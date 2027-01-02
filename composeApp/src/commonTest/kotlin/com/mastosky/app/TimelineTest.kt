package com.mastosky.app

import kotlinx.datetime.Instant
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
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
    fun mergesAccountsOldestFirstAndResumesAtOldestUnreadPost() {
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

        assertEquals(listOf("a-old", "b-read"), state.posts.map { it.id })
        assertEquals(0, state.resumeIndex())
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
            """{"id":"p1","url":"https://social.example/p1","created_at":"2025-01-01T00:00:00Z","account":{"acct":"writer"},"content":"photo","spoiler_text":"A sensitive photo","sensitive":true,"media_attachments":[{"type":"image","url":"https://cdn.example/image.jpg","description":"A blue sky"},{"type":"video","url":"https://cdn.example/clip.mp4","preview_url":"https://cdn.example/clip.jpg","description":"A short clip"},{"type":"audio","url":"https://cdn.example/track.mp3","description":"A song"}]}""",
        ).toMastodonPost(account)
        assertEquals("https://social.example/p1", post?.canonicalId)
        assertEquals(listOf(TimelineImage("https://cdn.example/image.jpg", "A blue sky")), post?.images)
        assertEquals("A sensitive photo", post?.contentWarning)
        assertEquals(
            listOf(
                TimelineMedia("https://cdn.example/clip.mp4", TimelineMediaKind.VIDEO, "A short clip", "https://cdn.example/clip.jpg"),
                TimelineMedia("https://cdn.example/track.mp3", TimelineMediaKind.AUDIO, "A song"),
            ),
            post?.media,
        )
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
    fun parsesBlueskyRichTextVideoAndContentWarning() {
        val post = Json.parseToJsonElement(
            """{"post":{"uri":"at://did:plc:writer/app.bsky.feed.post/rich","indexedAt":"2025-01-01T00:00:00Z","author":{"handle":"writer.bsky.social"},"record":{"text":"😀 see @writer and #calm","createdAt":"2025-01-01T00:00:00Z","facets":[{"index":{"byteStart":9,"byteEnd":16},"features":[{"${'$'}type":"app.bsky.richtext.facet#mention","did":"did:plc:writer"}]},{"index":{"byteStart":21,"byteEnd":26},"features":[{"${'$'}type":"app.bsky.richtext.facet#tag","tag":"calm"}]}],"labels":{"values":[{"val":"graphic-media"}]}},"embed":{"${'$'}type":"app.bsky.embed.video#view","playlist":"https://video.bsky.app/watch/clip/playlist.m3u8","thumbnail":"https://cdn.example/thumb.jpg","alt":"River"}}}""",
        ).toBlueskyPost(account(SocialService.BLUESKY))

        assertEquals("graphic media", post?.contentWarning)
        assertEquals(
            listOf(
                PostLink(7, 14, "https://bsky.app/profile/did:plc:writer"),
                PostLink(19, 24, "https://bsky.app/hashtag/calm"),
            ),
            post?.links,
        )
        assertEquals(
            listOf(
                TimelineMedia(
                    "https://video.bsky.app/watch/clip/playlist.m3u8",
                    TimelineMediaKind.VIDEO,
                    "River",
                    "https://cdn.example/thumb.jpg",
                ),
            ),
            post?.media,
        )
    }

    @Test
    fun parsesMastodonBoostContentAndReposter() {
        val boost = Json.parseToJsonElement(
            """{"id":"boost-1","created_at":"2025-05-01T00:00:00Z","account":{"acct":"booster"},"reblog":{"id":"original-1","url":"https://social.example/original-1","created_at":"2025-04-30T00:00:00Z","account":{"acct":"writer"},"content":"Original post","media_attachments":[]}}""",
        ).toMastodonPost(account(SocialService.MASTODON))

        assertEquals("Original post", boost?.text)
        assertEquals("@writer", boost?.author)
        assertEquals("@booster", boost?.repostedBy)
        assertEquals(true, boost?.isRepost)
        assertEquals("https://social.example/original-1", boost?.canonicalId)

        val boostedReply = Json.parseToJsonElement(
            """{"id":"boost-reply","created_at":"2025-05-01T00:00:00Z","account":{"acct":"booster"},"reblog":{"id":"reply","in_reply_to_id":"root","account":{"acct":"writer"},"content":"Reply"}}""",
        )
        assertNull(boostedReply.toMastodonPost(account(SocialService.MASTODON)))
    }

    @Test
    fun parsesBlueskyRepostReasonAndUsesRepostTime() {
        val repost = Json.parseToJsonElement(
            """{"post":{"uri":"at://did:plc:writer/app.bsky.feed.post/original","indexedAt":"2024-10-01T00:00:00Z","author":{"handle":"writer.bsky.social"},"record":{"text":"Original post","createdAt":"2024-10-01T00:00:00Z"}},"reason":{"${'$'}type":"app.bsky.feed.defs#reasonRepost","by":{"handle":"booster.bsky.social"},"indexedAt":"2025-05-01T00:00:00Z"}}""",
        ).toBlueskyPost(account(SocialService.BLUESKY))

        assertEquals(true, repost?.isRepost)
        assertEquals("@booster.bsky.social", repost?.repostedBy)
        assertEquals(
            Instant.parse("2025-05-01T00:00:00Z").toEpochMilliseconds(),
            repost?.createdAtEpochMillis,
        )
    }

    @Test
    fun markingAnOriginalReadDoesNotReintroduceHiddenReposts() {
        val original = post("original", "account-a", 200)
        val repost = post("repost", "account-b", 300).copy(isRepost = true)
        val state = TimelineState(listOf(original, repost), emptySet(), nowEpochMillis = 10_000, showReposts = false)

        assertEquals(emptyList(), state.markRead(original).posts)
    }

    @Test
    fun hidesRepostsButKeepsDuplicatesAlsoSeenAsOriginalPosts() {
        val original = post("original", "account-a", 200).copy(canonicalId = "same-post")
        val repost = post("repost", "account-b", 300).copy(
            canonicalId = "same-post",
            isRepost = true,
            repostedBy = "@booster",
        )

        val onlyRepost = TimelineState(listOf(repost), emptySet(), nowEpochMillis = 10_000, showReposts = false)
        val duplicateWithOriginal = TimelineState(
            listOf(repost, original),
            emptySet(),
            nowEpochMillis = 10_000,
            showReposts = false,
        )

        assertEquals(emptyList(), onlyRepost.posts)
        assertEquals(1, duplicateWithOriginal.posts.size)
        assertEquals(false, duplicateWithOriginal.posts.single().isRepost)
        assertEquals(2, duplicateWithOriginal.posts.single().sources.size)
    }

    @Test
    fun bookmarkedPostSnapshotsRoundTrip() {
        val bookmark = BookmarkedPost(post("saved", "account-a", 1234).copy(isRepost = true), 5678)

        assertEquals(bookmark, Json.decodeFromString<BookmarkedPost>(Json.encodeToString(bookmark)))
    }

    @Test
    fun hashtagHidingLeavesUrlFragmentsIntact() {
        assertEquals(
            "Read, then https://example.test/#fragment",
            hideHashtagsFromText("Read #wellness, then https://example.test/#fragment"),
        )
        assertEquals(
            "Read, then article",
            filterPostText(
                "Read #hide, then article",
                listOf(PostLink(17, 24, "https://example.test/article")),
                hideHashtags = true,
            ).first,
        )
        assertEquals(
            listOf(PostLink(11, 18, "https://example.test/article")),
            filterPostText(
                "Read #hide, then article",
                listOf(PostLink(17, 24, "https://example.test/article")),
                hideHashtags = true,
            ).second,
        )
    }

    @Test
    fun mastodonLinkLabelsHideUrlsAndRemainClickable() {
        val post = Json.parseToJsonElement(
            """{"id":"link1","created_at":"2025-01-01T00:00:00Z","content":"<p>Read <a href=\"https://news.example/story?x=1&amp;y=2\">the story</a></p>","account":{"acct":"writer"}}""",
        ).toMastodonPost(account(SocialService.MASTODON))

        assertEquals("Read the story", post?.text)
        assertEquals(listOf(PostLink(5, 14, "https://news.example/story?x=1&y=2")), post?.links)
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

        assertEquals(0, state.resumeIndex())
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
