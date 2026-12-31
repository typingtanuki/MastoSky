package com.mastosky.app

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.Parameters
import io.ktor.http.URLBuilder
import io.ktor.http.content.TextContent
import io.ktor.http.contentType
import io.ktor.http.formUrlEncode
import io.ktor.http.encodeURLParameter
import kotlinx.serialization.encodeToString
import kotlinx.datetime.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

private val apiJson = Json { ignoreUnknownKeys = true }
private const val BLUESKY_API = "https://bsky.social/xrpc"
private const val MASTODON_REDIRECT_URI = "mastosky://oauth"
private const val PAGE_SIZE = 40
private const val MAX_RESUME_PAGES = 10

expect fun createSocialHttpClient(): HttpClient

data class AccountFeed(val account: SocialAccount, val posts: List<TimelinePost>)
data class MastodonOAuthStart(val authorizationUrl: String, val pending: PendingMastodonOAuth)

expect fun createOAuthState(): String
expect fun createOAuthVerifier(): String
expect fun createOAuthChallenge(verifier: String): String
expect fun launchAuthorizationUrl(url: String)
expect val oauthCallback: kotlinx.coroutines.flow.StateFlow<String?>
expect fun updateOAuthCallback(uri: String?)

class SocialApi(private val client: HttpClient = createSocialHttpClient()) {
    suspend fun beginMastodonOAuth(instanceInput: String): MastodonOAuthStart {
        val baseUrl = normalizeInstance(instanceInput)
        val app = postForm(
            "$baseUrl/api/v1/apps",
            Parameters.build {
                append("client_name", "MastoSky")
                append("redirect_uris", MASTODON_REDIRECT_URI)
                append("scopes", "read")
            },
        ).jsonObject
        val verifier = createOAuthVerifier()
        val pending = PendingMastodonOAuth(
            baseUrl = baseUrl,
            clientId = app.string("client_id") ?: error("Mastodon did not return an OAuth client ID."),
            clientSecret = app.string("client_secret") ?: error("Mastodon did not return an OAuth client secret."),
            state = createOAuthState(),
            codeVerifier = verifier,
        )
        val url = URLBuilder("$baseUrl/oauth/authorize").apply {
            parameters.append("client_id", pending.clientId)
            parameters.append("redirect_uri", MASTODON_REDIRECT_URI)
            parameters.append("response_type", "code")
            parameters.append("scope", "read")
            parameters.append("state", pending.state)
            parameters.append("code_challenge", createOAuthChallenge(verifier))
            parameters.append("code_challenge_method", "S256")
        }.buildString()
        return MastodonOAuthStart(url, pending)
    }

    suspend fun completeMastodonOAuth(pending: PendingMastodonOAuth, callbackUri: String): SocialAccount {
        val callback = URLBuilder(callbackUri).build()
        require(callback.protocol.name == "mastosky" && callback.host == "oauth") {
            "Unexpected Mastodon sign-in callback."
        }
        require(callback.parameters["state"] == pending.state) {
            "Mastodon sign-in state did not match. Start sign-in again."
        }
        callback.parameters["error"]?.let { error("Mastodon sign-in was declined: $it") }
        val code = callback.parameters["code"] ?: error("Mastodon did not return an authorization code.")
        val token = postForm(
            "${pending.baseUrl}/oauth/token",
            Parameters.build {
                append("grant_type", "authorization_code")
                append("client_id", pending.clientId)
                append("client_secret", pending.clientSecret)
                append("redirect_uri", MASTODON_REDIRECT_URI)
                append("code", code)
                append("code_verifier", pending.codeVerifier)
            },
        ).jsonObject.string("access_token") ?: error("Mastodon did not return an access token.")
        return connectMastodon(pending.baseUrl, token, pending.clientId, pending.clientSecret)
    }

    suspend fun connectMastodon(
        instanceInput: String,
        accessToken: String,
        oauthClientId: String = "",
        oauthClientSecret: String = "",
    ): SocialAccount {
        require(accessToken.isNotBlank()) { "Enter a Mastodon access token." }
        val baseUrl = normalizeInstance(instanceInput)
        val user = getJson("$baseUrl/api/v1/accounts/verify_credentials", accessToken).jsonObject
        val acct = user.string("acct") ?: error("Mastodon returned no account handle.")
        val accountId = user.string("id") ?: error("Mastodon returned no account ID.")
        val label = user.string("display_name").orEmpty().ifBlank { acct }
        return SocialAccount(
            id = "mastodon:$baseUrl:$accountId",
            service = SocialService.MASTODON,
            label = label,
            baseUrl = baseUrl,
            handle = "@$acct",
            accessToken = accessToken.trim(),
            oauthClientId = oauthClientId,
            oauthClientSecret = oauthClientSecret,
        )
    }

