package com.example.ui.theme

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddHome
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiquidGlassTogglesTest {
  @get:Rule val composeRule = createComposeRule()

  @Test
  fun liquidGlassToggles_switchChipAndSegmented_toggleStateCleanly() {
    var switchState by mutableStateOf(false)
    var chipSelected by mutableStateOf(false)
    var segmentIndex by mutableIntStateOf(0)

    composeRule.setContent {
      MessExpenseTheme {
        LiquidGlassBackdrop {
          LiquidGlassCard {
            LiquidGlassSwitch(
              checked = switchState,
              onCheckedChange = { switchState = it },
              modifier = Modifier.testTag("test_glass_switch"),
            )
            LiquidGlassToggleChip(
              selected = chipSelected,
              onClick = { chipSelected = !chipSelected },
              label = { Text("Meal Updates") },
              modifier = Modifier.testTag("test_glass_chip"),
            )
            LiquidGlassSegmentedToggle(
              options =
                listOf(
                  LiquidSegmentedOption("Create Mess", Icons.Filled.AddHome, "test_seg_0"),
                  LiquidSegmentedOption("Join via Code", Icons.Filled.GroupAdd, "test_seg_1"),
                ),
              selectedIndex = segmentIndex,
              onSelect = { segmentIndex = it },
            )
            LiquidGlassBottomNavBar(
              items =
                listOf(
                  LiquidNavItem("Overview", Icons.Filled.Dashboard, segmentIndex == 0, "test_nav_0") {
                    segmentIndex = 0
                  },
                  LiquidNavItem("Meals", Icons.Filled.Restaurant, segmentIndex == 1, "test_nav_1") {
                    segmentIndex = 1
                  },
                ),
            )
          }
        }
      }
    }

    composeRule.onNodeWithTag("test_glass_switch").assertIsOff().performClick()
    composeRule.onNodeWithTag("test_glass_switch").assertIsOn()

    composeRule.onNodeWithTag("test_glass_chip").performClick()
    composeRule.onNodeWithTag("test_glass_chip").assertIsSelected()

    composeRule.onNodeWithTag("test_seg_0").assertIsSelected()
    composeRule.onNodeWithTag("test_seg_1").performClick()
    assertEquals(1, segmentIndex)
    composeRule.onNodeWithTag("test_nav_1").assertIsSelected()
    composeRule.onNodeWithTag("test_nav_0").performClick()
    assertEquals(0, segmentIndex)
  }
}
