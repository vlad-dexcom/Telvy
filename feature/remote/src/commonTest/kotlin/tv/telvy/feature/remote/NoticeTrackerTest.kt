package tv.telvy.feature.remote

import tv.telvy.data.remote.api.DiscoveryStatus
import tv.telvy.data.remote.api.LoungeStatus
import tv.telvy.data.remote.api.RemoteControlState
import tv.telvy.data.remote.api.RemoteDevice
import tv.telvy.data.remote.api.RemoteDeviceId
import tv.telvy.data.remote.api.RemoteDeviceKind
import kotlin.test.Test
import kotlin.test.assertEquals

/** remote-control AC-52 (logic): which lounge changes become notices. */
class NoticeTrackerTest {
    private val phone = RemoteDevice(RemoteDeviceId("p1"), "Pixel", RemoteDeviceKind.Phone)
    private val stranger = RemoteDevice(RemoteDeviceId("s1"), "S", RemoteDeviceKind.Phone)

    private fun running(vararg connected: RemoteDevice, blocked: Boolean = false) = RemoteControlState.Running(
        LoungeStatus.Connected,
        DiscoveryStatus.Off,
        connected.toList(),
        listOf(phone),
        blocked,
        true,
    )

    private val others = (1..3).map { RemoteDevice(RemoteDeviceId("o$it"), "O$it", RemoteDeviceKind.Phone) }

    @Test
    fun remoteControlAc52OnlyApprovedArrivalsAndDeparturesProduceNotices() {
        val tracker = NoticeTracker()
        assertEquals(emptyList(), tracker.update(running(phone), emptySet()))
        // Unapproved and pending devices: none.
        assertEquals(emptyList(), tracker.update(running(phone, stranger), setOf(stranger.id)).map { it.device })
        val left = tracker.update(running(stranger), setOf(stranger.id)).single()
        assertEquals(phone to false, left.device to left.connected)
        // An approved ID that gets a (spoofing) prompt is never announced during this stay, whether the prompt is
        // dismissed (Back/timeout: still connected, still approved, possibly an impostor) or allowed (T5).
        assertEquals(emptyList(), tracker.update(running(phone, stranger), setOf(phone.id, stranger.id)))
        assertEquals(emptyList(), tracker.update(running(phone, stranger), setOf(stranger.id)))
        assertEquals(emptyList(), tracker.update(running(phone, stranger), emptySet()))
        // It leaves (no notice, it was never announced) and rejoins silently: announced again.
        assertEquals(emptyList(), tracker.update(running(stranger), emptySet()))
        val joined = tracker.update(running(phone, stranger), emptySet()).single()
        assertEquals(phone to true, joined.device to joined.connected)
        // Stopping resets silently.
        assertEquals(emptyList(), tracker.update(RemoteControlState.Paused, emptySet()))
        assertEquals(emptyList(), tracker.update(running(), emptySet()))
    }

    /**
     * T5: an impostor with the approved ID is dismissed, leaves and rejoins within the 60 s prompt limit. It gets no
     * request (rate limit), but commands are blocked while it is in the lounge: never "connected".
     */
    @Test
    fun remoteControlAc52RejoinInsideThePromptRateLimitIsNotAnnounced() {
        val tracker = NoticeTracker()
        assertEquals(emptyList(), tracker.update(running(), emptySet()))
        // Joins with the approved ID on a tainted identity: prompted (blocked), then dismissed (still blocked).
        assertEquals(emptyList(), tracker.update(running(phone, blocked = true), setOf(phone.id)))
        assertEquals(emptyList(), tracker.update(running(phone, blocked = true), emptySet()))
        // Leaves, and rejoins at once: no request (rate limit), commands blocked.
        assertEquals(emptyList(), tracker.update(running(blocked = false), emptySet()))
        assertEquals(emptyList(), tracker.update(running(phone, blocked = true), emptySet()))
        // Even if blocking ends while it stays (e.g. a later loungeStatus), it is not announced during this stay.
        assertEquals(emptyList(), tracker.update(running(phone, blocked = false), emptySet()))
        // A clean rejoin (not blocked) is announced.
        assertEquals(emptyList(), tracker.update(running(blocked = false), emptySet()))
        val joined = tracker.update(running(phone, blocked = false), emptySet()).single()
        assertEquals(phone to true, joined.device to joined.connected)
    }

    /** T5: beyond the pending-request cap (3 pending), a join with the approved ID gets no request: not announced. */
    @Test
    fun remoteControlAc52JoinBeyondThePendingCapIsNotAnnounced() {
        val tracker = NoticeTracker()
        val pending = others.map { it.id }.toSet()
        assertEquals(emptyList(), tracker.update(running(*others.toTypedArray(), blocked = true), pending))
        assertEquals(
            emptyList(),
            tracker.update(running(*(others + phone).toTypedArray(), blocked = true), pending),
        )
        // The others leave and blocking ends: the device that arrived while blocked stays unannounced.
        assertEquals(emptyList(), tracker.update(running(phone, blocked = false), emptySet()))
    }
}
