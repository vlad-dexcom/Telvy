package tv.telvy.data.thirdparty.testing

import tv.telvy.core.model.VideoId

/** Recorded responses, stored once in this module's resources (jvmCommonMain) and shared by all three modules. */
public object ThirdPartyFixtures {
    /** A video present in all three recordings (re-record with `recordFixtures`, see the fixtures README). */
    public val videoId: VideoId = VideoId("q4FQa7N4kBg")

    /** `/api/skipSegments/{prefix}` 200 body (several videos). */
    public fun sponsorBlockBucket(): String = resource("sponsorblock-skipSegments.json")

    /** `/api/branding/{prefix}` 200 body (several videos). */
    public fun deArrowBucket(): String = resource("dearrow-branding.json")

    /** `/votes` 200 body. */
    public fun rydVotes(): String = resource("ryd-votes.json")

    private fun resource(name: String): String =
        checkNotNull(ThirdPartyFixtures::class.java.getResource("/thirdparty/$name")) { "Missing fixture $name" }
            .readText()
}
