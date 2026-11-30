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

    private fun running(vararg connected: RemoteDevice) = RemoteControlState.Running(
        LoungeStatus.Connected,
        DiscoveryStatus.Off,
        connected.toList(),
        listOf(phone),
        false,
        false,
    )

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
}
