package tv.telvy

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import okio.Path
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.dsl.module
import org.koin.test.verify.verify
import tv.telvy.app.Distribution
import tv.telvy.app.coreModule
import tv.telvy.app.platformModule
import kotlin.test.Test

class KoinGraphTest {
    /**
     * AC-10 (app-shells and crash-reporting): platformModule() + coreModule + this variant's flavor module verify,
     * with Context as an extra type.
     */
    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun ac10AndroidGraphVerifies() {
        module { includes(platformModule(), coreModule, flavorModule) }.verify(
            extraTypes = listOf(
                Context::class,
                // Constructor arguments that definitions build themselves rather than inject.
                String::class,
                Boolean::class,
                Path::class,
                Distribution::class,
                HttpClientEngine::class,
                HttpClientConfig::class,
                SqlDriver::class,
            ) + flavorVerifyExtraTypes,
        )
    }
}
