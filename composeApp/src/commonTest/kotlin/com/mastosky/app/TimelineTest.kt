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
    fun mergesAccountsNewestFirstAndResumesAtOldestUnreadPost() {
        val posts = listOf(
            post("a-new", "a", 300),
            post("b-new", "b", 250),
            post("a-read", "a", 200),
            post("b-read", "b", 150),
            post("a-old", "a", 100),
        )
        val readPosts = setOf(
            ReadPost("a", "a-new", 300),
            ReadPost("b", "b-new", 250),
            ReadPost("a", "a-read", 200),
        )
        val state = TimelineState(posts, readPosts, nowEpochMillis = 10_000)

        assertEquals(listOf("b-read", "a-old"), state.posts.map { it.id })
        assertEquals(1, state.resumeIndex())
    }

    @Test
    fun duplicateCanonicalPostsBecomeOneItemAndMarkEverySourceRead() {
        val first = post("m1", "account-a", 200).copy(canonicalId = "https://social.example/status/42")
        val duplicate = post("m42", "account-b", 200).copy(canonicalId = "https://social.example/status/42")
        val state = TimelineState(listOf(first, duplicate), emptySet(), nowEpochMillis = 10_000)

        assertEquals(1, state.posts.size)
        assertEquals(setOf("account-a", "account-b"), state.posts.single().sources.map { it.accountId }.toSet())
        val read = state.markRead(state.posts.single())
        assertEquals(
            setOf(ReadPost("account-a", "m1", 200), ReadPost("account-b", "m42", 200)),
            read.readPosts,
        )
        assertEquals(emptyList(), read.posts)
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
        ).toBlueskyPost(account)
        assertNull(reply)

        val post = Json.parseToJsonElement(
            """{"post":{"uri":"at://did/post/p1","indexedAt":"2025-01-01T00:00:00Z","author":{"handle":"writer.example"},"record":{"text":"photo","createdAt":"2025-01-01T00:00:00Z"},"embed":{"images":[{"fullsize":"https://cdn.example/blue.jpg","alt":"Blue sky"}]}}}""",
        ).toBlueskyPost(account)
        assertEquals("atproto:at://did/post/p1", post?.canonicalId)
        assertEquals(listOf(TimelineImage("https://cdn.example/blue.jpg", "Blue sky")), post?.images)

        val nestedImage = Json.parseToJsonElement(
            """{"post":{"uri":"at://did/post/nested","indexedAt":"2025-01-01T00:00:00Z","record":{"text":"nested photo","createdAt":"2025-01-01T00:00:00Z","embed":{"images":[{"url":"https://cdn.example/nested.jpg","alt":"Nested image"}]}}}}""",
        ).toBlueskyPost(account)
        assertEquals(listOf(TimelineImage("https://cdn.example/nested.jpg", "Nested image")), nestedImage?.images)
    }

    @Test
    fun mastodonLinkTargetsSurviveHtmlConversion() {
        val post = Json.parseToJsonElement(
            """{"id":"link1","created_at":"2025-01-01T00:00:00Z","content":"<p>Read <a href=\"https://news.example/story?x=1&amp;y=2\">the story</a></p>","account":{"acct":"writer"}}""",
        ).toMastodonPost(account(SocialService.MASTODON))

        assertEquals("Read the story https://news.example/story?x=1&y=2", post?.text)
    }

    @Test
    fun readPostsAreExcludedAndOldPostsAreDiscardedAtFortyFiveDays() {
        val now = 50_000_000L
        val cutoff = now - READ_RETENTION_MILLIS
        val posts = listOf(
            post("too-old", "a", cutoff - 1),
            post("at-cutoff", "a", cutoff),
            post("read", "a", cutoff + 1),
        )
        val read = setOf(
            ReadPost("a", "read", cutoff + 1),
            ReadPost("a", "expired-read", cutoff - 2),
        )
        val state = TimelineState(posts, read, nowEpochMillis = now)

        assertEquals(listOf("at-cutoff"), state.posts.map { it.id })
        assertEquals(setOf(ReadPost("a", "read", cutoff + 1)), state.readPosts)
    }

    @Test
    fun markingAnItemReadRemovesItFromTheTimeline() {
        val newer = post("newer", "a", 200)
        val older = post("older", "a", 100)
        val state = TimelineState(listOf(newer, older), emptySet(), nowEpochMillis = 10_000)

        assertEquals(1, state.resumeIndex())
        val next = state.markRead(older)

        assertEquals(listOf("newer"), next.posts.map { it.id })
        assertEquals(setOf(ReadPost("a", "older", 100)), next.readPosts)
        assertEquals(0, next.resumeIndex())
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
