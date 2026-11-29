package tv.telvy.data.thirdparty.testing

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.request.HttpRequestData
import kotlinx.coroutines.CoroutineDispatcher
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.update

/**
 * MockEngine wrapper that records every request (URL, headers, body) for the privacy assertions (AC-5, AC-7).
 * [dispatcher] (e.g. a test dispatcher) runs the engine, so that `runTest` controls requests, delays and timeouts;
 * null keeps MockEngine's default.
 */
@OptIn(ExperimentalAtomicApi::class)
public class RecordingEngine(handler: MockRequestHandler, dispatcher: CoroutineDispatcher? = null) {
    private val recorded = AtomicReference(emptyList<HttpRequestData>())

    /** Every request that reached the engine, in order. */
    public val requests: List<HttpRequestData> get() = recorded.load()

    public val engine: MockEngine = MockEngine(
        MockEngineConfig().apply {
            if (dispatcher != null) this.dispatcher = dispatcher
            addHandler { request ->
                recorded.update { it + request }
                handler(request)
            }
        },
    )
}
