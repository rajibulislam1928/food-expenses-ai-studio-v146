package com.example.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.example.data.model.CycleMode
import com.example.data.model.CycleStatus
import com.example.data.model.MessCycle
import com.example.data.model.MessGroup
import com.example.data.model.MessMember
import com.example.domain.CycleDatePolicy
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
class CycleManagementUiTest {
  @get:Rule val composeRule = createComposeRule()

  private val novStart = LocalDate.of(2026, 11, 1).toEpochDay()
  private val novEnd = LocalDate.of(2026, 11, 30).toEpochDay()
  private val dec5 = LocalDate.of(2026, 12, 5).toEpochDay()
  private val dec20 = LocalDate.of(2026, 12, 20).toEpochDay()
  private val jan1 = LocalDate.of(2027, 1, 1).toEpochDay()

  private val novCycle =
    MessCycle(
      id = "c_nov",
      groupId = "g1",
      label = "Nov 2026",
      cycleType = CycleMode.MONTHLY.name,
      startDateEpochDay = novStart,
      endDateEpochDay = novEnd,
      status = CycleStatus.ACTIVE.name,
    )
  private val group =
    MessGroup(
      id = "g1",
      name = "Emerald Hostel",
      ownerUid = "u1",
      memberUids = listOf("u1"),
      cycleMode = CycleMode.MONTHLY.name,
      activeCycleId = "c_nov",
    )
  private val members =
    listOf(MessMember(id = "m1", groupId = "g1", name = "Manager", linkedUid = "u1"))

  private fun buildData(cycles: List<MessCycle>, active: MessCycle): MessDashboardData =
    MessDashboardData(
      currentUserId = "u1",
      userProfile = null,
      allGroups = listOf(group.copy(activeCycleId = active.id)),
      activeGroup = group.copy(activeCycleId = active.id),
      cycles = cycles,
      activeCycle = active,
      members = members,
      cycleMeals = emptyList(),
      cycleTransactions = emptyList(),
      allGroupMeals = emptyList(),
      allGroupTransactions = emptyList(),
      summary = MessCalculator.computeCycleSummary(members, emptyList(), emptyList()),
      currentMemberStanding = null,
    )

