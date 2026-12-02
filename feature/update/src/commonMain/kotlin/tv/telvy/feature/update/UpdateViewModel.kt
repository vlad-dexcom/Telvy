package tv.telvy.feature.update

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import tv.telvy.core.common.Log
import tv.telvy.data.updater.UpdateError
import tv.telvy.data.updater.UpdateService
import tv.telvy.data.updater.UpdateState

/**
 * UI façade over [UpdateService]: mirrors its state and runs its suspend calls in [viewModelScope]. An unexpected
 * exception from the service never crashes the app: it shows as [UpdateState.Failed] until the service state changes.
 */
public class UpdateViewModel(private val service: UpdateService) : ViewModel() {
    private var autoChecked = false

    private val failure = MutableStateFlow<Failure?>(null)

    public val state: StateFlow<UpdateState> = FailureOverlay(service.state, failure)

    /** Manual check: ignores the auto-check interval and the skipped version. */
    public fun check() {
        run(UpdateError.Network) { service.check(userInitiated = true) }
    }

    /**
     * The startup auto-check, at most once per ViewModel (i.e. per app start, surviving configuration changes);
     * the service applies the AutoCheck setting, the 24 h interval and the skipped version.
     */
    public fun checkAutomatically() {
        if (autoChecked) return
        autoChecked = true
        run(UpdateError.Network) { service.check(userInitiated = false) }
    }

    public fun download() {
        run(UpdateError.Network) { service.download() }
    }

    public fun install() {
        run(UpdateError.InstallFailed) { service.install() }
    }

    public fun cancel() {
        service.cancel()
    }

    /** Skips the version of the current [UpdateState.Available] state (banner "Later"); no-op otherwise. */
    public fun skip() {
        val available = state.value as? UpdateState.Available ?: return
        run(error = null) { service.skip(available.release.version) }
    }

    /** False when no settings screen could be opened: the UI then shows manual instructions. */
    public fun openInstallPermissionSettings(): Boolean = service.openInstallPermissionSettings()

    /** Runs [action]; an unexpected exception (never a cancellation) shows [error], logged by type only. */
    private fun run(error: UpdateError?, action: suspend () -> Unit) {
        failure.value = null
        viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                if (error != null) failure.value = Failure(service.state.value, error)
                Log.w(Tag) { "Update action failed: ${e::class.simpleName}" }
            }
        }
    }

    /** [error] is shown while the service is still in the very state [at] it was in when the action threw. */
    private class Failure(val at: UpdateState, val error: UpdateError)

    /** Synchronous derived state (no scope): the UI and its tests read [value] right after the service changes. */
    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    private class FailureOverlay(
        private val source: StateFlow<UpdateState>,
        private val failure: StateFlow<Failure?>,
    ) : StateFlow<UpdateState> {
        override val value: UpdateState get() = resolve(source.value, failure.value)
        override val replayCache: List<UpdateState> get() = listOf(value)

        override suspend fun collect(collector: FlowCollector<UpdateState>): Nothing {
            combine(source, failure, ::resolve).distinctUntilChanged().collect(collector)
            awaitCancellation()
        }

        private fun resolve(state: UpdateState, failure: Failure?): UpdateState =
            if (failure != null && failure.at === state) UpdateState.Failed(failure.error) else state
    }

    private companion object {
        const val Tag = "Updater"
    }
}
