@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class) // Telvy pins one Media3 version

package tv.telvy.player.media3

import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleExtractor
import tv.telvy.core.model.SubtitleTrack
import tv.telvy.player.api.PlaybackItem
import tv.telvy.player.api.Selection
import tv.telvy.player.api.subtitleId
import kotlin.time.Duration

/** Builds the Media3 source for an item and its selection (spec §3.1 "Media source", "Live"). */
internal class MediaSources(
    private val dataSources: DataSource.Factory,
    /** Test hook (AC-3, AC-6): receives every generated MPD before it is parsed. Never logged. */
    private val onManifest: ((String) -> Unit)? = null,
) {
    /** [duration] is the MPD duration; without it a VOD selection uses the progressive fallback. */
    fun create(item: PlaybackItem, selection: Selection, mediaItem: MediaItem, duration: Duration?): MediaSource =
        if (item.isLive) live(item, mediaItem) else vod(selection, mediaItem, duration)

    private fun live(item: PlaybackItem, mediaItem: MediaItem): MediaSource {
        val hls = item.streams.hlsUrl
        return if (hls != null) {
            HlsMediaSource.Factory(dataSources)
                .createMediaSource(mediaItem.buildUpon().setUri(hls).setMimeType(MimeTypes.APPLICATION_M3U8).build())
        } else {
            val dash = requireNotNull(item.streams.dashUrl) { "Live item without manifest" }
            DashMediaSource.Factory(dataSources)
                .createMediaSource(mediaItem.buildUpon().setUri(dash).setMimeType(MimeTypes.APPLICATION_MPD).build())
        }
    }

    private fun vod(selection: Selection, mediaItem: MediaItem, duration: Duration?): MediaSource {
        val audio = requireNotNull(selection.audio) { "VOD selection without audio" }
        val sources = mutableListOf<MediaSource>()
        val mpd = if (selection.hasSegmentRanges() && duration != null) {
            runCatching { buildDashManifest(selection, duration) }.getOrNull()
        } else {
            null
        }
        if (mpd != null) {
            onManifest?.invoke(mpd)
            val manifest = DashManifestParser().parse(selection.video.first().url.toUri(), mpd.byteInputStream())
            sources += DashMediaSource.Factory(dataSources).createMediaSource(manifest, mediaItem)
        } else {
            val progressive = ProgressiveMediaSource.Factory(dataSources)
            sources += progressive.createMediaSource(mediaItem.buildUpon().setUri(selection.video.first().url).build())
            sources += progressive.createMediaSource(MediaItem.fromUri(audio.url))
        }
        selection.subtitle?.let { sources += subtitle(it) }
        @Suppress("SpreadOperator") // MergingMediaSource only takes varargs; at most three sources
        return if (sources.size == 1) sources.single() else MergingMediaSource(*sources.toTypedArray())
    }

    /** Side-loaded WebVTT, parsed during extraction (Media3's default path for side-loaded subtitles). */
    private fun subtitle(track: SubtitleTrack): MediaSource {
        val format = Format.Builder()
            .setSampleMimeType(MimeTypes.TEXT_VTT)
            .setLanguage(track.language)
            .setId(track.subtitleId.value)
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
        val parserFactory = DefaultSubtitleParserFactory()
        val extractors = ExtractorsFactory {
            arrayOf<Extractor>(SubtitleExtractor(parserFactory.create(format), format))
        }
        return ProgressiveMediaSource.Factory(dataSources, extractors)
            .createMediaSource(MediaItem.fromUri(track.url))
    }
}
