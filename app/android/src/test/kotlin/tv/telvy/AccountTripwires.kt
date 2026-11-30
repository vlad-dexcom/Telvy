package tv.telvy

import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.core.database.TelvyDatabase
import tv.telvy.core.security.SecureStorage
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.feature.search.SearchHistoryRepository

/**
 * voice-search AC-17/AC-21: Koin definitions for every account-side or storage component. Each records its creation
 * and then fails, so the external surface (provider, trampoline) must never resolve them.
 */
class AccountTripwires {
    val created = mutableListOf<String>()

    val module: Module = module {
        single<AuthenticatedYouTube> { trip("AuthenticatedYouTube") }
        single<AuthRepository> { trip("AuthRepository") }
        single<SecureStorage> { trip("SecureStorage") }
        single<TelvyDatabase> { trip("TelvyDatabase") }
        single<SearchHistoryRepository> { trip("SearchHistoryRepository") }
    }

    private fun trip(name: String): Nothing {
        created += name
        error("$name must not be created by the external search surface")
    }
}
