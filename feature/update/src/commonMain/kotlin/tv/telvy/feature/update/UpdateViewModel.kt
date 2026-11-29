package tv.telvy.feature.update

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import tv.telvy.data.updater.UpdateService
import tv.telvy.data.updater.UpdateState

/** UI façade over [UpdateService]: mirrors its state and runs its suspend calls in [viewModelScope]. */
public class UpdateViewModel(private val service: UpdateService) : ViewModel() {
    private var autoChecked = false

    public val state: StateFlow<UpdateState> = service.state

    /** Manual check: ignores the auto-check interval and the skipped version. */
    public fun check() {
        viewModelScope.launch { service.check(userInitiated = true) }
    }

    /**
     * The startup auto-check, at most once per ViewModel (i.e. per app start, surviving configuration changes);
     * the service applies the AutoCheck setting, the 24 h interval and the skipped version.
     */
    public fun checkAutomatically() {
        if (autoChecked) return
        autoChecked = true
        viewModelScope.launch { service.check(userInitiated = false) }
    }

    public fun download() {
        viewModelScope.launch { service.download() }
    }

    public fun install() {
        viewModelScope.launch { service.install() }
    }

    public fun cancel() {
        service.cancel()
    }

    /** Skips the version of the current [UpdateState.Available] state (banner "Later"); no-op otherwise. */
    public fun skip() {
        val available = state.value as? UpdateState.Available ?: return
        viewModelScope.launch { service.skip(available.release.version) }
    }

    /** False when no settings screen could be opened: the UI then shows manual instructions. */
    public fun openInstallPermissionSettings(): Boolean = service.openInstallPermissionSettings()
}
