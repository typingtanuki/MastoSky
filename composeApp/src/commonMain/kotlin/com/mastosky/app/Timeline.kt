package com.mastosky.app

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
data class ReadMarker(val postId: String, val createdAtEpochMillis: Long)

/** Per-account checkpoints prevent provider IDs from colliding across accounts. */
class TimelineState(
    posts: List<TimelinePost>,
    markers: Map<String, ReadMarker>,
) {
    val posts: List<TimelinePost> = mergeDuplicatePosts(posts).sortedWith(
        compareByDescending<TimelinePost> { it.createdAtEpochMillis }
            .thenBy { it.accountId }
            .thenBy { it.id },
    )
    val markers: Map<String, ReadMarker> = markers.toMap()

    /** First item older than a saved checkpoint for any source account. */
    fun resumeIndex(): Int? = posts.indexOfFirst { post ->
        post.sources.any { source ->
            val marker = markers[source.accountId] ?: return@any false
            source.createdAtEpochMillis < marker.createdAtEpochMillis ||
                (source.createdAtEpochMillis == marker.createdAtEpochMillis && source.postId > marker.postId)
        }
    }.takeIf { it >= 0 }

    fun markRead(post: TimelinePost, sources: List<PostSource> = post.sources): TimelineState {
        val next = markers.toMutableMap()
        sources.forEach { source ->
            next[source.accountId] = ReadMarker(source.postId, source.createdAtEpochMillis)
        }
        return if (next == markers) this else TimelineState(posts, next)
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
