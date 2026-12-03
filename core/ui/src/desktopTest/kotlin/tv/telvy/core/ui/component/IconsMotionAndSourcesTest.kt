package tv.telvy.core.ui.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.TelvyMotion
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.darkTelvyColors
import tv.telvy.core.ui.Colors
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.near
import tv.telvy.core.ui.samePixelsAs
import tv.telvy.core.ui.screen
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** commonMain sources of the S2 screens (screens-restyle §3.6, §3.7). */
private val S2Dirs = listOf(
    "feature/search/src/commonMain",
    "feature/channel/src/commonMain",
    "feature/playlist/src/commonMain",
)

/** commonMain sources of the S3 screens (screens-restyle §3.8, §3.9, §3.11; `:feature:remote` is already in S1's). */
private val S3Dirs = listOf(
    "feature/library/src/commonMain",
    "feature/auth/src/commonMain",
    "feature/update/src/commonMain",
)

/**
 * screens-restyle AC-16 (icons), AC-60 (no Color.Black/White), AC-62 (motion) for the S1 components; AC-40 (S2);
 * AC-54 (warning contrast, S3).
 */
@OptIn(ExperimentalTestApi::class)
class IconsMotionAndSourcesTest {
    /** AC-16: exactly the four new icons relative to main + the #57/#58 entries; each renders a non-empty vector. */
    @Test
    fun ac16Icons() = runComposeUiTest {
        val before = listOf(
            "Play", "Pause", "Replay10", "Forward10", "SkipNext", "Settings", "Subtitles", "AudioTrack", "Speed",
            "Quality", "Fullscreen", "FullscreenExit", "PictureInPicture", "Search", "History", "Close", "Clear", "Mic",
            "ChevronRight", "PlaylistPlay", "Info", "Error", "WifiOff", "Login", "Home", "Library", "HomeFilled",
            "SearchFilled", "LibraryFilled", "SettingsFilled", "Check", "ArrowBack",
        )
        val added = listOf("Warning", "ContentCopy", "SystemUpdate", "Refresh")
        // SkipPrevious: the player's Start over (library §3.7, after screens-restyle).
        // AccountCircle, PersonAdd: account-switcher §3.4 (AC-31). FastForward/FastRewind: the seek delta pill
        // (progressive-seek §3.10). AccountBox, Delete: the item menu entries (video-card-menu §3.6, AC-18).
        assertEquals(
            before + added + listOf(
                "SkipPrevious", "AccountCircle", "PersonAdd", "FastForward", "FastRewind", "AccountBox", "Delete",
                // remote-sender §3.7: cast button, remote screen and mini-controller.
                "Cast", "CastConnected", "Stop", "VolumeUp", "VolumeOff", "MoreVert", "Tv",
            ),
            TelvyIcon.entries.map { it.name },
        )
        // Reused by the restyled screens, not redefined (Check: player-overlay-restyle).
        listOf("Play", "History", "Close", "Check", "ChevronRight", "Info", "Error", "Login").forEach {
            assertTrue(it in before, it)
        }
        screen(DeviceType.Phone) {
            Column {
                added.forEach { name ->
                    TelvyIcon(TelvyIcon.valueOf(name), contentDescription = name, modifier = Modifier.testTag(name))
                }
            }
        }
        added.forEach { name ->
            val map = onNodeWithTag(name).captureToImage().toPixelMap()
            val drawn = (0 until map.height).sumOf { y ->
                (0 until map.width).count { x -> map[x, y].near(Colors.onSurface) }
            }
            assertTrue(drawn > 0, "$name draws its path")
        }
    }

    /**
     * AC-60: no Color.Black / Color.White in the restyled sources (QrCodeImage.kt is the only allowed file); S1
     * directories plus S2's `:feature:search`, `:feature:channel`, `:feature:playlist` and S3's `:feature:library`,
     * `:feature:auth`, `:feature:update`.
     */
    @Test
    fun ac60NoBlackOrWhite() {
        val root = repositoryRoot()
        val dirs = listOf(
            "core/ui/src/commonMain/kotlin/tv/telvy/core/ui/component",
            "feature/settings/src/commonMain",
            "feature/remote/src/commonMain",
        ) + S2Dirs + S3Dirs
        val offenders = dirs.flatMap { dir -> File(root, dir).walk().filter { it.extension == "kt" }.toList() }
            .filter { it.name != "QrCodeImage.kt" }
            .filter { file -> Regex("""Color\.(Black|White)\b""").containsMatchIn(file.readText()) }
        assertTrue(dirs.all { File(root, it).isDirectory })
        assertEquals(emptyList(), offenders.map { it.relativeTo(root).path })
    }

