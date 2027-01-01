package com.example.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import com.example.data.model.CycleStatus
import com.example.data.model.MealEntry
import com.example.data.model.MessCycle
import com.example.data.model.MessGroup
import com.example.data.model.MessMember
import com.example.data.model.MessTransaction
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

  @Test
  fun mealsScreen_oneJumpToPastAndFutureYearMonthDate_refreshesMealsExpensesAndSavesPickedDate() {
    val pastDay = LocalDate.of(2025, 3, 15).toEpochDay()
    val futureEmptyDay = LocalDate.of(2027, 8, 22).toEpochDay()
    val otherDay = LocalDate.of(2027, 8, 21).toEpochDay()
    var selectedDay by mutableLongStateOf(nov30)
    var savedMealDate: Long? = null
    var savedLunch = 0.0

    val group = MessGroup(id = "g1", name = "Mess", ownerUid = "u1", memberUids = listOf("u1"), currencySymbol = "₹")
    val meals =
      listOf(
        MealEntry(id = "e_nov30", groupId = "g1", cycleId = "cycle_nov", memberId = "m1", dateEpochDay = nov30, lunch = 2.0, dinner = 2.0),
        MealEntry(id = "e_past", groupId = "g1", cycleId = "cycle_nov", memberId = "m1", dateEpochDay = pastDay, lunch = 3.0, dinner = 1.0, guestMeals = 1.0),
        MealEntry(id = "e_other", groupId = "g1", cycleId = "cycle_nov", memberId = "m1", dateEpochDay = otherDay, lunch = 4.0, dinner = 4.0),
      )
    val txs =
      listOf(
        MessTransaction(id = "tx_nov30", groupId = "g1", cycleId = "cycle_nov", type = TransactionType.BAZAAR.name, title = "Nov Milk", amount = 90.0, dateEpochDay = nov30),
        MessTransaction(id = "tx_past", groupId = "g1", cycleId = "cycle_nov", type = TransactionType.BAZAAR.name, title = "Past Rice", amount = 450.0, dateEpochDay = pastDay),
        MessTransaction(id = "tx_other", groupId = "g1", cycleId = "cycle_nov", type = TransactionType.BAZAAR.name, title = "Aug 21 Oil", amount = 220.0, dateEpochDay = otherDay),
      )
    val data =
      MessDashboardData(
        currentUserId = "u1",
        userProfile = null,
        allGroups = listOf(group),
        activeGroup = group,
        cycles = listOf(novCycle),
        activeCycle = novCycle,
        members = sampleMembers,
        cycleMeals = meals,
        cycleTransactions = txs,
        allGroupMeals = meals,
        allGroupTransactions = txs,
        summary = MessCalculator.computeCycleSummary(sampleMembers, meals, txs),
        currentMemberStanding = null,
      )

    composeRule.setContent {
      MessExpenseTheme {
        MealsScreen(
          data = data,
          selectedDateEpochDay = selectedDay,
          onSelectDate = { selectedDay = it },
          onUpdateMeal = { _, dateEpochDay, lunch, _, _ ->
            savedMealDate = dateEpochDay
            savedLunch = lunch
          },
          onCopyYesterday = {},
          onMarkStandardDay = {},
        )
      }
    }

    // 1. One-jump from Nov 30, 2026 directly to past date 2025-03-15 via Year -> Month -> Day
    composeRule.onNodeWithTag("meals_header_year").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("meals_picker_year_grid").performScrollToNode(hasTestTag("meals_picker_year_2025"))
    composeRule.onNodeWithTag("meals_picker_year_2025").performClick()
    composeRule.onNodeWithTag("meals_picker_month_3").performClick()
    composeRule.onNodeWithTag("meals_picker_day_2025-03-15").performClick()
    composeRule.onNodeWithTag("meals_confirm_date_button").performClick()
    composeRule.waitForIdle()

    assertEquals(pastDay, selectedDay)
    composeRule.onNodeWithTag("meals_selected_date_label", useUnmergedTree = true).assertTextContains("Sat, Mar 15, 2025")
    composeRule.onNodeWithTag("meals_day_total_label", useUnmergedTree = true).assertTextContains("5 meals", substring = true)
    composeRule.onNodeWithTag("meals_list").performScrollToNode(hasTestTag("meals_day_expenses_section"))
    composeRule.onNodeWithText("Past Rice").fetchSemanticsNode()
    composeRule.onNodeWithTag("meals_day_expenses_total").assertTextContains("1 entries · ₹450")
    assertTrue(composeRule.onAllNodes(hasText("Nov Milk")).fetchSemanticsNodes().isEmpty())

    // 2. One-jump directly to future empty date 2027-08-22 -> header updates, meals = 0, expenses = 0/empty
    composeRule.onNodeWithTag("meals_list").performScrollToIndex(0)
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("meals_header_year").performClick()
    composeRule.onNodeWithTag("meals_picker_year_grid").performScrollToNode(hasTestTag("meals_picker_year_2027"))
    composeRule.onNodeWithTag("meals_picker_year_2027").performClick()
    composeRule.onNodeWithTag("meals_picker_month_8").performClick()
    composeRule.onNodeWithTag("meals_picker_day_2027-08-22").performClick()
    composeRule.onNodeWithTag("meals_confirm_date_button").performClick()
    composeRule.waitForIdle()

    assertEquals(futureEmptyDay, selectedDay)
    composeRule.onNodeWithTag("meals_selected_date_label", useUnmergedTree = true).assertTextContains("Sun, Aug 22, 2027")
    composeRule.onNodeWithTag("meals_day_total_label", useUnmergedTree = true).assertTextContains("0 meals", substring = true)
    composeRule.onNodeWithTag("meals_list").performScrollToNode(hasTestTag("meals_day_expenses_section"))
    composeRule.onNodeWithTag("meals_day_expenses_total").assertTextContains("0 entries · ₹0")
    composeRule.onNodeWithTag("meals_day_expenses_empty").fetchSemanticsNode()
    assertTrue(composeRule.onAllNodes(hasText("Past Rice")).fetchSemanticsNodes().isEmpty())
    assertTrue(composeRule.onAllNodes(hasText("Aug 21 Oil")).fetchSemanticsNodes().isEmpty())

    // 3. Adding a meal saves with exact picked future date 2027-08-22
    composeRule.onNodeWithTag("meals_list").performScrollToIndex(1)
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("meal_l_m1_inc").performClick()
    assertEquals(futureEmptyDay, savedMealDate)
    assertEquals(1.0, savedLunch, 0.001)
  }

  @Test
  fun expensesScreen_threePartJumpFilter_usesSameUnifiedPicker() {
    val dec15 = LocalDate.of(2026, 12, 15).toEpochDay()
    val group = MessGroup(id = "g1", name = "Mess", ownerUid = "u1", memberUids = listOf("u1"), currencySymbol = "₹")
    val txs =
      listOf(
        MessTransaction(id = "tx_1", groupId = "g1", cycleId = "cycle_nov", type = TransactionType.BAZAAR.name, title = "Dec 8 Fish", amount = 200.0, dateEpochDay = dec8),
        MessTransaction(id = "tx_2", groupId = "g1", cycleId = "cycle_nov", type = TransactionType.BAZAAR.name, title = "Dec 15 Rice", amount = 300.0, dateEpochDay = dec15),
      )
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
        cycleTransactions = txs,
        allGroupMeals = emptyList(),
        allGroupTransactions = txs,
        summary = MessCalculator.computeCycleSummary(sampleMembers, emptyList(), txs),
        currentMemberStanding = null,
      )

    composeRule.setContent {
      MessExpenseTheme {
        ExpensesScreen(
          data = data,
          selectedFilter = com.example.ui.TxFilter.ALL,
          showExpenseBanner = false,
          onSelectFilter = {},
          onDismissExpenseBanner = {},
          onOpenBulkBazaar = {},
          onDeleteTransaction = {},
        )
      }
    }

    composeRule.onNodeWithTag("expenses_pick_date_filter_button").performClick()
    composeRule.onNodeWithTag("expenses_filter_picker_year").performClick()
    composeRule.onNodeWithTag("expenses_filter_picker_year_grid").performScrollToNode(hasTestTag("expenses_filter_picker_year_2026"))
    composeRule.onNodeWithTag("expenses_filter_picker_year_2026").performClick()
    composeRule.onNodeWithTag("expenses_filter_picker_month_12").performClick()
    composeRule.onNodeWithTag("expenses_filter_picker_day_2026-12-15").performClick()
    composeRule.onNodeWithTag("expenses_filter_confirm_date_button").performClick()
    composeRule.waitForIdle()

    composeRule.onNodeWithText("Dec 15 Rice").fetchSemanticsNode()
    assertTrue(composeRule.onAllNodes(hasText("Dec 8 Fish")).fetchSemanticsNodes().isEmpty())
    composeRule.onNodeWithTag("expenses_filtered_total").assertTextContains("₹300")
  }
}