    suspend fun connectBluesky(handle: String, appPassword: String): SocialAccount {
        require(handle.isNotBlank()) { "Enter your Bluesky handle." }
        require(appPassword.isNotBlank()) { "Enter a Bluesky app password." }
        val payload = postJson(
            "$BLUESKY_API/com.atproto.server.createSession",
            buildJsonObject {
                put("identifier", handle.trim())
                put("password", appPassword.trim())
            },
        ).jsonObject
        val did = payload.string("did") ?: error("Bluesky returned no account ID.")
        val resolvedHandle = payload.string("handle") ?: handle.trim()
        val accessJwt = payload.string("accessJwt") ?: error("Bluesky returned no access session.")
        return SocialAccount(
            id = "bluesky:$did",
            service = SocialService.BLUESKY,
            label = "@$resolvedHandle",
            baseUrl = BLUESKY_API,
            handle = resolvedHandle,
            accessToken = accessJwt,
            refreshToken = payload.string("refreshJwt").orEmpty(),
        )
    }

    suspend fun renewAccount(account: SocialAccount): SocialAccount = when (account.service) {
        SocialService.MASTODON -> connectMastodon(
            account.baseUrl,
            account.accessToken,
            account.oauthClientId,
            account.oauthClientSecret,
        )
        SocialService.BLUESKY -> {
            val payload = postJson(
                "$BLUESKY_API/com.atproto.server.refreshSession",
                emptyJsonObject(),
                account.refreshToken,
            ).jsonObject
            account.copy(
                accessToken = payload.string("accessJwt") ?: error("Bluesky did not renew the session."),
                refreshToken = payload.string("refreshJwt") ?: account.refreshToken,
                handle = payload.string("handle") ?: account.handle,
                label = payload.string("handle")?.let { "@$it" } ?: account.label,
            )
        }
    }

    suspend fun revokeAccount(account: SocialAccount) {
        when (account.service) {
            SocialService.MASTODON -> {
                if (account.oauthClientId.isBlank() || account.oauthClientSecret.isBlank()) return
                postForm(
                    "${account.baseUrl}/oauth/revoke",
                    Parameters.build {
                        append("client_id", account.oauthClientId)
                        append("client_secret", account.oauthClientSecret)
                        append("token", account.accessToken)
                    },
                )
            }
            SocialService.BLUESKY -> {
                var token = account.accessToken
                var response = deleteBlueskySession(token)
                if (response.status.value == 401 && account.refreshToken.isNotBlank()) {
                    token = postJson(
                        "$BLUESKY_API/com.atproto.server.refreshSession",
                        emptyJsonObject(),
                        account.refreshToken,
                    ).jsonObject.string("accessJwt") ?: error("Bluesky could not renew the session for sign-out.")
                    response = deleteBlueskySession(token)
                }
                if (response.status.value !in 200..299) {
                    error("Provider could not revoke the Bluesky session (${response.status.value}).")
                }
            }
        }
    }

    suspend fun fetchFeed(account: SocialAccount, marker: ReadMarker?): AccountFeed = when (account.service) {
        SocialService.MASTODON -> fetchMastodon(account, marker)
        SocialService.BLUESKY -> fetchBluesky(account, marker)
    }
    suspend fun fetchComments(account: SocialAccount, postId: String): List<TimelineComment> =
        when (account.service) {
            SocialService.MASTODON -> {
                val context = getJson(
                    "${account.baseUrl}/api/v1/statuses/${postId.encodeURLParameter()}/context",
                    account.accessToken,
                ).jsonObject
                context["descendants"]?.jsonArray.orEmpty().mapNotNull { item ->
                    val reply = item.jsonObject
                    val id = reply.string("id") ?: return@mapNotNull null
                    val createdAt = reply.string("created_at")?.toEpochMillis() ?: return@mapNotNull null
                    val author = reply["account"]?.jsonObject?.string("acct") ?: "Unknown"
                    TimelineComment(id, "@$author", reply.string("content").orEmpty().htmlToText(), createdAt)
                }
            }
            SocialService.BLUESKY -> {
                val payload = getJson(
                    "${account.baseUrl}/app.bsky.feed.getPostThread?uri=${postId.encodeURLParameter()}&depth=6&parentHeight=0",
                    account.accessToken,
                ).jsonObject
                val comments = mutableListOf<TimelineComment>()
                payload["thread"]?.jsonObject?.let { collectBlueskyReplies(it, comments, 0) }
                comments
            }
        }