    /**
     * AC-40: the S2 screens (Search, Channel, Playlist) construct no `Color(…)` and build no card of their own: no
     * `TelvyCard`, only the P1 `VideoCard`/`PlaylistCard`/`ChannelCard`/`SkeletonCard`.
     */
    @Test
    fun ac40S2ScreensUseTokensAndP1Cards() {
        val root = repositoryRoot()
        val files = S2Dirs.flatMap { dir -> File(root, dir).walk().filter { it.extension == "kt" }.toList() }
        assertTrue(files.isNotEmpty())
        val colors = files.filter { Regex("""(?<![\w.])Color\(""").containsMatchIn(it.readText()) }
        assertEquals(emptyList(), colors.map { it.relativeTo(root).path }, "hard-coded Color(…)")
        val cards = files.filter { Regex("""\bTelvyCard\(""").containsMatchIn(it.readText()) }
        assertEquals(emptyList(), cards.map { it.relativeTo(root).path }, "own cards instead of P1 cards")
        val used = files.joinToString("\n") { it.readText() }
        listOf("VideoCard(", "PlaylistCard(", "ChannelCard(").forEach { assertTrue(it in used, "$it used") }
    }

    private fun repositoryRoot(): File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }

    /**
     * AC-54: the colour TelvyNotice(Warning) uses for its text has ≥ 4.5:1 contrast against the notice's own fill
     * (Level2 `surfaceVariant`) and against the dialog (`surfaceActive`), and it is not `onSurfaceMuted`.
     */
    @Test
    fun ac54WarningContrast() {
        val colors = darkTelvyColors()
        val text = TelvyTone.Warning.contentColor(colors)
        assertNotEquals(colors.onSurfaceMuted, text)
        listOf(colors.surfaceVariant, colors.surfaceActive).forEach { background ->
            assertTrue(contrast(text, background) >= MinContrast, "$text on $background: ${contrast(text, background)}")
        }
    }

    /** WCAG 2.x contrast ratio of two opaque colours (the designsystem-v2 helper's formula). */
    private fun contrast(a: Color, b: Color): Double {
        val la = a.luminance().toDouble()
        val lb = b.luminance().toDouble()
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private fun ComposeUiTest.settled(advance: () -> Unit) {
        val first = onRoot().captureToImage()
        advance()
        assertTrue(first.samePixelsAs(onRoot().captureToImage()), "no change after the settle time")
    }

    private fun ComposeUiTest.motionScene(
        reduced: Boolean,
        show: () -> Boolean,
        checked: () -> Boolean,
        expanded: () -> Boolean,
    ) {
        setContent {
            Box(Modifier.size(800.dp, 600.dp)) {
                tv.telvy.core.designsystem.theme.TelvyRoot(deviceType = DeviceType.Tv) {
                    TelvyTheme(motion = TelvyMotion(reduced = reduced)) {
                        Box(Modifier.fillMaxSize()) {
                            Column {
                                TelvySwitch(checked())
                                TelvyDisclosureRow("Group", expanded(), {}) { TelvyText("Child") }
                            }
                            if (show()) {
                                val first = remember { FocusRequester() }
                                TelvyDialog("Dialog", first, onDismissRequest = {}) {
                                    TelvyButton(onClick = {}, modifier = Modifier.focusRequester(first)) {
                                        TelvyText("OK")
                                    }
                                }
                                TelvySheet("Sheet", first, onDismissRequest = {}) { TelvyText("Sheet content") }
                            }
                        }
                    }
                }
            }
        }
    }

    /** AC-62: reduced motion: final rendering on the first frame; otherwise settled within mediumMillis + a frame. */
    @Test
    fun ac62Motion() {
        listOf(true, false).forEach { reduced ->
            runComposeUiTest {
                var show by mutableStateOf(false)
                var checked by mutableStateOf(false)
                var expanded by mutableStateOf(false)
                motionScene(reduced, { show }, { checked }, { expanded })
                waitForIdle()
                mainClock.autoAdvance = false
                show = true
                checked = true
                expanded = true
                mainClock.advanceTimeByFrame()
                if (!reduced) mainClock.advanceTimeBy(TelvyMotion().mediumMillis.toLong() + FrameMillis)
                settled { mainClock.advanceTimeBy(SettleCheckMillis) }
                mainClock.autoAdvance = true
                waitForIdle() // Returns: no animation keeps producing frames.
            }
        }
    }

    private companion object {
        const val FrameMillis = 16L
        const val MinContrast = 4.5
        const val SettleCheckMillis = 1_000L
    }
}
