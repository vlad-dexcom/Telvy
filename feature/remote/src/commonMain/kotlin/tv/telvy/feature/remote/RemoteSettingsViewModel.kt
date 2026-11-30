package tv.telvy.feature.remote

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import tv.telvy.core.common.Log
import tv.telvy.core.security.SecureStorage
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.Settings
import tv.telvy.data.remote.api.RemoteControl
import tv.telvy.data.remote.api.RemoteControlState
import tv.telvy.data.remote.api.RemoteDeviceId
import tv.telvy.data.remote.api.UnavailableReason

/** Content of the Settings "Remote control" section (remote-control §3.11). */
public data class RemoteSettingsUiState(
    /** `AppSettings.RemoteControlEnabled` (off by default). */
    val enabled: Boolean,
    /** SecureStorage cannot be used: the toggle cannot be turned on and the reason is shown. */
    val secureStorageUnavailable: Boolean,
    /** `AppSettings.RemoteDiscoveryEnabled`. */
    val discoveryEnabled: Boolean,
    /** False on Windows (no DIAL discovery, §3.6): the "Show on my Wi-Fi network" switch is hidden. */
    val discoverySupported: Boolean,
    val control: RemoteControlState,
    /** Devices that are waiting for Allow/Deny on the prompt. */
    val pending: Set<RemoteDeviceId>,
)

/** What the section's rows do; :app:shared routes [openLinkCode] and [resetPairing] (which asks first, AC-54). */
public interface RemoteSettingsActions {
    public fun setEnabled(enabled: Boolean)

    public fun setDiscoveryEnabled(enabled: Boolean)

    public fun openLinkCode()

    public fun forget(id: RemoteDeviceId)

    /** Must ask `Confirmation.ResetRemotePairing` before `RemoteControl.resetPairing()` runs. */
    public fun resetPairing()
}

/**
 * State and setting writes of the "Remote control" section. [discoverySupported] is false on Windows (§3.6).
 * [secureStorage] is only asked whether it is available; pairing data is handled by [RemoteControl].
 */
public class RemoteSettingsViewModel(
    private val remote: RemoteControl,
    private val settings: Settings,
    secureStorage: SecureStorage,
    discoverySupported: Boolean,
) : ViewModel() {
    private val storageUnavailable = MutableStateFlow(false)

    public val state: StateFlow<RemoteSettingsUiState> = combine(
        settings.observe(AppSettings.RemoteControlEnabled),
        settings.observe(AppSettings.RemoteDiscoveryEnabled),
        remote.state,
        remote.pairingRequests,
        storageUnavailable,
    ) { enabled, discovery, control, requests, unavailable ->
        RemoteSettingsUiState(
            enabled = enabled,
            secureStorageUnavailable = unavailable ||
                control == RemoteControlState.Unavailable(UnavailableReason.SecureStorageUnavailable),
            discoveryEnabled = discovery,
            discoverySupported = discoverySupported,
            control = control,
            pending = requests.map { it.device.id }.toSet(),
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        RemoteSettingsUiState(
            enabled = false,
            secureStorageUnavailable = false,
            discoveryEnabled = AppSettings.RemoteDiscoveryEnabled.default,
            discoverySupported = discoverySupported,
            control = remote.state.value,
            pending = emptySet(),
        ),
    )

    init {
        viewModelScope.launch {
            storageUnavailable.value = try {
                !secureStorage.isAvailable()
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                Log.w(Tag) { "Secure storage check failed: ${e::class.simpleName}" }
                true
            }
        }
    }

    /** Turning on is refused while SecureStorage is unavailable (§3.11); turning off always works. */
    public fun setEnabled(enabled: Boolean) {
        if (enabled && state.value.secureStorageUnavailable) return
        viewModelScope.launch { settings.set(AppSettings.RemoteControlEnabled, enabled) }
    }

    public fun setDiscoveryEnabled(enabled: Boolean) {
        if (!state.value.discoverySupported) return
        viewModelScope.launch { settings.set(AppSettings.RemoteDiscoveryEnabled, enabled) }
    }

    public fun forget(id: RemoteDeviceId) {
        viewModelScope.launch { remote.forgetDevice(id) }
    }

    private companion object {
        const val Tag = "Remote"
    }
}
