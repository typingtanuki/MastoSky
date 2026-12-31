package com.mastosky.app

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TimelineTest {
    @Test
    fun mastodonPkceChallengeMatchesRfc7636Vector() {
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            createOAuthChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
    }

    @Test
    fun mergesAccountsNewestFirstAndResumesAtFirstUnreadPost() {
        val posts = listOf(
            post("a-new", "a", 300),
            post("b-new", "b", 250),
            post("a-read", "a", 200),
            post("b-read", "b", 150),
            post("a-old", "a", 100),
        )
        val state = TimelineState(posts, mapOf("a" to ReadMarker("a-read", 200)))

        assertEquals(listOf("a-new", "b-new", "a-read", "b-read", "a-old"), state.posts.map { it.id })
        assertEquals(4, state.resumeIndex())
    }

    @Test
    fun duplicateCanonicalPostsBecomeOneItemAndMarkEverySourceRead() {
        val first = post("m1", "account-a", 200).copy(canonicalId = "https://social.example/status/42")
        val duplicate = post("m42", "account-b", 200).copy(canonicalId = "https://social.example/status/42")
        val state = TimelineState(listOf(first, duplicate), emptyMap())

        assertEquals(1, state.posts.size)
        assertEquals(setOf("account-a", "account-b"), state.posts.single().sources.map { it.accountId }.toSet())
        val read = state.markRead(state.posts.single())
        assertEquals(ReadMarker("m1", 200), read.markers["account-a"])
        assertEquals(ReadMarker("m42", 200), read.markers["account-b"])
    }

    @Test
    fun filtersMastodonRepliesAndExtractsImageAttachments() {
        val account = account(SocialService.MASTODON)
        val reply = Json.parseToJsonElement(
            """{"id":"r1","created_at":"2025-01-01T00:00:00Z","in_reply_to_id":"root","content":"reply"}""",
        )
        assertNull(reply.toMastodonPost(account))

        val post = Json.parseToJsonElement(
            """{"id":"p1","url":"https://social.example/p1","created_at":"2025-01-01T00:00:00Z","account":{"acct":"writer"},"content":"photo","media_attachments":[{"type":"image","url":"https://cdn.example/image.jpg","description":"A blue sky"}]}""",
        ).toMastodonPost(account)
        assertEquals("https://social.example/p1", post?.canonicalId)
        assertEquals(listOf(TimelineImage("https://cdn.example/image.jpg", "A blue sky")), post?.images)
    }

    @Test
    fun filtersBlueskyRepliesAndExtractsEmbeddedImages() {
        val account = account(SocialService.BLUESKY)
        val reply = Json.parseToJsonElement(
            """{"post":{"uri":"at://did/post/reply","record":{"text":"reply","createdAt":"2025-01-01T00:00:00Z","reply":{"root":{}}}}}""",
        )
        assertNull(reply.toBlueskyPost(account))

        val post = Json.parseToJsonElement(
            """{"post":{"uri":"at://did/post/p1","indexedAt":"2025-01-01T00:00:00Z","author":{"handle":"writer.example"},"record":{"text":"photo","createdAt":"2025-01-01T00:00:00Z"},"embed":{"images":[{"fullsize":"https://cdn.example/blue.jpg","alt":"Blue sky"}]}}}""",
        ).toBlueskyPost(account)
        assertEquals("atproto:at://did/post/p1", post?.canonicalId)
        assertEquals(listOf(TimelineImage("https://cdn.example/blue.jpg", "Blue sky")), post?.images)
    }

    @Test
    fun markerTracksLastReadPostAndResumeMovesTowardOlderPosts() {
        val first = post("a-10", "a", 200)
        val tiedAfter = post("a-11", "a", 200)
        val older = post("a-09", "a", 100)
        val state = TimelineState(listOf(first, tiedAfter, older), mapOf("a" to ReadMarker("a-10", 200)))

        assertEquals(1, state.resumeIndex())
        val afterOlderRead = state.markRead(older)
        assertEquals(ReadMarker("a-09", 100), afterOlderRead.markers["a"])
        assertEquals(null, afterOlderRead.resumeIndex())
        assertEquals(ReadMarker("a-11", 200), state.markRead(tiedAfter).markers["a"])
    }

    private fun account(service: SocialService) = SocialAccount(
        id = "account-a",
        service = service,
        label = "Writer",
        baseUrl = if (service == SocialService.MASTODON) "https://social.example" else "https://bsky.social/xrpc",
        handle = "writer",
        accessToken = "test-token",
    )

    private fun post(id: String, accountId: String, time: Long) = TimelinePost(
        id = id,
        accountId = accountId,
        accountName = accountId,
        service = SocialService.MASTODON,
        author = accountId,
        text = id,
        createdAtEpochMillis = time,
    )
}
