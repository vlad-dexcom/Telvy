package tv.telvy.player.testing

import tv.telvy.player.api.PlaybackItem
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.PlayerError

/** AC-36: FakePlayerController passes the public PlayerControllerContract. */
class FakePlayerControllerContractTest : PlayerControllerContract() {
    override fun createController(): PlayerController = FakePlayerController(scheduler = testScheduler)

    override fun playableItem(): PlaybackItem = PlayerFixtures.vodItem()

    override fun itemWithRequestHeaders(): PlaybackItem = PlayerFixtures.itemWithHeaders()

    override fun recordedRequests(controller: PlayerController): List<RecordedRequest> =
        (controller as FakePlayerController).requests

    override suspend fun induceFailure(controller: PlayerController) {
        (controller as FakePlayerController).fail(PlayerError.Network("connection reset"))
    }

    override suspend fun awaitReady(controller: PlayerController) {
        (controller as FakePlayerController).becomeReady()
    }
}
