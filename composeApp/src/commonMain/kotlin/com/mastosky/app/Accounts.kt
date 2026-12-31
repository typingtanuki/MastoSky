package com.mastosky.app

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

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

fun loadReadMarkers(): Map<String, ReadMarker> = platformReadSecureValue(MARKERS_KEY)
    ?.let { runCatching { storageJson.decodeFromString<Map<String, ReadMarker>>(it) }.getOrNull() }
    .orEmpty()

fun saveReadMarkers(markers: Map<String, ReadMarker>) {
    platformWriteSecureValue(MARKERS_KEY, storageJson.encodeToString(markers))
}

private const val ACCOUNTS_KEY = "accounts-v1"
private const val MARKERS_KEY = "read-markers-v1"
private const val PENDING_OAUTH_KEY = "pending-mastodon-oauth-v1"

expect fun platformReadSecureValue(key: String): String?
expect fun platformWriteSecureValue(key: String, value: String)
