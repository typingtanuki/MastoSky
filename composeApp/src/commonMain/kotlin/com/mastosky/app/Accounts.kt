package com.mastosky.app

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.datetime.Clock

@Serializable
data class SocialAccount(
    val id: String,
    val service: SocialService,
    val label: String,
    val baseUrl: String,
    val handle: String,
    val accessToken: String,
    val refreshToken: String = "",
    val oauthClientId: String = "",
    val oauthClientSecret: String = "",
)

@Serializable
enum class SocialService { MASTODON, BLUESKY }

private val storageJson = Json { ignoreUnknownKeys = true }

fun loadAccounts(): List<SocialAccount> = platformReadSecureValue(ACCOUNTS_KEY)
    ?.let { runCatching { storageJson.decodeFromString<List<SocialAccount>>(it) }.getOrNull() }
    .orEmpty()

fun saveAccounts(accounts: List<SocialAccount>) {
    platformWriteSecureValue(ACCOUNTS_KEY, storageJson.encodeToString(accounts))
}

@Serializable
data class PendingMastodonOAuth(
    val baseUrl: String,
    val clientId: String,
    val clientSecret: String,
    val state: String,
    val codeVerifier: String,
)

fun loadPendingMastodonOAuth(): PendingMastodonOAuth? = platformReadSecureValue(PENDING_OAUTH_KEY)
    ?.let { runCatching { storageJson.decodeFromString<PendingMastodonOAuth>(it) }.getOrNull() }

fun savePendingMastodonOAuth(pending: PendingMastodonOAuth?) {
    val serialized = pending?.let { storageJson.encodeToString(it) }.orEmpty()
    platformWriteSecureValue(PENDING_OAUTH_KEY, serialized)
}

fun loadReadPosts(): Set<ReadPost> {
    val now = Clock.System.now().toEpochMilliseconds()
    val stored = platformReadSecureValue(READ_POSTS_KEY)
    val decoded = stored?.let {
        runCatching { storageJson.decodeFromString<Set<ReadPost>>(it) }.getOrNull()
    }
    val readPosts = decoded ?: platformReadSecureValue(LEGACY_MARKERS_KEY)
        ?.let { raw -> runCatching { storageJson.decodeFromString<Map<String, ReadMarker>>(raw) }.getOrNull() }
        .orEmpty()
        .map { (accountId, marker) -> ReadPost(accountId, marker.postId, marker.createdAtEpochMillis) }
        .toSet()

    val recentReadPosts = readPosts.filter { it.createdAtEpochMillis >= now - READ_RETENTION_MILLIS }.toSet()
    if (decoded == null || recentReadPosts != decoded) saveReadPosts(recentReadPosts)
    return recentReadPosts
}

fun saveReadPosts(readPosts: Set<ReadPost>) {
    platformWriteSecureValue(READ_POSTS_KEY, storageJson.encodeToString(readPosts))
}

@Serializable
data class AppPreferences(
    val showReposts: Boolean = true,
    val hideHashtags: Boolean = false,
    val hideImages: Boolean = false,
    val confirmLinkOpening: Boolean = false,
)

fun loadAppPreferences(): AppPreferences =
    platformReadSecureValue(APP_PREFERENCES_KEY)
        ?.let { runCatching { storageJson.decodeFromString<AppPreferences>(it) }.getOrNull() }
        ?: AppPreferences()

fun saveAppPreferences(preferences: AppPreferences) {
    platformWriteSecureValue(APP_PREFERENCES_KEY, storageJson.encodeToString(preferences))
}

fun loadBookmarkedPosts(): List<BookmarkedPost> =
    platformReadSecureValue(BOOKMARKS_KEY)
        ?.let { runCatching { storageJson.decodeFromString<List<BookmarkedPost>>(it) }.getOrNull() }
        .orEmpty()
        .sortedByDescending { it.bookmarkedAtEpochMillis }

fun saveBookmarkedPosts(bookmarks: List<BookmarkedPost>) {
    platformWriteSecureValue(BOOKMARKS_KEY, storageJson.encodeToString(bookmarks))
}

private const val ACCOUNTS_KEY = "accounts-v1"
private const val LEGACY_MARKERS_KEY = "read-markers-v1"
private const val READ_POSTS_KEY = "read-posts-v2"
private const val PENDING_OAUTH_KEY = "pending-mastodon-oauth-v1"
private const val APP_PREFERENCES_KEY = "app-preferences-v1"
private const val BOOKMARKS_KEY = "bookmarks-v1"

expect fun platformReadSecureValue(key: String): String?
expect fun platformWriteSecureValue(key: String, value: String)
