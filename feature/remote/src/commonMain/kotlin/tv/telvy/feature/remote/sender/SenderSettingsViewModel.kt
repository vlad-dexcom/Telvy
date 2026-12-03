package tv.telvy.feature.remote.sender

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import tv.telvy.data.remote.api.sender.RemoteSender
import tv.telvy.data.remote.api.sender.SavedScreen
import tv.telvy.data.remote.api.sender.SavedScreenId

/** Settings "Linked TVs" (remote-sender §3.11): the remembered TVs, Forget and Forget all. */
public class SenderSettingsViewModel(private val sender: RemoteSender) : ViewModel() {
    public val saved: StateFlow<List<SavedScreen>> = sender.savedScreens

    public fun forget(id: SavedScreenId) {
        viewModelScope.launch { sender.forget(id) }
    }

    /** Called only after `Confirmation.ForgetAllTvs` was accepted. */
    public fun forgetAll() {
        val ids = sender.savedScreens.value.map { it.id }
        viewModelScope.launch { ids.forEach { sender.forget(it) } }
    }
}
