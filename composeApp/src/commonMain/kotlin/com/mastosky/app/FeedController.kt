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
    val loading: Boolean = false,
    val error: String? = null,
) {
    val timeline: TimelineState get() = TimelineState(posts, readPosts)
}

class FeedController(private val api: SocialApi = SocialApi()) {
    private val _state = MutableStateFlow(FeedUiState())
    val state: StateFlow<FeedUiState> = _state.asStateFlow()

    suspend fun refresh() {
        if (_state.value.loading) return
        val now = Clock.System.now().toEpochMilliseconds()
        val cutoff = now - READ_RETENTION_MILLIS
        val current = _state.value
        val recentReads = current.readPosts.filter { it.createdAtEpochMillis >= cutoff }.toSet()
        if (recentReads != current.readPosts) saveReadPosts(recentReads)
        _state.value = current.copy(loading = true, error = null, readPosts = recentReads)
        val refreshed = _state.value
        val loaded = mutableListOf<TimelinePost>()
        val refreshedAccounts = mutableListOf<SocialAccount>()
        val errors = mutableListOf<String>()
        for (account in refreshed.accounts) {
            try {
                val feed = api.fetchFeed(account, cutoff)
                refreshedAccounts += feed.account
                loaded += feed.posts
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
            posts = loaded.distinctBy { "${it.accountId}:${it.id}" },
            loading = false,
            error = errors.takeIf { it.isNotEmpty() }?.joinToString("\n"),
        )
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
