package tv.telvy

import kotlinx.coroutines.CoroutineDispatcher
import tv.telvy.crash.CrashlyticsFacade
import kotlin.reflect.KClass

/** Constructor arguments the `full` flavor module builds itself rather than injects (Koin verify extra types). */
internal val flavorVerifyExtraTypes: List<KClass<*>> = listOf(CrashlyticsFacade::class, CoroutineDispatcher::class)
