package tv.telvy.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class IdsTest {
    @Test
    fun ac5_videoIdAcceptsValidAndRejectsInvalid() {
        listOf("dQw4w9WgXcQ", "a-b_c-d_e-f", "00000000000").forEach {
            assertEquals(it, VideoId(it).value)
            assertEquals(VideoId(it), VideoId.parseOrNull(it))
        }
        listOf("", "dQw4w9WgXc", "dQw4w9WgXcQQ", "dQw4w9WgXc!", "dQw4w9WgXc Q", "../../etc/pa").forEach {
            assertFailsWith<IllegalArgumentException> { VideoId(it) }
            assertNull(VideoId.parseOrNull(it))
        }
    }

    @Test
    fun ac5_channelIdAcceptsValidAndRejectsInvalid() {
        val valid = "UC" + "x".repeat(22)
        listOf(valid, "UCuAXFkgsw1L7xaCfnd5JJOw").forEach {
            assertEquals(it, ChannelId(it).value)
            assertEquals(ChannelId(it), ChannelId.parseOrNull(it))
        }
        listOf("", "UC" + "x".repeat(21), "UC" + "x".repeat(23), "UX" + "x".repeat(22), "UC" + "x".repeat(21) + "/")
            .forEach {
                assertFailsWith<IllegalArgumentException> { ChannelId(it) }
                assertNull(ChannelId.parseOrNull(it))
            }
    }

    @Test
    fun ac5_playlistIdAcceptsValidAndRejectsInvalid() {
        listOf("PLx0sYbCqOb8TBPRdmBHs5Iftvv9TPboYG", "WL", "LL", "a".repeat(64)).forEach {
            assertEquals(it, PlaylistId(it).value)
            assertEquals(PlaylistId(it), PlaylistId.parseOrNull(it))
        }
        listOf("", "a", "a".repeat(65), "PL?list=1", "PL x").forEach {
            assertFailsWith<IllegalArgumentException> { PlaylistId(it) }
            assertNull(PlaylistId.parseOrNull(it))
        }
    }
}
