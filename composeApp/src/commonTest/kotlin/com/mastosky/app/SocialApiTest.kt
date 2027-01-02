package com.mastosky.app

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SocialApiTest {
    @Test
    fun manualBlueskyRenewalPostsWithoutARequestBody() = runTest {
        var refreshRequest: HttpRequestData? = null
        val client = HttpClient(MockEngine { request ->
            refreshRequest = request
            respond(
                content = ByteReadChannel(SESSION_RESPONSE),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        })
        try {
            val renewed = SocialApi(client).renewAccount(blueskyAccount())

            assertEquals("new-access", renewed.accessToken)
            assertEquals("new-refresh", renewed.refreshToken)
            val request = requireNotNull(refreshRequest)
            assertIs<OutgoingContent.NoContent>(request.body)
            assertEquals("Bearer old-refresh", request.headers[HttpHeaders.Authorization])
            assertEquals(null, request.headers[HttpHeaders.ContentType])
        } finally {
            client.close()
        }
    }

    @Test
    fun automaticBlueskyRenewalUsesAnEmptyRefreshRequestAndRetriesTimeline() = runTest {
        var timelineCalls = 0
        val client = HttpClient(MockEngine { request ->
            when (request.url.encodedPath) {
                "/xrpc/app.bsky.feed.getTimeline" -> {
                    timelineCalls += 1
                    if (timelineCalls == 1) {
                        respond(
                            content = ByteReadChannel("""{"error":"ExpiredToken","message":"Token has expired"}"""),
                            status = HttpStatusCode.BadRequest,
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    } else {
                        assertEquals("Bearer new-access", request.headers[HttpHeaders.Authorization])
                        respond(
                            content = ByteReadChannel("""{"feed":[]}"""),
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    }
                }
                "/xrpc/com.atproto.server.refreshSession" -> {
                    assertEquals(HttpMethod.Post, request.method)
                    assertIs<OutgoingContent.NoContent>(request.body)
                    assertEquals("Bearer old-refresh", request.headers[HttpHeaders.Authorization])
                    respond(
                        content = ByteReadChannel(SESSION_RESPONSE),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
                else -> error("Unexpected Bluesky endpoint: ${request.url}")
            }
        })
        try {
            val feed = SocialApi(client).fetchFeed(blueskyAccount(), 0L)

            assertEquals("new-access", feed.account.accessToken)
            assertEquals("new-refresh", feed.account.refreshToken)
            assertEquals(2, timelineCalls)
        } finally {
            client.close()
        }
    }


    @Test
    fun paginatedBlueskyFetchRefreshesAnExpiredTokenAndRetriesTheSameCursor() = runTest {
        var timelineCalls = 0
        var refreshCalls = 0
        val firstPost =
            """{"post":{"uri":"at://did:plc:test/app.bsky.feed.post/first","indexedAt":"2025-01-02T00:00:00Z","author":{"handle":"test.bsky.social"},"record":{"text":"first page","createdAt":"2025-01-02T00:00:00Z"}}}"""
        val client = HttpClient(MockEngine { request ->
            when (request.url.encodedPath) {
                "/xrpc/app.bsky.feed.getTimeline" -> {
                    timelineCalls += 1
                    if (timelineCalls == 1) {
                        respond(
                            content = ByteReadChannel("""{"feed":[$firstPost],"cursor":"next"}"""),
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    } else {
                        assertEquals("next", request.url.parameters["cursor"])
                        if (timelineCalls == 2) {
                            respond(
                                content = ByteReadChannel("""{"error":"ExpiredToken","message":"Token has expired"}"""),
                                status = HttpStatusCode.BadRequest,
                                headers = headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        } else {
                            assertEquals("Bearer new-access", request.headers[HttpHeaders.Authorization])
                            respond(
                                content = ByteReadChannel("""{"feed":[]}"""),
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        }
                    }
                }
                "/xrpc/com.atproto.server.refreshSession" -> {
                    refreshCalls += 1
                    assertIs<OutgoingContent.NoContent>(request.body)
                    respond(
                        content = ByteReadChannel(SESSION_RESPONSE),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
                else -> error("Unexpected Bluesky endpoint: ${request.url}")
            }
        })
        try {
            val feed = SocialApi(client).fetchFeed(blueskyAccount(), 0L, pageLimit = 2)

            assertEquals("new-access", feed.account.accessToken)
            assertEquals(3, timelineCalls)
            assertEquals(1, refreshCalls)
        } finally {
            client.close()
        }
    }



    @Test
    fun initialBlueskyFetchReturnsTheCursorForOnDemandOlderPages() = runTest {
        var timelineCalls = 0
        val post = """{"post":{"uri":"at://did:plc:test/app.bsky.feed.post/first","indexedAt":"2025-02-02T00:00:00Z","record":{"text":"first","createdAt":"2025-02-02T00:00:00Z"}}}"""
        val client = HttpClient(MockEngine {
            timelineCalls += 1
            respond(
                content = ByteReadChannel("""{"feed":[$post],"cursor":"next-page"}"""),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        })
        try {
            val cutoff = kotlinx.datetime.Instant.parse("2025-01-15T00:00:00Z").toEpochMilliseconds()
            val feed = SocialApi(client).fetchFeed(blueskyAccount(), cutoff)

            assertEquals("next-page", feed.nextCursor)
            assertEquals(1, timelineCalls)
        } finally {
            client.close()
        }
    }

    @Test
    fun recentBlueskyRepostOfAnOldPostSurvivesTheAgeCutoff() = runTest {
        val cutoff = Instant.parse("2025-01-01T00:00:00Z").toEpochMilliseconds()
        val entry =
            """{"post":{"uri":"at://did:plc:writer/app.bsky.feed.post/old","indexedAt":"2024-10-01T00:00:00Z","author":{"handle":"writer.bsky.social"},"record":{"text":"Original post","createdAt":"2024-10-01T00:00:00Z"}},"reason":{"${'$'}type":"app.bsky.feed.defs#reasonRepost","by":{"handle":"booster.bsky.social"},"indexedAt":"2025-01-02T00:00:00Z"}}"""
        val client = HttpClient(MockEngine {
            respond(
                content = ByteReadChannel("""{"feed":[$entry]}"""),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        })
        try {
            val feed = SocialApi(client).fetchFeed(blueskyAccount(), cutoff)

            assertEquals(1, feed.posts.size)
            assertEquals(true, feed.posts.single().isRepost)
            assertEquals(
                Instant.parse("2025-01-02T00:00:00Z").toEpochMilliseconds(),
                feed.posts.single().createdAtEpochMillis,
            )
        } finally {
            client.close()
        }
    }

    @Test
    fun blueskyFeedStopsAtTheFortyFiveDayCutoff() = runTest {
        var timelineCalls = 0
        val recent = """{"post":{"uri":"at://did:plc:test/app.bsky.feed.post/recent","indexedAt":"2025-02-02T00:00:00Z","record":{"text":"recent","createdAt":"2025-02-02T00:00:00Z"}}}"""
        val old = """{"post":{"uri":"at://did:plc:test/app.bsky.feed.post/old","indexedAt":"2025-01-01T00:00:00Z","record":{"text":"old","createdAt":"2025-01-01T00:00:00Z"}}}"""
        val client = HttpClient(MockEngine {
            timelineCalls += 1
            respond(
                content = ByteReadChannel("""{"feed":[$recent,$old],"cursor":"older-page"}"""),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json"),
            )
        })
        try {
            val cutoff = kotlinx.datetime.Instant.parse("2025-01-15T00:00:00Z").toEpochMilliseconds()
            val feed = SocialApi(client).fetchFeed(blueskyAccount(), cutoff)

            assertEquals(listOf("atproto:at://did:plc:test/app.bsky.feed.post/recent"), feed.posts.map { it.canonicalId })
            assertEquals(1, timelineCalls)
        } finally {
            client.close()
        }
    }

    private fun blueskyAccount() = SocialAccount(
        id = "bluesky:did:plc:test",
        service = SocialService.BLUESKY,
        label = "@test.bsky.social",
        baseUrl = "https://bsky.social/xrpc",
        handle = "test.bsky.social",
        accessToken = "old-access",
        refreshToken = "old-refresh",
    )

    private companion object {
        const val SESSION_RESPONSE = """{"did":"did:plc:test","handle":"test.bsky.social","accessJwt":"new-access","refreshJwt":"new-refresh"}"""
    }
}
