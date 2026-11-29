package tv.telvy.app

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import tv.telvy.core.settings.SettingKey
import tv.telvy.core.settings.Settings

/** In-memory [Settings]: unset keys read their default. */
internal class MapSettings : Settings {
    private val values = MutableStateFlow<Map<String, Any?>>(emptyMap())

    @Suppress("UNCHECKED_CAST")
    override fun <T> observe(key: SettingKey<T>): Flow<T> =
        values.map { (it[key.name] ?: key.default) as T }.distinctUntilChanged()

    @Suppress("UNCHECKED_CAST")
    override suspend fun <T> get(key: SettingKey<T>): T = (values.value[key.name] ?: key.default) as T

    override suspend fun <T> set(key: SettingKey<T>, value: T) {
        values.value += key.name to value
    }

    override suspend fun reset(key: SettingKey<*>) {
        values.value -= key.name
    }
}
