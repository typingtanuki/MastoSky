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
import kotlinx.serialization.json.JsonNull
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

expect fun createSocialHttpClient(): HttpClient

data class AccountFeed(
    val account: SocialAccount,
    val posts: List<TimelinePost>,
    val nextCursor: String? = null,
)
data class MastodonOAuthStart(val authorizationUrl: String, val pending: PendingMastodonOAuth)

internal data class ParsedPostText(val text: String, val links: List<PostLink>)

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
            val payload = refreshBlueskySession(account.refreshToken)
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
                    token = refreshBlueskySession(account.refreshToken).string("accessJwt")
                        ?: error("Bluesky could not renew the session for sign-out.")
                    response = deleteBlueskySession(token)
                }
                if (response.status.value !in 200..299) {
                    error("Provider could not revoke the Bluesky session (${response.status.value}).")
                }
            }
        }
    }

    suspend fun fetchFeed(
        account: SocialAccount,
        cutoffEpochMillis: Long,
        cursor: String? = null,
        pageLimit: Int = 1,
    ): AccountFeed {
        require(pageLimit > 0) { "Page limit must be positive." }
        return when (account.service) {
            SocialService.MASTODON -> fetchMastodon(account, cutoffEpochMillis, cursor, pageLimit)
            SocialService.BLUESKY -> fetchBluesky(account, cutoffEpochMillis, cursor, pageLimit)
        }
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
                    val parsed = reply.string("content").orEmpty().htmlToPostText(account.baseUrl)
                    TimelineComment(id, "@$author", parsed.text, createdAt, parsed.links)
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


    private suspend fun fetchMastodon(
        account: SocialAccount,
        cutoffEpochMillis: Long,
        cursor: String?,
        pageLimit: Int,
    ): AccountFeed {
        val collected = mutableListOf<TimelinePost>()
        var maxId = cursor
        var nextCursor: String? = null
        var pageCount = 0
        while (pageCount < pageLimit) {
            val url = buildString {
                append(account.baseUrl).append("/api/v1/timelines/home?limit=").append(PAGE_SIZE)
                maxId?.let { append("&max_id=").append(it.encodeURLParameter()) }
            }
            val page = getJson(url, account.accessToken).jsonArray
            if (page.isEmpty()) break
            val pagePosts = page.mapNotNull { it.toMastodonPost(account) }
            collected += pagePosts.filter { it.createdAtEpochMillis >= cutoffEpochMillis }
            pageCount++

            val oldestPost = page.mapNotNull { it.jsonObject.string("created_at")?.toEpochMillis() }.minOrNull()
            if (oldestPost != null && oldestPost < cutoffEpochMillis) {
                nextCursor = null
                break
            }
            val nextMaxId = page.lastOrNull()?.jsonObject?.string("id")
            if (nextMaxId == null || nextMaxId == maxId || page.size < PAGE_SIZE) {
                nextCursor = null
                break
            }
            maxId = nextMaxId
            nextCursor = maxId
        }
        return AccountFeed(account, collected, nextCursor)
    }

    private suspend fun fetchBluesky(
        original: SocialAccount,
        cutoffEpochMillis: Long,
        cursor: String?,
        pageLimit: Int,
    ): AccountFeed {
        var account = original
        var currentCursor = cursor
        var page = fetchBlueskyPage(account, currentCursor)
        account = page.account
        val collected = mutableListOf<TimelinePost>()
        var nextCursor: String? = null
        var pageCount = 0
        while (pageCount < pageLimit) {
            val body = page.body ?: page.response.bodyAsText()
            val payload = checkedJson(page.response.status.value, body).jsonObject
            val feed = payload["feed"]?.jsonArray ?: JsonArray(emptyList())
            if (feed.isEmpty()) {
                nextCursor = null
                break
            }
            val pagePosts = feed.mapNotNull { it.toBlueskyPost(account) }
            collected += pagePosts.filter { it.createdAtEpochMillis >= cutoffEpochMillis }
            pageCount++

            val oldestPost = feed.mapNotNull { item ->
                val entry = item.jsonObject
                val post = entry["post"]?.jsonObject ?: return@mapNotNull null
                val record = post["record"]?.jsonObject
                val reason = entry["reason"] as? JsonObject
                val repostedAt = reason
                    ?.takeIf { it.string("\$type") == "app.bsky.feed.defs#reasonRepost" }
                    ?.string("indexedAt")
                    ?.toEpochMillis()
                repostedAt ?: (record?.string("createdAt") ?: post.string("indexedAt"))?.toEpochMillis()
            }.minOrNull()
            if (oldestPost != null && oldestPost < cutoffEpochMillis) {
                nextCursor = null
                break
            }
            val responseCursor = payload.string("cursor")
            if (responseCursor == null || responseCursor == currentCursor) {
                nextCursor = null
                break
            }
            nextCursor = responseCursor
            if (pageCount < pageLimit) {
                currentCursor = responseCursor
                page = fetchBlueskyPage(account, currentCursor)
                account = page.account
            }
        }
        return AccountFeed(account, collected, nextCursor)
    }

    private suspend fun fetchBlueskyPage(account: SocialAccount, cursor: String?): BlueskyPageResponse {
        val response = blueskyTimeline(account, cursor)
        if (account.refreshToken.isBlank() || response.status.value !in 400..401) {
            return BlueskyPageResponse(account, response)
        }

        val status = response.status.value
        val body = if (status == 400) response.bodyAsText() else null
        val expired = status == 401 || isExpiredBlueskyToken(status, body.orEmpty())
        if (!expired) {
            checkedJson(status, body.orEmpty())
            return BlueskyPageResponse(account, response)
        }

        val session = refreshBlueskySession(account.refreshToken)
        val renewedAccount = account.copy(
            accessToken = session.string("accessJwt") ?: error("Bluesky did not renew the session."),
            refreshToken = session.string("refreshJwt") ?: account.refreshToken,
        )
        return BlueskyPageResponse(renewedAccount, blueskyTimeline(renewedAccount, cursor))
    }

    private fun isExpiredBlueskyToken(status: Int, body: String): Boolean {
        if (status != 400) return false
        val payload = runCatching { apiJson.parseToJsonElement(body).jsonObject }.getOrNull() ?: return false
        return listOfNotNull(payload.string("error"), payload.string("message")).any { reason ->
            reason.contains("expired", ignoreCase = true) && reason.contains("token", ignoreCase = true)
        }
    }

    private data class BlueskyPageResponse(
        val account: SocialAccount,
        val response: HttpResponse,
        val body: String? = null,
    )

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
            val text = record.string("text").orEmpty()
            output += TimelineComment(id, "@$author", text, createdAt, parseBlueskyLinks(record, text))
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

    private suspend fun refreshBlueskySession(refreshToken: String): JsonObject =
        client.post("$BLUESKY_API/com.atproto.server.refreshSession") {
            header(HttpHeaders.Authorization, "Bearer $refreshToken")
        }.let { response ->
            checkedJson(response.status.value, response.bodyAsText()).jsonObject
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
    val reblog = status["reblog"] as? JsonObject
    val contentStatus = reblog ?: status
    if (status["in_reply_to_id"]?.jsonPrimitive?.contentOrNull != null ||
        contentStatus["in_reply_to_id"]?.jsonPrimitive?.contentOrNull != null
    ) return null
    val id = status.string("id") ?: return null
    val createdAt = status.string("created_at")?.toEpochMillis() ?: return null
    val author = contentStatus["account"]?.jsonObject?.string("acct") ?: account.handle
    val repostedBy = if (reblog == null) null else status["account"]?.jsonObject?.string("acct")?.let { "@$it" }
    val images = mutableListOf<TimelineImage>()
    val media = mutableListOf<TimelineMedia>()
    contentStatus["media_attachments"]?.jsonArray.orEmpty().forEach { attachment ->
        val item = attachment.jsonObject
        val url = item.string("url")?.takeIf { it.startsWith("https://", ignoreCase = true) } ?: return@forEach
        val altText = item.string("description").orEmpty()
        when (item.string("type")) {
            "image" -> images += TimelineImage(url, altText)
            "audio" -> media += TimelineMedia(url, TimelineMediaKind.AUDIO, altText)
            "video", "gifv" -> media += TimelineMedia(
                url,
                TimelineMediaKind.VIDEO,
                altText,
                item.string("preview_url")?.takeIf { it.startsWith("https://", ignoreCase = true) },
            )
        }
    }
    val parsedText = contentStatus.string("content").orEmpty().htmlToPostText(account.baseUrl)
    val warning = contentStatus.string("spoiler_text").orEmpty().trim().takeIf { it.isNotEmpty() }
        ?: "Sensitive content".takeIf { contentStatus.string("sensitive") == "true" }
    val originalId = contentStatus.string("id") ?: id
    return TimelinePost(
        id = id,
        accountId = account.id,
        accountName = "Mastodon · ${account.handle}",
        service = SocialService.MASTODON,
        author = "@$author",
        text = parsedText.text,
        createdAtEpochMillis = createdAt,
        canonicalId = contentStatus.string("url") ?: "mastodon:${account.baseUrl}:$originalId",
        isRepost = reblog != null,
        repostedBy = repostedBy,
        contentWarning = warning,
        links = parsedText.links,
        images = images,
        media = media,
    )
}

internal fun JsonElement.toBlueskyPost(account: SocialAccount): TimelinePost? {
    val entry = jsonObject
    val post = entry["post"]?.jsonObject ?: return null
    val record = post["record"]?.jsonObject ?: return null
    if (record["reply"] != null && record["reply"] != JsonNull) return null
    val id = post.string("uri") ?: return null
    val reason = entry["reason"] as? JsonObject
    val isRepost = reason?.string("\$type") == "app.bsky.feed.defs#reasonRepost"
    val repostedBy = if (isRepost) reason?.get("by")?.jsonObject?.string("handle")?.let { "@$it" } else null
    val postCreatedAt = (record.string("createdAt") ?: post.string("indexedAt"))?.toEpochMillis() ?: return null
    val createdAt = if (isRepost) {
        reason?.string("indexedAt")?.toEpochMillis() ?: postCreatedAt
    } else {
        postCreatedAt
    }
    val author = post["author"]?.jsonObject?.string("handle") ?: account.handle
    val embed = post["embed"]?.jsonObject ?: record["embed"]?.jsonObject
    val imageItems = embed?.get("images")?.jsonArray
        ?: embed?.get("media")?.jsonObject?.get("images")?.jsonArray
    val images = imageItems.orEmpty().mapNotNull { image ->
        val fields = image.jsonObject
        val url = (fields.string("fullsize") ?: fields.string("url"))
            ?.takeIf { it.startsWith("https://", ignoreCase = true) }
            ?: return@mapNotNull null
        TimelineImage(url, fields.string("alt").orEmpty())
    }
    val mediaEmbed = embed?.get("media")?.jsonObject ?: embed
    val external = mediaEmbed?.get("external")?.jsonObject ?: embed?.get("external")?.jsonObject
    val externalImage = external?.string("thumb")
        ?.takeIf { it.startsWith("https://", ignoreCase = true) }
        ?.let { TimelineImage(it, external.string("description").orEmpty()) }
    val allImages = images.ifEmpty { listOfNotNull(externalImage) }
    val playlist = mediaEmbed?.string("playlist")
        ?.takeIf { it.startsWith("https://", ignoreCase = true) }
    val media = listOfNotNull(
        playlist?.let { TimelineMedia(it, TimelineMediaKind.VIDEO, mediaEmbed?.string("alt").orEmpty(), mediaEmbed?.string("thumbnail")) },
        external?.let { audioExternalMedia(it) },
    )
    val text = record.string("text").orEmpty()
    return TimelinePost(
        id = id,
        accountId = account.id,
        accountName = "Bluesky · @${account.handle}",
        service = SocialService.BLUESKY,
        author = "@$author",
        text = text,
        createdAtEpochMillis = createdAt,
        canonicalId = "atproto:$id",
        isRepost = isRepost,
        repostedBy = repostedBy,
        contentWarning = blueskyContentWarning(post, record),
        links = parseBlueskyLinks(record, text),
        images = allImages,
        media = media,
    )
}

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

private val HtmlAnchorPattern = Regex(
    """<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>(.*?)</a>""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
)

private fun String.htmlToPostText(baseUrl: String): ParsedPostText {
    val output = StringBuilder()
    val links = mutableListOf<PostLink>()
    var cursor = 0
    HtmlAnchorPattern.findAll(this).forEach { match ->
        output.append(cleanHtmlText(substring(cursor, match.range.first)))
        val label = cleanHtmlText(match.groupValues[2]).trim()
        val href = decodeHtmlEntities(match.groupValues[1]).trim()
        val target = when {
            href.startsWith("https://", ignoreCase = true) || href.startsWith("http://", ignoreCase = true) -> href
            href.startsWith("/") -> baseUrl.trimEnd('/') + href
            else -> null
        }
        val displayText = label.ifEmpty { href }
        if (displayText.isNotEmpty()) {
            val start = output.length
            output.append(displayText)
            if (target != null) links += PostLink(start, output.length, target)
        }
        cursor = match.range.last + 1
    }
    output.append(cleanHtmlText(substring(cursor)))
    val untrimmed = output.toString()
    val trimStart = untrimmed.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) untrimmed.length else it }
    val trimEnd = untrimmed.indexOfLast { !it.isWhitespace() } + 1
    val text = untrimmed.substring(trimStart, trimEnd.coerceAtLeast(trimStart))
    return ParsedPostText(
        text,
        links.mapNotNull { link ->
            val start = link.start - trimStart
            val end = link.end - trimStart
            if (start < 0 || end > text.length || start >= end) null else link.copy(start = start, end = end)
        },
    )
}

private fun cleanHtmlText(html: String): String = decodeHtmlEntities(
    html.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("</p\\s*>", RegexOption.IGNORE_CASE), "\n\n")
        .replace(Regex("<[^>]*>"), ""),
)

private fun decodeHtmlEntities(value: String): String = value
    .replace("&amp;", "&")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&quot;", "\"")
    .replace("&#39;", "'")
    .replace("&nbsp;", " ")

private fun audioExternalMedia(external: JsonObject): TimelineMedia? {
    val url = external.string("uri")?.takeIf { it.startsWith("https://", ignoreCase = true) } ?: return null
    val mimeType = external.string("mimeType").orEmpty()
    val path = url.substringBefore('?').lowercase()
    return if (mimeType.startsWith("audio/") || listOf(".mp3", ".m4a", ".aac", ".ogg", ".opus", ".wav").any(path::endsWith)) {
        TimelineMedia(url, TimelineMediaKind.AUDIO, external.string("description").orEmpty())
    } else {
        null
    }
}

private fun parseBlueskyLinks(record: JsonObject, text: String): List<PostLink> =
    record["facets"]?.jsonArray.orEmpty().flatMap { facet ->
        val value = facet.jsonObject
        val index = value["index"]?.jsonObject ?: return@flatMap emptyList()
        val start = index.string("byteStart")?.toIntOrNull()?.let { utf8OffsetToUtf16(text, it) }
            ?: return@flatMap emptyList()
        val end = index.string("byteEnd")?.toIntOrNull()?.let { utf8OffsetToUtf16(text, it) }
            ?: return@flatMap emptyList()
        if (start >= end || end > text.length) return@flatMap emptyList()
        value["features"]?.jsonArray.orEmpty().mapNotNull { feature ->
            val item = feature.jsonObject
            when (item.string("\$type")) {
                "app.bsky.richtext.facet#link" -> item.string("uri")?.let { PostLink(start, end, it) }
                "app.bsky.richtext.facet#mention" -> item.string("did")?.let { PostLink(start, end, "https://bsky.app/profile/$it") }
                "app.bsky.richtext.facet#tag" -> item.string("tag")?.let { PostLink(start, end, "https://bsky.app/hashtag/${it.encodeURLParameter()}") }
                else -> null
            }
        }
    }.distinctBy { "${it.start}:${it.end}:${it.url}" }

private fun utf8OffsetToUtf16(text: String, byteOffset: Int): Int? {
    if (byteOffset < 0) return null
    var bytes = 0
    var chars = 0
    while (chars < text.length && bytes < byteOffset) {
        val current = text[chars]
        val surrogatePair = current in '\uD800'..'\uDBFF' &&
            chars + 1 < text.length && text[chars + 1] in '\uDC00'..'\uDFFF'
        val bytesInChar = when {
            surrogatePair -> 4
            current.code <= 0x7F -> 1
            current.code <= 0x7FF -> 2
            else -> 3
        }
        if (bytes + bytesInChar > byteOffset) return null
        bytes += bytesInChar
        chars += if (surrogatePair) 2 else 1
    }
    return chars.takeIf { bytes == byteOffset }
}

private fun blueskyContentWarning(post: JsonObject, record: JsonObject): String? {
    val labels = mutableListOf<String>()
    fun collect(element: JsonElement?) {
        when (element) {
            is JsonArray -> element.forEach(::collect)
            is JsonObject -> {
                element.string("val")?.let(labels::add)
                collect(element["values"])
            }
            else -> Unit
        }
    }
    collect(post["labels"])
    collect(record["labels"])
    val warningLabels = labels.distinct().filter { label ->
        val normalized = label.lowercase()
        normalized in setOf("porn", "sexual", "nudity", "graphic-media", "gore", "spoiler", "sensitive", "!warn") ||
            normalized.startsWith("content-warning")
    }
    return warningLabels.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.removePrefix("!").replace('-', ' ') }
}
