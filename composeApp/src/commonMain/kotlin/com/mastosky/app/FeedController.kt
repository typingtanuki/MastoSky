package com.mastosky.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.datetime.Clock
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class FeedUiState(
    val accounts: List<SocialAccount> = loadAccounts(),
    val posts: List<TimelinePost> = emptyList(),
    val readPosts: Set<ReadPost> = loadReadPosts(),
    val bookmarks: List<BookmarkedPost> = loadBookmarkedPosts(),
    val preferences: AppPreferences = loadAppPreferences(),
    val olderCursors: Map<String, String> = emptyMap(),
    val historyComplete: Set<String> = emptySet(),
    val loading: Boolean = false,
    val loadingOlder: Boolean = false,
    val error: String? = null,
) {
    val timeline: TimelineState get() = TimelineState(posts, readPosts, showReposts = preferences.showReposts)
}

class FeedController(private val api: SocialApi = SocialApi()) {
    private companion object {
        const val OLDER_PAGE_BATCH_SIZE = 3
    }
    private val _state = MutableStateFlow(FeedUiState())
    val state: StateFlow<FeedUiState> = _state.asStateFlow()

    suspend fun refresh() {
        if (_state.value.loading) return
        val now = Clock.System.now().toEpochMilliseconds()
        val cutoff = now - READ_RETENTION_MILLIS
        val current = _state.value
        val recentReads = current.readPosts.filter { it.createdAtEpochMillis >= cutoff }.toSet()
        if (recentReads != current.readPosts) saveReadPosts(recentReads)
        _state.value = current.copy(loading = true, loadingOlder = false, error = null, readPosts = recentReads)
        val refreshed = _state.value
        val loaded = mutableListOf<TimelinePost>()
        val refreshedAccounts = mutableListOf<SocialAccount>()
        val olderCursors = refreshed.olderCursors.toMutableMap()
        val historyComplete = refreshed.historyComplete.toMutableSet()
        val errors = mutableListOf<String>()
        for (account in refreshed.accounts) {
            try {
                val feed = api.fetchFeed(account, cutoff)
                refreshedAccounts += feed.account
                loaded += feed.posts
                if (account.id !in olderCursors && account.id !in historyComplete) {
                    feed.nextCursor?.let { olderCursors[account.id] = it } ?: historyComplete.add(account.id)
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                refreshedAccounts += account
                loaded += refreshed.posts.filter { it.accountId == account.id }
                errors += "${account.label}: ${failure.message ?: "Could not refresh feed."}"
            }
        }
        saveAccounts(refreshedAccounts)
        _state.value = _state.value.copy(
            accounts = refreshedAccounts,
            posts = (loaded + refreshed.posts.filter { it.createdAtEpochMillis >= cutoff })
                .distinctBy { "${it.accountId}:${it.id}" },
            olderCursors = olderCursors,
            historyComplete = historyComplete,
            loading = false,
            error = errors.takeIf { it.isNotEmpty() }?.joinToString("\n"),
        )
    }

    suspend fun loadOlder() {
        val current = _state.value
        if (current.loading || current.olderCursors.isEmpty()) return
        val cutoff = Clock.System.now().toEpochMilliseconds() - READ_RETENTION_MILLIS
        _state.value = current.copy(loading = true, loadingOlder = true, error = null)
        val refreshed = _state.value
        val accounts = refreshed.accounts.toMutableList()
        val olderCursors = refreshed.olderCursors.toMutableMap()
        val historyComplete = refreshed.historyComplete.toMutableSet()
        val loaded = mutableListOf<TimelinePost>()
        val errors = mutableListOf<String>()

        for ((accountId, cursor) in refreshed.olderCursors) {
            val accountIndex = accounts.indexOfFirst { it.id == accountId }
            val account = accounts.getOrNull(accountIndex)
            if (account == null) {
                olderCursors.remove(accountId)
                historyComplete += accountId
                continue
            }
            try {
                val feed = api.fetchFeed(account, cutoff, cursor, pageLimit = OLDER_PAGE_BATCH_SIZE)
                accounts[accountIndex] = feed.account
                loaded += feed.posts
                if (feed.nextCursor == null) {
                    olderCursors.remove(accountId)
                    historyComplete += accountId
                } else {
                    olderCursors[accountId] = feed.nextCursor
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                errors += "${account.label}: ${failure.message ?: "Could not load older posts."}"
            }
        }

        saveAccounts(accounts)
        val latest = _state.value
        _state.value = latest.copy(
            accounts = accounts,
            posts = (latest.posts.filter { it.createdAtEpochMillis >= cutoff } + loaded)
                .distinctBy { "${it.accountId}:${it.id}" },
            olderCursors = olderCursors,
            historyComplete = historyComplete,
            loading = false,
            loadingOlder = false,
            error = errors.takeIf { it.isNotEmpty() }?.joinToString("\n"),
        )
    }

    fun updatePreferences(preferences: AppPreferences) {
        if (preferences == _state.value.preferences) return
        saveAppPreferences(preferences)
        _state.value = _state.value.copy(preferences = preferences)
    }

    fun toggleBookmark(post: TimelinePost) {
        val current = _state.value
        val key = post.bookmarkKey()
        val alreadyBookmarked = current.bookmarks.any { it.post.bookmarkKey() == key }
        val bookmarks = if (alreadyBookmarked) {
            current.bookmarks.filterNot { it.post.bookmarkKey() == key }
        } else {
            (listOf(BookmarkedPost(post, Clock.System.now().toEpochMilliseconds())) + current.bookmarks)
                .sortedByDescending { it.bookmarkedAtEpochMillis }
        }
        saveBookmarkedPosts(bookmarks)
        _state.value = current.copy(bookmarks = bookmarks)
    }

    suspend fun beginMastodonLogin(instance: String): String? {
        _state.value = _state.value.copy(loading = true, error = null)
        return try {
            val start = api.beginMastodonOAuth(instance)
            savePendingMastodonOAuth(start.pending)
            _state.value = _state.value.copy(loading = false)
            start.authorizationUrl
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            _state.value = _state.value.copy(loading = false, error = failure.message ?: "Could not start Mastodon login.")
            null
        }
    }

    suspend fun completeMastodonLogin(callbackUri: String) {
        val pending = loadPendingMastodonOAuth()
        if (pending == null) {
            updateError("Mastodon login expired. Start the login flow again.")
            return
        }
        _state.value = _state.value.copy(loading = true, error = null)
        try {
            val account = api.completeMastodonOAuth(pending, callbackUri)
            addAccount(account)
            savePendingMastodonOAuth(null)
            refresh()
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            savePendingMastodonOAuth(null)
            _state.value = _state.value.copy(loading = false, error = failure.message ?: "Could not finish Mastodon login.")
        }
    }

    fun cancelMastodonLogin() {
        savePendingMastodonOAuth(null)
    }

    suspend fun addBluesky(handle: String, appPassword: String) {
        runConnection {
            val account = api.connectBluesky(handle, appPassword)
            addAccount(account)
        }
    }

    suspend fun renewAccount(account: SocialAccount) {
        if (_state.value.loading) return
        _state.value = _state.value.copy(loading = true, error = null)
        try {
            val renewed = api.renewAccount(account)
            val accounts = _state.value.accounts.map { if (it.id == account.id) renewed else it }
            saveAccounts(accounts)
            _state.value = _state.value.copy(accounts = accounts, loading = false)
            refresh()
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            _state.value = _state.value.copy(loading = false, error = failure.message ?: "Could not renew account login.")
        }
    }

    suspend fun removeAccount(account: SocialAccount) {
        if (_state.value.loading) return
        _state.value = _state.value.copy(loading = true, error = null)
        var revokeWarning: String? = null
        try {
            api.revokeAccount(account)
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            revokeWarning = "Removed from this device, but provider sign-out failed: ${failure.message ?: "unknown error"}"
        }
        val accounts = _state.value.accounts.filterNot { it.id == account.id }
        val readPosts = _state.value.readPosts.filterNot { it.accountId == account.id }.toSet()
        saveAccounts(accounts)
        saveReadPosts(readPosts)
        _state.value = _state.value.copy(
            accounts = accounts,
            readPosts = readPosts,
            olderCursors = _state.value.olderCursors - account.id,
            historyComplete = _state.value.historyComplete - account.id,
            posts = _state.value.posts.filterNot { it.accountId == account.id },
            loading = false,
            error = revokeWarning,
        )
    }

    suspend fun loadComments(post: TimelinePost): List<TimelineComment> {
        val source = post.sources.firstOrNull() ?: error("Post has no source account.")
        val account = _state.value.accounts.firstOrNull { it.id == source.accountId }
            ?: error("The account for this post is no longer connected.")
        return api.fetchComments(account, source.postId)
    }

    fun markRead(post: TimelinePost, sources: List<PostSource> = post.sources) {
        val current = _state.value
        val next = current.timeline.markRead(post, sources)
        if (next.readPosts != current.readPosts) {
            saveReadPosts(next.readPosts)
            _state.value = current.copy(readPosts = next.readPosts)
        }
    }

    private suspend fun runConnection(connect: suspend () -> Unit) {
        _state.value = _state.value.copy(loading = true, error = null)
        try {
            connect()
            refresh()
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            _state.value = _state.value.copy(loading = false, error = failure.message ?: "Could not connect account.")
        }
    }

    private fun addAccount(account: SocialAccount) {
        val existing = _state.value.accounts
        val updated = if (existing.any { it.id == account.id }) {
            existing.map { if (it.id == account.id) account else it }
        } else {
            existing + account
        }
        saveAccounts(updated)
        _state.value = _state.value.copy(accounts = updated, loading = false)
    }

    private fun updateError(message: String) {
        _state.value = _state.value.copy(error = message)
    }
}
