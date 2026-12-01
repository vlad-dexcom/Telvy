package tv.telvy.core.ui

import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorNode
import androidx.compose.ui.graphics.vector.VectorPath
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.common.UnavailableReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StateIconTest {
    /** cards-and-rows-restyle AC-21: Network → WifiOff, AuthRequired → Login, every other AppError → Error. */
    @Test
    fun ac21StateIconOfEveryAppErrorSubtype() {
        val expected = buildList {
            add(AppError.Network("n") to TelvyIcon.WifiOff)
            AuthRequiredReason.entries.forEach { add(AppError.AuthRequired(it, "a") to TelvyIcon.Login) }
            add(AppError.Http(500, "h") to TelvyIcon.Error)
            add(AppError.Security("s") to TelvyIcon.Error)
            add(AppError.Storage("s") to TelvyIcon.Error)
            add(AppError.Unknown("u") to TelvyIcon.Error)
            add(AppError.Parsing("p") to TelvyIcon.Error)
            UnavailableReason.entries.forEach { add(AppError.Unavailable(it, "u") to TelvyIcon.Error) }
        }
        expected.forEach { (error, icon) -> assertEquals(icon, error.stateIcon, error.toString()) }
    }

    /** cards-and-rows-restyle AC-23: every TelvyIcon (incl. the six new ones) builds a vector with path data. */
    @Test
    fun ac23EveryIconHasPathData() {
        TelvyIcon.entries.forEach { icon ->
            val paths = TelvyIcons.vector(icon).root.paths()
            assertTrue(paths.isNotEmpty() && paths.all { it.isNotEmpty() }, "$icon has no path data")
        }
    }

    private fun VectorNode.paths(): List<List<PathNode>> = when (this) {
        is VectorPath -> listOf(pathData)
        is VectorGroup -> flatMap { it.paths() }
    }
}
