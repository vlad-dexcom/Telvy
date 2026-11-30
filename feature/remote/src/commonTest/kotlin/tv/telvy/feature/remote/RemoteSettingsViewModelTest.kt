@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.feature.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import tv.telvy.core.settings.SettingKey
import tv.telvy.core.settings.Settings
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.core.testing.UnavailableSecureStorage
import tv.telvy.data.remote.api.DiscoveryStatus
import tv.telvy.data.remote.api.LoungeStatus
import tv.telvy.data.remote.api.RemoteControlState
import tv.telvy.data.remote.api.RemoteDeviceId
import tv.telvy.data.remote.api.UnavailableReason
import tv.telvy.data.remote.testing.FakeRemoteControl
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class MapSettings : Settings {
    val values = MutableStateFlow<Map<String, Any>>(emptyMap())

    @Suppress("UNCHECKED_CAST")
    override fun <T> observe(key: SettingKey<T>): Flow<T> = values.map { (it[key.name] as T?) ?: key.default }

    @Suppress("UNCHECKED_CAST")
    override suspend fun <T> get(key: SettingKey<T>): T = (values.value[key.name] as T?) ?: key.default

    override suspend fun <T> set(key: SettingKey<T>, value: T) {
        values.value = values.value + (key.name to value as Any)
    }

    override suspend fun reset(key: SettingKey<*>) {
        values.value = values.value - key.name
    }
}

/** remote-control AC-54 and AC-69 (view-model part). */
class RemoteSettingsViewModelTest {
    private val remote = FakeRemoteControl()
    private val settings = MapSettings()

    @AfterTest
    fun reset() {
        Dispatchers.resetMain()
    }

    @Test
    fun remoteControlAc54ToggleOffByDefaultAndWritesTheSetting() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val vm = RemoteSettingsViewModel(remote, settings, InMemorySecureStorage(), true)
        advanceUntilIdle()
        assertFalse(vm.state.value.enabled)
        assertFalse(vm.state.value.secureStorageUnavailable)
        vm.setEnabled(true)
        advanceUntilIdle()
        assertEquals(true, settings.values.value["remote_control_enabled"])
        assertTrue(vm.state.value.enabled)
        vm.forget(RemoteDeviceId("p1"))
        advanceUntilIdle()
        assertEquals(listOf("forget:p1"), remote.calls)
    }

    @Test
    fun remoteControlAc54UnavailableStorageRefusesToTurnOn() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val vm = RemoteSettingsViewModel(remote, settings, UnavailableSecureStorage(), true)
        advanceUntilIdle()
        assertTrue(vm.state.value.secureStorageUnavailable)
        vm.setEnabled(true)
        advanceUntilIdle()
        assertFalse("remote_control_enabled" in settings.values.value)
        // Already on (e.g. storage failed later): the runtime reports it, and turning off still works.
        settings.values.value = mapOf("remote_control_enabled" to true)
        remote.state.value = RemoteControlState.Unavailable(UnavailableReason.SecureStorageUnavailable)
        advanceUntilIdle()
        vm.setEnabled(false)
        advanceUntilIdle()
        assertEquals(false, settings.values.value["remote_control_enabled"])
    }

    @Test
    fun remoteControlAc69NoDiscoverySwitchOnWindows() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val vm = RemoteSettingsViewModel(remote, settings, InMemorySecureStorage(), discoverySupported = false)
        remote.state.value = RemoteControlState.Running(
            LoungeStatus.Connected, DiscoveryStatus.UnsupportedPlatform, emptyList(), emptyList(), false, false,
        )
        advanceUntilIdle()
        assertFalse(vm.state.value.discoverySupported)
        vm.setDiscoveryEnabled(false)
        advanceUntilIdle()
        assertFalse("remote_discovery_enabled" in settings.values.value)
    }
}
