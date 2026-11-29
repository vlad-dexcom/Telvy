// throwaway harness
@file:Suppress(
    "InjectDispatcher",
    "RedundantSuspendModifier",
    "UnreachableCode",
    "MagicNumber",
    "LongMethod",
    "TooManyFunctions",
    "CyclomaticComplexMethod",
    "SleepInsteadOfDelay",
)

package tv.telvy.player.mpv.prototype

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import tv.telvy.player.api.ui.ScaleMode
import tv.telvy.player.mpv.GlContextFactory
import tv.telvy.player.mpv.MpvHandle
import tv.telvy.player.mpv.MpvLib
import tv.telvy.player.mpv.MpvLoadResult
import tv.telvy.player.mpv.MpvOptions
import tv.telvy.player.mpv.MpvRenderer
import tv.telvy.player.mpv.MpvRuntime
import tv.telvy.player.mpv.MpvVideoSurface
import tv.telvy.player.mpv.RenderHost
import tv.telvy.player.mpv.RenderMode
import tv.telvy.player.mpv.RenderPath
import java.awt.GraphicsEnvironment
import java.io.File
import kotlin.system.exitProcess

/**
 * Prototype harness for spec §4.1 (AC-1…AC-6). Not shipped (test source set). Run with
 * `./gradlew :player:mpv:runMpvPrototype -PmpvArgs="<video> <audio> <auto|gl|sw> <scenario> [hwdec]"`, scenarios:
 * `measure` (60 s drop/fps/hwdec measurement after 5 s warm-up), `stress` (2 min resize/minimise/fullscreen),
 * `focus` (overlay focus + synthetic keys), `interactive`. Results are printed as `RESULT key=value` lines.
 */
private class PrototypePlayer(runtime: MpvRuntime, override val renderMode: RenderMode, hwdec: String?) : RenderHost {
    override val glContextFactory: GlContextFactory = GlContextFactory.Default
    override val handle: MpvHandle = MpvHandle(
        lib = runtime.lib,
        profile = if (renderMode == RenderMode.Software) {
            MpvOptions.Profile.ProductionSoftware
        } else {
            MpvOptions.Profile.Production
        },
        userAgent = "Telvy-prototype",
        extraOptions = listOfNotNull(hwdec?.let { "hwdec" to it }, "loop-file" to "inf"),
        onEvent = { event ->
            if (event.eventId == MpvLib.EVENT_END_FILE) println("EVENT end-file")
            if (event.eventId == MpvLib.EVENT_VIDEO_RECONFIG) videoSizeChanged()
        },
    )

    @Volatile
    override var videoSize: Pair<Int, Int>? = null

    private fun videoSizeChanged() {
        val w = handle.getLong("dwidth")?.toInt()
        val h = handle.getLong("dheight")?.toInt()
        videoSize = if (w != null && h != null) w to h else null
    }

    @Volatile
    var renderer: MpvRenderer? = null

    @Volatile
    var path: RenderPath? = null

    @Volatile
    var everLostPath = false

    private var pendingLoad: (() -> Unit)? = null

    override fun onRendererChanged(renderer: MpvRenderer?, path: RenderPath?) {
        this.renderer = renderer
        if (path != null) pendingLoad?.invoke().also { pendingLoad = null }
        if (this.path != null && path == null) everLostPath = true
        this.path = path
        println("EVENT renderPath=$path")
    }

    /** vo=libmpv needs a render context before the file opens, so loading waits for the first renderer. */
    fun load(video: String, audio: String?) {
        pendingLoad = {
            if (audio != null) {
                handle.command("loadfile", video, "replace", "-1", "audio-files-append=$audio")
            } else {
                handle.command("loadfile", video)
            }
        }
    }

    fun shutdown() {
        renderer?.close()
        handle.destroy()
    }

    fun drops(): Long = (handle.getLong("frame-drop-count") ?: 0) + (handle.getLong("decoder-frame-drop-count") ?: 0)

    fun snapshot(): String = "path=$path hwdec=${handle.getString("hwdec-current")} " +
        "codec=${handle.getString("video-codec")} size=${handle.getLong("width")}x${handle.getLong("height")} " +
        "fps=${handle.getDouble("container-fps")} renderFps=${renderer?.renderFps} drops=${drops()} " +
        "pos=${handle.getDouble("time-pos")}"
}

