package tv.telvy.player.media3

import android.media.MediaCrypto
import android.media.MediaFormat
import android.view.Surface
import androidx.media3.common.PlaybackException
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowMediaCodec
import tv.telvy.core.model.VideoCodec
import tv.telvy.player.api.CodecPreference
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.PlayerError
import tv.telvy.player.testing.PlayerFixtures
import java.nio.ByteBuffer
import kotlin.random.Random
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** AC-20: the spec §3.1 error table, one test per row, and no URL/secret in `detail` or `state`. */
@RunWith(AndroidJUnit4::class)
class ErrorMappingTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val prefs = PlaybackPreferences(allowSoftwareDecoding = true)
    private val streamUrls = (
        Media3Fixtures.videoFiles.map { Media3Fixtures.url(it.file) } +
            listOf("en", "de").map { Media3Fixtures.url("audio_$it.m4a") }
        )

    /** Plays to Ready at 4 s, applies [breakRoutes], rebuilds the source and returns the resulting error. */
    private suspend fun errorAfterReload(
        h: PlayerHarness,
        breakRoutes: () -> Unit
    ): Pair<PlayerError, Media3PlayerController> {
        val controller = h.newController()
        controller.load(Media3Fixtures.item(), prefs, startPosition = 4.seconds, playWhenReady = false)
        controller.awaitStatus(PlaybackStatus.Ready)
        breakRoutes()
        controller.setVideoQuality(prefs.quality)
        val state = controller.awaitStatus(PlaybackStatus.Error)
        assertNoSecrets(state.error!!.detail)
        assertNoSecrets(state.toString())
        return state.error!! to controller
    }

    private fun assertNoSecrets(text: String) {
        assertFalse(text.contains("://"), text)
        assertFalse(text.contains(PlayerFixtures.SIG_VALUE), text)
        assertFalse(text.contains(PlayerFixtures.POT_VALUE), text)
    }

    @Test
    fun ac20Http403OnAStreamHostIsSourceExpiredAndKeepsThePosition() = runWithPlayer { h ->
        val (error, controller) = errorAfterReload(
            h
        ) { streamUrls.forEach { h.upstream.routes[it] = Route.Status(403) } }
        assertIs<PlayerError.SourceExpired>(error)
        assertTrue((controller.progress.value.position - 4.seconds).absoluteValue <= 100.milliseconds)
    }

    @Test
    fun ac20Http410OnAStreamHostIsSourceExpired() = runWithPlayer { h ->
        val (error, _) = errorAfterReload(h) { streamUrls.forEach { h.upstream.routes[it] = Route.Status(410) } }
        assertIs<PlayerError.SourceExpired>(error)
    }

    @Test
    fun ac20Http403OnAnotherHostIsNetwork() = runWithPlayer { h ->
        val controller = h.newController()
        h.upstream.routes[Media3Fixtures.subtitleUrl] = Route.Status(403)
        controller.load(
            Media3Fixtures.item(),
            prefs.copy(subtitles = tv.telvy.player.api.SubtitlePreference.Language("en")),
            playWhenReady = false,
        )
        assertIs<PlayerError.Network>(controller.awaitStatus(PlaybackStatus.Error).error)
    }

    @Test
    fun ac20OtherHttpStatusIsNetwork() = runWithPlayer { h ->
        val (error, _) = errorAfterReload(h) { streamUrls.forEach { h.upstream.routes[it] = Route.Status(500) } }
        assertIs<PlayerError.Network>(error)
    }

    @Test
    fun ac20IoExceptionIsNetworkAndItsMessageNeverLeaks() = runWithPlayer { h ->
        val (error, _) = errorAfterReload(h) { h.fail() }
        assertIs<PlayerError.Network>(error)
        h.heal()
    }

    @Test
    fun ac20UnparsableMediaIsUnsupportedFormat() = runWithPlayer { h ->
        val random = Random(1)
        streamUrls.forEach { url ->
            val size = (h.upstream.routes.getValue(url) as Route.Bytes).data.size
            h.upstream.routes[url] = Route.Bytes(random.nextBytes(size))
        }
        val item = Media3Fixtures.item(
            video = Media3Fixtures.videoFiles.map { Media3Fixtures.video(it, ranges = false) },
            audio = listOf(Media3Fixtures.audio("en", ranges = false)),
        )
        val controller = h.newController()
        controller.load(item, prefs, playWhenReady = false)
        val error = controller.awaitStatus(PlaybackStatus.Error).error!!
        assertIs<PlayerError.UnsupportedFormat>(error, error.detail)
    }

    @Test
    fun ac20RemainingRowsMapByErrorCode() {
        fun map(code: Int) = PlaybackException("x https://h/?sig=S", null, code).toPlayerError(emptySet())
        assertIs<PlayerError.Decoder>(map(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertIs<PlayerError.Decoder>(map(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertIs<PlayerError.UnsupportedFormat>(map(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
        assertIs<PlayerError.UnsupportedFormat>(map(PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES))
        assertIs<PlayerError.UnsupportedFormat>(map(PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED))
        assertIs<PlayerError.Network>(map(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertIs<PlayerError.Network>(map(PlaybackException.ERROR_CODE_TIMEOUT))
        val unknown = map(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED)
        assertIs<PlayerError.Unknown>(unknown)
        assertNoSecrets(unknown.detail)
        assertTrue(unknown.detail.startsWith("ERROR_CODE_AUDIO_TRACK_INIT_FAILED"))
    }
}

/**
 * AC-20 decoder row: every video decoder fails in ShadowMediaCodec when it is configured (decoder init), so decoder
 * recovery (spec §3.1) has nothing left to fall back to.
 */
@RunWith(AndroidJUnit4::class)
class DecoderErrorMappingTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @Test
    fun ac20DecoderInitFailureIsDecoder() = runWithPlayer { h ->
        val failing = object : ShadowMediaCodec.CodecConfig.Codec {
            override fun process(input: ByteBuffer, output: ByteBuffer) = Unit

            override fun onConfigured(format: MediaFormat, surface: Surface?, crypto: MediaCrypto?, flags: Int) {
                error("configure failed")
            }
        }
        listOf(ShadowMediaCodecConfig.CODEC_INFO_VP9, ShadowMediaCodecConfig.CODEC_INFO_AVC).forEach {
            ShadowMediaCodec.addDecoder(it.codecName, ShadowMediaCodec.CodecConfig(BUFFER_SIZE, BUFFER_SIZE, failing))
        }
        val controller = h.newController()
        val prefs = PlaybackPreferences(allowSoftwareDecoding = true, codec = CodecPreference.Prefer(VideoCodec.VP9))
        controller.load(Media3Fixtures.item(), prefs, playWhenReady = false)
        val error = controller.awaitStatus(PlaybackStatus.Error).error!!
        assertIs<PlayerError.Decoder>(error, error.detail)
        assertTrue(error.detail.startsWith("ERROR_CODE_DECODER_INIT_FAILED"), error.detail)
    }

    private companion object {
        const val BUFFER_SIZE = 150_000
    }
}
