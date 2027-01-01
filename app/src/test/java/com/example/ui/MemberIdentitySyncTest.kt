package com.example.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.MutableNetworkConnectivityProvider
import com.example.data.export.ImportedWorkbookData
import com.example.data.model.CycleMode
import com.example.data.model.CycleStatus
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
import com.example.data.sync.PendingSyncStore
import com.example.data.sync.RenameMemberOp
import com.example.data.sync.SharedPrefsPendingSyncPersistence
import com.example.data.sync.SyncOperationStatus
import com.example.domain.BulkBazaarItem
import com.example.domain.ReminderMessageBuilder
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MemberIdentitySyncTest {
  private val testDispatcher = UnconfinedTestDispatcher()
  private lateinit var context: Context

  private val uidAlice = "uid_alice_1"
  private val uidBob = "uid_bob_2"
  private val groupId = "group_sync_name"
  private val cycleId = "cycle_dec"
  private val dec10 = LocalDate.of(2026, 12, 10).toEpochDay()

  private val alice =
    MessMember(
      id = "m_alice",
      groupId = groupId,
      memberUids = listOf(uidAlice, uidBob),
      name = "Alice",
      linkedUid = uidAlice,
      role = MemberRole.MANAGER.name,
      isActive = true,
      updatedAt = Timestamp(100L, 0),
    )
  private val bob =
    MessMember(
      id = "m_bob",
      groupId = groupId,
      memberUids = listOf(uidAlice, uidBob),
      name = "Bob",
      linkedUid = uidBob,
      role = MemberRole.MEMBER.name,
      isActive = true,
      updatedAt = Timestamp(100L, 0),
    )
  private val group =
    MessGroup(
      id = groupId,
      name = "Emerald Mess",
      ownerUid = uidAlice,
      memberUids = listOf(uidAlice, uidBob),
      editorUids = listOf(uidAlice, uidBob),
      editPermissionsInitialized = true,
      currencySymbol = "৳",
      activeCycleId = cycleId,
    )
  private val activeCycle =
    MessCycle(
      id = cycleId,
      groupId = groupId,
      memberUids = listOf(uidAlice, uidBob),
      label = "Dec 2026",
      cycleType = CycleMode.MONTHLY.name,
      startDateEpochDay = dec10 - 5,
      endDateEpochDay = dec10 + 20,
      status = CycleStatus.ACTIVE.name,
    )

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
    context = ApplicationProvider.getApplicationContext()
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun onlineRename_waitsForConfirmation_showsExactErrorOnFailure_thenUpdatesSameProfileWithTotalsUnchanged() = runTest(testDispatcher) {
    val server = SharedFakeMessServer(group, activeCycle, listOf(alice, bob), dec10)
    val aliceConnectivity = MutableNetworkConnectivityProvider(true)
    val bobConnectivity = MutableNetworkConnectivityProvider(true)

    val aliceVm =
      MessViewModel(
        repository = server.asRepo(uidAlice),
        currentUserId = uidAlice,
        userDisplayName = "Alice",
        userEmail = "alice@test.com",
        networkProvider = aliceConnectivity,
        pendingSyncStore = PendingSyncStore(uidAlice),
      )
    val bobVm =
      MessViewModel(
        repository = server.asRepo(uidBob),
        currentUserId = uidBob,
        userDisplayName = "Bob",
        userEmail = "bob@test.com",
        networkProvider = bobConnectivity,
        pendingSyncStore = PendingSyncStore(uidBob),
      )

    val jobA = backgroundScope.launch(testDispatcher) { aliceVm.uiState.collect {} }
    val jobB = backgroundScope.launch(testDispatcher) { bobVm.uiState.collect {} }

    val beforeData = (aliceVm.uiState.first { it is MessUiState.Ready } as MessUiState.Ready).data
    bobVm.uiState.first { it is MessUiState.Ready }
    val beforeMeals = beforeData.summary.totalMeals
    val beforeBazaar = beforeData.summary.totalBazaar
    val beforeBobNet = beforeData.summary.standings.first { it.member.id == bob.id }.netBalance

    // Simulate server error first: local rename must stay unconfirmed, keep retryable FAILED op, and show exact error.
    server.nextRenameError = FirebaseFirestoreException("PERMISSION_DENIED: Missing permissions", Code.PERMISSION_DENIED)
    bobVm.updateMyProfileName("Bobby Denied")

    assertTrue(bobVm.snackbarMessage.value!!.contains("PERMISSION_DENIED", ignoreCase = true))
    val failedOp = bobVm.pendingSyncOps.value.filterIsInstance<RenameMemberOp>().single()
    assertEquals(SyncOperationStatus.FAILED, failedOp.status)
    assertEquals("Bobby Denied", failedOp.newName)
    // Confirmed name must NOT diverge locally while Firestore failed.
    val unconfirmedBobState = (bobVm.uiState.value as MessUiState.Ready).data
    assertEquals("Bob", unconfirmedBobState.members.first { it.id == bob.id }.name)

    // Clear server error and retry via Sync: updates single profile in place across BOTH Device B and Device A.
    server.nextRenameError = null
    bobVm.updateMyProfileName("Bobby Verified")
    assertEquals(emptyList<RenameMemberOp>(), bobVm.pendingSyncOps.value.filterIsInstance<RenameMemberOp>())
    assertEquals("Name updated to Bobby Verified", bobVm.snackbarMessage.value)

    val afterAliceData = (aliceVm.uiState.value as MessUiState.Ready).data
    assertEquals(2, afterAliceData.members.size)
    val renamedBobOnAlice = afterAliceData.members.single { it.id == bob.id }
    assertEquals("Bobby Verified", renamedBobOnAlice.name)
    assertEquals(uidBob, renamedBobOnAlice.linkedUid)
    assertEquals(beforeMeals, afterAliceData.summary.totalMeals, 0.001)
    assertEquals(beforeBazaar, afterAliceData.summary.totalBazaar, 0.001)
    assertEquals(beforeBobNet, afterAliceData.summary.standings.first { it.member.id == bob.id }.netBalance, 0.001)
    assertEquals("Guest derived from: Bobby Verified", "Guest derived from: ${afterAliceData.summary.guestMealRecords.first { it.memberId == bob.id }.memberName}")
    assertEquals("Bobby Verified", afterAliceData.summary.settlementTransfers.first { it.fromMemberId == bob.id }.fromMemberName)
    val reminder =
      ReminderMessageBuilder.buildMessage(
        standing = afterAliceData.summary.standings.first { it.member.id == bob.id },
        group = afterAliceData.activeGroup,
        cycle = afterAliceData.activeCycle,
        settlementTransfers = afterAliceData.summary.settlementTransfers,
      )
    assertTrue(reminder.startsWith("Hi Bobby Verified"))

    jobA.cancel()
    jobB.cancel()
  }

  @Test
  fun offlineRename_queuesPersistedRetryableChange_flushesOnReconnect_andLatestServerTimestampWins() = runTest(testDispatcher) {
    val server = SharedFakeMessServer(group, activeCycle, listOf(alice, bob), dec10)
    val persistenceA = SharedPrefsPendingSyncPersistence(context, cipher = null, prefsName = "rename_sync_test_${UUID.randomUUID()}")
    val conn1PreRestart = MutableNetworkConnectivityProvider(false)
    val conn1 = MutableNetworkConnectivityProvider(false)
    val conn2 = MutableNetworkConnectivityProvider(false)

    val bobDevice1 =
      MessViewModel(
        repository = server.asRepo(uidBob),
        currentUserId = uidBob,
        userDisplayName = "Bob",
        userEmail = "bob@test.com",
        networkProvider = conn1PreRestart,
        pendingSyncStore = PendingSyncStore(uidBob, persistenceA),
      )
    val bobDevice2 =
      MessViewModel(
        repository = server.asRepo(uidBob),
        currentUserId = uidBob,
        userDisplayName = "Bob",
        userEmail = "bob@test.com",
        networkProvider = conn2,
        pendingSyncStore = PendingSyncStore(uidBob),
      )

    val job1 = backgroundScope.launch(testDispatcher) { bobDevice1.uiState.collect {} }
    val job2 = backgroundScope.launch(testDispatcher) { bobDevice2.uiState.collect {} }
    bobDevice1.uiState.first { it is MessUiState.Ready }
    bobDevice2.uiState.first { it is MessUiState.Ready }

    // Both devices rename the same member while offline.
    bobDevice1.updateMyProfileName("Bob Device 1 Offline")
    assertEquals(1, persistenceA.load(uidBob).filterIsInstance<RenameMemberOp>().size)
    assertTrue(bobDevice1.snackbarMessage.value!!.contains("queued", ignoreCase = true))

    bobDevice2.updateMyProfileName("Bob Device 2 Winner")
    assertEquals(1, bobDevice2.pendingSyncOps.value.filterIsInstance<RenameMemberOp>().size)

    // Recreate Device 1 after process restart: queued rename persists cleanly.
    val job1Reloaded =
      MessViewModel(
        repository = server.asRepo(uidBob),
        currentUserId = uidBob,
        userDisplayName = "Bob",
        userEmail = "bob@test.com",
        networkProvider = conn1,
        pendingSyncStore = PendingSyncStore(uidBob, persistenceA),
      )
    val job1ReloadedCollect = backgroundScope.launch(testDispatcher) { job1Reloaded.uiState.collect {} }
    job1Reloaded.uiState.first { it is MessUiState.Ready }
    assertEquals("Bob Device 1 Offline", persistenceA.load(uidBob).filterIsInstance<RenameMemberOp>().single().newName)

    // Device 1 reconnects first -> commits at serverTs = 1001.
    conn1.setOnline(true)
    val stateAfterConn1 = (bobDevice2.uiState.value as MessUiState.Ready).data
    assertEquals("Bob Device 1 Offline", stateAfterConn1.members.first { it.id == bob.id }.name)
    assertTrue(persistenceA.load(uidBob).isEmpty())

    // Device 2 reconnects second -> commits at latest serverTs = 1002 -> wins on ALL devices with 1 profile.
    conn2.setOnline(true)
    assertTrue(bobDevice2.pendingSyncOps.value.isEmpty())

    val finalOnDevice1 = (job1Reloaded.uiState.value as MessUiState.Ready).data
    val finalOnDevice2 = (bobDevice2.uiState.value as MessUiState.Ready).data
    assertEquals(2, finalOnDevice1.members.size)
    assertEquals(2, finalOnDevice2.members.size)
    assertEquals("Bob Device 2 Winner", finalOnDevice1.members.single { it.id == bob.id }.name)
    assertEquals("Bob Device 2 Winner", finalOnDevice2.members.single { it.id == bob.id }.name)
    assertEquals(server.serverClockSeconds.get() - 1L, finalOnDevice1.members.single { it.id == bob.id }.updatedAt?.seconds)

    job1.cancel()
    job2.cancel()
    job1ReloadedCollect.cancel()
  }

  private class SharedFakeMessServer(
    initialGroup: MessGroup,
    initialCycle: MessCycle,
    initialMembers: List<MessMember>,
    day: Long,
  ) {
    val serverClockSeconds = java.util.concurrent.atomic.AtomicLong(1000L)
    var nextRenameError: Throwable? = null

    val groupsFlow = MutableStateFlow(listOf(initialGroup))
    val cyclesFlow = MutableStateFlow(listOf(initialCycle))
    val membersFlow = MutableStateFlow(initialMembers)
    val mealsFlow =
      MutableStateFlow(
        listOf(
          MealEntry(id = "e_alice", groupId = initialGroup.id, cycleId = initialCycle.id, memberId = "m_alice", dateEpochDay = day, lunch = 2.0, dinner = 2.0),
          MealEntry(id = "e_bob", groupId = initialGroup.id, cycleId = initialCycle.id, memberId = "m_bob", dateEpochDay = day, lunch = 2.0, dinner = 2.0, guestMeals = 2.0),
        )
      )
    val txsFlow =
      MutableStateFlow(
        listOf(
          MessTransaction(id = "tx_bazaar", groupId = initialGroup.id, cycleId = initialCycle.id, type = TransactionType.BAZAAR.name, title = "Bazaar", amount = 1000.0, paidByMemberId = "m_alice", dateEpochDay = day),
          MessTransaction(id = "tx_dep", groupId = initialGroup.id, cycleId = initialCycle.id, type = TransactionType.DEPOSIT.name, title = "Deposit", amount = 100.0, paidByMemberId = "m_bob", dateEpochDay = day),
        )
      )
    val profiles =
      initialMembers.associate {
        it.linkedUid to MutableStateFlow<UserProfile?>(UserProfile(userId = it.linkedUid, displayName = it.name, activeGroupId = initialGroup.id))
      }

    fun asRepo(actingUid: String): MessRepositoryApi =
      object : MessRepositoryApi {
        override fun observeUserProfile(uid: String): Flow<UserProfile?> = profiles[uid] ?: flowOf(null)
        override suspend fun ensureUserProfile(displayName: String, email: String): Result<Unit> = Result.success(Unit)
        override suspend fun setActiveGroupId(groupId: String): Result<Unit> = Result.success(Unit)
        override fun observeUserGroups(uid: String): Flow<List<MessGroup>> = groupsFlow
        override fun observeGroupCycles(groupId: String, uid: String): Flow<List<MessCycle>> = cyclesFlow
        override fun observeGroupMembers(groupId: String, uid: String): Flow<List<MessMember>> = membersFlow
        override fun observeGroupMealEntries(groupId: String, uid: String): Flow<List<MealEntry>> = mealsFlow
        override fun observeGroupTransactions(groupId: String, uid: String): Flow<List<MessTransaction>> = txsFlow
        override fun observeGroupActivityLogs(groupId: String, uid: String): Flow<List<MessActivityLog>> = flowOf(emptyList())
        override suspend fun wakeNetworkAndRefreshAuth(expectedUid: String?): Result<Unit> = Result.success(Unit)
        override suspend fun syncFromServer(activeGroupId: String?, expectedUid: String?): Result<Unit> = Result.success(Unit)
        override suspend fun fetchUserGroupsFromServer(expectedUid: String?): List<MessGroup> = groupsFlow.value
        override suspend fun createMessGroup(name: String, currencySymbol: String, cycleMode: CycleMode, creatorMemberName: String, initialMemberNames: List<String>): Result<String> = Result.success("g1")
        override suspend fun joinMessGroupByInviteCode(rawInviteCode: String, memberDisplayName: String): Result<String> = Result.success("g1")
        override suspend fun propagateMemberUidsIfNeeded(group: MessGroup, cycles: List<MessCycle>, members: List<MessMember>, meals: List<MealEntry>, transactions: List<MessTransaction>, activityLogs: List<MessActivityLog>) = Unit
        override suspend fun addMember(group: MessGroup, name: String, role: MemberRole): Result<String> = Result.success("m_new")
        override suspend fun updateMyMemberPhoto(groupId: String, member: MessMember, avatarBase64: String?): Result<Unit> = Result.success(Unit)
        override suspend fun updateMemberEditPermission(group: MessGroup, member: MessMember, canEdit: Boolean): Result<Unit> = Result.success(Unit)
        override suspend fun updateMemberActive(groupId: String, member: MessMember, isActive: Boolean): Result<Unit> = Result.success(Unit)
        override suspend fun permanentlyDeleteMember(group: MessGroup, member: MessMember): Result<Int> = Result.success(0)
        override suspend fun removeMember(group: MessGroup, member: MessMember): Result<Unit> = Result.success(Unit)
        override suspend fun regenerateInviteCode(group: MessGroup): Result<String> = Result.success("ABC123")
        override suspend fun upsertMealEntry(group: MessGroup, cycleId: String, memberId: String, dateEpochDay: Long, lunch: Double, dinner: Double, guestMeals: Double, targetMemberName: String, actorName: String, expectedUid: String?, activityLogId: String?, checkIfLogExistsOnServer: Boolean, serverTimeoutMs: Long): Result<Unit> = Result.success(Unit)
        override suspend fun applyDayPresetToMembers(group: MessGroup, cycleId: String, targetDateEpochDay: Long, entriesToWrite: List<MealEntry>, memberNamesById: Map<String, String>, actorName: String): Result<Unit> = Result.success(Unit)
        override suspend fun addTransaction(group: MessGroup, cycleId: String, type: TransactionType, title: String, notes: String, amount: Double, paidByMemberId: String, dateEpochDay: Long, actorName: String, targetMemberName: String, expectedUid: String?, txId: String?, activityLogId: String?, checkIfAlreadyExists: Boolean, serverTimeoutMs: Long): Result<String> = Result.success("tx1")
        override suspend fun addBulkBazaarTransactions(group: MessGroup, cycleId: String, items: List<BulkBazaarItem>, sharedNotes: String, paidByMemberId: String, dateEpochDay: Long, actorName: String, targetMemberName: String, expectedUid: String?, opIdPrefix: String?, checkIfAlreadyExists: Boolean, serverTimeoutMs: Long): Result<Int> = Result.success(0)
        override suspend fun deleteTransaction(groupId: String, txId: String, actorName: String, currencySymbol: String, groupMemberUids: List<String>?): Result<Unit> = Result.success(Unit)
        override suspend fun unlockCycle(groupId: String, cycleId: String): Result<Unit> = Result.success(Unit)
        override suspend fun resetGroupData(groupId: String): Result<Unit> = Result.success(Unit)
        override suspend fun switchActiveCycle(groupId: String, cycleId: String): Result<Unit> = Result.success(Unit)
        override suspend fun createCycle(group: MessGroup, cycleMode: CycleMode, referenceDate: LocalDate, closePreviousCycleId: String?, carryForwardBalances: Map<String, Double>, startDateEpochDay: Long?, endDateEpochDay: Long?): Result<String> = Result.success("c2")
        override suspend fun updateGroupSettings(group: MessGroup, name: String, currencySymbol: String, cycleMode: CycleMode, weekStartDay: Int, customWeekStartEpochDay: Long): Result<Unit> = Result.success(Unit)
        override suspend fun importWorkbookIntoCycle(group: MessGroup, cycleId: String, existingMembers: List<MessMember>, imported: ImportedWorkbookData): Result<Pair<Int, Int>> = Result.success(0 to 0)
        override suspend fun mergeDuplicateMembers(group: MessGroup, canonicalMemberId: String, duplicateMemberId: String): Result<Int> = Result.success(0)

        override suspend fun updateMyProfileName(
          groupId: String?,
          member: MessMember?,
          newName: String,
          expectedUid: String?,
          serverTimeoutMs: Long,
        ): Result<Unit> {
          nextRenameError?.let { return Result.failure(it) }
          val uid = expectedUid ?: actingUid
          val ts = Timestamp(serverClockSeconds.getAndIncrement(), 0)
          membersFlow.value =
            membersFlow.value.map { existing ->
              if (existing.linkedUid == uid && !existing.isRemoved) {
                existing.copy(name = newName, updatedAt = ts)
              } else {
                existing
              }
            }
          profiles[uid]?.value =
            profiles[uid]?.value?.copy(displayName = newName, updatedAt = ts)
          return Result.success(Unit)
        }
      }
  }
}
