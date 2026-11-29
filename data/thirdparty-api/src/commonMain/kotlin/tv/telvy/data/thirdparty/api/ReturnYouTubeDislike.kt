package tv.telvy.data.thirdparty.api

import tv.telvy.core.model.VideoId

/** RYD estimates. Counts are ≥ 0; [dislikes] is an estimate, not YouTube's data (the UI says so, spec §3.6.2). */
public data class VideoVotes(val videoId: VideoId, val likes: Long?, val dislikes: Long)

public interface DislikeSource {
    /**
     * null when RYD is disabled, the video is unknown to RYD, or the request fails. Never throws (except
     * cancellation).
     */
    public suspend fun votes(videoId: VideoId): VideoVotes?

    public companion object {
        /** Always null. */
        public val None: DislikeSource = object : DislikeSource {
            override suspend fun votes(videoId: VideoId): VideoVotes? = null
        }
    }
}
