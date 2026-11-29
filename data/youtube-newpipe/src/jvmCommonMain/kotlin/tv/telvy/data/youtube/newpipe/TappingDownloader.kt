package tv.telvy.data.youtube.newpipe

import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response

/**
 * The [Downloader] installed into NewPipe. Lets the calling thread observe responses of the extraction it runs, for
 * data NewPipe parses but does not expose (the channel handle). Observers see bodies only in memory; nothing logs them.
 */
internal class TappingDownloader(private val delegate: Downloader) : Downloader() {
    private val tap = ThreadLocal<((Request, Response) -> Unit)?>()

    internal val delegateForTest: Downloader get() = delegate

    override fun execute(request: Request): Response {
        val response = delegate.execute(request)
        tap.get()?.invoke(request, response)
        return response
    }

    fun <T> observing(observer: (Request, Response) -> Unit, block: () -> T): T {
        val previous = tap.get()
        tap.set(observer)
        try {
            return block()
        } finally {
            tap.set(previous)
        }
    }
}
