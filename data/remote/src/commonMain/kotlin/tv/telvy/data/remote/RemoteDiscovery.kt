package tv.telvy.data.remote

import tv.telvy.data.remote.api.DiscoveryStatus

/** Platform facts (§7 decisions 1 and 4): whether this device is a receiver, and its fixed, unlocalized screen name. */
public class RemotePlatform(public val isReceiver: Boolean, public val screenName: String) {
    public companion object {
        public const val ANDROID_TV: String = "Telvy (Android TV)"

        /** "Telvy (Windows|macOS|Linux)" from `os.name`; no device model or user name (§7 decision 4). */
        public fun desktopScreenName(osName: String): String = when {
            osName.startsWith("Windows", ignoreCase = true) -> "Telvy (Windows)"
            osName.startsWith("Mac", ignoreCase = true) -> "Telvy (macOS)"
            else -> "Telvy (Linux)"
        }
    }
}

/** Outcome of a DIAL `POST /apps/YouTube` (§3.6): `201`, `400` or `429`. */
public enum class DialLaunchResult { Created, Rejected, RateLimited }

/** DIAL discovery (SSDP + DIAL HTTP, §3.6). `LanDiscovery` on JVM platforms, [None] where there is no LAN listener. */
public interface RemoteDiscovery {
    /**
     * Advertises until cancelled, reporting [onStatus]; every accepted DIAL launch calls [onLaunch] with a V11-valid
     * pairing code. Must close every socket and release every lock when cancelled; never throws except cancellation.
     */
    public suspend fun run(
        screenName: String,
        udn: String,
        onLaunch: suspend (pairingCode: String) -> DialLaunchResult,
        onStatus: (DiscoveryStatus) -> Unit,
    )

    /** No discovery at all (status [DiscoveryStatus.Off]). */
    public object None : RemoteDiscovery {
        override suspend fun run(
            screenName: String,
            udn: String,
            onLaunch: suspend (pairingCode: String) -> DialLaunchResult,
            onStatus: (DiscoveryStatus) -> Unit,
        ) {
            onStatus(DiscoveryStatus.Off)
        }
    }
}