    private suspend fun fetchMastodon(account: SocialAccount, marker: ReadMarker?): AccountFeed {
        val collected = mutableListOf<TimelinePost>()
        var maxId: String? = null
        var pageNumber = 0
        var keepPaging = true
        while (keepPaging && pageNumber < MAX_RESUME_PAGES) {
            val url = buildString {
                append(account.baseUrl).append("/api/v1/timelines/home?limit=").append(PAGE_SIZE)
                maxId?.let { append("&max_id=").append(it.encodeURLParameter()) }
            }
            val page = getJson(url, account.accessToken).jsonArray
            if (page.isEmpty()) break
            val pagePosts = page.mapNotNull { it.toMastodonPost(account) }
            collected += pagePosts
            pageNumber++
            keepPaging = marker != null && pagePosts.none { isUnreadAfter(it, marker) }
            maxId = page.lastOrNull()?.jsonObject?.string("id")
            if (maxId == null) break
        }
        return AccountFeed(account, collected)
    }

    private suspend fun fetchBluesky(original: SocialAccount, marker: ReadMarker?): AccountFeed {
        var account = original
        var response = blueskyTimeline(account, null)
        if (response.status.value == 401 && account.refreshToken.isNotBlank()) {
            val session = postJson(
                "$BLUESKY_API/com.atproto.server.refreshSession",
                emptyJsonObject(),
                account.refreshToken,
            ).jsonObject
            account = account.copy(
                accessToken = session.string("accessJwt") ?: error("Bluesky did not renew the session."),
                refreshToken = session.string("refreshJwt") ?: account.refreshToken,
            )
            response = blueskyTimeline(account, null)
        }

        val collected = mutableListOf<TimelinePost>()
        var cursor: String? = null
        var pageNumber = 0
        var pageResponse: HttpResponse? = response
        while (pageNumber < MAX_RESUME_PAGES) {
            val currentResponse = pageResponse ?: blueskyTimeline(account, cursor)
            val payload = checkedJson(currentResponse.status.value, currentResponse.bodyAsText()).jsonObject
            val feed = payload["feed"]?.jsonArray ?: JsonArray(emptyList())
            if (feed.isEmpty()) break
            val pagePosts = feed.mapNotNull { it.toBlueskyPost(account) }
            collected += pagePosts
            pageNumber++
            cursor = payload.string("cursor")
            val foundNextUnread = marker != null && pagePosts.any { isUnreadAfter(it, marker) }
            val reachedMarker = marker == null || foundNextUnread
            if (reachedMarker || cursor == null) break
            pageResponse = null
        }
        return AccountFeed(account, collected)
    }

    private fun collectBlueskyReplies(thread: JsonObject, output: MutableList<TimelineComment>, depth: Int) {
        if (depth >= 8) return
        thread["replies"]?.jsonArray.orEmpty().forEach { reply ->
            val nested = reply.jsonObject
            val post = nested["post"]?.jsonObject ?: return@forEach
            val record = post["record"]?.jsonObject ?: return@forEach
            val id = post.string("uri") ?: return@forEach
            val createdAt = (record.string("createdAt") ?: post.string("indexedAt"))?.toEpochMillis()
                ?: return@forEach
            val author = post["author"]?.jsonObject?.string("handle") ?: "Unknown"
            output += TimelineComment(id, "@$author", record.string("text").orEmpty(), createdAt)
            collectBlueskyReplies(nested, output, depth + 1)
        }
    }

    private suspend fun deleteBlueskySession(token: String): HttpResponse =
        client.post("$BLUESKY_API/com.atproto.server.deleteSession") {
            header(HttpHeaders.Authorization, "Bearer $token")
        }

    private suspend fun blueskyTimeline(account: SocialAccount, cursor: String?): HttpResponse = client.get(
        buildString {
            append(account.baseUrl).append("/app.bsky.feed.getTimeline?limit=").append(PAGE_SIZE)
            cursor?.let { append("&cursor=").append(it.encodeURLParameter()) }
        },
    ) {
        header(HttpHeaders.Authorization, "Bearer ${account.accessToken}")
    }

    private suspend fun getJson(url: String, token: String): JsonElement {
        val response = client.get(url) { header(HttpHeaders.Authorization, "Bearer $token") }
        return checkedJson(response.status.value, response.bodyAsText())
    }

    private suspend fun postForm(url: String, form: Parameters): JsonElement {
        val response = client.post(url) {
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(TextContent(form.formUrlEncode(), ContentType.Application.FormUrlEncoded))
        }
        return checkedJson(response.status.value, response.bodyAsText())
    }

    private suspend fun postJson(url: String, body: JsonObject, bearer: String? = null): JsonElement {
        val response = client.post(url) {
            contentType(ContentType.Application.Json)
            if (bearer != null) header(HttpHeaders.Authorization, "Bearer $bearer")
            setBody(TextContent(apiJson.encodeToString(JsonObject.serializer(), body), ContentType.Application.Json))
        }
        return checkedJson(response.status.value, response.bodyAsText())
    }

