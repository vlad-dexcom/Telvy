package tv.telvy.data.updater

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import tv.telvy.core.common.Log
import java.util.concurrent.ConcurrentHashMap

/**
 * Non-exported receiver of the PackageInstaller commit status, reached only through the explicit PendingIntent of
 * [AndroidPackageInstallerGateway]. Broadcasts for a session id the gateway did not create are ignored (AC-21).
 */
internal class InstallStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, NoSession)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val confirmation = if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) intent.confirmation() else null
        if (!InstallStatusBus.deliver(sessionId, InstallStatusBus.Event(status, confirmation))) {
            Log.w(Tag) { "Ignored install status for an unknown session" }
        }
    }

    private fun Intent.confirmation(): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(Intent.EXTRA_INTENT)
        }

    private companion object {
        const val NoSession = -1
        const val Tag = "Updater"
    }
}

/** Process-wide hand-over from [InstallStatusReceiver] to the gateway waiting for its own session. */
internal object InstallStatusBus {
    class Event(val status: Int, val confirmation: Intent?)

    private val sessions = ConcurrentHashMap<Int, Channel<Event>>()

    fun register(sessionId: Int): ReceiveChannel<Event> =
        Channel<Event>(Channel.UNLIMITED).also { sessions[sessionId] = it }

    fun unregister(sessionId: Int) {
        sessions.remove(sessionId)?.close()
    }

    /** False when nobody waits for [sessionId] (foreign or stale session) — the event is dropped. */
    fun deliver(sessionId: Int, event: Event): Boolean = sessions[sessionId]?.trySend(event)?.isSuccess == true
}
