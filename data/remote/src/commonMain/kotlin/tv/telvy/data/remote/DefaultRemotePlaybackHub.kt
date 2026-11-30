package tv.telvy.data.remote

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import tv.telvy.core.model.VideoId
import tv.telvy.data.remote.api.RemoteCommand
import tv.telvy.data.remote.api.RemotePlaybackHub
import tv.telvy.data.remote.api.RemotePlaybackTarget
import tv.telvy.data.remote.api.RemoteQueue

/** §3.2/§3.7 hub; one instance per process, shared by [DefaultRemoteControl] and the app coordinator (§3.9). */
public class DefaultRemotePlaybackHub : RemotePlaybackHub {
    private val mutableCommands = MutableSharedFlow<RemoteCommand>(
        replay = 0,
        extraBufferCapacity = COMMAND_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val mutableQueue = MutableStateFlow<RemoteQueue?>(null)
    private val mutableTarget = MutableStateFlow<RemotePlaybackTarget?>(null)

    override val commands: SharedFlow<RemoteCommand> = mutableCommands.asSharedFlow()
    override val queue: StateFlow<RemoteQueue?> = mutableQueue.asStateFlow()

    /** The registered player, for the status reporter. */
    internal val target: StateFlow<RemotePlaybackTarget?> = mutableTarget.asStateFlow()

    override fun moveTo(videoId: VideoId) {
        mutableQueue.update { current -> current?.moveTo(videoId) ?: current }
    }

    override fun register(target: RemotePlaybackTarget): RemotePlaybackHub.Registration {
        mutableTarget.value = target
        return RemotePlaybackHub.Registration { mutableTarget.compareAndSet(target, null) }
    }

    /** Called by [DefaultRemoteControl] for validated, approved, rate-limited commands only. */
    internal fun emit(command: RemoteCommand) {
        when (command) {
            is RemoteCommand.PlayQueue -> mutableQueue.value = command.queue
            is RemoteCommand.UpdateQueue -> mutableQueue.value = command.queue
            else -> Unit
        }
        mutableCommands.tryEmit(command)
    }

    /** The remote session ended (identity rotated, feature stopped). */
    internal fun clearQueue() {
        mutableQueue.value = null
    }

    private companion object {
        const val COMMAND_BUFFER = 16
    }
}