    private fun checkedJson(status: Int, body: String): JsonElement {
        if (status !in 200..299) {
            val reason = runCatching { apiJson.parseToJsonElement(body).jsonObject.string("message") }.getOrNull()
                ?: runCatching { apiJson.parseToJsonElement(body).jsonObject.string("error") }.getOrNull()
            error(reason?.let { "Service request failed ($status): $it" } ?: "Service request failed ($status).")
        }
        return if (body.isBlank()) emptyJsonObject() else apiJson.parseToJsonElement(body)
    }
}

internal fun JsonElement.toMastodonPost(account: SocialAccount): TimelinePost? {
    val status = jsonObject
    if (status["in_reply_to_id"]?.jsonPrimitive?.contentOrNull != null) return null
    val id = status.string("id") ?: return null
    val createdAt = status.string("created_at")?.toEpochMillis() ?: return null
    val author = status["account"]?.jsonObject?.string("acct") ?: account.handle
    val images = status["media_attachments"]?.jsonArray.orEmpty().mapNotNull { attachment ->
        val image = attachment.jsonObject
        if (image.string("type") != "image") return@mapNotNull null
        val url = image.string("url")?.takeIf { it.startsWith("https://", ignoreCase = true) }
            ?: return@mapNotNull null
        TimelineImage(url, image.string("description").orEmpty())
    }
    return TimelinePost(
        id = id,
        accountId = account.id,
        accountName = "Mastodon · ${account.handle}",
        service = SocialService.MASTODON,
        author = "@$author",
        text = status.string("content").orEmpty().htmlToText(),
        createdAtEpochMillis = createdAt,
        canonicalId = status.string("url") ?: "mastodon:${account.baseUrl}:$id",
        images = images,
    )
}

internal fun JsonElement.toBlueskyPost(account: SocialAccount): TimelinePost? {
    val post = jsonObject["post"]?.jsonObject ?: return null
    val record = post["record"]?.jsonObject ?: return null
    if (record["reply"] != null && record["reply"] != kotlinx.serialization.json.JsonNull) return null
    val id = post.string("uri") ?: return null
    val createdAt = (record.string("createdAt") ?: post.string("indexedAt"))?.toEpochMillis() ?: return null
    val author = post["author"]?.jsonObject?.string("handle") ?: account.handle
    val embed = post["embed"]?.jsonObject
    val imageItems = embed?.get("images")?.jsonArray
        ?: embed?.get("media")?.jsonObject?.get("images")?.jsonArray
    val images = imageItems.orEmpty().mapNotNull { image ->
        val fields = image.jsonObject
        val url = fields.string("fullsize")?.takeIf { it.startsWith("https://", ignoreCase = true) }
            ?: return@mapNotNull null
        TimelineImage(url, fields.string("alt").orEmpty())
    }
    return TimelinePost(
        id = id,
        accountId = account.id,
        accountName = "Bluesky · @${account.handle}",
        service = SocialService.BLUESKY,
        author = "@$author",
        text = record.string("text").orEmpty(),
        createdAtEpochMillis = createdAt,
        canonicalId = "atproto:$id",
        images = images,
    )
}

private fun isUnreadAfter(post: TimelinePost, marker: ReadMarker): Boolean =
    post.createdAtEpochMillis < marker.createdAtEpochMillis ||
        (post.createdAtEpochMillis == marker.createdAtEpochMillis && post.id > marker.postId)

private fun emptyJsonObject() = JsonObject(emptyMap())

private fun JsonObject.string(name: String): String? = this[name]?.jsonPrimitive?.contentOrNull

private fun normalizeInstance(input: String): String {
    val candidate = input.trim().trimEnd('/')
    require(candidate.isNotEmpty()) { "Enter your Mastodon instance domain." }
    require(!candidate.startsWith("http://", ignoreCase = true)) { "Mastodon instances must use HTTPS." }
    val normalized = if (candidate.startsWith("https://", ignoreCase = true)) candidate else "https://$candidate"
    val hostAndPath = normalized.substringAfter("://")
    require(hostAndPath.isNotBlank() && !hostAndPath.contains('/') && !hostAndPath.contains('@')) {
        "Enter an instance domain, not a profile URL."
    }
    require(normalized.startsWith("https://", ignoreCase = true)) { "Mastodon instances must use HTTPS." }
    return normalized
}

private fun String.toEpochMillis(): Long? = runCatching { Instant.parse(this).toEpochMilliseconds() }.getOrNull()

private fun String.htmlToText(): String = replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
    .replace(Regex("</p\\s*>", RegexOption.IGNORE_CASE), "\n\n")
    .replace(Regex("<[^>]*>"), "")
    .replace("&amp;", "&")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&quot;", "\"")
    .replace("&#39;", "'")
    .trim()
