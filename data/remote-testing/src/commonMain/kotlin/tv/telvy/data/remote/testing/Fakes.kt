package tv.telvy.data.remote.testing

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.flowOf
import tv.telvy.core.model.VideoId
import tv.telvy.data.remote.api.LinkCodeState
import tv.telvy.data.remote.api.PairingRequest
import tv.telvy.data.remote.api.PairingRequestId
import tv.telvy.data.remote.api.RemoteCommand
import tv.telvy.data.remote.api.RemoteControl
import tv.telvy.data.remote.api.RemoteControlState
import tv.telvy.data.remote.api.RemoteDeviceId
import tv.telvy.data.remote.api.RemotePlaybackHub
import tv.telvy.data.remote.api.RemotePlaybackTarget
import tv.telvy.data.remote.api.RemoteQueue
import tv.telvy.data.remote.api.RemoteResult
import tv.telvy.data.remote.api.sender.DiscoveredScreen
import tv.telvy.data.remote.api.sender.DiscoveryState
import tv.telvy.data.remote.api.sender.RemoteSender
import tv.telvy.data.remote.api.sender.SavedScreen
import tv.telvy.data.remote.api.sender.SavedScreenId
import tv.telvy.data.remote.api.sender.SenderCommand
import tv.telvy.data.remote.api.sender.SenderError
import tv.telvy.data.remote.api.sender.SenderResult
import tv.telvy.data.remote.api.sender.SenderState
import tv.telvy.data.remote.api.sender.TakeBackResult
import tv.telvy.data.remote.api.sender.TvAfterTakeBack

/** Settable [RemoteControl] for UI tests; records every call. */
public class FakeRemoteControl : RemoteControl {
    override val state: MutableStateFlow<RemoteControlState> = MutableStateFlow(RemoteControlState.Disabled)
    override val pairingRequests: MutableStateFlow<List<PairingRequest>> = MutableStateFlow(emptyList())

    /** What [linkCodes] emits. */
    public var linkCodeFlow: Flow<LinkCodeState> = flowOf(LinkCodeState.Loading)
    public var result: RemoteResult = RemoteResult.Ok
    public val calls: MutableList<String> = mutableListOf()

    override suspend fun approve(requestId: PairingRequestId): RemoteResult = record("approve:${requestId.value}")

    override suspend fun deny(requestId: PairingRequestId): RemoteResult = record("deny:${requestId.value}")

    override suspend fun dismiss(requestId: PairingRequestId): RemoteResult = record("dismiss:${requestId.value}")

    override fun linkCodes(): Flow<LinkCodeState> = linkCodeFlow

    override suspend fun forgetDevice(id: RemoteDeviceId): RemoteResult = record("forget:${id.value}")

    override suspend fun resetPairing(): RemoteResult = record("reset")

    private fun record(call: String): RemoteResult {
        calls += call
        return result
    }
}

/** [RemotePlaybackHub] whose commands are emitted by the test; registrations can be inspected. */
public class FakeRemotePlaybackHub : RemotePlaybackHub {
    private val mutableCommands = MutableSharedFlow<RemoteCommand>(0, 16, BufferOverflow.DROP_OLDEST)
    override val commands: SharedFlow<RemoteCommand> = mutableCommands.asSharedFlow()
    override val queue: MutableStateFlow<RemoteQueue?> = MutableStateFlow(null)
    private val mutableTarget = MutableStateFlow<RemotePlaybackTarget?>(null)

    /** The currently registered target (the last registration wins). */
    public val target: StateFlow<RemotePlaybackTarget?> = mutableTarget
    public val registrations: MutableList<RemotePlaybackTarget> = mutableListOf()
    public val moves: MutableList<VideoId> = mutableListOf()

    public fun emit(command: RemoteCommand): Boolean = mutableCommands.tryEmit(command)

    override fun moveTo(videoId: VideoId) {
        moves += videoId
        queue.value = queue.value?.moveTo(videoId) ?: queue.value
    }

    override fun register(target: RemotePlaybackTarget): RemotePlaybackHub.Registration {
        registrations += target
        mutableTarget.value = target
        return RemotePlaybackHub.Registration { mutableTarget.compareAndSet(target, null) }
    }
}

/** Settable [RemoteSender] for UI tests (remote-sender §3.10); records every call, never touches the network. */
public class FakeRemoteSender : RemoteSender {
    override val state: MutableStateFlow<SenderState> = MutableStateFlow(SenderState.Idle)
    override val savedScreens: MutableStateFlow<List<SavedScreen>> = MutableStateFlow(emptyList())
    override val canRemember: MutableStateFlow<Boolean> = MutableStateFlow(true)

    /** What [discover] emits. */
    public var discoveryFlow: Flow<DiscoveryState> = flowOf(DiscoveryState.Searching)
    public var result: SenderResult = SenderResult.Ok
    public var takeBackResult: TakeBackResult = TakeBackResult.Failed(SenderError.NothingPlaying)
    public val calls: MutableList<String> = mutableListOf()
    public val commands: MutableList<SenderCommand> = mutableListOf()

    override fun discover(): Flow<DiscoveryState> = discoveryFlow

    override suspend fun connect(screen: DiscoveredScreen, remember: Boolean): SenderResult =
        record("connect:${screen.handle}:$remember")

    override suspend fun connectWithCode(code: String, remember: Boolean): SenderResult =
        record("code:$code:$remember")

    override suspend fun connect(screen: SavedScreenId): SenderResult = record("saved:${screen.value}")

    override suspend fun disconnect() {
        record("disconnect")
    }

    override suspend fun forget(screen: SavedScreenId): SenderResult = record("forget:${screen.value}")

    override suspend fun send(command: SenderCommand): SenderResult {
        commands += command
        return record("send")
    }

    override suspend fun sendFromBackground(command: SenderCommand): SenderResult {
        commands += command
        return record("background")
    }

    override suspend fun takeBack(tvAfter: TvAfterTakeBack): TakeBackResult {
        calls += "takeBack:$tvAfter"
        return takeBackResult
    }

    private fun record(call: String): SenderResult {
        calls += call
        return result
    }
}
