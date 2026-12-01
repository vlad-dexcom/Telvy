package tv.telvy.data.youtube.innertube

import kotlin.time.Instant

/** Embedded YouTube TV client identity. Source constants: never fetched or overridden at runtime (§7 decision 9). */
internal object TvClient {
    const val NAME: String = "TVHTML5"

    /** Pinned TVHTML5 `clientVersion` (the one the yt-dlp `tv` client sends, July 2026); also `cver` of pings. */
    const val VERSION: String = "7.20260707.07.00"

    /** Cobalt (YouTube on TV) user agent matching [VERSION] (Cobalt 25 LTS). */
    const val USER_AGENT: String = "Mozilla/5.0 (ChromiumStylePlatform) " +
        "Cobalt/25.lts.30.1034943-gold (unlike Gecko), Unknown_TV_Unknown_0/Unknown (Unknown, Unknown)"
    const val BASE_URL: String = "https://www.youtube.com/youtubei/v1/"

    /** Host of the playback-stats (watch history) pings. */
    const val STATS_HOST: String = "s.youtube.com"
    const val API_HOST: String = "www.youtube.com"

    /**
     * Identity of the `player` call only (the yt-dlp `tv_samsung` client, Nov 2026). Since mid-2026 YouTube answers
     * the Cobalt identity's authenticated `player` with `UNPLAYABLE` ("The page needs to be reloaded") and no
     * `playbackTracking`; this identity, with a recent `signatureTimestamp`, still gets them. Also `cver` of pings.
     */
    object Player {
        const val VERSION: String = "5.20260707"
        const val DEVICE_MAKE: String = "Samsung"
        const val DEVICE_MODEL: String = "UKS9800"
        const val OS_NAME: String = "Tizen"
        const val OS_VERSION: String = "2.4.0"
        const val USER_AGENT: String = "Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) AppleWebKit/538.1 " +
            "(KHTML, like Gecko) Version/2.4.0 TV Safari/538.1"

        private const val SECONDS_PER_DAY = 86_400L

        /**
         * `signatureTimestamp` sent with `player`: the UTC day number of [now]. The player JS carries the day number
         * of its build; YouTube rejects stale values (one 2 years old was refused) but accepts recent and slightly future
         * ones (checked: 48 days old to 32 days ahead), so the day number is used instead of fetching the TV player JS
         * (§7 decision 9: nothing is fetched at runtime).
         */
        fun signatureTimestamp(now: Instant): Long = now.epochSeconds.floorDiv(SECONDS_PER_DAY)
    }
}
