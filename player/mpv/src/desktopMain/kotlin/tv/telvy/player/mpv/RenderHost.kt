package tv.telvy.player.mpv

/** What [MpvVideoSurface] needs from a controller. */
internal interface RenderHost {
    val handle: MpvHandle
    val renderMode: RenderMode
    val glContextFactory: GlContextFactory

    /** `dwidth`×`dheight` from property observation, or null before the video is configured. */
    val videoSize: Pair<Int, Int>?

    /** Called on the render thread when a render context is created (path) or freed (null). */
    fun onRendererChanged(renderer: MpvRenderer?, path: RenderPath?)

    /** Creates a renderer the host knows about (it must be closed before the mpv handle is destroyed). */
    fun createRenderer(onFrame: () -> Unit): MpvRenderer {
        lateinit var created: MpvRenderer
        created = MpvRenderer(
            handle = handle,
            mode = renderMode,
            glFactory = glContextFactory,
            onPath = { path -> onRendererChanged(created.takeIf { path != null }, path) },
            onFrame = onFrame,
            videoSize = { videoSize },
        )
        return created
    }

    /** Leaving composition: stop using [renderer], then close it (frees its render context). */
    fun detachRenderer(renderer: MpvRenderer) {
        renderer.close()
    }
}
