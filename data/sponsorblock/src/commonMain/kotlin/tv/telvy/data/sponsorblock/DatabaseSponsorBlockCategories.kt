package tv.telvy.data.sponsorblock

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.database.Sponsorblock_category
import tv.telvy.core.database.TelvyDatabase
import tv.telvy.core.model.SegmentCategory
import tv.telvy.data.thirdparty.api.SponsorBlockCategories
import tv.telvy.player.api.SegmentAction

/**
 * Category actions in `sponsorblock_category` (spec §3.3.2): the API name and the lower-case action. Rows with an
 * unknown category or action are ignored; a missing row means the default.
 */
public class DatabaseSponsorBlockCategories(
    database: TelvyDatabase,
    private val dispatchers: DispatcherProvider,
    scope: CoroutineScope,
) : SponsorBlockCategories {
    private val queries = database.sponsorBlockCategoryQueries

    override val actions: StateFlow<Map<SegmentCategory, SegmentAction>> = queries.selectAll()
        .asFlow()
        .mapToList(dispatchers.io)
        .map(::toActions)
        .stateIn(scope, SharingStarted.Eagerly, SponsorBlockCategories.Defaults)

    override suspend fun setAction(category: SegmentCategory, action: SegmentAction) {
        withContext(dispatchers.io) { queries.setAction(category.apiName, action.storedName) }
    }

    override suspend fun resetToDefaults() {
        withContext(dispatchers.io) { queries.deleteAll() }
    }

    private fun toActions(rows: List<Sponsorblock_category>): Map<SegmentCategory, SegmentAction> =
        SponsorBlockCategories.Defaults + rows.mapNotNull { row ->
            val category = categoryOfApiName(row.category) ?: return@mapNotNull null
            val action = actionOfStoredName(row.action) ?: return@mapNotNull null
            category to action
        }
}
