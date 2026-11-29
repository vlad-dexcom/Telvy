package tv.telvy.core.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import okio.Path

/** Non-secret settings. */
public interface Settings {
    public fun <T> observe(key: SettingKey<T>): Flow<T>

    public suspend fun <T> get(key: SettingKey<T>): T

    public suspend fun <T> set(key: SettingKey<T>, value: T)

    public suspend fun reset(key: SettingKey<*>)
}

public class DataStoreSettings(private val dataStore: DataStore<Preferences>) : Settings {
    override fun <T> observe(key: SettingKey<T>): Flow<T> =
        dataStore.data.map { it[key.preferencesKey()] ?: key.default }.distinctUntilChanged()

    override suspend fun <T> get(key: SettingKey<T>): T = observe(key).first()

    override suspend fun <T> set(key: SettingKey<T>, value: T) {
        dataStore.edit { it[key.preferencesKey()] = value }
    }

    override suspend fun reset(key: SettingKey<*>) {
        dataStore.edit { it.remove(key.preferencesKey()) }
    }
}

/**
 * Preferences DataStore at [path] (must end with `.preferences_pb`).
 * Android: `filesDir/datastore/telvy.preferences_pb`; Desktop: `AppDirectories.dataDir/telvy.preferences_pb`.
 * Only one instance may be active per file.
 */
public fun createSettingsDataStore(path: Path, scope: CoroutineScope): DataStore<Preferences> =
    PreferenceDataStoreFactory.createWithPath(scope = scope, produceFile = { path })

@Suppress("UNCHECKED_CAST")
private fun <T> SettingKey<T>.preferencesKey(): Preferences.Key<T> = when (this) {
    is SettingKey.BooleanKey -> booleanPreferencesKey(name)
    is SettingKey.IntKey -> intPreferencesKey(name)
    is SettingKey.FloatKey -> floatPreferencesKey(name)
    is SettingKey.StringKey -> stringPreferencesKey(name)
} as Preferences.Key<T>
