package tv.telvy.data.youtube.newpipe

import kotlinx.coroutines.Dispatchers
import org.mozilla.javascript.ContextFactory
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.testing.FakeClock
import java.io.IOException
import java.util.Collections
import kotlin.time.Clock

/** Test helpers of the player JS extractor (signed-in-streams §3.3, §3.4). */
internal object PlayerJsTesting {
    /** Loads a synthetic player from `resources/playerjs/` (written from scratch for Telvy, see its header). */
    fun synthetic(name: String): String = resource("$name.js")

    fun resource(name: String): String =
        checkNotNull(PlayerJsTesting::class.java.getResource("/playerjs/$name")) { "missing playerjs/$name" }
            .readText()

    fun iframeApi(id: String): String =
        "var scriptUrl = 'https:\\/\\/www.youtube.com\\/s\\/player\\/$id\\/www-widgetapi.vflset\\/www-widgetapi.js';"

    /** The installed [TelvyRhinoContextFactory] (installing it if needed, like the source factory does). */
    fun rhino(): TelvyRhinoContextFactory =
        (ContextFactory.getGlobal() as? TelvyRhinoContextFactory)
            ?: TelvyRhinoContextFactory.installGlobal(FixtureSupport.defaultConfig.scriptTimeout)

    @Suppress("LongParameterList")
    fun deobfuscator(
        downloader: Downloader,
        config: NewPipeConfig = FixtureSupport.defaultConfig,
        clock: Clock = FakeClock(),
        checker: StreamChecker = StreamChecker { AppResult.Success(Unit) },
        heap: HeapProbe = RuntimeHeapProbe,
        dispatchers: DispatcherProvider = TestIo,
    ): PlayerJsDeobfuscator =
        PlayerJsDeobfuscator(downloader, PlayerJsRuntime(rhino()), checker, config, dispatchers, clock, heap)

    /** Serves the `iframe_api` of [id] and [players] (id → JS) like YouTube. */
    fun downloaderFor(id: String, players: Map<String, String>): MapDownloader = MapDownloader().apply {
        respond(PlayerJsDeobfuscator.IFRAME_API_URL, iframeApi(id))
        players.forEach { (playerId, js) -> respond(PlayerJsDeobfuscator.playerJsUrl(playerId), js) }
    }

    private object TestIo : DispatcherProvider {
        override val main = Dispatchers.Unconfined
        override val io = Dispatchers.IO
        override val default = Dispatchers.Default
    }
}

/** A [Downloader] answering from a URL map; records every request (method, URL, headers). */
internal class MapDownloader : Downloader() {
    private val responses = Collections.synchronizedMap(mutableMapOf<String, () -> Response>())
    val requests: MutableList<Request> = Collections.synchronizedList(mutableListOf())

    fun respond(url: String, body: String, status: Int = 200) {
        responses[url] = { Response(status, "", emptyMap(), body, url) }
    }

    fun fail(url: String, error: () -> Exception = { IOException("connection reset") }) {
        responses[url] = { throw error() }
    }

    fun count(url: String): Int = requests.count { it.url() == url }

    override fun execute(request: Request): Response {
        requests += request
        val answer = responses[request.url()] ?: return Response(404, "", emptyMap(), "", request.url())
        return answer()
    }
}
