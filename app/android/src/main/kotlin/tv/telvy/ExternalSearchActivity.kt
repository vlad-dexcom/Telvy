package tv.telvy

import android.app.Activity
import android.app.SearchManager
import android.content.Intent
import android.os.Bundle
import org.koin.mp.KoinPlatform
import tv.telvy.app.ExternalNavigation
import tv.telvy.feature.search.SearchRequest
import tv.telvy.feature.search.SearchRequests
import tv.telvy.feature.search.external.ExternalRequest
import tv.telvy.feature.search.external.ExternalSearchInput
import tv.telvy.feature.search.external.ExternalSearchParser

/**
 * voice-search §3.5: the searchable activity, a display-less trampoline (`Theme.NoDisplay`, so [finish] is always
 * called in [onCreate]). It accepts a search query (`ACTION_SEARCH` + `SearchManager.QUERY`, through its only intent
 * filter) and a global-search row (`ACTION_VIEW` + `telvy://video/<id>`, delivered as an explicit intent by the
 * system search UI). It reads only the action, `SearchManager.QUERY` and the data string; every other extra, the
 * flags, clip data, categories and the referrer are never read. The validated request is handed to the app in
 * memory and [MainActivity] is started with a clean launcher intent, so MainActivity still accepts no intent input
 * (app-shells AC-22). Nothing here can play a video, write history or change an account or a setting.
 */
public class ExternalSearchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
        finish()
    }

    /** Same as [onCreate] (rare: `noHistory` finishes the activity once it leaves the screen). */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
        finish()
    }

    private fun handle(intent: Intent?) {
        val request = intent?.let(::inputOf)?.let(ExternalSearchParser::parse)
        val koin = KoinPlatform.getKoinOrNull()
        if (koin != null) {
            when (request) {
                is ExternalRequest.Search -> koin.get<SearchRequests>().post(SearchRequest.ExternalQuery(request.query))
                is ExternalRequest.OpenVideo -> koin.get<ExternalNavigation>().post(request.videoId)
                null -> Unit
            }
        }
        startActivity(
            Intent(this, MainActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
        )
    }

    /**
     * Only these three fields. A hostile extras `Bundle` can throw while it is unparcelled (BadParcelableException
     * and other RuntimeExceptions): the intent is then ignored.
     */
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun inputOf(intent: Intent): ExternalSearchInput? = try {
        ExternalSearchInput(intent.action, intent.getStringExtra(SearchManager.QUERY), intent.dataString)
    } catch (e: RuntimeException) {
        null
    }
}