  @Test
  fun startNewCycleDialog_supportsEditableStartEnd_blocksOverlap_clearsError_andPersistsExactDates() {
    var cyclesState by mutableStateOf(listOf(novCycle))
    var activeCycleState by mutableStateOf(novCycle)
    var showScreen by mutableStateOf(true)
    var saveAttempts = 0

    composeRule.setContent {
      MessExpenseTheme {
        if (showScreen) {
          LedgerScreen(
            data = buildData(cyclesState, activeCycleState),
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
            onStartNewCycle = { mode, startDay, endDay, closeCurrent, _ ->
              saveAttempts++
              val updatedExisting =
                if (closeCurrent) {
                  cyclesState.map {
                    if (it.id == activeCycleState.id) it.copy(status = CycleStatus.CLOSED.name) else it
                  }
                } else {
                  cyclesState
                }
              val created =
                MessCycle(
                  id = "c_custom",
                  groupId = "g1",
                  label = CycleDatePolicy.formatRange(startDay, endDay),
                  cycleType = mode.name,
                  startDateEpochDay = startDay,
                  endDateEpochDay = endDay,
                  status = CycleStatus.ACTIVE.name,
                )
              cyclesState = listOf(created) + updatedExisting
              activeCycleState = created
            },
            onExportXlsx = {},
            onImportXlsx = {},
            onSendReminder = {},
            onCopiedCode = {},
            todayEpochDay = jan1,
          )
        }
      }
    }

    // Open New Cycle dialog -> defaults Start = Dec 1, 2026 (Nov 30 + 1), End = Dec 31, 2026
    composeRule.onNodeWithTag("start_new_cycle_button").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("new_cycle_start_date_button").performScrollTo()
    composeRule.onNodeWithText("Tue, Dec 1, 2026").fetchSemanticsNode()
    composeRule.onNodeWithText("Thu, Dec 31, 2026").fetchSemanticsNode()

    // Select Start Date inside Nov cycle (Nov 25, 2026) -> End auto-shifts (Dec 25), overlap blocked on save!
    composeRule.onNodeWithTag("new_cycle_start_date_button").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("new_cycle_start_picker_month").performClick()
    composeRule.onNodeWithTag("new_cycle_start_picker_month_11").performClick()
    composeRule
      .onAllNodes(hasContentDescription("November 25, 2026", substring = true))[0]
      .performClick()
    composeRule.onNodeWithTag("new_cycle_start_confirm_date_button").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithText("Wed, Nov 25, 2026").fetchSemanticsNode()
    composeRule.onNodeWithText("Fri, Dec 25, 2026").fetchSemanticsNode()

    // Attempt save -> blocked by overlap, error banner displayed, zero saves called
    composeRule.onNodeWithTag("confirm_new_cycle_button").performClick()
    composeRule.waitForIdle()
    assertEquals(0, saveAttempts)
    composeRule.onNodeWithTag("new_cycle_error_banner").performScrollTo().assertIsDisplayed()

    // Pick valid Start Date Dec 5 -> error clears immediately & End auto-shifts to Jan 4, 2027 (31 days)
    composeRule.onNodeWithTag("new_cycle_start_date_button").performScrollTo().performClick()
    composeRule.onNodeWithTag("new_cycle_start_picker_month").performClick()
    composeRule.onNodeWithTag("new_cycle_start_picker_month_12").performClick()
    composeRule
      .onAllNodes(hasContentDescription("December 5, 2026", substring = true))[0]
      .performClick()
    composeRule.onNodeWithTag("new_cycle_start_confirm_date_button").performClick()
    composeRule.waitForIdle()

    assertTrue(composeRule.onAllNodesWithTag("new_cycle_error_banner").fetchSemanticsNodes().isEmpty())
    composeRule.onNodeWithText("Sat, Dec 5, 2026").fetchSemanticsNode()
    composeRule.onNodeWithText("Mon, Jan 4, 2027").fetchSemanticsNode()

    // Manually change End Date to Dec 20, 2026 -> custom range persisted & Start-End displayed
    composeRule.onNodeWithTag("new_cycle_end_date_button").performScrollTo().performClick()
    composeRule.onNodeWithTag("new_cycle_end_picker_year").performClick()
    composeRule.onNodeWithTag("new_cycle_end_picker_year_grid").performScrollToNode(hasTestTag("new_cycle_end_picker_year_2026"))
    composeRule.onNodeWithTag("new_cycle_end_picker_year_2026").performClick()
    composeRule.onNodeWithTag("new_cycle_end_picker_month_12").performClick()
    composeRule
      .onAllNodes(hasContentDescription("December 20, 2026", substring = true))[0]
      .performClick()
    composeRule.onNodeWithTag("new_cycle_end_confirm_date_button").performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithText("Sun, Dec 20, 2026").fetchSemanticsNode()

    composeRule.onNodeWithTag("confirm_new_cycle_button").performClick()
    composeRule.waitForIdle()
    assertEquals(1, saveAttempts)

    // Leave and reopen LedgerScreen -> confirm exact persisted Start & End and Start-End display, old cycle intact
    showScreen = false
    composeRule.waitForIdle()
    showScreen = true
    composeRule.waitForIdle()

    assertEquals(dec5, activeCycleState.startDateEpochDay)
    assertEquals(dec20, activeCycleState.endDateEpochDay)
    val persistedNov = cyclesState.first { it.id == "c_nov" }
    assertEquals(novStart, persistedNov.startDateEpochDay)
    assertEquals(novEnd, persistedNov.endDateEpochDay)
    composeRule.onNodeWithTag("active_cycle_date_range").fetchSemanticsNode()
    assertTrue(
      composeRule
        .onAllNodes(hasText("Dec 5 – Dec 20, 2026", substring = true))
        .fetchSemanticsNodes()
        .isNotEmpty(),
    )
  }
}
