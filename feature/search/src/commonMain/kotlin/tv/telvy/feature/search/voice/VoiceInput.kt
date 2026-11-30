package tv.telvy.feature.search.voice

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * Platform speech input (voice-search §3.1). Android: `AndroidVoiceInput` (`:app:shared` androidMain). Desktop and
 * tests: [NoVoiceInput].
 */
public interface VoiceInput {
    /**
     * False when no system RecognitionService exists (common on foss-only devices and Desktop). The mic button is
     * shown only while this is true. Re-evaluated on every Search entry (a service may be installed later).
     */
    public fun isAvailable(): Boolean

    /** Current RECORD_AUDIO state without prompting. */
    public fun micPermission(): MicPermission

    /**
     * Shows the system permission prompt (main thread, needs the attached activity). Never called unless the user
     * pressed the mic button or confirmed the rationale.
     */
    public suspend fun requestMicPermission(): MicPermissionResult

    /** Opens the app's system settings page. Returns false if no activity can handle it (some TV builds). */
    public fun openAppSettings(): Boolean

    /**
     * Cold flow: collecting starts one recognition session; cancelling the collector stops and destroys the
     * recognizer. Emits partial text, then exactly one terminal event ([VoiceEvent.Final] or [VoiceEvent.Failed]),
     * then completes. [languageTag] is a BCP-47 tag ("en", "ru") or null for the system default.
     */
    public fun listen(languageTag: String?): Flow<VoiceEvent>
}

public enum class MicPermission { Granted, NotGranted, NotGrantedShowRationale }

/** [Blocked] = denied and the system will not ask again. */
public enum class MicPermissionResult { Granted, Denied, Blocked }

public sealed interface VoiceEvent {
    /** The recognizer is listening. */
    public data object Ready : VoiceEvent

    /** 0f..1f, normalised RMS; UI only. */
    public data class Level(val level: Float) : VoiceEvent

    public data class Partial(val text: String) : VoiceEvent {
        // The transcript never ends up in logs through toString() (§5 3.8, AC-9).
        override fun toString(): String = "Partial(length=${text.length})"
    }

    /** Best hypothesis only. */
    public data class Final(val text: String) : VoiceEvent {
        override fun toString(): String = "Final(length=${text.length})"
    }

    public data class Failed(val error: VoiceError) : VoiceEvent
}

public enum class VoiceError { NoMatch, Timeout, Network, Busy, Audio, PermissionDenied, Unavailable, Other }

/** No speech input (Desktop, §7 decision 6): never available; [listen] fails with [VoiceError.Unavailable]. */
public object NoVoiceInput : VoiceInput {
    override fun isAvailable(): Boolean = false

    override fun micPermission(): MicPermission = MicPermission.NotGranted

    override suspend fun requestMicPermission(): MicPermissionResult = MicPermissionResult.Denied

    override fun openAppSettings(): Boolean = false

    override fun listen(languageTag: String?): Flow<VoiceEvent> = flowOf(VoiceEvent.Failed(VoiceError.Unavailable))
}