fun main(args: Array<String>) {
    val video = args.getOrNull(0) ?: error("video path required")
    val audio = args.getOrNull(1)?.takeIf { it != "-" }
    val mode = when (args.getOrNull(2) ?: "auto") {
        "gl" -> RenderMode.OpenGl
        "sw" -> RenderMode.Software
        else -> RenderMode.Auto
    }
    val scenario = args.getOrNull(3) ?: "interactive"
    val hwdec = args.getOrNull(4)
    val runtime = when (val r = MpvRuntime.load()) {
        is MpvLoadResult.Loaded -> r.runtime
        is MpvLoadResult.Unavailable -> error("libmpv unavailable: ${r.reason}")
    }
    println("RESULT mpvVersion=${runtime.mpvVersion}")
    val player = PrototypePlayer(runtime, mode, hwdec)
    player.load(File(video).absolutePath, audio?.let { File(it).absolutePath })
    application {
        val windowState = rememberWindowState(size = DpSize(1920.dp, 1080.dp))
        Window(onCloseRequest = ::exitApplication, state = windowState, title = "Telvy mpv prototype") {
            val focusRequester = remember { FocusRequester() }
            var focused by remember { mutableStateOf(false) }
            var presses by remember { mutableStateOf(0) }
            var status by remember { mutableStateOf("") }
            Box(Modifier.fillMaxSize()) {
                MpvVideoSurface(player, Modifier.fillMaxSize(), ScaleMode.Fit)
                // AC-1 overlay: semi-transparent Compose content drawn on top of the video, with a focusable button.
                Column(
                    Modifier.align(Alignment.BottomStart).padding(32.dp)
                        .background(Color.Black.copy(alpha = 0.5f)).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BasicText(status, style = TextStyle(color = Color.White, fontSize = 14.sp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(
                            Modifier
                                .focusRequester(focusRequester)
                                .onFocusChanged { focused = it.isFocused }
                                .onKeyEvent {
                                    if (it.type == KeyEventType.KeyUp && it.key == Key.Enter) {
                                        presses++
                                        println("EVENT buttonPressed=$presses focused=$focused")
                                        true
                                    } else {
                                        false
                                    }
                                }
                                .focusable()
                                .border(3.dp, if (focused) Color.Yellow else Color.Transparent)
                                .background(Color(0xCC3366CC))
                                .padding(horizontal = 24.dp, vertical = 12.dp),
                        ) {
                            BasicText("Focused button (presses: $presses)", style = TextStyle(color = Color.White))
                        }
                    }
                }
            }
            LaunchedEffect(Unit) {
                focusRequester.requestFocus()
                while (true) {
                    status = player.snapshot() + " focused=$focused"
                    delay(500)
                }
            }
            LaunchedEffect(scenario) {
                when (scenario) {
                    "measure" -> measure(player)
                    "stress" -> stress(player, windowState, window)
                    "focus" -> focusScenario(player, window) { focused to presses }
                    else -> return@LaunchedEffect
                }
                player.shutdown()
                exitProcess(0)
            }
        }
    }
}

private suspend fun measure(player: PrototypePlayer) {
    delay(5_000)
    val startDrops = player.drops()
    val startPos = player.handle.getDouble("time-pos") ?: 0.0
    val fpsSamples = mutableListOf<Float>()
    repeat(60) {
        delay(1_000)
        player.renderer?.renderFps?.let(fpsSamples::add)
        if (it % 10 == 9) println("PROGRESS ${player.snapshot()}")
    }
    val dropped = player.drops() - startDrops
    val played = (player.handle.getDouble("time-pos") ?: 0.0) - startPos
    val fps = player.handle.getDouble("container-fps") ?: 0.0
    val frames = if (played > 0) played * fps else 60 * fps
    println(
        "RESULT path=${player.path} hwdec=${player.handle.getString("hwdec-current")} " +
            "codec=${player.handle.getString("video-codec")} dropped=$dropped frames=${frames.toLong()} " +
            "dropPercent=${"%.3f".format(100.0 * dropped / frames)} " +
            "renderFpsAvg=${"%.1f".format(fpsSamples.average())} " +
            "renderFpsMin=${fpsSamples.minOrNull()}",
    )
}

private suspend fun stress(
    player: PrototypePlayer,
    state: androidx.compose.ui.window.WindowState,
    window: androidx.compose.ui.awt.ComposeWindow,
) {
    delay(3_000)
    // A process started from a terminal is not the active app; AppKit then never completes a minimise request.
    runCatching { java.awt.Desktop.getDesktop().requestForeground(true) }
    withContext(Dispatchers.Main) { window.toFront() }
    delay(1_000)
    val sizes = listOf(
        DpSize(1920.dp, 1080.dp),
        DpSize(640.dp, 360.dp),
        DpSize(1280.dp, 900.dp),
        DpSize(400.dp, 700.dp),
    )
    val screens = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
    println("RESULT screens=${screens.size}")
    val end = System.currentTimeMillis() + 120_000
    var step = 0
    kotlin.concurrent.thread(isDaemon = true) {
        var last = -1
        while (true) {
            Thread.sleep(10_000)
            if (last == step) {
                Thread.getAllStackTraces()
                    .filterKeys { it.name.startsWith("AWT-EventQueue") || it.name.startsWith("mpv") }
                    .forEach { (t, st) ->
                        println("STACK ${t.name}\n" + st.take(25).joinToString("\n") { "   at $it" })
                    }
            }
            last = step
        }
    }
    while (System.currentTimeMillis() < end) {
        when (step % 8) {
            0, 1, 2, 3 -> state.size = sizes[step % sizes.size]
            // AppKit never completes a minimise for a process that is not the active app (started from a
            // terminal), so the harness hides/shows the window instead; real minimise is checked by hand.
            4 -> withContext(Dispatchers.Main) { window.isVisible = false }
            5 -> withContext(Dispatchers.Main) { window.isVisible = true }
            6 -> state.placement = WindowPlacement.Fullscreen
            7 -> state.placement = WindowPlacement.Floating
        }
        if (screens.size > 1 && step % 5 == 0) {
            val target = screens[(step / 5) % screens.size].defaultConfiguration.bounds
            withContext(Dispatchers.Main) { window.setLocation(target.x + 50, target.y + 50) }
        }
        step++
        println("PROGRESS step=$step")
        delay(if (step % 8 in 5..7) 3_000 else 1_500)
        if (player.path == null) println("PROGRESS renderPath lost at step $step")
    }
    state.placement = WindowPlacement.Floating
    delay(2_000)
    println(
        "RESULT stressSteps=$step pathAtEnd=${player.path} everLostPath=${player.everLostPath} " +
            "threads=${Thread.getAllStackTraces().keys.count { it.name.startsWith("mpv-render") }} " +
            player.snapshot(),
    )
}

@Suppress("ReturnCount") // guard clauses
private suspend fun focusScenario(
    player: PrototypePlayer,
    window: androidx.compose.ui.awt.ComposeWindow,
    read: () -> Pair<Boolean, Int>,
) {
    delay(3_000)
    val target = javax.swing.SwingUtilities.getDeepestComponentAt(
        window.contentPane, window.contentPane.width / 2, window.contentPane.height / 2,
    ) ?: window
    println("RESULT keyTarget=${target.javaClass.simpleName}")
    repeat(3) {
        withContext(Dispatchers.Main) {
            for (type in listOf(java.awt.event.KeyEvent.KEY_PRESSED, java.awt.event.KeyEvent.KEY_RELEASED)) {
                val event = java.awt.event.KeyEvent(
                    target,
                    type,
                    System.currentTimeMillis(),
                    0,
                    java.awt.event.KeyEvent.VK_ENTER,
                    '\n',
                )
                target.dispatchEvent(event)
            }
        }
        delay(500)
    }
    delay(1_000)
    val (focused, presses) = read()
    println("RESULT overlayFocused=$focused enterPresses=$presses")
    // On-screen capture needs the macOS Screen Recording permission, so dump the frame Compose is drawing instead.
    val renderer = player.renderer ?: return
    val frame = renderer.frames.acquireFront() ?: return
    val bytes = ByteArray(frame.bytes.toInt()).also { frame.pixels.read(0, it, 0, it.size) }
    for (i in 3 until bytes.size step 4) bytes[i] = -1 // opaque
    val image = org.jetbrains.skia.Image.makeRaster(
        org.jetbrains.skia.ImageInfo(
            frame.width,
            frame.height,
            org.jetbrains.skia.ColorType.BGRA_8888,
            org.jetbrains.skia.ColorAlphaType.OPAQUE,
        ),
        bytes,
        frame.stride,
    )
    val png = image.encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG) ?: return
    val out = File("build/prototype-media/frame-${player.path}-${frame.width}x${frame.height}.png")
    out.writeBytes(png.bytes)
    println("RESULT frameDump=${out.absolutePath}")
}
