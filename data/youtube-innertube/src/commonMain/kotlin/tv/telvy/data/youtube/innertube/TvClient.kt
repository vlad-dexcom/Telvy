package tv.telvy.data.youtube.innertube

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
}
