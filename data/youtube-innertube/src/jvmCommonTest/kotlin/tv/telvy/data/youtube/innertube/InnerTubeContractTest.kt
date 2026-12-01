package tv.telvy.data.youtube.innertube

import kotlinx.coroutines.test.TestScope
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.HistoryRemoval
import tv.telvy.data.youtube.testing.AuthenticatedScenario
import tv.telvy.data.youtube.testing.AuthenticatedYouTubeContract

/**
 * AC-32 (and home-personalized AC-10): InnerTubeAuthenticatedYouTube passes the AuthenticatedYouTubeContract on the
 * synthetic fixtures.
 */
class InnerTubeContractTest : AuthenticatedYouTubeContract() {
    override val scenario = AuthenticatedScenario(
        videoId = Synthetic.video(1),
        channelId = Synthetic.channel2,
        playlistId = Synthetic.privatePlaylist,
    )

    private var test = ""
    private var env: InnerTubeEnv? = null

    override fun removalOfAnotherAccount(): HistoryRemoval =
        HistoryRemovals.encode("another-account", scenario.videoId, "synthFeedbackOther")

    override fun onContractTest(name: String) {
        test = name
    }

    override suspend fun TestScope.createSignedIn(): AuthenticatedYouTube {
        val env = InnerTubeEnv(this).also { env = it }
        env.signIn("contract")
        when (test) {
            "subscriptions" -> env.load("subscriptions")
            "recommendations" -> env.load("recommendations", 1)
            "homeFeed" -> env.load("home-2025")
            "history" -> env.load("history")
            "channels" -> env.load("channels")
            "playlists" -> env.load("playlists", "playlist-private")
            "videoState" -> env.load("video-state", 1)
            "watchSession" -> env.load("player")
        }
        return env.youtube()
    }

    override suspend fun TestScope.createSignedOut(): AuthenticatedYouTube = InnerTubeEnv(
        this
    ).also { env = it }.youtube()

    override fun afterContractTest(name: String) {
        val env = checkNotNull(env)
        env.assertNoUnexpectedRequests()
        if (name == "signedOut" || name == "malformedToken" || name == "otherAccountRemoval") {
            check(
                env.innerTube.isEmpty()
            ) { "requests sent for $name" }
        }
    }
}
