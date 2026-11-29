package tv.telvy.data.thirdparty.api

import kotlinx.coroutines.flow.StateFlow
import tv.telvy.core.model.Segment
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.model.VideoId
import tv.telvy.player.api.SegmentAction
import tv.telvy.player.api.SegmentProvider

/** Implements the player-api hook: segments of one video for the categories whose action is not Off. */
public interface SponsorBlockSegments : SegmentProvider {
    /**
     * Returns [] without a network request when SponsorBlock is disabled or every category is Off. Throws on network
     * or parse errors (SegmentProvider contract: the skipper treats a failure as "no segments").
     */
    override suspend fun segments(videoId: VideoId): List<Segment>

    /**
     * Called by the player when [segment] (possibly a merged skip target) was skipped automatically or by the user.
     * Sends the "viewed" ping only if SponsorBlockSendViews is on (spec §3.3.3). It never throws and never suspends
     * the caller (fire-and-forget on the service scope).
     */
    public fun reportSkipped(videoId: VideoId, segment: Segment)

    public companion object {
        public val None: SponsorBlockSegments = object : SponsorBlockSegments {
            override suspend fun segments(videoId: VideoId): List<Segment> = emptyList()

            override fun reportSkipped(videoId: VideoId, segment: Segment) = Unit
        }
    }
}

/** Per-category actions (core:database sponsorblock_category). Read by the player and by settings-feature. */
public interface SponsorBlockCategories {
    /** Every SegmentCategory has an entry: the stored action, or the spec §3.3.2 default when no row exists. */
    public val actions: StateFlow<Map<SegmentCategory, SegmentAction>>

    public suspend fun setAction(category: SegmentCategory, action: SegmentAction)

    /** Deletes all rows, so every category is back to its default. */
    public suspend fun resetToDefaults()

    public companion object {
        /** Spec §3.3.2 (§7 decision 2). */
        public val Defaults: Map<SegmentCategory, SegmentAction> = mapOf(
            SegmentCategory.Sponsor to SegmentAction.Skip,
            SegmentCategory.SelfPromo to SegmentAction.Ask,
            SegmentCategory.Interaction to SegmentAction.Ask,
            SegmentCategory.Intro to SegmentAction.Show,
            SegmentCategory.Outro to SegmentAction.Show,
            SegmentCategory.Preview to SegmentAction.Show,
            SegmentCategory.MusicOfftopic to SegmentAction.Off,
            SegmentCategory.Filler to SegmentAction.Off,
        )
    }
}
