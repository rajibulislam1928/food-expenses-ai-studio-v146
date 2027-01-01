package com.example.auth

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.example.data.MutableNetworkConnectivityProvider
import com.example.data.export.ImportedWorkbookData
import com.example.data.model.CycleMode
import com.example.data.model.MealEntry
import com.example.data.model.MemberRole
import com.example.data.model.MessActivityLog
import com.example.data.model.MessCycle
import com.example.data.model.MessGroup
import com.example.data.model.MessMember
import com.example.data.model.MessTransaction
import com.example.data.model.TransactionType
import com.example.data.model.UserProfile
import com.example.data.repository.MessRepositoryApi
import com.example.domain.BulkBazaarItem
import com.example.security.SecurityAuditLogger
import com.example.ui.MessViewModel
import com.example.ui.screens.AuthScreen
import com.example.ui.theme.MessExpenseTheme
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuthSecurityTest {
  @get:Rule val composeRule = createComposeRule()

  private lateinit var context: Context
  private val testDispatcher = UnconfinedTestDispatcher()

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    Dispatchers.setMain(testDispatcher)
    SecurityAuditLogger.clearEventsForTest()
  }

  @After
  fun tearDown() {
    runBlocking { LoginThrottlePreferences(context).clearGlobalLocksForTest() }
    Dispatchers.resetMain()
  }

  @Test
  fun wrongPasswordAndUnknownUser_showIdenticalGenericError_withoutEnumeratingAccount() {
    var nowMs = 1_000_000L
    val wrongPassEmail = "wrong_${UUID.randomUUID()}@example.com"
    val unknownEmail = "missing_${UUID.randomUUID()}@example.com"
    val throttle = LoginThrottlePreferences(context, clock = { nowMs })

    composeRule.setContent {
      MessExpenseTheme {
        AuthScreen(
          onAuthSuccess = {},
          loginThrottlePreferences = throttle,
          signInWithEmailAction = { emailArg, _ ->
            if (emailArg == wrongPassEmail) {
              throw FirebaseAuthInvalidCredentialsException("ERROR_WRONG_PASSWORD", "Bad password")
            } else {
              throw FirebaseAuthInvalidUserException("ERROR_USER_NOT_FOUND", "No account")
            }
          },
        )
      }
    }

    composeRule.onNodeWithTag("email_field").performScrollTo().performTextReplacement(wrongPassEmail)
    composeRule.onNodeWithTag("password_field").performScrollTo().performTextReplacement("wrongpass")
    composeRule.onNodeWithTag("email_auth_button").performScrollTo().performClick()
    composeRule.waitUntil(3_000L) {
      composeRule.onAllNodesWithTag("auth_error_banner").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("auth_error_banner").assertTextContains("Email or password is incorrect", substring = true)

    composeRule.onNodeWithTag("email_field").performScrollTo().performTextReplacement(unknownEmail)
    composeRule.onNodeWithTag("password_field").performScrollTo().performTextReplacement("wrongpass")
    composeRule.onNodeWithTag("email_auth_button").performScrollTo().performClick()
    composeRule.waitUntil(3_000L) {
      composeRule.onAllNodesWithTag("auth_error_banner").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("auth_error_banner").assertTextContains("Email or password is incorrect", substring = true)

    val events = SecurityAuditLogger.recentEventsSnapshot()
    assertTrue(events.any { it.startsWith("LOGIN_FAILED") })
    assertTrue(events.none { it.contains(wrongPassEmail) || it.contains(unknownEmail) })
  }

  @Test
  fun repeatedWrongPasswordInUi_triggers5AttemptLockout_andDisablesSubmit() = runBlocking {
    var nowMs = 5_000_000L
    val email = "lock_${UUID.randomUUID()}@example.com"
    val throttle = LoginThrottlePreferences(context, clock = { nowMs })

    composeRule.setContent {
      MessExpenseTheme {
        AuthScreen(
          onAuthSuccess = {},
          loginThrottlePreferences = throttle,
          signInWithEmailAction = { _, _ ->
            throw FirebaseAuthInvalidCredentialsException("ERROR_WRONG_PASSWORD", "Invalid")
          },
        )
      }
    }

    composeRule.onNodeWithTag("email_field").performScrollTo().performTextReplacement(email)
    composeRule.onNodeWithTag("password_field").performScrollTo().performTextReplacement("bad123")

    repeat(LoginThrottlePolicy.MAX_FAILED_ATTEMPTS) { attempt ->
      if (attempt > 0) {
        nowMs += 20_000L
        composeRule.waitUntil(5_000L) {
          val nodes = composeRule.onAllNodesWithTag("email_auth_button").fetchSemanticsNodes()
          nodes.singleOrNull()?.config?.contains(SemanticsProperties.Disabled) == false
        }
      }
      composeRule.onNodeWithTag("email_auth_button").performScrollTo().performClick()
      composeRule.waitUntil(3_000L) {
        runBlocking {
          val state = throttle.checkSignIn(email)
          when {
            attempt + 1 < LoginThrottlePolicy.MAX_FAILED_ATTEMPTS ->
              state is LoginCheckResult.Throttled && state.failedCount == attempt + 1
            else -> state is LoginCheckResult.Locked
          }
        }
      }
    }

    composeRule.waitUntil(3_000L) {
      composeRule.onAllNodesWithTag("auth_throttle_banner").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("auth_throttle_banner").assertTextContains("Too many failed attempts (5)", substring = true)
    composeRule.onNodeWithTag("email_auth_button").assertIsNotEnabled()
    assertTrue(SecurityAuditLogger.recentEventsSnapshot().any { it.startsWith("LOGIN_LOCKED") })
  }

  @Test
  fun globalThrottle_locksAfter10FailuresAcrossDistinctEmails() = runBlocking {
    var nowMs = 10_000_000L
    val throttle = LoginThrottlePreferences(context, clock = { nowMs })

    repeat(LoginThrottlePolicy.GLOBAL_MAX_FAILED_ATTEMPTS) { idx ->
      nowMs += 20_000L
      val email = "spray_${idx}_${UUID.randomUUID()}@example.com"
      throttle.recordSignInFailure(email)
    }

    val freshEmailGate = throttle.checkSignIn("brandnew_${UUID.randomUUID()}@example.com")
    assertTrue(freshEmailGate is LoginCheckResult.Locked)
  }

  @Test
  fun inviteJoin_locksAfter5WrongInviteCodes_andRedactsInviteLogs() = runBlocking {
    var nowMs = 20_000_000L
    val throttle = LoginThrottlePreferences(context, clock = { nowMs })
    val uid = "uid_invite_${UUID.randomUUID().toString().take(8)}"
    val repo = FakeInviteOnlyRepo()

    val vm =
      MessViewModel(
        repository = repo,
        currentUserId = uid,
        userDisplayName = "Tester",
        userEmail = "tester@example.com",
        networkProvider = MutableNetworkConnectivityProvider(true),
        throttlePreferences = throttle,
      )

    repeat(LoginThrottlePolicy.MAX_INVITE_FAILED_ATTEMPTS) { idx ->
      nowMs += 20_000L
      vm.joinMessGroup("ZXCV23", "Tester")
      withTimeout(5_000L) {
        while (repo.joinCalls < idx + 1 || throttle.checkInviteJoin(uid) is LoginCheckResult.Allowed) {
          delay(20L)
        }
      }
    }
    assertEquals(LoginThrottlePolicy.MAX_INVITE_FAILED_ATTEMPTS, repo.joinCalls)

    // 6th call must be blocked locally without calling Firestore repository again
    vm.joinMessGroup("ZXCV24", "Tester")
    withTimeout(5_000L) {
      while (vm.snackbarMessage.value?.contains("Too many wrong invite codes") != true) {
        delay(20L)
      }
    }
    assertEquals(LoginThrottlePolicy.MAX_INVITE_FAILED_ATTEMPTS, repo.joinCalls)
    assertTrue(vm.snackbarMessage.value?.contains("Too many wrong invite codes") == true)

    val events = SecurityAuditLogger.recentEventsSnapshot()
    assertTrue(events.any { it.startsWith("INVITE_JOIN_LOCKED") })
    assertTrue(events.none { it.contains("ZXCV23") || it.contains("ZXCV24") })
  }

  private class FakeInviteOnlyRepo : MessRepositoryApi {
    var joinCalls = 0

    override fun observeUserProfile(uid: String): Flow<UserProfile?> = flowOf(null)
    override suspend fun ensureUserProfile(displayName: String, email: String): Result<Unit> = Result.success(Unit)
    override suspend fun setActiveGroupId(groupId: String): Result<Unit> = Result.success(Unit)
    override fun observeUserGroups(uid: String): Flow<List<MessGroup>> = flowOf(emptyList())
    override fun observeGroupCycles(groupId: String, uid: String): Flow<List<MessCycle>> = flowOf(emptyList())
    override fun observeGroupMembers(groupId: String, uid: String): Flow<List<MessMember>> = flowOf(emptyList())
    override fun observeGroupMealEntries(groupId: String, uid: String): Flow<List<MealEntry>> = flowOf(emptyList())
    override fun observeGroupTransactions(groupId: String, uid: String): Flow<List<MessTransaction>> = flowOf(emptyList())
    override fun observeGroupActivityLogs(groupId: String, uid: String): Flow<List<MessActivityLog>> = flowOf(emptyList())
    override suspend fun wakeNetworkAndRefreshAuth(expectedUid: String?): Result<Unit> = Result.success(Unit)
    override suspend fun syncFromServer(activeGroupId: String?, expectedUid: String?): Result<Unit> = Result.success(Unit)
    override suspend fun fetchUserGroupsFromServer(expectedUid: String?): List<MessGroup> = emptyList()
    override suspend fun createMessGroup(name: String, currencySymbol: String, cycleMode: CycleMode, creatorMemberName: String, initialMemberNames: List<String>): Result<String> = Result.success("g1")

    override suspend fun joinMessGroupByInviteCode(rawInviteCode: String, memberDisplayName: String): Result<String> {
      joinCalls++
      return Result.failure(IllegalArgumentException("No mess group found for invite code $rawInviteCode."))
    }

    override suspend fun propagateMemberUidsIfNeeded(group: MessGroup, cycles: List<MessCycle>, members: List<MessMember>, meals: List<MealEntry>, transactions: List<MessTransaction>, activityLogs: List<MessActivityLog>) {}
    override suspend fun addMember(group: MessGroup, name: String, role: MemberRole): Result<String> = Result.success("m1")
    override suspend fun updateMyProfileName(groupId: String?, member: MessMember?, newName: String, expectedUid: String?, serverTimeoutMs: Long): Result<Unit> = Result.success(Unit)
    override suspend fun mergeDuplicateMembers(group: MessGroup, canonicalMemberId: String, duplicateMemberId: String): Result<Int> = Result.success(0)
    override suspend fun updateMyMemberPhoto(groupId: String, member: MessMember, avatarBase64: String?): Result<Unit> = Result.success(Unit)
    override suspend fun updateMemberEditPermission(group: MessGroup, member: MessMember, canEdit: Boolean): Result<Unit> = Result.success(Unit)
    override suspend fun updateMemberActive(groupId: String, member: MessMember, isActive: Boolean): Result<Unit> = Result.success(Unit)
    override suspend fun permanentlyDeleteMember(group: MessGroup, member: MessMember): Result<Int> = Result.success(0)
    override suspend fun removeMember(group: MessGroup, member: MessMember): Result<Unit> = Result.success(Unit)
    override suspend fun regenerateInviteCode(group: MessGroup): Result<String> = Result.success("ABC234")
    override suspend fun upsertMealEntry(group: MessGroup, cycleId: String, memberId: String, dateEpochDay: Long, lunch: Double, dinner: Double, guestMeals: Double, targetMemberName: String, actorName: String, expectedUid: String?, activityLogId: String?, checkIfLogExistsOnServer: Boolean, serverTimeoutMs: Long): Result<Unit> = Result.success(Unit)
    override suspend fun applyDayPresetToMembers(group: MessGroup, cycleId: String, targetDateEpochDay: Long, entriesToWrite: List<MealEntry>, memberNamesById: Map<String, String>, actorName: String): Result<Unit> = Result.success(Unit)
    override suspend fun addTransaction(group: MessGroup, cycleId: String, type: TransactionType, title: String, notes: String, amount: Double, paidByMemberId: String, dateEpochDay: Long, actorName: String, targetMemberName: String, expectedUid: String?, txId: String?, activityLogId: String?, checkIfAlreadyExists: Boolean, serverTimeoutMs: Long): Result<String> = Result.success("tx1")
    override suspend fun addBulkBazaarTransactions(group: MessGroup, cycleId: String, items: List<BulkBazaarItem>, sharedNotes: String, paidByMemberId: String, dateEpochDay: Long, actorName: String, targetMemberName: String, expectedUid: String?, opIdPrefix: String?, checkIfAlreadyExists: Boolean, serverTimeoutMs: Long): Result<Int> = Result.success(0)
    override suspend fun deleteTransaction(groupId: String, txId: String, actorName: String, currencySymbol: String, groupMemberUids: List<String>?): Result<Unit> = Result.success(Unit)
    override suspend fun unlockCycle(groupId: String, cycleId: String): Result<Unit> = Result.success(Unit)
    override suspend fun resetGroupData(groupId: String): Result<Unit> = Result.success(Unit)
    override suspend fun switchActiveCycle(groupId: String, cycleId: String): Result<Unit> = Result.success(Unit)
    override suspend fun createCycle(group: MessGroup, cycleMode: CycleMode, referenceDate: LocalDate, closePreviousCycleId: String?, carryForwardBalances: Map<String, Double>, startDateEpochDay: Long?, endDateEpochDay: Long?): Result<String> = Result.success("c1")
    override suspend fun updateGroupSettings(group: MessGroup, name: String, currencySymbol: String, cycleMode: CycleMode, weekStartDay: Int, customWeekStartEpochDay: Long): Result<Unit> = Result.success(Unit)
    override suspend fun importWorkbookIntoCycle(group: MessGroup, cycleId: String, existingMembers: List<MessMember>, imported: ImportedWorkbookData): Result<Pair<Int, Int>> = Result.success(0 to 0)
  }
}
