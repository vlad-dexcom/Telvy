package tv.telvy.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.NavigationLayout
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.LibraryRoute
import tv.telvy.core.navigation.SearchRoute
import tv.telvy.core.navigation.SettingsRoute
import tv.telvy.core.navigation.TopLevelDestination
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class TelvyAppStateUiTest : TelvyAppUiTest() {
    /** AC-3 / AC-5: a layout switch across 600dp (phone rotation) keeps the destination's saved state. */
    @Test
    fun ac3StateSurvivesLayoutSwitch() = runComposeUiTest {
        start()
        var width by mutableStateOf(400.dp)
        setContent {
            nav = rememberNavController()
            Box(Modifier.requiredSize(width, 700.dp)) {
                TelvyAppContent(Modifier, DeviceType.Phone, nav) {
                    composable<HomeRoute> { Counter() }
                    composable<SearchRoute> { Counter() }
                    composable<LibraryRoute> { Counter() }
                    composable<SettingsRoute> { Counter() }
                }
            }
        }
        onNodeWithTag(navigationTestTag(NavigationLayout.BottomBar)).assertExists()
        repeat(3) { onNodeWithTag("increment").performClick() }
        onNodeWithTag("count").assertTextEquals("3")

        width = 700.dp
        waitForIdle()
        onNodeWithTag(navigationTestTag(NavigationLayout.NavigationRail)).assertExists()
        onNodeWithTag("count").assertTextEquals("3")

        width = 400.dp
        waitForIdle()
        onNodeWithTag(navigationTestTag(NavigationLayout.BottomBar)).assertExists()
        onNodeWithTag("count").assertTextEquals("3")
        assertEquals(TopLevelDestination.Home, currentDestination())
    }
}

@Composable
private fun Counter() {
    var count by rememberSaveable { mutableIntStateOf(0) }
    Column {
        BasicText(count.toString(), Modifier.testTag("count"))
        BasicText("+", Modifier.testTag("increment").clickable { count++ })
    }
}
