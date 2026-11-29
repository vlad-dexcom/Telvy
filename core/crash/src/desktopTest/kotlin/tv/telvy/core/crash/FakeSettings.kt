package tv.telvy.core.crash

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import tv.telvy.core.settings.SettingKey
import tv.telvy.core.settings.Settings

/** In-memory [Settings]; with [hang] every read suspends forever (consent that cannot be read). */
class FakeSettings(initial: Map<String, Any> = emptyMap(), private val hang: Boolean = false) : Settings {
    val values = MutableStateFlow(initial)

    @Suppress("UNCHECKED_CAST")
    override fun <T> observe(key: SettingKey<T>): Flow<T> =
        if (hang) {
            flow { awaitCancellation() }
        } else {
            values.map { (it[key.name] as T?) ?: key.default }.distinctUntilChanged()
        }

    override suspend fun <T> get(key: SettingKey<T>): T = observe(key).first()

    override suspend fun <T> set(key: SettingKey<T>, value: T) {
        values.update { it + (key.name to value as Any) }
    }

    override suspend fun reset(key: SettingKey<*>) {
        values.update { it - key.name }
    }
}
