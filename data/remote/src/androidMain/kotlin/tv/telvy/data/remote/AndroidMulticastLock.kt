package tv.telvy.data.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.wifi.WifiManager
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** `WifiManager.MulticastLock` (reference-counted, tag `telvy-remote`), held only while discovery runs (§3.6). */
public class AndroidMulticastLock(context: Context) : MulticastLock {
    private val lock: WifiManager.MulticastLock? =
        (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
            ?.createMulticastLock(TAG)
            ?.apply { setReferenceCounted(true) }

    /** For tests (AC-58). */
    internal val isHeld: Boolean get() = lock?.isHeld == true

    override fun acquire() {
        lock?.acquire()
    }

    override fun release() {
        lock?.takeIf { it.isHeld }?.release()
    }

    private companion object {
        const val TAG = "telvy-remote"
    }
}

/** Emits whenever the default network or its addresses change (§3.5), so discovery re-selects interfaces. */
public fun androidNetworkChanges(context: Context): Flow<Unit> = callbackFlow {
    val manager = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            trySend(Unit)
        }

        override fun onLost(network: Network) {
            trySend(Unit)
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            trySend(Unit)
        }
    }
    manager?.registerDefaultNetworkCallback(callback)
    awaitClose { manager?.unregisterNetworkCallback(callback) }
}
