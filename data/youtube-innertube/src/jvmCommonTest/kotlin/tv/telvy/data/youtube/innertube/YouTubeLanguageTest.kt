package tv.telvy.data.youtube.innertube

import kotlin.test.Test
import kotlin.test.assertEquals

class YouTubeLanguageTest {
    /** YouTube rejects any `hl` outside its language list ("ru-US", "en-LT", "de-AT" → HTTP 400). */
    @Test
    fun mapsTagsToTheYouTubeLanguageList() {
        mapOf(
            "ru-US" to "ru",
            "en-LT" to "en",
            "de-AT" to "de",
            "ru" to "ru",
            "en-US" to "en",
            "en-GB" to "en-GB",
            "pt-BR" to "pt-BR",
            "pt_PT" to "pt-PT",
            "es-419" to "es-419",
            "es-MX" to "es",
            "zh" to "zh-CN",
            "zh-Hant-TW" to "zh-TW",
            "zh-HK" to "zh-HK",
            "sr-Latn-RS" to "sr-Latn",
            "he-IL" to "iw",
            "nb-NO" to "no",
            "en-US-u-rg-ltzzzz" to "en",
            "und" to "en",
            "" to "en",
            "12-34" to "en",
        ).forEach { (tag, hl) -> assertEquals(hl, youTubeHl(tag), tag) }
    }
}
