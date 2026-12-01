package tv.telvy.player.api

import kotlin.test.Test
import kotlin.test.assertEquals

class PlayerStateTest {
    @Test
    fun keepsScreenOnOnlyWhilePlaybackIsIntendedAndNotFinished() {
        val awake = setOf(PlaybackStatus.Loading, PlaybackStatus.Buffering, PlaybackStatus.Ready)
        PlaybackStatus.entries.forEach { status ->
            listOf(true, false).forEach { playWhenReady ->
                val state = PlayerState.Initial.copy(status = status, playWhenReady = playWhenReady)
                assertEquals(playWhenReady && status in awake, state.keepsScreenOn, "$status playWhenReady=$playWhenReady")
            }
        }
    }
}
