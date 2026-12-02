package tv.telvy.data.remote.sender

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import tv.telvy.data.remote.api.sender.DiscoveredScreen
import tv.telvy.data.remote.api.sender.DiscoveryState
import tv.telvy.data.remote.api.sender.DiscoveryUnavailableReason

/** Outcome of a DIAL `POST <Application-URL>YouTube` with a one-time `pairingCode` (remote-sender §3.4). */
public enum class DialLaunchOutcome { Launched, Failed, RateLimited }

/**
 * The phone's DIAL discovery client (§3.4): `DialDiscovery` on JVM platforms, [None] where there is no LAN discovery.
 * Outbound only; it never listens.
 */
public interface SenderDiscovery {
    /** SSDP search + device checks while collected, at most 30 s per collection; sockets closed on cancellation. */
    public fun discover(): Flow<DiscoveryState>

    /**
     * Launches the YouTube app on [screen] (found by this discovery) with [pairingCode].
     * Rate limited per TV (1 per 5 s, 10 per 10 min); an unknown handle is [DialLaunchOutcome.Failed].
     */
    public suspend fun launch(screen: DiscoveredScreen, pairingCode: String): DialLaunchOutcome

    /** No LAN discovery: code pairing only. */
    public object None : SenderDiscovery {
        override fun discover(): Flow<DiscoveryState> =
            flowOf(DiscoveryState.Unavailable(DiscoveryUnavailableReason.NoLanInterface))

        override suspend fun launch(screen: DiscoveredScreen, pairingCode: String): DialLaunchOutcome =
            DialLaunchOutcome.Failed
    }
}
