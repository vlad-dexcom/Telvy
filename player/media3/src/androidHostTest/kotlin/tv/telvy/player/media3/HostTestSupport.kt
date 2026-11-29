package tv.telvy.player.media3

import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.robolectric.util.ReflectionHelpers
import org.w3c.dom.Element
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.PlayerState
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.time.Duration.Companion.seconds

/** Runs [body] on virtual time with the [PlayerHarness] looper pump; releases everything afterwards. */
internal fun runWithPlayer(
    harness: PlayerHarness = PlayerHarness(),
    body: suspend TestScope.(PlayerHarness) -> Unit,
): TestResult = runTest(timeout = 60.seconds) {
    harness.startPump(this)
    try {
        body(harness)
    } finally {
        harness.release()
    }
}

@Suppress("RedundantSuspendModifier") // Flow.first suspends; detekt cannot resolve it in this source set
internal suspend fun PlayerController.awaitStatus(status: PlaybackStatus): PlayerState =
    state.first { it.status == status }

/** Direct children of a [MergingMediaSource] (the source itself otherwise). */
internal fun MediaSource.children(): List<MediaSource> = if (this is MergingMediaSource) {
    ReflectionHelpers.getField<Array<MediaSource>>(this, "mediaSources").toList()
} else {
    listOf(this)
}

internal fun MediaSource.uri(): String? = mediaItem.localConfiguration?.uri?.toString()

/** Parsed MPD: AdaptationSets by contentType, each a list of Representation elements. */
internal class Mpd(xml: String) {
    val root: Element = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(xml.byteInputStream()).documentElement

    fun adaptationSets(): List<Element> = root.elements("AdaptationSet")

    fun representations(contentType: String): List<Element> =
        adaptationSets().filter { it.getAttribute("contentType") == contentType }.flatMap {
            it.elements(
                "Representation"
            )
        }

    fun baseUrls(contentType: String): List<String> =
        representations(contentType).map { it.elements("BaseURL").single().textContent }
}

internal fun Element.elements(name: String): List<Element> {
    val nodes = getElementsByTagNameNS("*", name)
    return (0 until nodes.length).map { nodes.item(it) as Element }
}
