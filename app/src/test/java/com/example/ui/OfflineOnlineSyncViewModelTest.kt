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
import com.example.data.sync.SharedPrefsPendingSyncPersistence
import com.example.data.sync.SyncOperationStatus
import com.example.domain.BulkBazaarItem
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import java.io.IOException
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OfflineOnlineSyncViewModelTest {
  private val testDispatcher = UnconfinedTestDispatcher()
  private lateinit var context: Context

  private val uid = "user_member_a"
  private val groupId = "group_1"
  private val cycleId = "cycle_dec"
  private val dec8 = LocalDate.of(2026, 12, 8).toEpochDay()
  private val memberA =
    MessMember(
      id = "m_a",
      groupId = groupId,
      memberUids = listOf(uid),
      name = "Member A",
      linkedUid = uid,
      role = MemberRole.MANAGER.name,
      isActive = true,
    )
  private val group =
    MessGroup(
      id = groupId,
      name = "Flat 4B",
      ownerUid = uid,
      memberUids = listOf(uid),
      editorUids = listOf(uid),
      editPermissionsInitialized = true,
      currencySymbol = "₹",
      activeCycleId = cycleId,
    )
  private val activeCycle =
    MessCycle(
      id = cycleId,
      groupId = groupId,
      memberUids = listOf(uid),
      label = "Dec 2026",
      cycleType = CycleMode.MONTHLY.name,
      startDateEpochDay = LocalDate.of(2026, 12, 1).toEpochDay(),
      endDateEpochDay = LocalDate.of(2026, 12, 31).toEpochDay(),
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

  private fun createViewModel(
    repo: FakeMessRepository,
    network: MutableNetworkConnectivityProvider,
    userId: String = uid,
    prefsKeySuffix: String = UUID.randomUUID().toString().take(8),
  ): MessViewModel {
    val store =
      PendingSyncStore(
        userId = "${userId}_$prefsKeySuffix",
        persistence = SharedPrefsPendingSyncPersistence(context),
      )
    return MessViewModel(
      repository = repo,
      currentUserId = userId,
      userDisplayName = "Member A",
      userEmail = "a@test.com",
      networkProvider = network,
      pendingSyncStore = store,
    )
  }

  @Test
  fun addMealOnline_savesWithGuestMealDisplay_andClearsPendingQueue() = runTest(testDispatcher) {
    val repo = FakeMessRepository(group, activeCycle, listOf(memberA))
    val network = MutableNetworkConnectivityProvider(true)
    val vm = createViewModel(repo, network)
    val collectJob = backgroundScope.launch(testDispatcher) { vm.uiState.collect {} }
    val syncCollectJob = backgroundScope.launch(testDispatcher) { vm.syncStatusState.collect {} }

    vm.addTransaction(TransactionType.BAZAAR, "Veggies", "", 100.0, memberA.id, dec8)
    vm.updateMealEntry(memberA.id, dec8, lunch = 1.0, dinner = 1.0, guestMeals = 2.0)

    val ready = (vm.uiState.value as MessUiState.Ready).data
    assertEquals(4.0, ready.summary.totalMeals, 0.001)
    assertEquals(2.0, ready.summary.totalOwnMeals, 0.001)
    assertEquals(2.0, ready.summary.totalGuestMeals, 0.001)
    assertEquals(25.0, ready.summary.mealRate, 0.001)
    assertEquals(1, ready.summary.guestMealRecords.size)
    assertEquals("Member A", ready.summary.guestMealRecords.single().memberName)
    assertEquals(50.0, ready.summary.guestMealRecords.single().guestCost, 0.001)
    assertEquals(1, repo.remoteMeals.value.size)
    assertTrue(vm.pendingSyncOps.value.isEmpty())
    assertEquals("Live Sync", vm.syncStatusState.value.pillLabel)

    collectJob.cancel()
    syncCollectJob.cancel()
  }

  @Test
  fun addMealOffline_savesLocallyWithGuestMealDisplay_andSurvivesRestart() = runTest(testDispatcher) {
    val repo = FakeMessRepository(group, activeCycle, listOf(memberA))
    val network = MutableNetworkConnectivityProvider(false)
    val storeSuffix = "persist_meal_${UUID.randomUUID().toString().take(6)}"
    val vm = createViewModel(repo, network, prefsKeySuffix = storeSuffix)
    val collectJob = backgroundScope.launch(testDispatcher) { vm.uiState.collect {} }
    val syncCollectJob = backgroundScope.launch(testDispatcher) { vm.syncStatusState.collect {} }

    vm.updateMealEntry(memberA.id, dec8, lunch = 1.0, dinner = 1.0, guestMeals = 2.0)

    assertEquals(0, repo.remoteMeals.value.size)
    assertEquals(1, vm.pendingSyncOps.value.size)
    val ready = (vm.uiState.value as MessUiState.Ready).data
    assertEquals(4.0, ready.summary.totalMeals, 0.001)
    assertEquals(2.0, ready.summary.totalGuestMeals, 0.001)
    assertEquals("Member A", ready.summary.guestMealRecords.single().memberName)
    assertEquals("Offline · 1 queued", vm.syncStatusState.value.pillLabel)
    assertTrue(vm.snackbarMessage.value?.contains("Offline") == true)

    collectJob.cancel()
    syncCollectJob.cancel()

    // Simulate app restart with same SharedPreferences-backed queue
    val vmRestarted = createViewModel(repo, network, prefsKeySuffix = storeSuffix)
    val restartedJob = backgroundScope.launch(testDispatcher) { vmRestarted.uiState.collect {} }
    val readyAfterRestart = (vmRestarted.uiState.value as MessUiState.Ready).data
    assertEquals(1, vmRestarted.pendingSyncOps.value.size)
    assertEquals(4.0, readyAfterRestart.summary.totalMeals, 0.001)
    assertEquals(2.0, readyAfterRestart.summary.totalGuestMeals, 0.001)
    restartedJob.cancel()
  }

  @Test
  fun addExpenseOffline_savesLocally_keepsBusyFalse_andSyncReportsStillOffline() = runTest(testDispatcher) {
    val repo = FakeMessRepository(group, activeCycle, listOf(memberA))
    val network = MutableNetworkConnectivityProvider(false)
    val vm = createViewModel(repo, network)
    val collectJob = backgroundScope.launch(testDispatcher) { vm.uiState.collect {} }
    val syncCollectJob = backgroundScope.launch(testDispatcher) { vm.syncStatusState.collect {} }

    vm.addTransaction(TransactionType.BAZAAR, "Fish & Rice", "Fresh", 300.0, memberA.id, dec8)

    assertFalse(vm.isBusy.value)
    assertEquals(0, repo.remoteTransactions.value.size)
    assertEquals(1, vm.pendingSyncOps.value.size)
    val ready = (vm.uiState.value as MessUiState.Ready).data
    assertEquals(1, ready.cycleTransactions.size)
    assertEquals("Fish & Rice", ready.cycleTransactions.single().title)
    assertEquals(300.0, ready.summary.totalBazaar, 0.001)
    assertEquals("Offline · 1 queued", vm.syncStatusState.value.pillLabel)

    vm.triggerManualSync()
    assertTrue(vm.snackbarMessage.value?.contains("Still offline") == true)
    assertEquals(1, vm.pendingSyncOps.value.size)

    collectJob.cancel()
    syncCollectJob.cancel()
  }

  @Test
  fun syncAfterReconnect_uploadsQueuedMealExpenseAndBulkWithoutDuplicatesOnRetry() = runTest(testDispatcher) {
    val repo = FakeMessRepository(group, activeCycle, listOf(memberA))
    val network = MutableNetworkConnectivityProvider(false)
    val vm = createViewModel(repo, network)
    val collectJob = backgroundScope.launch(testDispatcher) { vm.uiState.collect {} }
    val syncCollectJob = backgroundScope.launch(testDispatcher) { vm.syncStatusState.collect {} }

    vm.updateMealEntry(memberA.id, dec8, lunch = 1.0, dinner = 1.0, guestMeals = 2.0)
    vm.addTransaction(TransactionType.BAZAAR, "Chicken", "", 200.0, memberA.id, dec8)
    vm.addBulkBazaarTransactions(
      listOf(BulkBazaarItem("Oil", 120.0), BulkBazaarItem("Salt", 40.0)),
      sharedNotes = "Weekly groceries",
      paidByMemberId = memberA.id,
      dateEpochDay = dec8,
    )

    assertEquals(3, vm.pendingSyncOps.value.size)
    assertEquals(0, repo.remoteMeals.value.size)
    assertEquals(0, repo.remoteTransactions.value.size)

    // Reconnect and sync -> auto-sync or manual Sync uploads all 3 without duplicates
    network.setOnline(true)
    vm.triggerManualSync()

    assertTrue(vm.pendingSyncOps.value.isEmpty())
    assertEquals(1, repo.remoteMeals.value.size)
    assertEquals(3, repo.remoteTransactions.value.size)
    val ready = (vm.uiState.value as MessUiState.Ready).data
    assertEquals(360.0, ready.summary.totalBazaar, 0.001)
    assertEquals(4.0, ready.summary.totalMeals, 0.001)
    assertEquals(90.0, ready.summary.mealRate, 0.001)
    assertEquals("Live Sync", vm.syncStatusState.value.pillLabel)

    // Retry Sync again -> still exact same 1 meal and 3 transactions
    val upsertCallsBefore = repo.mealWriteAttempts
    val txCallsBefore = repo.txWriteAttempts
    vm.triggerManualSync()
    assertEquals(1, repo.remoteMeals.value.size)
    assertEquals(3, repo.remoteTransactions.value.size)
    assertEquals(upsertCallsBefore, repo.mealWriteAttempts)
    assertEquals(txCallsBefore, repo.txWriteAttempts)

    collectJob.cancel()
    syncCollectJob.cancel()
  }

  @Test
  fun retryAfterTimedOutServerCommit_doesNotDuplicateExpense() = runTest(testDispatcher) {
    val repo = FakeMessRepository(group, activeCycle, listOf(memberA))
    // Simulate server storing tx on initial write, but throwing transient network error before ACK returns
    repo.failAfterServerCommitWith = IOException("Timed out waiting for ACK")
    val network = MutableNetworkConnectivityProvider(true)
    val vm = createViewModel(repo, network)
    val collectJob = backgroundScope.launch(testDispatcher) { vm.uiState.collect {} }

    vm.addTransaction(TransactionType.BAZAAR, "Eggs", "", 150.0, memberA.id, dec8)

    assertEquals(1, repo.remoteTransactions.value.size)
    assertEquals(1, vm.pendingSyncOps.value.size)
    // UI overlay deduplicates by txId -> only 1 entry visible!
    val readyMid = (vm.uiState.value as MessUiState.Ready).data
    assertEquals(1, readyMid.cycleTransactions.size)

    // Clear simulated ACK failure and trigger Sync
    repo.failAfterServerCommitWith = null
    vm.triggerManualSync()

    assertTrue(vm.pendingSyncOps.value.isEmpty())
    assertEquals(1, repo.remoteTransactions.value.size)
    val readyEnd = (vm.uiState.value as MessUiState.Ready).data
    assertEquals(1, readyEnd.cycleTransactions.size)

    collectJob.cancel()
  }

  @Test
  fun permissionDeniedAndUnauthenticatedErrors_showRealReasonAndRecoverOnSync() = runTest(testDispatcher) {
    val repo = FakeMessRepository(group, activeCycle, listOf(memberA))
    val network = MutableNetworkConnectivityProvider(true)
    val vm = createViewModel(repo, network)
    val collectJob = backgroundScope.launch(testDispatcher) { vm.uiState.collect {} }
    val syncCollectJob = backgroundScope.launch(testDispatcher) { vm.syncStatusState.collect {} }

    // 1. Permission Denied on addTransaction
    repo.nextError = FirebaseFirestoreException("Missing or insufficient permissions", Code.PERMISSION_DENIED)
    vm.addTransaction(TransactionType.BAZAAR, "Fruit", "", 80.0, memberA.id, dec8)

    assertEquals(1, vm.pendingSyncOps.value.size)
    assertEquals(SyncOperationStatus.FAILED, vm.pendingSyncOps.value.single().status)
    assertEquals(1, vm.syncStatusState.value.failedCount)
    assertTrue(vm.snackbarMessage.value?.contains("PERMISSION_DENIED") == true)
    assertFalse(vm.snackbarMessage.value.equals("Online is not available", ignoreCase = true))

    // 2. Unauthenticated on updateMealEntry
    repo.nextError = FirebaseFirestoreException("Auth token invalid", Code.UNAUTHENTICATED)
    vm.updateMealEntry(memberA.id, dec8, lunch = 1.0, dinner = 0.0, guestMeals = 1.0)
    assertEquals(2, vm.pendingSyncOps.value.size)
    assertEquals(2, vm.syncStatusState.value.failedCount)
    assertTrue(vm.snackbarMessage.value?.contains("UNAUTHENTICATED") == true)

    // 3. Fix server permissions/auth and tap Sync -> both queued items succeed!
    repo.nextError = null
    vm.triggerManualSync()

    assertTrue(vm.pendingSyncOps.value.isEmpty())
    assertEquals(0, vm.syncStatusState.value.failedCount)
    assertEquals(1, repo.remoteTransactions.value.size)
    assertEquals(1, repo.remoteMeals.value.size)
    assertEquals("Synced 2 queued item(s) with cloud ledger", vm.snackbarMessage.value)

    collectJob.cancel()
    syncCollectJob.cancel()
  }

  @Test
  fun missingCycleOrClosedCycle_showClearBlockingMessageInsteadOfSilentReturn() = runTest(testDispatcher) {
    val closedCycle = activeCycle.copy(status = CycleStatus.CLOSED.name)
    val repo = FakeMessRepository(group, closedCycle, listOf(memberA))
    val network = MutableNetworkConnectivityProvider(true)
    val vm = createViewModel(repo, network)
    val collectJob = backgroundScope.launch(testDispatcher) { vm.uiState.collect {} }

    vm.addTransaction(TransactionType.BAZAAR, "Oil", "", 100.0, memberA.id, dec8)
    assertNotNull(vm.snackbarMessage.value)
    assertTrue(vm.snackbarMessage.value!!.contains("Closed cycles", ignoreCase = true))

    // No active cycle case
    repo.cyclesFlow.value = emptyList()
    vm.updateMealEntry(memberA.id, dec8, 1.0, 1.0, 0.0)
    assertTrue(vm.snackbarMessage.value!!.contains("No active billing cycle", ignoreCase = true))

    collectJob.cancel()
  }

  private class FakeMessRepository(
    initialGroup: MessGroup,
    initialCycle: MessCycle,
    initialMembers: List<MessMember>,
  ) : MessRepositoryApi {
    val groupsFlow = MutableStateFlow(listOf(initialGroup))
    val cyclesFlow = MutableStateFlow(listOf(initialCycle))
    val membersFlow = MutableStateFlow(initialMembers)
    val remoteMeals = MutableStateFlow<List<MealEntry>>(emptyList())
    val remoteTransactions = MutableStateFlow<List<MessTransaction>>(emptyList())
    val logsFlow = MutableStateFlow<List<MessActivityLog>>(emptyList())

    var nextError: Throwable? = null
    var failAfterServerCommitWith: Throwable? = null
    var mealWriteAttempts = 0
    var txWriteAttempts = 0

    override fun observeUserProfile(uid: String): Flow<UserProfile?> =
      flowOf(UserProfile(userId = uid, displayName = "Member A", email = "a@test.com", activeGroupId = groupsFlow.value.first().id))

    override suspend fun ensureUserProfile(displayName: String, email: String): Result<Unit> =
      Result.success(Unit)

    override suspend fun setActiveGroupId(groupId: String): Result<Unit> = Result.success(Unit)

    override fun observeUserGroups(uid: String): Flow<List<MessGroup>> = groupsFlow

    override fun observeGroupCycles(groupId: String, uid: String): Flow<List<MessCycle>> = cyclesFlow

    override fun observeGroupMembers(groupId: String, uid: String): Flow<List<MessMember>> = membersFlow

    override fun observeGroupMealEntries(groupId: String, uid: String): Flow<List<MealEntry>> = remoteMeals

    override fun observeGroupTransactions(groupId: String, uid: String): Flow<List<MessTransaction>> =
      remoteTransactions.map { it.sortedByDescending { tx -> tx.dateEpochDay } }

    override fun observeGroupActivityLogs(groupId: String, uid: String): Flow<List<MessActivityLog>> = logsFlow

    override suspend fun wakeNetworkAndRefreshAuth(expectedUid: String?): Result<Unit> =
      Result.success(Unit)

    override suspend fun syncFromServer(activeGroupId: String?, expectedUid: String?): Result<Unit> =
      nextError?.let { Result.failure(it) } ?: Result.success(Unit)

    override suspend fun fetchUserGroupsFromServer(expectedUid: String?): List<MessGroup> =
      groupsFlow.value

    override suspend fun upsertMealEntry(
      group: MessGroup,
      cycleId: String,
      memberId: String,
      dateEpochDay: Long,
      lunch: Double,
      dinner: Double,
      guestMeals: Double,
      targetMemberName: String,
      actorName: String,
      expectedUid: String?,
      activityLogId: String?,
      checkIfLogExistsOnServer: Boolean,
      serverTimeoutMs: Long,
    ): Result<Unit> {
      mealWriteAttempts++
      nextError?.let { return Result.failure(it) }
      val entryId = "${cycleId}_${dateEpochDay}_${memberId}"
      val updated =
        MealEntry(
          id = entryId,
          groupId = group.id,
          cycleId = cycleId,
          memberUids = group.memberUids,
          memberId = memberId,
          dateEpochDay = dateEpochDay,
          lunch = lunch,
          dinner = dinner,
          guestMeals = guestMeals,
          updatedByUid = expectedUid ?: group.ownerUid,
        )
      remoteMeals.value = remoteMeals.value.filterNot { it.id == entryId } + updated
      failAfterServerCommitWith?.let { return Result.failure(it) }
      return Result.success(Unit)
    }

    override suspend fun addTransaction(
      group: MessGroup,
      cycleId: String,
      type: TransactionType,
      title: String,
      notes: String,
      amount: Double,
      paidByMemberId: String,
      dateEpochDay: Long,
      actorName: String,
      targetMemberName: String,
      expectedUid: String?,
      txId: String?,
      activityLogId: String?,
      checkIfAlreadyExists: Boolean,
      serverTimeoutMs: Long,
    ): Result<String> {
      txWriteAttempts++
      nextError?.let { return Result.failure(it) }
      val id = txId ?: "tx_${UUID.randomUUID()}"
      if (checkIfAlreadyExists && remoteTransactions.value.any { it.id == id }) {
        return Result.success(id)
      }
      val newTx =
        MessTransaction(
          id = id,
          groupId = group.id,
          cycleId = cycleId,
          memberUids = group.memberUids,
          type = type.name,
          title = title,
          notes = notes,
          amount = amount,
          paidByMemberId = paidByMemberId,
          dateEpochDay = dateEpochDay,
          createdByUid = expectedUid ?: group.ownerUid,
        )
      remoteTransactions.value = remoteTransactions.value.filterNot { it.id == id } + newTx
      failAfterServerCommitWith?.let { return Result.failure(it) }
      return Result.success(id)
    }

    override suspend fun addBulkBazaarTransactions(
      group: MessGroup,
      cycleId: String,
      items: List<BulkBazaarItem>,
      sharedNotes: String,
      paidByMemberId: String,
      dateEpochDay: Long,
      actorName: String,
      targetMemberName: String,
      expectedUid: String?,
      opIdPrefix: String?,
      checkIfAlreadyExists: Boolean,
      serverTimeoutMs: Long,
    ): Result<Int> {
      txWriteAttempts++
      nextError?.let { return Result.failure(it) }
      val prefix = opIdPrefix ?: UUID.randomUUID().toString()
      val created = mutableListOf<MessTransaction>()
      items.forEachIndexed { idx, item ->
        val id = "tx_${prefix}_$idx"
        if (!checkIfAlreadyExists || remoteTransactions.value.none { it.id == id }) {
          created.add(
            MessTransaction(
              id = id,
              groupId = group.id,
              cycleId = cycleId,
              memberUids = group.memberUids,
              type = TransactionType.BAZAAR.name,
              title = item.title,
              notes = sharedNotes,
              amount = item.amount,
              paidByMemberId = paidByMemberId,
              dateEpochDay = dateEpochDay,
              createdByUid = expectedUid ?: group.ownerUid,
            )
          )
        }
      }
      remoteTransactions.value = remoteTransactions.value + created
      return Result.success(items.size)
    }

    override suspend fun createMessGroup(
      name: String,
      currencySymbol: String,
      cycleMode: CycleMode,
      creatorMemberName: String,
      initialMemberNames: List<String>,
    ): Result<String> = Result.success(groupsFlow.value.first().id)

    override suspend fun joinMessGroupByInviteCode(
      rawInviteCode: String,
      memberDisplayName: String,
    ): Result<String> = Result.success(groupsFlow.value.first().id)

    override suspend fun propagateMemberUidsIfNeeded(
      group: MessGroup,
      cycles: List<MessCycle>,
      members: List<MessMember>,
      meals: List<MealEntry>,
      transactions: List<MessTransaction>,
      activityLogs: List<MessActivityLog>,
    ) = Unit

    override suspend fun addMember(group: MessGroup, name: String, role: MemberRole): Result<String> =
      Result.success("m_new")

    override suspend fun updateMyProfileName(
      groupId: String?,
      member: MessMember?,
      newName: String,
      expectedUid: String?,
      serverTimeoutMs: Long,
    ): Result<Unit> = Result.success(Unit)

    override suspend fun mergeDuplicateMembers(
      group: MessGroup,
      canonicalMemberId: String,
      duplicateMemberId: String,
    ): Result<Int> = Result.success(0)

    override suspend fun updateMyMemberPhoto(
      groupId: String,
      member: MessMember,
      avatarBase64: String?,
    ): Result<Unit> = Result.success(Unit)

    override suspend fun updateMemberEditPermission(
      group: MessGroup,
      member: MessMember,
      canEdit: Boolean,
    ): Result<Unit> = Result.success(Unit)

    override suspend fun updateMemberActive(
      groupId: String,
      member: MessMember,
      isActive: Boolean,
    ): Result<Unit> = Result.success(Unit)

    override suspend fun permanentlyDeleteMember(group: MessGroup, member: MessMember): Result<Int> =
      Result.success(0)

    override suspend fun removeMember(group: MessGroup, member: MessMember): Result<Unit> =
      Result.success(Unit)

    override suspend fun regenerateInviteCode(group: MessGroup): Result<String> = Result.success("ABC123")

    override suspend fun applyDayPresetToMembers(
      group: MessGroup,
      cycleId: String,
      targetDateEpochDay: Long,
      entriesToWrite: List<MealEntry>,
      memberNamesById: Map<String, String>,
      actorName: String,
    ): Result<Unit> = Result.success(Unit)

    override suspend fun deleteTransaction(
      groupId: String,
      txId: String,
      actorName: String,
      currencySymbol: String,
      groupMemberUids: List<String>?,
    ): Result<Unit> = Result.success(Unit)

    override suspend fun unlockCycle(groupId: String, cycleId: String): Result<Unit> = Result.success(Unit)

    override suspend fun resetGroupData(groupId: String): Result<Unit> = Result.success(Unit)

    override suspend fun switchActiveCycle(groupId: String, cycleId: String): Result<Unit> =
      Result.success(Unit)

    override suspend fun createCycle(
      group: MessGroup,
      cycleMode: CycleMode,
      referenceDate: LocalDate,
      closePreviousCycleId: String?,
      carryForwardBalances: Map<String, Double>,
      startDateEpochDay: Long?,
      endDateEpochDay: Long?,
    ): Result<String> = Result.success("cycle_next")

    override suspend fun updateGroupSettings(
      group: MessGroup,
      name: String,
      currencySymbol: String,
      cycleMode: CycleMode,
      weekStartDay: Int,
      customWeekStartEpochDay: Long,
    ): Result<Unit> = Result.success(Unit)

    override suspend fun importWorkbookIntoCycle(
      group: MessGroup,
      cycleId: String,
      existingMembers: List<MessMember>,
      imported: ImportedWorkbookData,
    ): Result<Pair<Int, Int>> = Result.success(0 to 0)
  }
}
