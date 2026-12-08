package com.example.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import com.example.data.model.CycleStatus
import com.example.data.model.MessCycle
import com.example.data.model.MessGroup
import com.example.data.model.MessMember
import com.example.data.model.TransactionType
import com.example.domain.MessCalculator
import com.example.ui.MessDashboardData
import com.example.ui.theme.MessExpenseTheme
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CycleDatePickerTest {
  @get:Rule val composeRule = createComposeRule()

  private val novCycle =
    MessCycle(
      id = "cycle_nov",
      groupId = "g1",
      label = "Nov 2026",
      startDateEpochDay = LocalDate.of(2026, 11, 1).toEpochDay(),
      endDateEpochDay = LocalDate.of(2026, 11, 30).toEpochDay(),
      status = CycleStatus.ACTIVE.name,
    )

  private val dec8 = LocalDate.of(2026, 12, 8).toEpochDay()
  private val dec15 = LocalDate.of(2026, 12, 15).toEpochDay()
  private val dec20 = LocalDate.of(2026, 12, 20).toEpochDay()
  private val nov30 = LocalDate.of(2026, 11, 30).toEpochDay()
  private val dec1 = LocalDate.of(2026, 12, 1).toEpochDay()

  private val sampleMembers = listOf(MessMember(id = "m1", groupId = "g1", name = "Alice", linkedUid = "u1"))

  @Test
  fun addTransactionSheet_withNovCycleAndDec8Today_defaultsToTodayAndSavesPickedDecDate() {
    var savedEpochDay: Long? = null
    var savedTitle: String? = null

    composeRule.setContent {
      MessExpenseTheme {
        AddTransactionSheet(
          initialType = TransactionType.BAZAAR,
          members = sampleMembers,
          activeCycle = novCycle,
          currencySymbol = "৳",
          onDismiss = {},
          onSwitchToBulkBazaar = {},
          onSubmit = { _, title, _, _, _, dateEpochDay ->
            savedTitle = title
            savedEpochDay = dateEpochDay
          },
          todayEpochDay = dec8,
        )
      }
    }

    composeRule.onNodeWithTag("tx_date_today").performScrollTo().assertIsSelected()
    composeRule.onNodeWithTag("tx_date_yesterday").performScrollTo().fetchSemanticsNode()
    composeRule.onNodeWithText("Tue, Dec 8, 2026").performScrollTo().fetchSemanticsNode()

    // Open calendar and select Dec 15 (past Nov 30 cycle end)
    composeRule.onNodeWithTag("tx_pick_date_button").performScrollTo().performClick()
    composeRule.waitForIdle()
    composeRule
      .onAllNodes(hasContentDescription("December 15, 2026", substring = true) or hasText("December 15, 2026", substring = true))[0]
      .performClick()
    composeRule.waitForIdle()

    // DatePicker header updates on tap before confirming
    assertTrue(
      composeRule
        .onAllNodes(hasText("Dec 15, 2026", substring = true) or hasContentDescription("Dec 15, 2026", substring = true))
        .fetchSemanticsNodes()
        .isNotEmpty()
    )

    composeRule.onNodeWithTag("tx_confirm_date_button").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithText("Tue, Dec 15, 2026").performScrollTo().fetchSemanticsNode()

    composeRule.onNodeWithTag("tx_title_input").performScrollTo().performTextReplacement("Dec Fish")
    composeRule.onNodeWithTag("tx_amount_input").performScrollTo().performTextReplacement("250")
    composeRule.onNodeWithTag("tx_submit_button").performScrollTo().performClick()

    assertEquals("Dec Fish", savedTitle)
    assertEquals(dec15, savedEpochDay)
  }

  @Test
  fun bulkBazaarDialog_withNovCycleAndDec8Today_defaultsToTodayAndSavesPickedDecDate() {
    var savedEpochDay: Long? = null

    composeRule.setContent {
      MessExpenseTheme {
        BulkBazaarDialog(
          members = sampleMembers,
          activeCycle = novCycle,
          currencySymbol = "৳",
          onDismiss = {},
          onSubmitBulk = { _, _, _, dateEpochDay -> savedEpochDay = dateEpochDay },
          todayEpochDay = dec8,
        )
      }
    }

    composeRule.onNodeWithTag("bulk_date_today").assertIsSelected()
    composeRule.onNodeWithText("Tue, Dec 8, 2026").fetchSemanticsNode()

    composeRule.onNodeWithTag("bulk_date_yesterday").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithText("Mon, Dec 7, 2026").fetchSemanticsNode()

    composeRule.onNodeWithTag("bulk_pick_date_button").performClick()
    composeRule.waitForIdle()
    composeRule
      .onAllNodes(hasContentDescription("December 20, 2026", substring = true) or hasText("December 20, 2026", substring = true))[0]
      .performClick()
    composeRule.waitForIdle()

    assertTrue(
      composeRule
        .onAllNodes(hasText("Dec 20, 2026", substring = true) or hasContentDescription("Dec 20, 2026", substring = true))
        .fetchSemanticsNodes()
        .isNotEmpty()
    )

    composeRule.onNodeWithTag("bulk_confirm_date_button").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithText("Sun, Dec 20, 2026").fetchSemanticsNode()

    composeRule.onNodeWithTag("bulk_bazaar_list").performScrollToIndex(3)
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("bulk_item_title_1").performTextReplacement("Rice")
    composeRule.onNodeWithTag("bulk_item_amount_1").performTextReplacement("120")
    composeRule.onNodeWithTag("bulk_bazaar_submit_button").performClick()

    assertEquals(dec20, savedEpochDay)
  }

  @Test
  fun mealsScreen_fromNov30_advancesToDecemberAndUpdatesHeaderAndSaveDate() {
    var selectedDay by mutableLongStateOf(nov30)
    var updatedDate: Long? = null

    val group = MessGroup(id = "g1", name = "Mess", ownerUid = "u1", memberUids = listOf("u1"))
    val data =
      MessDashboardData(
        currentUserId = "u1",
        userProfile = null,
        allGroups = listOf(group),
        activeGroup = group,
        cycles = listOf(novCycle),
        activeCycle = novCycle,
        members = sampleMembers,
        cycleMeals = emptyList(),
        cycleTransactions = emptyList(),
        allGroupMeals = emptyList(),
        allGroupTransactions = emptyList(),
        summary = MessCalculator.computeCycleSummary(sampleMembers, emptyList(), emptyList()),
        currentMemberStanding = null,
      )

    composeRule.setContent {
      MessExpenseTheme {
        MealsScreen(
          data = data,
          selectedDateEpochDay = selectedDay,
          onSelectDate = { selectedDay = it },
          onUpdateMeal = { _, dateEpochDay, _, _, _ -> updatedDate = dateEpochDay },
          onCopyYesterday = {},
          onMarkStandardDay = {},
        )
      }
    }

    composeRule.onNodeWithText("Mon, Nov 30, 2026").fetchSemanticsNode()
    composeRule.onNodeWithTag("meals_next_day").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithText("Tue, Dec 1, 2026").fetchSemanticsNode()

    composeRule.onNodeWithTag("meals_list").performScrollToIndex(1)
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("meal_l_m1_inc").performClick()
    assertEquals(dec1, updatedDate)
  }
}
