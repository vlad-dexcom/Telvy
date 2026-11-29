package tv.telvy.app

import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import org.koin.core.module.Module
import org.koin.core.qualifier.Qualifier
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.dsl.onClose
import tv.telvy.core.ui.VideoBrandingProvider
import tv.telvy.data.dearrow.DeArrowService
import tv.telvy.data.dearrow.createDeArrowHttpClient
import tv.telvy.data.ryd.RydService
import tv.telvy.data.ryd.createRydHttpClient
import tv.telvy.data.sponsorblock.DatabaseSponsorBlockCategories
import tv.telvy.data.sponsorblock.SponsorBlockService
import tv.telvy.data.sponsorblock.createSponsorBlockHttpClient
import tv.telvy.data.thirdparty.api.BrandingSource
import tv.telvy.data.thirdparty.api.DislikeSource
import tv.telvy.data.thirdparty.api.SponsorBlockCategories
import tv.telvy.data.thirdparty.api.SponsorBlockSegments

/** third-party §3.8: one pinned client per service, none of them a Google/OAuth/YouTube/image client. */
public val SponsorBlockHttpClient: Qualifier = named("sponsorblock")
public val DeArrowHttpClient: Qualifier = named("dearrow")
public val RydHttpClient: Qualifier = named("ryd")

/**
 * third-party bindings (spec §3.8). The services get their client through a lambda, so a client exists only after the
 * first request of an enabled service (§3.2 rule 5).
 */
public val thirdPartyModule: Module = module {
    single<HttpClient>(SponsorBlockHttpClient) { createSponsorBlockHttpClient(get()) } onClose { it?.close() }
    single<HttpClient>(DeArrowHttpClient) { createDeArrowHttpClient(get()) } onClose { it?.close() }
    single<HttpClient>(RydHttpClient) { createRydHttpClient(get()) } onClose { it?.close() }
    single<SponsorBlockCategories> { DatabaseSponsorBlockCategories(get(), get(), get<CoroutineScope>(AppScope)) }
    single<SponsorBlockSegments> {
        val koin = getKoin()
        SponsorBlockService(
            httpClient = { koin.get(SponsorBlockHttpClient) },
            settings = get(),
            categories = get(),
            dispatchers = get(),
            clock = get(),
            scope = get<CoroutineScope>(AppScope),
        )
    }
    single<DislikeSource> {
        val koin = getKoin()
        RydService({ koin.get(RydHttpClient) }, get(), get(), get(), get<CoroutineScope>(AppScope))
    }
    single<VideoBrandingProvider> { DeArrowVideoBrandingProvider(get(), get()) }
    single<BrandingSource> {
        val koin = getKoin()
        DeArrowService({ koin.get(DeArrowHttpClient) }, get(), get(), get(), get<CoroutineScope>(AppScope))
    }
}
