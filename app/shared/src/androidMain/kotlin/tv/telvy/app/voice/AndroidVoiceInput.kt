package tv.telvy.app.voice

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import tv.telvy.core.common.Log
import tv.telvy.feature.search.voice.MicPermission
import tv.telvy.feature.search.voice.MicPermissionResult
import tv.telvy.feature.search.voice.VoiceError
import tv.telvy.feature.search.voice.VoiceEvent
import tv.telvy.feature.search.voice.VoiceInput

/**
 * Platform `SpeechRecognizer` voice input (voice-search §3.3). The recognizer is created on the main thread per
 * session (collecting [listen]) and destroyed when the flow completes or is cancelled; creating this class creates
 * none. The permission prompt goes through the activity attached to [host]. Telvy never reads, stores or sends audio
 * itself (`onBufferReceived` is ignored), and transcripts are never logged. Public because the Robolectric tests live
 * in `:app:android`.
 */
public class AndroidVoiceInput(private val context: Context, private val host: VoiceActivityHolder) : VoiceInput {
    override fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    override fun micPermission(): MicPermission = when {
        ContextCompat.checkSelfPermission(context, RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED ->
            MicPermission.Granted
        showRationale() -> MicPermission.NotGrantedShowRationale
        else -> MicPermission.NotGranted
    }

    override suspend fun requestMicPermission(): MicPermissionResult = withContext(Dispatchers.Main.immediate) {
        when (host.requestPermission(RECORD_AUDIO)?.await()) {
            true -> MicPermissionResult.Granted
            null -> MicPermissionResult.Denied
            // The system no longer asks once the rationale flag is false after a denial ("don't ask again").
            false -> if (showRationale()) MicPermissionResult.Denied else MicPermissionResult.Blocked
        }
    }

    override fun openAppSettings(): Boolean {
        val packageUri = Uri.fromParts("package", context.packageName, null)
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        val activity = host.currentActivity
        return try {
            if (activity != null) {
                activity.startActivity(intent)
            } else {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            true
        } catch (_: ActivityNotFoundException) {
            Log.w(Tag) { "no app settings activity" }
            false
        }
    }

    override fun listen(languageTag: String?): Flow<VoiceEvent> = callbackFlow {
        val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        var finished = false
        fun finish(event: VoiceEvent?) {
            if (finished) return
            finished = true
            event?.let(::trySend)
            close()
        }
        recognizer.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    trySend(VoiceEvent.Ready)
                }

                override fun onRmsChanged(rmsdB: Float) {
                    trySend(VoiceEvent.Level(normalizeRms(rmsdB)))
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    partialResults.bestResult()?.let { trySend(VoiceEvent.Partial(it)) }
                }

                override fun onResults(results: Bundle?) {
                    finish(VoiceEvent.Final(results.bestResult().orEmpty()))
                }

                override fun onError(error: Int) {
                    Log.d(Tag) { "recognizer error $error" }
                    finish(VoiceEvent.Failed(voiceErrorOf(error)))
                }

                override fun onBeginningOfSpeech() = Unit

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() = Unit

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            },
        )
        // MainActivity.onStop: no listening in the background or in PiP.
        val session = VoiceSession { finish(VoiceEvent.Failed(VoiceError.Other)) }
        host.register(session)
        recognizer.startListening(recognizerIntent(context.packageName, languageTag))
        awaitClose {
            host.unregister(session)
            // After our own cancel an ERROR_CLIENT may follow; the channel is closed, so it is dropped.
            recognizer.cancel()
            recognizer.destroy()
        }
    }.flowOn(Dispatchers.Main.immediate)

    private fun showRationale(): Boolean =
        host.currentActivity?.let { ActivityCompat.shouldShowRequestPermissionRationale(it, RECORD_AUDIO) } == true

    private companion object {
        const val Tag = "Voice"
        const val RECORD_AUDIO = Manifest.permission.RECORD_AUDIO
        const val MIN_RMS_DB = -2f
        const val RMS_RANGE_DB = 12f

        fun Bundle?.bestResult(): String? =
            this?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

        fun normalizeRms(rmsdB: Float): Float = ((rmsdB - MIN_RMS_DB) / RMS_RANGE_DB).coerceIn(0f, 1f)
    }
}

/** §3.3: exactly these extras; [languageTag] only when given. */
private fun recognizerIntent(packageName: String, languageTag: String?): Intent =
    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        .apply { if (languageTag != null) putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag) }

/** §3.3 error mapping; codes added after API 28 only on the API levels that define them. */
private fun voiceErrorOf(code: Int): VoiceError = when (code) {
    SpeechRecognizer.ERROR_NO_MATCH -> VoiceError.NoMatch
    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> VoiceError.Timeout
    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER ->
        VoiceError.Network
    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> VoiceError.Busy
    SpeechRecognizer.ERROR_AUDIO -> VoiceError.Audio
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> VoiceError.PermissionDenied
    else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) voiceErrorOfApi31(code) else VoiceError.Other
}

@RequiresApi(Build.VERSION_CODES.S)
private fun voiceErrorOfApi31(code: Int): VoiceError = when (code) {
    SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> VoiceError.Network
    SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> VoiceError.Busy
    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> VoiceError.Other
    else -> VoiceError.Other
}
