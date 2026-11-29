package tv.telvy.core.designsystem

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.AdaptiveInfo
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.NavigationLayout
import tv.telvy.core.designsystem.adaptive.WindowHeightSizeClass
import tv.telvy.core.designsystem.adaptive.WindowSizeClass
import tv.telvy.core.designsystem.adaptive.WindowWidthSizeClass
import kotlin.test.Test
import kotlin.test.assertEquals

class AdaptiveInfoTest {
    /** AC-1 */
    @Test
    fun ac1WidthBoundaries() {
        val expected = mapOf(
            599 to WindowWidthSizeClass.Compact,
            600 to WindowWidthSizeClass.Medium,
            839 to WindowWidthSizeClass.Medium,
            840 to WindowWidthSizeClass.Expanded,
        )
        expected.forEach { (width, sizeClass) ->
            assertEquals(sizeClass, WindowSizeClass.calculate(width.dp, 500.dp).width, "width $width")
        }
    }

    /** AC-1 */
    @Test
    fun ac1HeightBoundaries() {
        val expected = mapOf(
            479 to WindowHeightSizeClass.Compact,
            480 to WindowHeightSizeClass.Medium,
            899 to WindowHeightSizeClass.Medium,
            900 to WindowHeightSizeClass.Expanded,
        )
        expected.forEach { (height, sizeClass) ->
            assertEquals(sizeClass, WindowSizeClass.calculate(700.dp, height.dp).height, "height $height")
        }
    }

    /** AC-2: the navigation table of spec §3.1 for every device × width class. */
    @Test
    fun ac2NavigationLayoutTable() {
        val widths = listOf(400, 700, 1000) // Compact, Medium, Expanded
        val table = mapOf(
            DeviceType.Tv to listOf(NavigationLayout.SideMenu, NavigationLayout.SideMenu, NavigationLayout.SideMenu),
            DeviceType.Phone to listOf(
                NavigationLayout.BottomBar,
                NavigationLayout.NavigationRail,
                NavigationLayout.NavigationRail,
            ),
            DeviceType.Desktop to listOf(
                NavigationLayout.NavigationRail,
                NavigationLayout.NavigationRail,
                NavigationLayout.SideMenu,
            ),
        )
        table.forEach { (device, layouts) ->
            widths.zip(layouts).forEach { (width, layout) ->
                assertEquals(layout, AdaptiveInfo.of(device, width.dp, 800.dp).navigationLayout, "$device $width")
            }
        }
    }

    /** AC-3 */
    @Test
    fun ac3TvHasOverscanPaddingOthersNone() {
        assertPadding(AdaptiveInfo.of(DeviceType.Tv, 960.dp, 540.dp).contentPadding, 48, 27)
        assertPadding(AdaptiveInfo.of(DeviceType.Phone, 400.dp, 800.dp).contentPadding, 0, 0)
        assertPadding(AdaptiveInfo.of(DeviceType.Desktop, 1200.dp, 800.dp).contentPadding, 0, 0)
    }

    private fun assertPadding(padding: PaddingValues, horizontal: Int, vertical: Int) {
        assertEquals(horizontal.dp, padding.calculateLeftPadding(LayoutDirection.Ltr))
        assertEquals(horizontal.dp, padding.calculateRightPadding(LayoutDirection.Ltr))
        assertEquals(vertical.dp, padding.calculateTopPadding())
        assertEquals(vertical.dp, padding.calculateBottomPadding())
    }

    /** AC-4 */
    @Test
    fun ac4GridColumnsFloorWithMinimumOne() {
        DeviceType.entries.forEach { device ->
            val info = AdaptiveInfo.of(device, 1000.dp, 800.dp)
            val card = info.minCardWidth
            assertEquals(1, info.gridColumns(0.dp))
            assertEquals(1, info.gridColumns(card / 2))
            assertEquals(1, info.gridColumns(card))
            assertEquals(1, info.gridColumns(card * 2 - 1.dp))
            assertEquals(2, info.gridColumns(card * 2))
            assertEquals(5, info.gridColumns(card * 5.5f))
        }
    }
}
