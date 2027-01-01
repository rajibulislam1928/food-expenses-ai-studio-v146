package com.example.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.example.data.model.CycleMode
import com.example.data.model.CycleStatus
import com.example.data.model.MemberRole
import com.example.data.model.MessCycle
import com.example.data.model.MessGroup
import com.example.data.model.MessMember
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
class MemberMergeUiTest {
  @get:Rule val composeRule = createComposeRule()

  private val today = LocalDate.of(2026, 12, 10).toEpochDay()
  private val group = MessGroup(id = "g1", name = "Flat 4B", ownerUid = "u1", memberUids = listOf("u1", "u2"), currencySymbol = "৳")
  private val cycle =
    MessCycle(
      id = "c1",
      groupId = "g1",
      label = "Dec 2026",
      cycleType = CycleMode.MONTHLY.name,
      startDateEpochDay = today - 5,
      endDateEpochDay = today + 20,
      status = CycleStatus.ACTIVE.name,
    )

  @Test
  fun ledgerScreen_detectsDuplicateProfiles_opensConfirmDialog_andTriggersMerge() {
    val manager = MessMember(id = "m1", groupId = "g1", name = "Alice", linkedUid = "u1", role = MemberRole.MANAGER.name, isActive = true)
    val bobCanonical = MessMember(id = "m2", groupId = "g1", name = "Bobby Verified", linkedUid = "u2", role = MemberRole.MEMBER.name, isActive = true)
    val bobDuplicate = MessMember(id = "m3", groupId = "g1", name = "Bob Legacy", linkedUid = "u2", role = MemberRole.MEMBER.name, isActive = true)

    val members = listOf(manager, bobCanonical, bobDuplicate)
    val summary = MessCalculator.computeCycleSummary(members, emptyList(), emptyList())
    val data =
      MessDashboardData(
        currentUserId = "u1",
        userProfile = null,
        allGroups = listOf(group),
        activeGroup = group,
        cycles = listOf(cycle),
        activeCycle = cycle,
        members = members,
        cycleMeals = emptyList(),
        cycleTransactions = emptyList(),
        allGroupMeals = emptyList(),
        allGroupTransactions = emptyList(),
        summary = summary,
        currentMemberStanding = summary.standings.first(),
      )

    var mergedPair: Pair<String, String>? = null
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
          todayEpochDay = today,
          onMergeDuplicateMember = { canonical, dup -> mergedPair = canonical.id to dup.id },
        )
      }
    }

    composeRule
      .onNodeWithTag("ledger_list")
      .performScrollToNode(hasAnyDescendant(hasTestTag("merge_duplicate_m3")))
    composeRule.onNodeWithTag("merge_duplicate_m3").performClick()
    composeRule.onNodeWithTag("merge_member_confirm_dialog").assertIsDisplayed()
    composeRule.onNodeWithTag("confirm_merge_member_button").performClick()

    assertEquals("m2" to "m3", mergedPair)
  }

  @Test
  fun sendReminderDialog_updatesDisplayedAndDraftedNameWhenLiveMemberRenames() {
    val initialBob = MessMember(id = "m2", groupId = "g1", name = "Bob Initial", linkedUid = "u2", isActive = true)
    val updatedBob = initialBob.copy(name = "Bobby Live Update")
    val standingInitial =
      com.example.domain.MemberStanding(
        member = initialBob,
        totalMeals = 5.0,
        mealCost = 500.0,
        fixedShare = 0.0,
        totalPayable = 500.0,
        totalDeposited = 200.0,
        outOfPocketPaid = 0.0,
        settlementDuePaid = 0.0,
        settlementRefundReceived = 0.0,
        netBalance = -300.0,
      )
    var liveStanding by mutableStateOf(standingInitial)

    composeRule.setContent {
      MessExpenseTheme {
        SendReminderDialog(
          standing = liveStanding,
          group = group,
          cycle = cycle,
          settlementTransfers = emptyList(),
          onCopied = {},
          onDismiss = {},
        )
      }
    }

    assertTrue(composeRule.onAllNodesWithText("Bob Initial · Due ৳300").fetchSemanticsNodes().isNotEmpty())

    liveStanding = standingInitial.copy(member = updatedBob)
    composeRule.waitForIdle()

    assertTrue(composeRule.onAllNodesWithText("Bobby Live Update · Due ৳300").fetchSemanticsNodes().isNotEmpty())
  }
}
