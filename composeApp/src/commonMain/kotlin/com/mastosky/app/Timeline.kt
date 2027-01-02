package com.mastosky.app

import kotlinx.datetime.Clock

@kotlinx.serialization.Serializable
data class PostSource(
    val accountId: String,
    val postId: String,
    val createdAtEpochMillis: Long,
)

@kotlinx.serialization.Serializable
data class TimelineImage(val url: String, val altText: String)

@kotlinx.serialization.Serializable
enum class TimelineMediaKind { AUDIO, VIDEO }

@kotlinx.serialization.Serializable
data class TimelineMedia(
    val url: String,
    val kind: TimelineMediaKind,
    val altText: String = "",
    val previewUrl: String? = null,
)

@kotlinx.serialization.Serializable
data class PostLink(val start: Int, val end: Int, val url: String)

data class TimelineComment(
    val id: String,
    val author: String,
    val text: String,
    val createdAtEpochMillis: Long,
    val links: List<PostLink> = emptyList(),
)

/** A rendered post may represent the same status returned by several accounts. */
@kotlinx.serialization.Serializable
data class TimelinePost(
    val id: String,
    val accountId: String,
    val accountName: String,
    val service: SocialService,
    val author: String,
    val text: String,
    val createdAtEpochMillis: Long,
    val canonicalId: String? = null,
    val isRepost: Boolean = false,
    val repostedBy: String? = null,
    val contentWarning: String? = null,
    val links: List<PostLink> = emptyList(),
    val images: List<TimelineImage> = emptyList(),
    val media: List<TimelineMedia> = emptyList(),
    val sources: List<PostSource> = listOf(PostSource(accountId, id, createdAtEpochMillis)),
) {
    fun bookmarkKey(): String =
        canonicalId?.let { "${service.name}:$it" } ?: "${service.name}:$accountId:$id"
}

@kotlinx.serialization.Serializable
data class BookmarkedPost(val post: TimelinePost, val bookmarkedAtEpochMillis: Long)

@kotlinx.serialization.Serializable
data class ReadPost(
    val accountId: String,
    val postId: String,
    val createdAtEpochMillis: Long,
)

@kotlinx.serialization.Serializable
data class ReadMarker(val postId: String, val createdAtEpochMillis: Long)

const val READ_RETENTION_MILLIS = 45L * 24 * 60 * 60 * 1000

private data class ReadPostKey(val accountId: String, val postId: String)

private fun ReadPost.key() = ReadPostKey(accountId, postId)
private fun PostSource.key() = ReadPostKey(accountId, postId)

/** The timeline contains only recent posts with at least one unread account source. */
class TimelineState(
    private val sourcePosts: List<TimelinePost>,
    readPosts: Set<ReadPost>,
    private val nowEpochMillis: Long = Clock.System.now().toEpochMilliseconds(),
    private val showReposts: Boolean = true,
) {
    private val cutoffEpochMillis = nowEpochMillis - READ_RETENTION_MILLIS
    val readPosts: Set<ReadPost> = readPosts.filter { it.createdAtEpochMillis >= cutoffEpochMillis }.toSet()
    private val readKeys = this.readPosts.mapTo(HashSet()) { it.key() }

    val posts: List<TimelinePost> = mergeDuplicatePosts(sourcePosts)
        .sortedWith(
            compareBy<TimelinePost> { it.createdAtEpochMillis }
                .thenBy { it.accountId }
                .thenBy { it.id },
        )
        .filter { post ->
            (showReposts || !post.isRepost) &&
                post.createdAtEpochMillis >= cutoffEpochMillis &&
                post.sources.any { it.key() !in readKeys }
        }

    /** The oldest remaining unread post is the resume position. */
    fun resumeIndex(): Int? = 0.takeIf { posts.isNotEmpty() }

    fun markRead(post: TimelinePost, sources: List<PostSource> = post.sources): TimelineState {
        val next = readPosts.associateBy { it.key() }.toMutableMap()
        sources.filter { it.createdAtEpochMillis >= cutoffEpochMillis }.forEach { source ->
            val readPost = ReadPost(source.accountId, source.postId, source.createdAtEpochMillis)
            next[readPost.key()] = readPost
        }
        val updated = next.values.toSet()
        return if (updated == readPosts) this else TimelineState(sourcePosts, updated, nowEpochMillis, showReposts)
    }
}

private fun mergeDuplicatePosts(posts: List<TimelinePost>): List<TimelinePost> {
    val merged = linkedMapOf<String, TimelinePost>()
    posts.forEach { post ->
        val key = post.canonicalId?.let { "canonical:$it" }
            ?: "source:${post.service}:${post.accountId}:${post.id}"
        val previous = merged[key]
        if (previous == null) {
            merged[key] = post
        } else {
            val representative = if (post.createdAtEpochMillis > previous.createdAtEpochMillis) post else previous
            val sources = (previous.sources + post.sources).distinctBy { "${it.accountId}:${it.postId}" }
            merged[key] = representative.copy(
                sources = sources,
                isRepost = previous.isRepost && post.isRepost,
                repostedBy = if (previous.isRepost && post.isRepost) representative.repostedBy else null,
            )
        }
    }
    return merged.values.toList()
}

private val HashtagPattern = Regex("""(?m)(^|\s)#[\p{L}\p{M}\p{N}_]+""")

internal fun hideHashtagsFromText(text: String): String = filterPostText(text, emptyList(), true).first

internal fun filterPostText(
    text: String,
    links: List<PostLink>,
    hideHashtags: Boolean,
): Pair<String, List<PostLink>> {
    if (!hideHashtags) return text to links
    val matches = HashtagPattern.findAll(text).toList()
    if (matches.isEmpty()) return text to links
    val output = StringBuilder()
    val replacements = mutableListOf<Pair<MatchResult, Int>>()
    var cursor = 0
    matches.forEach { match ->
        output.append(text.substring(cursor, match.range.first))
        val punctuationFollows = text.getOrNull(match.range.last + 1) in listOf(',', '.', ';', '!', '?')
        val replacement = if (punctuationFollows) "" else match.groupValues[1]
        val actualReplacement = if (replacement.isNotEmpty() && replacement.all(Char::isWhitespace) &&
            output.lastOrNull()?.isWhitespace() == true
        ) {
            ""
        } else {
            replacement
        }
        output.append(actualReplacement)
        replacements += match to actualReplacement.length
        cursor = match.range.last + 1
    }
    output.append(text.substring(cursor))
    val untrimmed = output.toString()
    val trimStart = untrimmed.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) untrimmed.length else it }
    val visibleText = untrimmed.trim()
    val visibleLinks = links.mapNotNull { link ->
        if (matches.any { match -> match.range.first < link.end && match.range.last + 1 > link.start }) {
            return@mapNotNull null
        }
        val removedBefore = replacements.sumOf { (match, replacementLength) ->
            if (match.range.last + 1 <= link.start) match.value.length - replacementLength else 0
        }
        val start = link.start - removedBefore - trimStart
        val end = link.end - removedBefore - trimStart
        if (start < 0 || end > visibleText.length || start >= end) null else link.copy(start = start, end = end)
    }
    return visibleText to visibleLinks
}
