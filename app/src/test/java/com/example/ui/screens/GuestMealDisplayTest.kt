package com.example.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GuestMealDisplayTest {
  @get:Rule val composeRule = createComposeRule()

  private val dec8 = LocalDate.of(2026, 12, 8).toEpochDay()
  private val decCycle =
    MessCycle(
      id = "cycle_dec",
      groupId = "g1",
      label = "Dec 2026",
      startDateEpochDay = LocalDate.of(2026, 12, 1).toEpochDay(),
      endDateEpochDay = LocalDate.of(2026, 12, 31).toEpochDay(),
      status = CycleStatus.ACTIVE.name,
    )
  private val group =
    MessGroup(
      id = "g1",
      name = "Test Mess",
      ownerUid = "u1",
      memberUids = listOf("u1"),
      currencySymbol = "₹",
    )
  private val memberA = MessMember(id = "m1", groupId = "g1", name = "Member A", linkedUid = "u1", isActive = true)
  private val memberB = MessMember(id = "m2", groupId = "g1", name = "Member B", linkedUid = "u2", isActive = true)

  private fun buildData(
    members: List<MessMember>,
    meals: List<MealEntry>,
    bazaarAmount: Double = 900.0,
  ): MessDashboardData {
    val txs =
      listOf(
        MessTransaction(
          id = "tx_bazaar",
          groupId = "g1",
          cycleId = "cycle_dec",
          type = TransactionType.BAZAAR.name,
          title = "Bazaar",
          amount = bazaarAmount,
          paidByMemberId = MessTransaction.POOL_PAYER_ID,
          dateEpochDay = dec8,
        )
      )
    val summary = MessCalculator.computeCycleSummary(members, meals, txs)
    return MessDashboardData(
      currentUserId = "u1",
      userProfile = null,
      allGroups = listOf(group),
      activeGroup = group,
      cycles = listOf(decCycle),
      activeCycle = decCycle,
      members = members,
      cycleMeals = meals,
      cycleTransactions = txs,
      allGroupMeals = meals,
      allGroupTransactions = txs,
      summary = summary,
      currentMemberStanding = summary.standings.firstOrNull { it.member.id == "m1" },
    )
  }

  @Test
  fun mealsScreen_addTwoGuestMealsAsMemberA_showsCountAttributionAndIncreasesRateAdjustedCost() {
    val members = listOf(memberA, memberB)
    var entries by mutableStateOf(
      listOf(
        MealEntry(id = "e1", memberId = "m1", dateEpochDay = dec8, lunch = 4.0, dinner = 4.0, guestMeals = 0.0, updatedByUid = "u1"),
        MealEntry(id = "e2", memberId = "m2", dateEpochDay = dec8, lunch = 5.0, dinner = 5.0, guestMeals = 0.0, updatedByUid = "u2"),
      )
    )

    composeRule.setContent {
      MessExpenseTheme {
        val data = buildData(members = members, meals = entries, bazaarAmount = 900.0)
        MealsScreen(
          data = data,
          selectedDateEpochDay = dec8,
          onSelectDate = {},
          onUpdateMeal = { memberId, dateEpochDay, lunch, dinner, guestMeals ->
            entries =
              entries.map { existing ->
                if (existing.memberId == memberId && existing.dateEpochDay == dateEpochDay) {
                  existing.copy(lunch = lunch, dinner = dinner, guestMeals = guestMeals)
                } else {
                  existing
                }
              }
          },
          onCopyYesterday = {},
          onMarkStandardDay = {},
        )
      }
    }

    composeRule.onNodeWithTag("meals_list").performScrollToNode(hasTestTag("meals_member_row_m1"))
    composeRule.onNodeWithTag("meals_member_m1_own_meals").performScrollTo().assertTextEquals("8")
    composeRule.onNodeWithTag("meals_member_m1_guest_meals").assertTextEquals("0")
    composeRule.onNodeWithTag("meals_member_m1_total_meals").assertTextEquals("8")
    composeRule.onNodeWithTag("meals_member_m1_total_cost").assertTextEquals("₹400")

    // Add 2 guest meals as Member A (900 / 20 = ₹45/meal -> A total 10 meals, A cost increases from ₹400 to ₹450)
    composeRule.onNodeWithTag("meal_g_m1_inc").performScrollTo().performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("meal_g_m1_inc").performClick()
    composeRule.waitForIdle()

    assertEquals(2.0, entries.first { it.memberId == "m1" }.guestMeals, 0.001)
    composeRule.onNodeWithTag("meals_member_m1_own_meals").performScrollTo().assertTextEquals("8")
    composeRule.onNodeWithTag("meals_member_m1_guest_meals").assertTextEquals("2")
    composeRule.onNodeWithTag("meals_member_m1_total_meals").assertTextEquals("10")
    composeRule.onNodeWithTag("meals_member_m1_total_cost").assertTextEquals("₹450")

    composeRule.onNodeWithTag("meals_list").performScrollToNode(hasTestTag("meals_guest_entries_section"))
    composeRule.onNodeWithText("Dec 8, 2026 · 2 guest meals").fetchSemanticsNode()
    composeRule.onNodeWithText("Guest derived from: Member A").fetchSemanticsNode()
    composeRule.onNodeWithText("Taken from Member A · 2 × ₹45/meal").fetchSemanticsNode()
    composeRule.onNodeWithText("₹90").fetchSemanticsNode()
  }

  @Test
  fun overviewAndLedgerScreens_showSeparatedMemberSummaryAndUnknownOldGuestRecords() {
    val members = listOf(memberA)
    val meals =
      listOf(
        MealEntry(id = "e1", memberId = "m1", dateEpochDay = dec8, lunch = 2.0, dinner = 2.0, guestMeals = 2.0, updatedByUid = "u1"),
        MealEntry(id = "legacy_orphan", memberId = "", dateEpochDay = dec8, guestMeals = 2.0),
      )
    val data = buildData(members = members, meals = meals, bazaarAmount = 400.0)
    // Total = 4 + 2 + 2 = 8 meals; rate = ₹50/meal; Member A = 6 meals -> ₹300 cost; Guest cost per entry = ₹100

    composeRule.setContent {
      MessExpenseTheme {
        OverviewScreen(
          data = data,
          isWideLayout = false,
          onNavigateTab = {},
          onQuickAddBazaar = {},
          onQuickBulkBazaar = {},
          onQuickAddDeposit = {},
          onShareInvite = {},
          onDownloadReport = {},
          onSendReminder = {},
        )
      }
    }

    composeRule.onNodeWithTag("overview_list").performScrollToNode(hasTestTag("overview_member_row_m1"))
    composeRule.onNodeWithTag("overview_member_m1_own_meals", useUnmergedTree = true).performScrollTo().assertTextEquals("4")
    composeRule.onNodeWithTag("overview_member_m1_guest_meals", useUnmergedTree = true).assertTextEquals("2")
    composeRule.onNodeWithTag("overview_member_m1_total_meals", useUnmergedTree = true).assertTextEquals("6")
    composeRule.onNodeWithTag("overview_member_m1_total_cost", useUnmergedTree = true).assertTextEquals("₹300")

    composeRule.onNodeWithTag("overview_list").performScrollToNode(hasTestTag("overview_guest_entries_section"))
    composeRule.onNodeWithText("Guest derived from: Member A").fetchSemanticsNode()
    composeRule.onNodeWithText("Added by: Unknown member").fetchSemanticsNode()
  }

  @Test
  fun ledgerScreen_showsSeparatedMemberSummaryGuestEntriesAndUnknownOldRecord() {
    val members = listOf(memberA)
    val meals =
      listOf(
        MealEntry(id = "e1", memberId = "m1", dateEpochDay = dec8, lunch = 2.0, dinner = 2.0, guestMeals = 2.0, updatedByUid = "u1"),
        MealEntry(id = "legacy_orphan", memberId = "missing_member", dateEpochDay = dec8, guestMeals = 2.0),
      )
    val data = buildData(members = members, meals = meals, bazaarAmount = 400.0)

    composeRule.setContent {
      MessExpenseTheme {
        LedgerScreen(
          data = data,
          isManager = true,
          onUnlockCycle = {},
          onResetGroupData = {},
          onSettleMember = {},
          onAddMember = {},
          onToggleMemberActive = { _, _ -> },
          onToggleMemberEditPermission = { _, _ -> },
          onRemoveMember = {},
          onPermanentlyDeleteMember = {},
          onSwitchCycle = {},
          onStartNewCycle = { _, _, _, _, _ -> },
          onExportXlsx = {},
          onImportXlsx = {},
          onSendReminder = {},
          onCopiedCode = {},
        )
      }
    }

    composeRule.onNodeWithTag("ledger_list").performScrollToNode(hasTestTag("ledger_member_row_m1"))
    composeRule.onNodeWithTag("ledger_member_m1_own_meals").performScrollTo().assertTextEquals("4")
    composeRule.onNodeWithTag("ledger_member_m1_guest_meals").assertTextEquals("2")
    composeRule.onNodeWithTag("ledger_member_m1_total_meals").assertTextEquals("6")
    composeRule.onNodeWithTag("ledger_member_m1_total_cost").assertTextEquals("₹300")

    composeRule.onNodeWithTag("ledger_list").performScrollToNode(hasTestTag("ledger_guest_entries_section"))
    composeRule.onNodeWithText("Guest derived from: Member A").fetchSemanticsNode()
    composeRule.onNodeWithText("Added by: Unknown member").fetchSemanticsNode()
  }
}
