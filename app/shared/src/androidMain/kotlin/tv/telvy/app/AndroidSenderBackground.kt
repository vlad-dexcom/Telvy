package tv.telvy.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.telvy.app.voice.VoiceActivityHolder
import tv.telvy.core.common.Log
import tv.telvy.data.remote.api.sender.RemoteSender

/**
 * §3.13 Start (Android phones): starts `RemoteSenderService` with `startForegroundService` exactly when the sender is
 * `Connected(Active)` while a Telvy activity is started ([activityStarted], not debounced, so the start is always a
 * foreground start) and the service does not run. A refused start (`ForegroundServiceStartNotAllowedException`, a
 * missing permission) leaves the sender working in the foreground only and logs the exception class name (AC-S64).
 * Never started from the background, from a notification intent or by incoming Lounge data.
 */
internal class AndroidSenderBackground(
    private val context: Context,
    private val serviceState: SenderServiceState,
    val activityStarted: StateFlow<Boolean>,
    private val scope: CoroutineScope,
    private val loadTexts: suspend () -> SenderNotificationTexts = { SenderNotificationTexts.load() },
    private val startService: (Context, Intent) -> Unit = { c, i -> ContextCompat.startForegroundService(c, i) },
) : SenderBackground {
    /** Loaded before every start, in the app language of the moment (read by the service). */
    @Volatile
    var texts: SenderNotificationTexts = SenderNotificationTexts.Empty
        private set

    private val mutablePermissionChanges = MutableStateFlow(0)

    /** Bumped after the notification permission prompt: the running service posts its notification again. */
    val permissionChanges: StateFlow<Int> = mutablePermissionChanges.asStateFlow()

    fun onPermissionResult() {
        mutablePermissionChanges.value++
    }

    override fun attach(sender: RemoteSender) {
        scope.launch(Dispatchers.Main.immediate) {
            senderServiceWanted(sender.state, activityStarted, serviceState.running).collect { wanted ->
                if (wanted) start()
            }
        }
    }

    private suspend fun start() {
        texts = loadTexts()
        if (!activityStarted.value) return
        val intent = Intent(RemoteSenderService.ACTION_START).setClass(context, RemoteSenderService::class.java)
        try {
            startService(context, intent)
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException (API 31+) is an IllegalStateException.
            refused(e)
        } catch (e: SecurityException) {
            refused(e)
        }
    }

    private fun refused(e: Exception) {
        Log.w(TAG) { "Background control unavailable: ${e::class.simpleName}" }
    }

    private companion object {
        const val TAG = "RemoteSender"
    }
}

/**
 * §3.13 (AC-S62): `POST_NOTIFICATIONS` on Android 13+, asked once (a private SharedPreferences flag, not a setting:
 * nothing to export), through the activity's permission launcher. Below API 33 there is nothing to ask.
 */
internal class AndroidNotificationPermissionGate(
    private val context: Context,
    private val holder: VoiceActivityHolder,
    private val sdk: Int = Build.VERSION.SDK_INT,
    private val onResult: () -> Unit = {},
) : NotificationPermissionGate {
    private val prefs by lazy { context.getSharedPreferences(FILE, Context.MODE_PRIVATE) }

    private val asked: Boolean get() = prefs.getBoolean(KEY_ASKED, false)

    @SuppressLint("InlinedApi") // Read only on API 33+ (sdk check first).
    private fun granted(): Boolean = sdk < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

    override fun shouldAsk(): Boolean = sdk >= Build.VERSION_CODES.TIRAMISU && !granted() && !asked

    override fun denied(): Boolean = sdk >= Build.VERSION_CODES.TIRAMISU && asked && !granted()

    @SuppressLint("InlinedApi") // Only on API 33+.
    override suspend fun request() {
        markAsked()
        if (sdk < Build.VERSION_CODES.TIRAMISU) return
        withContext(Dispatchers.Main.immediate) {
            holder.requestPermission(Manifest.permission.POST_NOTIFICATIONS)?.await()
        }
        onResult()
    }

    override fun decline() {
        markAsked()
    }

    private fun markAsked() {
        prefs.edit { putBoolean(KEY_ASKED, true) }
    }

    private companion object {
        const val FILE = "remote_sender"
        const val KEY_ASKED = "notifications_asked"
    }
}
