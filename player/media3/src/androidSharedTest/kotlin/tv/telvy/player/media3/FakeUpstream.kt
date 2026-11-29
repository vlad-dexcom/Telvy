package tv.telvy.player.media3

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import tv.telvy.player.testing.PlayerFixtures
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Scripted response for a URL served by [FakeUpstream]. */
internal sealed interface Route {
    class Bytes(val data: ByteArray) : Route

    class Redirect(val location: String, val status: Int = 302) : Route

    class Status(val status: Int) : Route

    class Fail(val message: String) : Route

    /** Blocks the opening thread until it is interrupted; [interrupted] then becomes true. */
    class Hang : Route {
        @Volatile var interrupted: Boolean = false
    }
}

/**
 * Offline HTTP upstream below [StreamDataSource] (spec AC-1/AC-2): maps exact `https://` URLs to [Route]s and throws
 * on unknown URLs, so no test can reach a real host. Records what it was asked for in [requests].
 */
internal class FakeUpstream : HttpDataSource.Factory {
    companion object {
        /** An exception message an engine must never copy into errors or state (AC-20). */
        val LEAKY_MESSAGE: String = "failed https://${PlayerFixtures.STREAM_HOST}/videoplayback?itag=1" +
            "&sig=${PlayerFixtures.SIG_VALUE}&pot=${PlayerFixtures.POT_VALUE}"
    }

    val routes: MutableMap<String, Route> = java.util.concurrent.ConcurrentHashMap()
    val requests: MutableList<Pair<String, Map<String, String>>> = CopyOnWriteArrayList()
    val unknown: MutableList<String> = CopyOnWriteArrayList()
    private val open = AtomicInteger()

    /** While set, every open fails with an IOException (AC-1 `induceFailure`); cleared by the test. */
    @Volatile var failing: Boolean = false

    /** Data sources currently between open and close (used by the looper pump to wait for I/O). */
    val openCount: Int get() = open.get()

    override fun createDataSource(): HttpDataSource = Source()

    override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): HttpDataSource.Factory =
        this

    private inner class Source : BaseDataSource(true), HttpDataSource {
        private var data: ByteArray? = null
        private var position = 0
        private var remaining = 0
        private var uri: Uri? = null
        private var counted = false

        override fun open(dataSpec: DataSpec): Long {
            val url = dataSpec.uri.toString()
            requests += url to dataSpec.httpRequestHeaders
            if (failing) throw IOException(LEAKY_MESSAGE)
            transferInitializing(dataSpec)
            val bytes = when (val route = routes[url]) {
                null -> {
                    unknown += url
                    throw IOException("Unknown URL in offline test")
                }
                is Route.Fail -> throw IOException(route.message)
                is Route.Hang -> try {
                    Thread.sleep(Long.MAX_VALUE)
                    error("unreachable")
                } catch (e: InterruptedException) {
                    route.interrupted = true
                    throw java.io.InterruptedIOException("cancelled").apply { initCause(e) }
                }
                is Route.Status -> throw invalid(route.status, emptyMap(), dataSpec)
                is Route.Redirect ->
                    throw invalid(route.status, mapOf("location" to listOf(route.location)), dataSpec)
                is Route.Bytes -> route.data
            }
            if (dataSpec.position > bytes.size) {
                throw HttpDataSource.InvalidResponseCodeException(
                    416,
                    "Range Not Satisfiable",
                    null,
                    emptyMap(),
                    dataSpec,
                    ByteArray(0),
                )
            }
            data = bytes
            uri = dataSpec.uri
            position = dataSpec.position.toInt()
            val available = bytes.size - position
            remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
                available
            } else {
                minOf(available.toLong(), dataSpec.length).toInt()
            }
            open.incrementAndGet()
            counted = true
            transferStarted(dataSpec)
            return remaining.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0 || remaining == 0) return if (length == 0) 0 else C.RESULT_END_OF_INPUT
            val count = minOf(length, remaining)
            System.arraycopy(checkNotNull(data), position, buffer, offset, count)
            position += count
            remaining -= count
            bytesTransferred(count)
            return count
        }

        override fun getUri(): Uri? = uri

        override fun close() {
            if (counted) {
                counted = false
                open.decrementAndGet()
                transferEnded()
            }
            data = null
            uri = null
        }

        override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()

        override fun setRequestProperty(name: String, value: String) = Unit

        override fun clearRequestProperty(name: String) = Unit

        override fun clearAllRequestProperties() = Unit

        override fun getResponseCode(): Int = if (data != null) 200 else -1

        private fun invalid(status: Int, headers: Map<String, List<String>>, spec: DataSpec) =
            HttpDataSource.InvalidResponseCodeException(status, null, null, headers, spec, ByteArray(0))
    }
}
