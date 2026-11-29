@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.sponsorblock

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import tv.telvy.core.database.TelvyDatabase
import tv.telvy.core.database.createDatabase
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.testing.TestDispatcherProvider
import tv.telvy.data.thirdparty.api.SponsorBlockCategories
import tv.telvy.player.api.SegmentAction
import java.util.Properties
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class DatabaseSponsorBlockCategoriesTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), TelvyDatabase.Schema)
    private val database = createDatabase(driver)
    private val queries = database.sponsorBlockCategoryQueries

    @AfterTest
    fun close() {
        driver.close()
    }

    private fun rows() = queries.selectAll().executeAsList().map { it.category to it.action }

    @Test
    fun ac15EmptyTableGivesTheDefaultsForAllEightCategories() = runTest {
        val categories = DatabaseSponsorBlockCategories(
            database,
            TestDispatcherProvider(StandardTestDispatcher(testScheduler)),
            backgroundScope,
        )
        testScheduler.runCurrent()
        assertEquals(SponsorBlockCategories.Defaults, categories.actions.value)
        assertEquals(8, categories.actions.value.size)
    }

    @Test
    fun ac15SetActionPersistsApiNameAndLowerCaseActionAndUpdatesActions() = runTest {
        val categories = DatabaseSponsorBlockCategories(
            database,
            TestDispatcherProvider(StandardTestDispatcher(testScheduler)),
            backgroundScope,
        )
        categories.setAction(SegmentCategory.MusicOfftopic, SegmentAction.Skip)
        categories.setAction(SegmentCategory.Sponsor, SegmentAction.Ask)
        assertEquals(listOf("music_offtopic" to "skip", "sponsor" to "ask"), rows())
        val actions = categories.actions.first { it[SegmentCategory.Sponsor] == SegmentAction.Ask }
        assertEquals(SegmentAction.Skip, actions[SegmentCategory.MusicOfftopic])
        assertEquals(SegmentAction.Ask, actions[SegmentCategory.SelfPromo])
    }

    @Test
    fun ac15UnknownRowsAreIgnoredAndResetDeletesAllRows() = runTest {
        queries.setAction("poi_highlight", "skip")
        queries.setAction("filler", "show")
        val categories = DatabaseSponsorBlockCategories(
            database,
            TestDispatcherProvider(StandardTestDispatcher(testScheduler)),
            backgroundScope,
        )
        testScheduler.runCurrent()
        assertEquals(SponsorBlockCategories.Defaults + (SegmentCategory.Filler to SegmentAction.Show), categories.actions.value)
        categories.resetToDefaults()
        assertEquals(emptyList(), rows())
        assertEquals(SponsorBlockCategories.Defaults, categories.actions.first { it == SponsorBlockCategories.Defaults })
    }
}
