package com.mastosky.app

import kotlinx.datetime.Clock

data class PostSource(
    val accountId: String,
    val postId: String,
    val createdAtEpochMillis: Long,
)

data class TimelineImage(val url: String, val altText: String)

data class TimelineComment(
    val id: String,
    val author: String,
    val text: String,
    val createdAtEpochMillis: Long,
)

/** A rendered post may represent the same status returned by several accounts. */
data class TimelinePost(
    val id: String,
    val accountId: String,
    val accountName: String,
    val service: SocialService,
    val author: String,
    val text: String,
    val createdAtEpochMillis: Long,
    val canonicalId: String? = null,
    val images: List<TimelineImage> = emptyList(),
    val sources: List<PostSource> = listOf(PostSource(accountId, id, createdAtEpochMillis)),
)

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
) {
    private val cutoffEpochMillis = nowEpochMillis - READ_RETENTION_MILLIS
    val readPosts: Set<ReadPost> = readPosts.filter { it.createdAtEpochMillis >= cutoffEpochMillis }.toSet()
    private val readKeys = this.readPosts.mapTo(HashSet()) { it.key() }

    val posts: List<TimelinePost> = mergeDuplicatePosts(sourcePosts)
        .sortedWith(
            compareByDescending<TimelinePost> { it.createdAtEpochMillis }
                .thenBy { it.accountId }
                .thenBy { it.id },
        )
        .filter { post ->
            post.createdAtEpochMillis >= cutoffEpochMillis && post.sources.any { it.key() !in readKeys }
        }

    /** The oldest remaining unread post is the resume position. */
    fun resumeIndex(): Int? = posts.lastIndex.takeIf { it >= 0 }

    fun markRead(post: TimelinePost, sources: List<PostSource> = post.sources): TimelineState {
        val next = readPosts.associateBy { it.key() }.toMutableMap()
        sources.filter { it.createdAtEpochMillis >= cutoffEpochMillis }.forEach { source ->
            val readPost = ReadPost(source.accountId, source.postId, source.createdAtEpochMillis)
            next[readPost.key()] = readPost
        }
        val updated = next.values.toSet()
        return if (updated == readPosts) this else TimelineState(sourcePosts, updated, nowEpochMillis)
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
            merged[key] = representative.copy(sources = sources)
        }
    }
    return merged.values.toList()
}
