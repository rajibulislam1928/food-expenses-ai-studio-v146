package com.example.ui

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.auth.GoogleSignInOutcome
import com.example.auth.LoginCheckResult
import com.example.auth.LoginThrottlePolicy
import com.example.auth.LoginThrottlePreferences
import com.example.auth.isGoogleProviderLinked
import com.example.auth.signInOrSwitchWithGoogle as performGoogleSignInOrSwitch
import com.example.data.AndroidNetworkConnectivityProvider
import com.example.data.MutableNetworkConnectivityProvider
import com.example.data.NetworkConnectivityProvider
import com.example.data.export.DownloadPhase
import com.example.data.export.DownloadedReportResult
import com.example.data.export.ExportScope
import com.example.data.export.ReportDownloader
import com.example.data.export.ReportFormat
import com.example.data.export.XlsxCodec
import com.example.data.formatFirestoreActionError
import com.example.data.isRetryableSyncFailure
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
import com.example.data.preferences.ExpenseBannerPreferences
import com.example.data.preferences.NotificationPreferences
import com.example.data.preferences.NotificationPrefsSnapshot
import com.example.data.repository.MessRepositoryApi
import com.example.data.sync.AddBulkBazaarOp
import com.example.data.sync.AddTransactionOp
import com.example.data.sync.InMemoryPendingSyncPersistence
import com.example.data.sync.PendingSyncOp
import com.example.data.sync.PendingSyncStore
import com.example.data.sync.RenameMemberOp
import com.example.data.sync.SharedPrefsPendingSyncPersistence
import com.example.data.sync.SyncOperationStatus
import com.example.data.sync.UpsertMealOp
import com.example.data.unwrapFirestoreException
import com.example.domain.BulkBazaarItem
import com.example.domain.CycleDatePolicy
import com.example.domain.CycleSummary
import com.example.domain.MemberDuplicatePolicy
import com.example.domain.MemberStanding
import com.example.domain.MessCalculator
import com.example.notifications.AppVisibilityTracker
import com.example.notifications.MessBackgroundSyncWorker
import com.example.notifications.MessNotificationHelper
import com.example.security.MessInputValidator
import com.example.security.SecurityAuditLogger
import com.example.update.ApkInstallOutcome
import com.example.update.AppUpdateCheckResult
import com.example.update.AppUpdateReleaseInfo
import com.example.update.AppUpdateUiState
import com.example.update.AppUpdater
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestoreException
import java.io.File
import java.io.InputStream
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class MessTab {
  OVERVIEW,
  MEALS,
  EXPENSES,
  LEDGER,
}

enum class TxFilter(val label: String) {
  ALL("All"),
  BAZAAR("Bazaar"),
  FIXED_UTILITY("Fixed Bills"),
  DEPOSIT("Deposits"),
  SETTLEMENT("Settlements"),
}

data class MessDashboardData(
  val currentUserId: String,
  val userProfile: UserProfile?,
  val allGroups: List<MessGroup>,
  val activeGroup: MessGroup,
  val cycles: List<MessCycle>,
  val activeCycle: MessCycle?,
  val members: List<MessMember>,
  val cycleMeals: List<MealEntry>,
  val cycleTransactions: List<MessTransaction>,
  val allGroupMeals: List<MealEntry>,
  val allGroupTransactions: List<MessTransaction>,
  val activityLogs: List<MessActivityLog> = emptyList(),
  val summary: CycleSummary,
  val currentMemberStanding: MemberStanding?,
)

sealed interface MessUiState {
  data object Loading : MessUiState
  data class NeedsGroup(val allGroups: List<MessGroup>) : MessUiState
  data class Ready(val data: MessDashboardData) : MessUiState
  data class Error(val message: String) : MessUiState
}

data class SyncStatusUi(
  val isOnline: Boolean = true,
  val isSyncing: Boolean = false,
  val pendingCount: Int = 0,
  val failedCount: Int = 0,
  val latestError: String? = null,
) {
  val totalQueuedCount: Int
    get() = pendingCount + failedCount

  val hasAttentionNeeded: Boolean
    get() = !isOnline || totalQueuedCount > 0 || isSyncing

  val pillLabel: String
    get() =
      when {
        isSyncing -> "Syncing…"
        failedCount > 0 -> "Sync Error ($failedCount)"
        !isOnline && pendingCount > 0 -> "Offline · $pendingCount queued"
        !isOnline -> "Offline"
        pendingCount > 0 -> "Pending Sync ($pendingCount)"
        else -> "Live Sync"
      }
}

sealed interface DownloadUiState {
  data object Hidden : DownloadUiState
  data class ReadyToDownload(
    val initialFormat: ReportFormat = ReportFormat.XLSX,
    val initialScope: ExportScope = ExportScope.CURRENT_MONTH,
  ) : DownloadUiState
  data class InProgress(
    val format: ReportFormat,
    val scope: ExportScope,
    val fileName: String,
    val progress: Float,
    val statusText: String,
    val bytesWritten: Long = 0L,
    val totalBytes: Long = 0L,
  ) : DownloadUiState
  data class Completed(val result: DownloadedReportResult) : DownloadUiState
  data class Failed(
    val format: ReportFormat,
    val scope: ExportScope,
    val message: String,
  ) : DownloadUiState
}

@OptIn(ExperimentalCoroutinesApi::class)
class MessViewModel(
  private val repository: MessRepositoryApi,
  private val currentUserId: String,
  private val userDisplayName: String,
  private val userEmail: String,
  private val expenseBannerPreferences: ExpenseBannerPreferences? = null,
  private val notificationPreferences: NotificationPreferences? = null,
  private val applicationContext: Context? = null,
  private val appVersionName: String = BuildConfig.VERSION_NAME,
  networkProvider: NetworkConnectivityProvider? = null,
  pendingSyncStore: PendingSyncStore? = null,
  throttlePreferences: LoginThrottlePreferences? = null,
) : ViewModel() {

  private val inviteThrottle: LoginThrottlePreferences? =
    throttlePreferences ?: applicationContext?.let { LoginThrottlePreferences(it) }

  private val connectivityProvider: NetworkConnectivityProvider =
    networkProvider
      ?: applicationContext?.let { AndroidNetworkConnectivityProvider(it) }
      ?: MutableNetworkConnectivityProvider(true)

  private val ownsConnectivityProvider: Boolean = networkProvider == null

  private val pendingStore: PendingSyncStore =
    pendingSyncStore
      ?: PendingSyncStore(
        userId = currentUserId,
        persistence =
          applicationContext?.let { SharedPrefsPendingSyncPersistence(it) }
            ?: InMemoryPendingSyncPersistence(),
      )

  private val syncMutex = Mutex()
  private val _isSyncing = MutableStateFlow(false)
  val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()
  val pendingSyncOps: StateFlow<List<PendingSyncOp>> = pendingStore.ops

  private val _selectedTab = MutableStateFlow(MessTab.OVERVIEW)
  val selectedTab: StateFlow<MessTab> = _selectedTab.asStateFlow()

  private val _selectedDateEpochDay = MutableStateFlow(LocalDate.now().toEpochDay())
  val selectedDateEpochDay: StateFlow<Long> = _selectedDateEpochDay.asStateFlow()

  private val _txFilter = MutableStateFlow(TxFilter.ALL)
  val txFilter: StateFlow<TxFilter> = _txFilter.asStateFlow()

  private val _isBusy = MutableStateFlow(false)
  val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

  private val _lastSyncedMillis = MutableStateFlow(System.currentTimeMillis())
  val lastSyncedMillis: StateFlow<Long> = _lastSyncedMillis.asStateFlow()

  private val _snackbarMessage = MutableStateFlow<String?>(null)
  val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

  private val _downloadState = MutableStateFlow<DownloadUiState>(DownloadUiState.Hidden)
  val downloadState: StateFlow<DownloadUiState> = _downloadState.asStateFlow()

  private val _showActivitySheet = MutableStateFlow(false)
  val showActivitySheet: StateFlow<Boolean> = _showActivitySheet.asStateFlow()

  private val _liveUserProfile = MutableStateFlow<UserProfile?>(null)
  val liveUserProfile: StateFlow<UserProfile?> = _liveUserProfile.asStateFlow()

  private val _appUpdateState = MutableStateFlow<AppUpdateUiState>(AppUpdateUiState.Idle)
  val appUpdateState: StateFlow<AppUpdateUiState> = _appUpdateState.asStateFlow()

  private val _isGoogleLinked =
    MutableStateFlow(runCatching { isGoogleProviderLinked() }.getOrDefault(false))
  val isGoogleLinked: StateFlow<Boolean> = _isGoogleLinked.asStateFlow()

  private val _liveEmail = MutableStateFlow(userEmail)
  val liveEmail: StateFlow<String> = _liveEmail.asStateFlow()

  private val _fallbackBannerVisible = MutableStateFlow(true)
  val isExpenseBannerVisible: StateFlow<Boolean> =
    (expenseBannerPreferences?.isBannerVisible(appVersionName) ?: _fallbackBannerVisible)
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = false,
      )

  private val _fallbackNotificationPrefs = MutableStateFlow(NotificationPrefsSnapshot())
  val notificationPrefs: StateFlow<NotificationPrefsSnapshot> =
    (notificationPreferences?.observePrefs() ?: _fallbackNotificationPrefs)
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = NotificationPrefsSnapshot(),
      )

  private var activeDownloadJob: Job? = null
  private var activeUpdateJob: Job? = null
  private val manualRefreshTrigger = MutableStateFlow(0)
  private val viewedCycleByGroupId = MutableStateFlow<Map<String, String>>(emptyMap())
  private var observedGroupForSnackId: String = ""

  val syncStatusState: StateFlow<SyncStatusUi> =
    combine(
      connectivityProvider.isOnline,
      _isSyncing,
      pendingStore.ops,
    ) { isOnline, syncing, ops ->
      val failed = ops.filter { it.status == SyncOperationStatus.FAILED }
      val pending = ops.filter { it.status != SyncOperationStatus.FAILED }
      val latestErr = failed.lastOrNull()?.lastError ?: pending.lastOrNull()?.lastError
      SyncStatusUi(
        isOnline = isOnline,
        isSyncing = syncing,
        pendingCount = pending.size,
        failedCount = failed.size,
        latestError = latestErr,
      )
    }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = SyncStatusUi(isOnline = connectivityProvider.isOnlineNow()),
      )

  init {
    viewModelScope.launch {
      repository.ensureUserProfile(userDisplayName, userEmail).onFailure { err ->
        Log.w(TAG, "Profile ensure warning: ${SecurityAuditLogger.redactSensitiveText(err.javaClass.simpleName)}")
      }
      notificationPreferences?.ensureBaselineInitialized()
      if (applicationContext != null) {
        checkForAppUpdate(silentIfUpToDate = true)
      }
    }
    viewModelScope.launch {
      connectivityProvider.isOnline
        .drop(1)
        .distinctUntilChanged()
        .filter { it }
        .collect {
          if (pendingStore.currentOps().isNotEmpty()) {
            flushPendingAndSync(showSuccessSnackbar = true)
          }
        }
    }
  }

  override fun onCleared() {
    super.onCleared()
    if (ownsConnectivityProvider) {
      connectivityProvider.unregister()
    }
  }

  val uiState: StateFlow<MessUiState> =
    combine(
        repository.observeUserProfile(currentUserId).onEach { _liveUserProfile.value = it },
        repository.observeUserGroups(currentUserId),
        manualRefreshTrigger,
        viewedCycleByGroupId,
      ) { profile, groups, _, viewedCycles ->
        Triple(profile, groups, viewedCycles)
      }
      .flatMapLatest { (profile, groups, viewedCycles) ->
        if (groups.isEmpty()) {
          flowOf<MessUiState>(MessUiState.NeedsGroup(emptyList()))
        } else {
          val activeGroup =
            groups.firstOrNull { it.id == profile?.activeGroupId } ?: groups.first()
          val preferredCycleId = viewedCycles[activeGroup.id] ?: activeGroup.activeCycleId
          combine(
            combine(
              repository.observeGroupCycles(activeGroup.id, currentUserId),
              repository.observeGroupMembers(activeGroup.id, currentUserId),
              repository.observeGroupActivityLogs(activeGroup.id, currentUserId),
              ::Triple,
            ),
            repository.observeGroupMealEntries(activeGroup.id, currentUserId),
            repository.observeGroupTransactions(activeGroup.id, currentUserId),
            pendingStore.ops,
          ) { (cycles, members, activityLogs), remoteMeals, remoteTransactions, pendingOps ->
            val meals =
              PendingSyncStore.applyPendingMeals(
                remoteMeals = remoteMeals,
                pendingOps = pendingOps,
                group = activeGroup,
                currentUserId = currentUserId,
              )
            val transactions =
              PendingSyncStore.applyPendingTransactions(
                remoteTransactions = remoteTransactions,
                pendingOps = pendingOps,
                group = activeGroup,
                currentUserId = currentUserId,
              )
            val activeCycle =
              cycles.firstOrNull { it.id == preferredCycleId }
                ?: cycles.firstOrNull { it.id == activeGroup.activeCycleId }
                ?: cycles.firstOrNull { it.status == CycleStatus.ACTIVE.name }
                ?: cycles.firstOrNull()

            val cycleId = activeCycle?.id.orEmpty()
            val cycleMeals = meals.filter { it.cycleId == cycleId }
            val cycleTransactions = transactions.filter { it.cycleId == cycleId }

            val summary =
              MessCalculator.computeCycleSummary(
                members = members,
                mealEntries = cycleMeals,
                transactions = cycleTransactions,
              )

            val canonicalLinked =
              MemberDuplicatePolicy.resolveCanonicalLinkedMember(members, currentUserId)
            val myStanding =
              canonicalLinked?.let { linked ->
                summary.standings.firstOrNull { it.member.id == linked.id }
              }

            MessDashboardData(
              currentUserId = currentUserId,
              userProfile = profile,
              allGroups = groups,
              activeGroup = activeGroup,
              cycles = cycles,
              activeCycle = activeCycle,
              members = members,
              cycleMeals = cycleMeals,
              cycleTransactions = cycleTransactions,
              allGroupMeals = meals,
              allGroupTransactions = transactions,
              activityLogs = activityLogs,
              summary = summary,
              currentMemberStanding = myStanding,
            )
          }
            .onEach { bundle ->
              _lastSyncedMillis.value = System.currentTimeMillis()
              // Ensure newly joined roommates are synced to existing group documents
              val isOwner = bundle.activeGroup.ownerUid == currentUserId
              val targetUids = bundle.activeGroup.memberUids.toSet()
              val needsPropagation =
                bundle.cycles.any { it.memberUids.toSet() != targetUids } ||
                  (isOwner && bundle.members.any { it.memberUids.toSet() != targetUids }) ||
                  bundle.allGroupMeals.any { it.memberUids.toSet() != targetUids } ||
                  bundle.allGroupTransactions.any { it.memberUids.toSet() != targetUids } ||
                  bundle.activityLogs.any { it.memberUids.toSet() != targetUids }
              if (needsPropagation) {
                viewModelScope.launch {
                  repository.propagateMemberUidsIfNeeded(
                    group = bundle.activeGroup,
                    cycles = bundle.cycles,
                    members = if (isOwner) bundle.members else emptyList(),
                    meals = bundle.allGroupMeals,
                    transactions = bundle.allGroupTransactions,
                    activityLogs = bundle.activityLogs,
                  )
                }
              }
              processActivityLogNotifications(bundle)
            }
            .map<MessDashboardData, MessUiState> { MessUiState.Ready(it) }
        }
      }
      .catch { error ->
        val firestoreError = error.unwrapFirestoreException()
        if (firestoreError == null && error is CancellationException) throw error
        val rootError = firestoreError ?: error
        Log.w(TAG, "Error observing mess data: ${rootError.javaClass.simpleName}")
        emit(MessUiState.Error(formatFirestoreActionError(rootError, "Sync mess ledger")))
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = MessUiState.Loading,
      )

  val unreadActivityCount: StateFlow<Int> =
    combine(uiState, notificationPrefs) { state, prefs ->
      val ready = state as? MessUiState.Ready ?: return@combine 0
      val seenAfter = prefs.lastSeenActivityMillis
      ready.data.activityLogs.count { log ->
        MessCalculator.isActivityLogUnread(
          log = log,
          currentUid = currentUserId,
          lastSeenMillis = seenAfter,
          includeSelfChanges = prefs.includeSelfChanges,
        )
      }
    }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = 0,
      )

  private fun processActivityLogNotifications(bundle: MessDashboardData) {
    val prefsStore = notificationPreferences ?: return
    val isFirstEmissionForGroup = observedGroupForSnackId != bundle.activeGroup.id
    observedGroupForSnackId = bundle.activeGroup.id
    viewModelScope.launch {
      val snapshot = prefsStore.getSnapshot()
      val baseline =
        snapshot.baselineMillis.takeIf { it > 0L } ?: prefsStore.ensureBaselineInitialized()
      val minTs = maxOf(baseline, snapshot.lastSeenActivityMillis)
      val pending =
        MessCalculator.filterPendingActivityNotifications(
          logs = bundle.activityLogs,
          currentUid = currentUserId,
          seenIds = snapshot.notifiedActivityIds,
          minTimestampMillis = minTs,
          notifyOnMeals = snapshot.notifyOnMeals,
          notifyOnExpenses = snapshot.notifyOnExpenses,
          includeSelfChanges = snapshot.includeSelfChanges,
        )
      if (pending.isEmpty()) return@launch

      prefsStore.markActivityIdsNotified(pending.map { it.id })

      val appCtx = applicationContext
      if (snapshot.backgroundEnabled && appCtx != null && (!AppVisibilityTracker.isForeground || snapshot.includeSelfChanges)) {
        MessNotificationHelper.postActivityNotifications(
          context = appCtx,
          groupName = bundle.activeGroup.name,
          logs = pending,
        )
      }

      if (AppVisibilityTracker.isForeground && !isFirstEmissionForGroup) {
        val remoteLatest = pending.lastOrNull { it.actorUid != currentUserId }
        if (remoteLatest != null) {
          val (title, _) = MessNotificationHelper.buildNotificationContent(remoteLatest)
          _snackbarMessage.value = "$title • ${remoteLatest.changeDetail}"
        }
      }
    }
  }

  private fun currentActorName(members: List<MessMember>): String =
    MessCalculator.resolveActorName(
      uid = currentUserId,
      members = members,
      currentUserId = currentUserId,
      currentUserDisplayName =
        _liveUserProfile.value?.displayName?.takeIf { it.isNotBlank() } ?: userDisplayName,
    )

  fun openActivitySheet() {
    _showActivitySheet.value = true
  }

  fun dismissActivitySheet() {
    _showActivitySheet.value = false
  }

  fun markAllActivityRead() {
    val logs = (uiState.value as? MessUiState.Ready)?.data?.activityLogs.orEmpty()
    val latestMillis = maxOf(System.currentTimeMillis(), logs.maxOfOrNull { it.createdAtMillis() } ?: 0L)
    notificationPreferences?.let { prefs ->
      viewModelScope.launch {
        prefs.markAllActivityRead(latestMillis)
      }
    }
  }

  fun setBackgroundNotificationsEnabled(enabled: Boolean) {
    _fallbackNotificationPrefs.value = _fallbackNotificationPrefs.value.copy(backgroundEnabled = enabled)
    notificationPreferences?.let { prefs ->
      viewModelScope.launch { prefs.setBackgroundEnabled(enabled) }
    }
    applicationContext?.let { ctx ->
      if (enabled) MessBackgroundSyncWorker.enqueuePeriodic(ctx)
      else MessBackgroundSyncWorker.cancelPeriodic(ctx)
    }
  }

  fun setNotifyOnMeals(enabled: Boolean) {
    _fallbackNotificationPrefs.value = _fallbackNotificationPrefs.value.copy(notifyOnMeals = enabled)
    notificationPreferences?.let { prefs ->
      viewModelScope.launch { prefs.setNotifyOnMeals(enabled) }
    }
  }

  fun setNotifyOnExpenses(enabled: Boolean) {
    _fallbackNotificationPrefs.value = _fallbackNotificationPrefs.value.copy(notifyOnExpenses = enabled)
    notificationPreferences?.let { prefs ->
      viewModelScope.launch { prefs.setNotifyOnExpenses(enabled) }
    }
  }

  fun setIncludeSelfChanges(enabled: Boolean) {
    _fallbackNotificationPrefs.value = _fallbackNotificationPrefs.value.copy(includeSelfChanges = enabled)
    notificationPreferences?.let { prefs ->
      viewModelScope.launch { prefs.setIncludeSelfChanges(enabled) }
    }
  }

  fun runBackgroundCheckNow() {
    val ctx = applicationContext ?: return
    MessBackgroundSyncWorker.enqueueImmediateCheck(ctx)
    _snackbarMessage.value = "Checking cloud activity in background…"
  }

  fun selectTab(tab: MessTab) {
    _selectedTab.value = tab
  }

  fun selectDate(epochDay: Long) {
    val safeEpochDay =
      runCatching { MessInputValidator.validateEpochDay(epochDay) }.getOrElse { err ->
        _snackbarMessage.value =
          err.localizedMessage ?: "Selected date is outside the valid calendar range."
        return
      }
    _selectedDateEpochDay.value = safeEpochDay
    // Clear stale date/save error messages whenever the picked date changes.
    _snackbarMessage.value = null
  }

  fun selectTxFilter(filter: TxFilter) {
    _txFilter.value = filter
  }

  fun dismissExpenseBanner() {
    _fallbackBannerVisible.value = false
    val prefs = expenseBannerPreferences ?: return
    viewModelScope.launch {
      prefs.dismissBannerForVersion(appVersionName)
    }
  }

  fun consumeSnackbar() {
    _snackbarMessage.value = null
  }

  fun showSnackbar(message: String) {
    _snackbarMessage.value = message
  }

  fun dismissFailedSyncItems() {
    val activeGroupId = (uiState.value as? MessUiState.Ready)?.data?.activeGroup?.id
    if (!activeGroupId.isNullOrBlank()) {
      pendingStore.dismissFailedForGroup(activeGroupId)
      _snackbarMessage.value = "Cleared failed sync items"
    }
  }

  fun triggerManualSync() {
    viewModelScope.launch {
      flushPendingAndSync(showSuccessSnackbar = true)
    }
  }

  private suspend fun flushPendingAndSync(showSuccessSnackbar: Boolean) {
    if (syncMutex.isLocked) return
    syncMutex.withLock {
      val currentGroupId = (uiState.value as? MessUiState.Ready)?.data?.activeGroup?.id
      val knownGroups =
        (uiState.value as? MessUiState.Ready)?.data?.allGroups?.associateBy { it.id }.orEmpty()
      val queuedOps = pendingStore.currentOps()

      if (!connectivityProvider.isOnlineNow()) {
        _snackbarMessage.value =
          if (queuedOps.isNotEmpty()) {
            "Still offline — ${queuedOps.size} local item(s) saved and queued for sync."
          } else {
            "Device is offline. Reconnect to sync with cloud ledger."
          }
        return@withLock
      }

      _isSyncing.value = true
      try {
        repository.wakeNetworkAndRefreshAuth(expectedUid = currentUserId).onFailure { authErr ->
          val detail = formatFirestoreActionError(authErr, "Sync")
          _snackbarMessage.value = detail
          return@withLock
        }

        val serverGroupsById =
          runCatching { repository.fetchUserGroupsFromServer(currentUserId).associateBy { it.id } }
            .getOrElse { emptyMap() }

        var syncedCount = 0
        var firstRemainingError: String? = null

        for (op in queuedOps) {
          if (op is RenameMemberOp) {
            pendingStore.updateStatus(op.operationId, SyncOperationStatus.SYNCING, null)
            val latestMember =
              op.memberId.takeIf { it.isNotBlank() }?.let { id ->
                (uiState.value as? MessUiState.Ready)?.data?.members?.firstOrNull { it.id == id }
                  ?: MessMember(id = id, groupId = op.groupId, linkedUid = op.linkedUid)
              }
            repository
              .updateMyProfileName(
                groupId = op.groupId.ifBlank { null },
                member = latestMember,
                newName = op.newName,
                expectedUid = currentUserId,
              )
              .onSuccess {
                pendingStore.removeIfMatching(op.operationId)
                syncedCount++
              }
              .onFailure { err ->
                if (err is CancellationException && !err.isRetryableSyncFailure()) throw err
                val detail = formatFirestoreActionError(err, "Sync member name")
                val status =
                  if (err.isRetryableSyncFailure()) SyncOperationStatus.PENDING
                  else SyncOperationStatus.FAILED
                pendingStore.updateStatus(op.operationId, status, detail)
                if (firstRemainingError == null) firstRemainingError = detail
              }
            continue
          }

          val targetGroup = serverGroupsById[op.groupId] ?: knownGroups[op.groupId]
          if (targetGroup == null) {
            val missingErr = "Group ${op.groupId} is no longer accessible for this account."
            pendingStore.updateStatus(op.operationId, SyncOperationStatus.FAILED, missingErr)
            if (firstRemainingError == null) firstRemainingError = missingErr
            continue
          }

          pendingStore.updateStatus(op.operationId, SyncOperationStatus.SYNCING, null)
          val opResult: Result<Unit> =
            when (op) {
              is UpsertMealOp ->
                repository.upsertMealEntry(
                  group = targetGroup,
                  cycleId = op.cycleId,
                  memberId = op.memberId,
                  dateEpochDay = op.dateEpochDay,
                  lunch = op.lunch,
                  dinner = op.dinner,
                  guestMeals = op.guestMeals,
                  targetMemberName = op.targetMemberName,
                  actorName = op.actorName,
                  expectedUid = currentUserId,
                  activityLogId = op.logId(),
                  checkIfLogExistsOnServer = true,
                )
              is AddTransactionOp -> {
                val txType =
                  TransactionType.entries.firstOrNull { it.name == op.typeName }
                    ?: TransactionType.BAZAAR
                repository
                  .addTransaction(
                    group = targetGroup,
                    cycleId = op.cycleId,
                    type = txType,
                    title = op.title,
                    notes = op.notes,
                    amount = op.amount,
                    paidByMemberId = op.paidByMemberId,
                    dateEpochDay = op.dateEpochDay,
                    actorName = op.actorName,
                    targetMemberName = op.targetMemberName,
                    expectedUid = currentUserId,
                    txId = op.txId(),
                    activityLogId = op.logId(),
                    checkIfAlreadyExists = true,
                  )
                  .map { Unit }
              }
              is AddBulkBazaarOp ->
                repository
                  .addBulkBazaarTransactions(
                    group = targetGroup,
                    cycleId = op.cycleId,
                    items = op.items,
                    sharedNotes = op.sharedNotes,
                    paidByMemberId = op.paidByMemberId,
                    dateEpochDay = op.dateEpochDay,
                    actorName = op.actorName,
                    targetMemberName = op.targetMemberName,
                    expectedUid = currentUserId,
                    opIdPrefix = op.operationId,
                    checkIfAlreadyExists = true,
                  )
                  .map { Unit }
              is RenameMemberOp -> Result.success(Unit)
            }

          opResult
            .onSuccess {
              pendingStore.removeIfMatching(op.operationId)
              syncedCount++
            }
            .onFailure { err ->
              if (err is CancellationException && !err.isRetryableSyncFailure()) throw err
              val detail = formatFirestoreActionError(err, "Sync")
              val status =
                if (err.isRetryableSyncFailure()) SyncOperationStatus.PENDING
                else SyncOperationStatus.FAILED
              pendingStore.updateStatus(op.operationId, status, detail)
              if (firstRemainingError == null) firstRemainingError = detail
            }
        }

        val pullResult = repository.syncFromServer(currentGroupId, expectedUid = currentUserId)
        pullResult
          .onSuccess {
            manualRefreshTrigger.value += 1
            _lastSyncedMillis.value = System.currentTimeMillis()
            when {
              firstRemainingError != null -> _snackbarMessage.value = firstRemainingError
              showSuccessSnackbar && syncedCount > 0 ->
                _snackbarMessage.value = "Synced $syncedCount queued item(s) with cloud ledger"
              showSuccessSnackbar -> _snackbarMessage.value = "Synced with cloud ledger"
            }
          }
          .onFailure { err ->
            if (err is CancellationException && !err.isRetryableSyncFailure()) throw err
            _snackbarMessage.value = firstRemainingError ?: formatFirestoreActionError(err, "Sync")
          }
      } finally {
        _isSyncing.value = false
      }
    }
  }

  fun createMessGroup(
    name: String,
    currencySymbol: String,
    cycleMode: CycleMode,
    creatorMemberName: String,
    initialMembersCsv: String,
    onSuccess: () -> Unit = {},
  ) {
    val cleanName = MessInputValidator.sanitizeSingleLine(name, 80)
    val cleanCreator = MessInputValidator.sanitizeSingleLine(creatorMemberName, 60)
    val cleanCurrency = MessInputValidator.sanitizeSingleLine(currencySymbol, 6).ifBlank { "৳" }
    viewModelScope.launch {
      _isBusy.value = true
      val extras =
        initialMembersCsv
          .split(",", "\n")
          .map { MessInputValidator.sanitizeSingleLine(it, 60) }
          .filter { it.isNotEmpty() }
      val result =
        repository.createMessGroup(
          name = cleanName,
          currencySymbol = cleanCurrency,
          cycleMode = cycleMode,
          creatorMemberName = cleanCreator,
          initialMemberNames = extras,
        )
      _isBusy.value = false
      result
        .onSuccess {
          _snackbarMessage.value = "Mess group created!"
          onSuccess()
        }
        .onFailure { err ->
          _snackbarMessage.value =
            SecurityAuditLogger.redactSensitiveText(err.localizedMessage)
              .ifBlank { "Failed to create mess group." }
        }
    }
  }

  fun joinMessGroup(
    inviteCode: String,
    memberDisplayName: String,
    onSuccess: () -> Unit = {},
  ) {
    val cleanName = MessInputValidator.sanitizeSingleLine(memberDisplayName, 60).ifBlank { "Member" }
    viewModelScope.launch {
      when (val gate = inviteThrottle?.checkInviteJoin(currentUserId)) {
        is LoginCheckResult.Locked -> {
          val waitText = LoginThrottlePolicy.formatRemainingDuration(gate.remainingMillis)
          _snackbarMessage.value =
            "Too many wrong invite codes (${LoginThrottlePolicy.MAX_INVITE_FAILED_ATTEMPTS}). Wait $waitText before trying again."
          return@launch
        }
        is LoginCheckResult.Throttled -> {
          val waitText = LoginThrottlePolicy.formatRemainingDuration(gate.remainingMillis)
          _snackbarMessage.value = "Please wait $waitText before retrying the invite code."
          return@launch
        }
        LoginCheckResult.Allowed, null -> Unit
      }

      val validatedCode =
        runCatching { MessInputValidator.requireValidInviteCode(inviteCode) }.getOrElse { err ->
          _snackbarMessage.value = err.localizedMessage ?: "Invite code must be 6 letters or digits."
          return@launch
        }

      _isBusy.value = true
      val result = repository.joinMessGroupByInviteCode(validatedCode, cleanName)
      _isBusy.value = false
      result
        .onSuccess {
          inviteThrottle?.clearInviteJoinFailures(currentUserId)
          _snackbarMessage.value = "Joined mess group!"
          onSuccess()
        }
        .onFailure { err ->
          val updated = inviteThrottle?.recordInviteJoinFailure(currentUserId)
          if (updated != null) {
            SecurityAuditLogger.logInviteFailure(
              uid = currentUserId,
              locked = updated.lockedUntilMillis > 0L,
              attemptCount = updated.failedCount,
            )
            if (updated.lockedUntilMillis > 0L) {
              _snackbarMessage.value =
                "Too many wrong invite codes. Try again in ${LoginThrottlePolicy.formatRemainingDuration(LoginThrottlePolicy.LOCKOUT_DURATION_MS)}."
              return@onFailure
            }
          }
          _snackbarMessage.value =
            SecurityAuditLogger.redactSensitiveText(err.localizedMessage)
              .ifBlank { "Invalid or expired invite code." }
        }
    }
  }

  fun switchGroup(groupId: String) {
    viewModelScope.launch {
      repository.setActiveGroupId(groupId).onFailure { err ->
        _snackbarMessage.value = err.localizedMessage ?: "Could not switch mess group."
      }
    }
  }

  fun addMember(name: String) {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return
    if (!isCurrentUserManager(data)) {
      _snackbarMessage.value = "Only the group manager can add members."
      return
    }
    viewModelScope.launch {
      _isBusy.value = true
      repository
        .addMember(data.activeGroup, name)
        .onSuccess { _snackbarMessage.value = "Added $name to mess" }
        .onFailure { err -> _snackbarMessage.value = err.localizedMessage ?: "Failed to add member." }
      _isBusy.value = false
    }
  }

  fun updateMyProfilePhoto(uri: Uri?) {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return
    val member = data.members.firstOrNull { it.linkedUid == currentUserId }
    if (member == null) {
      _snackbarMessage.value = "Your account isn't linked to a member row in this group yet."
      return
    }
    viewModelScope.launch {
      _isBusy.value = true
      val encoded = if (uri == null) null else runCatching {
        withContext(Dispatchers.IO) {
          ProfilePhotoCodec.encode(applicationContext ?: throw IllegalStateException("Photo picker unavailable."), uri)
        }
      }.getOrElse { error ->
        _snackbarMessage.value = error.localizedMessage ?: "Couldn't prepare that photo."
        _isBusy.value = false
        return@launch
      }
      repository.updateMyMemberPhoto(data.activeGroup.id, member, encoded)
        .onSuccess { _snackbarMessage.value = if (encoded == null) "Profile photo removed." else "Profile photo updated for this group." }
        .onFailure { error ->
          _snackbarMessage.value = error.localizedMessage ?: "Could not save your profile photo."
        }
      _isBusy.value = false
    }
  }

  fun updateMyProfileName(newName: String) {
    if (currentUserId.isBlank()) {
      _snackbarMessage.value = "Unauthenticated: sign in before renaming your profile."
      return
    }
    val cleanName = MessInputValidator.sanitizeSingleLine(newName, 60)
    if (cleanName.isEmpty()) {
      _snackbarMessage.value = "Member name cannot be empty."
      return
    }
    val readyData = (uiState.value as? MessUiState.Ready)?.data
    val member =
      readyData?.let {
        MemberDuplicatePolicy.resolveCanonicalLinkedMember(it.members, currentUserId)
      }
    val op =
      RenameMemberOp(
        groupId = readyData?.activeGroup?.id.orEmpty(),
        memberId = member?.id.orEmpty(),
        linkedUid = currentUserId,
        newName = cleanName,
      )
    pendingStore.enqueueRename(op)

    if (!connectivityProvider.isOnlineNow()) {
      val offlineReason = "Offline — rename to \"$cleanName\" queued for sync. Waiting for cloud confirmation."
      pendingStore.updateStatus(op.operationId, SyncOperationStatus.PENDING, offlineReason)
      _snackbarMessage.value = offlineReason
      return
    }

    viewModelScope.launch {
      _isBusy.value = true
      try {
        repository
          .updateMyProfileName(
            groupId = readyData?.activeGroup?.id,
            member = member,
            newName = cleanName,
            expectedUid = currentUserId,
          )
          .onSuccess {
            pendingStore.removeIfMatching(op.operationId)
            repository.syncFromServer(readyData?.activeGroup?.id, expectedUid = currentUserId)
            manualRefreshTrigger.value += 1
            _lastSyncedMillis.value = System.currentTimeMillis()
            _snackbarMessage.value = "Name updated to $cleanName"
          }
          .onFailure { error ->
            val detail = formatFirestoreActionError(error, "Save member name")
            val status =
              if (error.isRetryableSyncFailure()) SyncOperationStatus.PENDING
              else SyncOperationStatus.FAILED
            pendingStore.updateStatus(op.operationId, status, detail)
            _snackbarMessage.value = detail
          }
      } finally {
        _isBusy.value = false
      }
    }
  }

  fun mergeDuplicateMembers(canonicalMember: MessMember, duplicateMember: MessMember) {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return
    if (!isCurrentUserManager(data)) {
      _snackbarMessage.value = "Only the group manager can merge duplicate member profiles."
      return
    }
    viewModelScope.launch {
      _isBusy.value = true
      try {
        repository
          .mergeDuplicateMembers(data.activeGroup, canonicalMember.id, duplicateMember.id)
          .onSuccess { movedCount ->
            repository.syncFromServer(data.activeGroup.id, expectedUid = currentUserId)
            manualRefreshTrigger.value += 1
            _lastSyncedMillis.value = System.currentTimeMillis()
            _snackbarMessage.value =
              "Merged \"${duplicateMember.name}\" into \"${canonicalMember.name}\" ($movedCount record(s) verified)."
          }
          .onFailure { err ->
            _snackbarMessage.value = formatFirestoreActionError(err, "Merge duplicate members")
          }
      } finally {
        _isBusy.value = false
      }
    }
  }

  fun linkOrSwitchGoogleAccount(context: Context, forceAccountChooser: Boolean = false) {
    viewModelScope.launch {
      _isBusy.value = true
      when (val outcome = performGoogleSignInOrSwitch(context, forceAccountChooser = forceAccountChooser)) {
        is GoogleSignInOutcome.SignedIn -> {
          _isGoogleLinked.value = runCatching { isGoogleProviderLinked() }.getOrDefault(true)
          if (outcome.email.isNotBlank()) {
            _liveEmail.value = outcome.email
          }
          if (outcome.linkedToExisting) {
            val freshName = Firebase.auth.currentUser?.displayName ?: _liveUserProfile.value?.displayName.orEmpty()
            repository.ensureUserProfile(freshName, outcome.email)
            _snackbarMessage.value = "Connected Gmail (${outcome.email})"
          } else {
            _snackbarMessage.value = "Signed in with ${outcome.email.ifBlank { "Gmail" }}"
          }
        }
        GoogleSignInOutcome.Cancelled -> Unit
        is GoogleSignInOutcome.Failed -> {
          _snackbarMessage.value = outcome.message
        }
      }
      _isBusy.value = false
    }
  }

  fun checkForAppUpdate(silentIfUpToDate: Boolean = false) {
    activeUpdateJob?.cancel()
    activeUpdateJob =
      viewModelScope.launch {
        if (!silentIfUpToDate) {
          _appUpdateState.value = AppUpdateUiState.Checking
        }
        when (val result = AppUpdater.checkForLatestRelease(appVersionName)) {
          is AppUpdateCheckResult.UpdateAvailable -> {
            _appUpdateState.value = AppUpdateUiState.UpdateAvailable(result.release)
          }
          is AppUpdateCheckResult.UpToDate -> {
            _appUpdateState.value =
              AppUpdateUiState.UpToDate(
                currentVersion = appVersionName,
                checkedAtMillis = System.currentTimeMillis(),
              )
            if (!silentIfUpToDate) {
              _snackbarMessage.value = "You are on the latest version (v$appVersionName)."
            }
          }
          is AppUpdateCheckResult.Failed -> {
            if (!silentIfUpToDate) {
              _appUpdateState.value = AppUpdateUiState.Error(result.message)
              _snackbarMessage.value = result.message
            }
          }
        }
      }
  }

  fun downloadAndInstallUpdate(context: Context, release: AppUpdateReleaseInfo) {
    if (release.apkDownloadUrl.isNullOrBlank()) {
      openLatestReleasePage(context, release.htmlUrl)
      return
    }
    activeUpdateJob?.cancel()
    activeUpdateJob =
      viewModelScope.launch {
        _appUpdateState.value = AppUpdateUiState.Downloading(release, progress = 0f)
        val downloadResult =
          AppUpdater.downloadReleaseApk(
            context = context.applicationContext,
            release = release,
            onProgress = { progress ->
              _appUpdateState.value = AppUpdateUiState.Downloading(release, progress = progress)
            },
          )
        downloadResult
          .onSuccess { apkFile ->
            _appUpdateState.value = AppUpdateUiState.ReadyToInstall(release, apkFile.absolutePath)
            triggerApkInstall(context, release, apkFile)
          }
          .onFailure { error ->
            val msg = error.localizedMessage ?: "Failed to download update APK."
            _appUpdateState.value = AppUpdateUiState.Error(msg)
            _snackbarMessage.value = msg
          }
      }
  }

  fun installReadyUpdate(context: Context, release: AppUpdateReleaseInfo, apkPath: String) {
    triggerApkInstall(context, release, File(apkPath))
  }

  private fun triggerApkInstall(
    context: Context,
    release: AppUpdateReleaseInfo,
    apkFile: File,
  ) {
    when (val outcome = AppUpdater.installDownloadedApk(context, apkFile)) {
      ApkInstallOutcome.PromptLaunched -> {
        _snackbarMessage.value = "Opening Android installer for v${release.versionName}."
      }
      ApkInstallOutcome.NeedsUnknownSourcesPermission -> {
        AppUpdater.openUnknownSourcesSettings(context)
        _snackbarMessage.value =
          "Allow 'Install unknown apps' in Settings, then tap Install v${release.versionName}."
      }
      is ApkInstallOutcome.Failed -> {
        _snackbarMessage.value = outcome.message
      }
    }
  }

  fun openLatestReleasePage(context: Context, url: String) {
    if (!AppUpdater.openReleasePage(context, url)) {
      _snackbarMessage.value = "No browser app found to open GitHub Releases."
    }
  }

  fun toggleMemberActive(member: MessMember, isActive: Boolean) {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return
    if (!isCurrentUserManager(data)) {
      _snackbarMessage.value = "Only the group manager can change member status."
      return
    }
    if (member.isRemoved) return
    viewModelScope.launch {
      repository
        .updateMemberActive(data.activeGroup.id, member, isActive)
        .onFailure { err ->
          _snackbarMessage.value = err.localizedMessage ?: "Failed to update member status."
        }
    }
  }

  fun toggleMemberEditPermission(member: MessMember, canEdit: Boolean) {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return
    if (!isCurrentUserManager(data)) {
      _snackbarMessage.value = "Only the group manager can change edit permissions."
      return
    }
    if (member.isRemoved) return
    if (member.role == MemberRole.MANAGER.name || member.linkedUid == data.activeGroup.ownerUid) {
      if (!canEdit) _snackbarMessage.value = "The manager's Meals/Expenses access must stay on."
      return
    }
    viewModelScope.launch {
      repository.updateMemberEditPermission(data.activeGroup, member, canEdit)
        .onFailure { err -> _snackbarMessage.value = err.localizedMessage ?: "Failed to update edit permission." }
    }
  }

  private fun canCurrentUserEdit(data: MessDashboardData): Boolean {
    val actor = data.currentUserId
    return if (data.activeGroup.editPermissionsInitialized) actor in data.activeGroup.editorUids
      else actor in data.activeGroup.memberUids
  }

  fun removeMember(member: MessMember) {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return
    if (!isCurrentUserManager(data)) {
      _snackbarMessage.value = "Only the group manager can remove members."
      return
    }
    if (member.role == MemberRole.MANAGER.name || member.linkedUid == data.currentUserId) {
      _snackbarMessage.value = "The group manager cannot be removed."
      return
    }
    viewModelScope.launch {
      _isBusy.value = true
      repository.removeMember(data.activeGroup, member)
        .onSuccess { _snackbarMessage.value = "${member.name} removed. Their history is kept." }
        .onFailure { err -> _snackbarMessage.value = err.localizedMessage ?: "Could not remove member." }
      _isBusy.value = false
    }
  }

  fun permanentlyDeleteMember(member: MessMember) {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return
    if (!isCurrentUserManager(data)) {
      _snackbarMessage.value = "Only the group manager can permanently delete a member."
      return
    }
    if (member.role == MemberRole.MANAGER.name || member.linkedUid == data.currentUserId) {
      _snackbarMessage.value = "The group manager cannot be deleted."
      return
    }
    viewModelScope.launch {
      _isBusy.value = true
      repository.permanentlyDeleteMember(data.activeGroup, member)
        .onSuccess { count -> _snackbarMessage.value = "${member.name} and $count linked history records deleted." }
        .onFailure { err -> _snackbarMessage.value = err.localizedMessage ?: "Could not permanently delete member." }
      _isBusy.value = false
    }
  }

  private fun requireEditableContext(): Pair<MessDashboardData, MessCycle>? {
    if (currentUserId.isBlank()) {
      _snackbarMessage.value = "Unauthenticated: sign in before saving."
      return null
    }
    val data = (uiState.value as? MessUiState.Ready)?.data
    if (data == null) {
      _snackbarMessage.value = "Mess ledger is still loading. Try again in a moment."
      return null
    }
    val cycle = data.activeCycle
    if (cycle == null || cycle.id.isBlank()) {
      _snackbarMessage.value = "No active billing cycle found. Create or select a cycle in Ledger."
      return null
    }
    if (cycle.status == CycleStatus.CLOSED.name) {
      _snackbarMessage.value = "Closed cycles are locked. Switch to or start an active cycle to edit."
      return null
    }
    if (!canCurrentUserEdit(data)) {
      _snackbarMessage.value = "You don't have permission to edit meals and expenses."
      return null
    }
    return data to cycle
  }

  fun updateMealEntry(
    memberId: String,
    dateEpochDay: Long,
    lunch: Double,
    dinner: Double,
    guestMeals: Double,
  ) {
    val (data, cycle) = requireEditableContext() ?: return
    val targetMember = data.members.firstOrNull { it.id == memberId }
    if (targetMember == null) {
      _snackbarMessage.value = "Member not found in this group. Tap Sync and try again."
      return
    }
    if (targetMember.isRemoved) {
      _snackbarMessage.value = "Removed members' past meal entries are kept read-only."
      return
    }

    val safeDate =
      runCatching { MessInputValidator.validateEpochDay(dateEpochDay) }.getOrElse { err ->
        _snackbarMessage.value = err.localizedMessage ?: "Selected date is invalid."
        return
      }
    val safeL = lunch.coerceIn(0.0, 20.0)
    val safeD = dinner.coerceIn(0.0, 20.0)
    val safeG = guestMeals.coerceIn(0.0, 50.0)
    val actorName = currentActorName(data.members)
    val op =
      UpsertMealOp(
        groupId = data.activeGroup.id,
        cycleId = cycle.id,
        memberId = memberId,
        dateEpochDay = safeDate,
        lunch = safeL,
        dinner = safeD,
        guestMeals = safeG,
        targetMemberName = targetMember.name,
        actorName = actorName,
      )
    pendingStore.enqueueMeal(op)

    if (!connectivityProvider.isOnlineNow()) {
      _snackbarMessage.value = "Offline — saved meal locally. Tap Sync when online."
      return
    }

    viewModelScope.launch {
      repository
        .upsertMealEntry(
          group = data.activeGroup,
          cycleId = cycle.id,
          memberId = memberId,
          dateEpochDay = safeDate,
          lunch = safeL,
          dinner = safeD,
          guestMeals = safeG,
          targetMemberName = targetMember.name,
          actorName = actorName,
          expectedUid = currentUserId,
          activityLogId = op.logId(),
        )
        .onSuccess {
          pendingStore.removeIfMatching(op.operationId)
          _lastSyncedMillis.value = System.currentTimeMillis()
        }
        .onFailure { err ->
          val detail = formatFirestoreActionError(err, "Save meal")
          val status =
            if (err.isRetryableSyncFailure()) SyncOperationStatus.PENDING
            else SyncOperationStatus.FAILED
          pendingStore.updateStatus(op.operationId, status, detail)
          _snackbarMessage.value = detail
        }
    }
  }

  fun copyYesterdayMeals(targetEpochDay: Long) {
    if (_isBusy.value) return
    val (data, cycle) = requireEditableContext() ?: return
    val yesterday = targetEpochDay - 1L
    val yesterdayEntries = data.cycleMeals.filter { it.dateEpochDay == yesterday }
    if (yesterdayEntries.isEmpty()) {
      _snackbarMessage.value = "No meals logged on the previous day to copy."
      return
    }
    val memberNamesById = data.members.associate { it.id to it.name }
    val actorName = currentActorName(data.members)
    if (!connectivityProvider.isOnlineNow()) {
      yesterdayEntries.forEach { src ->
        pendingStore.enqueueMeal(
          UpsertMealOp(
            groupId = data.activeGroup.id,
            cycleId = cycle.id,
            memberId = src.memberId,
            dateEpochDay = targetEpochDay,
            lunch = src.lunch.coerceIn(0.0, 20.0),
            dinner = src.dinner.coerceIn(0.0, 20.0),
            guestMeals = src.guestMeals.coerceIn(0.0, 50.0),
            targetMemberName = memberNamesById[src.memberId].orEmpty(),
            actorName = actorName,
          )
        )
      }
      _snackbarMessage.value = "Offline — copied yesterday's meals locally. Tap Sync when online."
      return
    }
    viewModelScope.launch {
      try {
        _isBusy.value = true
        repository
          .applyDayPresetToMembers(
            group = data.activeGroup,
            cycleId = cycle.id,
            targetDateEpochDay = targetEpochDay,
            entriesToWrite = yesterdayEntries,
            memberNamesById = memberNamesById,
            actorName = actorName,
          )
          .onSuccess {
            _lastSyncedMillis.value = System.currentTimeMillis()
            _snackbarMessage.value = "Copied previous day's meals"
          }
          .onFailure { err ->
            if (err.isRetryableSyncFailure()) {
              yesterdayEntries.forEach { src ->
                pendingStore.enqueueMeal(
                  UpsertMealOp(
                    groupId = data.activeGroup.id,
                    cycleId = cycle.id,
                    memberId = src.memberId,
                    dateEpochDay = targetEpochDay,
                    lunch = src.lunch.coerceIn(0.0, 20.0),
                    dinner = src.dinner.coerceIn(0.0, 20.0),
                    guestMeals = src.guestMeals.coerceIn(0.0, 50.0),
                    targetMemberName = memberNamesById[src.memberId].orEmpty(),
                    actorName = actorName,
                    lastError = formatFirestoreActionError(err, "Copy meals"),
                  )
                )
              }
            }
            _snackbarMessage.value = formatFirestoreActionError(err, "Copy meals")
          }
      } finally {
        _isBusy.value = false
      }
    }
  }

  fun markStandardMealsForActiveMembers(targetEpochDay: Long) {
    if (_isBusy.value) return
    val (data, cycle) = requireEditableContext() ?: return
    val activeMembers = data.members.filter { it.isActive }
    if (activeMembers.isEmpty()) {
      _snackbarMessage.value = "No active members in this mess."
      return
    }
    val entries =
      activeMembers.map { member ->
        MealEntry(
          groupId = data.activeGroup.id,
          cycleId = cycle.id,
          memberId = member.id,
          dateEpochDay = targetEpochDay,
          lunch = 1.0,
          dinner = 1.0,
          guestMeals = 0.0,
        )
      }
    val memberNamesById = data.members.associate { it.id to it.name }
    val actorName = currentActorName(data.members)
    if (!connectivityProvider.isOnlineNow()) {
      entries.forEach { entry ->
        pendingStore.enqueueMeal(
          UpsertMealOp(
            groupId = data.activeGroup.id,
            cycleId = cycle.id,
            memberId = entry.memberId,
            dateEpochDay = targetEpochDay,
            lunch = 1.0,
            dinner = 1.0,
            guestMeals = 0.0,
            targetMemberName = memberNamesById[entry.memberId].orEmpty(),
            actorName = actorName,
          )
        )
      }
      _snackbarMessage.value = "Offline — marked L+D locally. Tap Sync when online."
      return
    }
    viewModelScope.launch {
      try {
        _isBusy.value = true
        repository
          .applyDayPresetToMembers(
            group = data.activeGroup,
            cycleId = cycle.id,
            targetDateEpochDay = targetEpochDay,
            entriesToWrite = entries,
            memberNamesById = memberNamesById,
            actorName = actorName,
          )
          .onSuccess {
            _lastSyncedMillis.value = System.currentTimeMillis()
            _snackbarMessage.value = "Marked L+D for active members"
          }
          .onFailure { err ->
            if (err.isRetryableSyncFailure()) {
              entries.forEach { entry ->
                pendingStore.enqueueMeal(
                  UpsertMealOp(
                    groupId = data.activeGroup.id,
                    cycleId = cycle.id,
                    memberId = entry.memberId,
                    dateEpochDay = targetEpochDay,
                    lunch = 1.0,
                    dinner = 1.0,
                    guestMeals = 0.0,
                    targetMemberName = memberNamesById[entry.memberId].orEmpty(),
                    actorName = actorName,
                    lastError = formatFirestoreActionError(err, "Mark standard meals"),
                  )
                )
              }
            }
            _snackbarMessage.value = formatFirestoreActionError(err, "Mark standard meals")
          }
      } finally {
        _isBusy.value = false
      }
    }
  }

  private fun resolvePayerLabel(members: List<MessMember>, paidByMemberId: String): String =
    if (paidByMemberId == MessTransaction.POOL_PAYER_ID) {
      "Mess Pool"
    } else {
      members.firstOrNull { it.id == paidByMemberId }?.name ?: "Member"
    }

  fun addTransaction(
    type: TransactionType,
    title: String,
    notes: String,
    amount: Double,
    paidByMemberId: String,
    dateEpochDay: Long,
  ) {
    val (data, cycle) = requireEditableContext() ?: return
    val cleanTitle = MessInputValidator.sanitizeSingleLine(title, 100)
    if (cleanTitle.isEmpty()) {
      _snackbarMessage.value = "Description cannot be empty."
      return
    }
    if (!amount.isFinite() || amount <= 0.0 || amount > 10_000_000.0) {
      _snackbarMessage.value = "Amount must be greater than zero."
      return
    }
    val safeDate =
      runCatching { MessInputValidator.validateEpochDay(dateEpochDay) }.getOrElse { err ->
        _snackbarMessage.value = err.localizedMessage ?: "Selected date is invalid."
        return
      }
    val actorName = currentActorName(data.members)
    val payerLabel = resolvePayerLabel(data.members, paidByMemberId)
    val op =
      AddTransactionOp(
        groupId = data.activeGroup.id,
        cycleId = cycle.id,
        typeName = type.name,
        title = cleanTitle,
        notes = MessInputValidator.sanitizeNotes(notes, 300),
        amount = amount,
        paidByMemberId = paidByMemberId,
        dateEpochDay = safeDate,
        actorName = actorName,
        targetMemberName = payerLabel,
      )
    pendingStore.enqueueTransaction(op)

    if (!connectivityProvider.isOnlineNow()) {
      _snackbarMessage.value = "Offline — saved ${type.label} locally. Tap Sync when online."
      return
    }

    viewModelScope.launch {
      try {
        _isBusy.value = true
        repository
          .addTransaction(
            group = data.activeGroup,
            cycleId = cycle.id,
            type = type,
            title = cleanTitle,
            notes = op.notes,
            amount = amount,
            paidByMemberId = paidByMemberId,
            dateEpochDay = safeDate,
            actorName = actorName,
            targetMemberName = payerLabel,
            expectedUid = currentUserId,
            txId = op.txId(),
            activityLogId = op.logId(),
          )
          .onSuccess {
            pendingStore.removeIfMatching(op.operationId)
            _lastSyncedMillis.value = System.currentTimeMillis()
            _snackbarMessage.value = "${type.label} recorded"
          }
          .onFailure { err ->
            val detail = formatFirestoreActionError(err, "Save ${type.label}")
            val status =
              if (err.isRetryableSyncFailure()) SyncOperationStatus.PENDING
              else SyncOperationStatus.FAILED
            pendingStore.updateStatus(op.operationId, status, detail)
            _snackbarMessage.value = detail
          }
      } finally {
        _isBusy.value = false
      }
    }
  }

  fun addBulkBazaarTransactions(
    items: List<BulkBazaarItem>,
    sharedNotes: String,
    paidByMemberId: String,
    dateEpochDay: Long,
  ) {
    val (data, cycle) = requireEditableContext() ?: return
    val validItems =
      items
        .map { it.copy(title = MessInputValidator.sanitizeSingleLine(it.title, 100)) }
        .filter { it.title.isNotEmpty() && it.amount.isFinite() && it.amount > 0.0 && it.amount <= 10_000_000.0 }
    if (validItems.isEmpty()) {
      _snackbarMessage.value = "Add at least one bazaar item with an amount."
      return
    }
    val safeDate =
      runCatching { MessInputValidator.validateEpochDay(dateEpochDay) }.getOrElse { err ->
        _snackbarMessage.value = err.localizedMessage ?: "Selected date is invalid."
        return
      }
    val total = validItems.sumOf { it.amount }
    val actorName = currentActorName(data.members)
    val payerLabel = resolvePayerLabel(data.members, paidByMemberId)
    val op =
      AddBulkBazaarOp(
        groupId = data.activeGroup.id,
        cycleId = cycle.id,
        items = validItems,
        sharedNotes = MessInputValidator.sanitizeNotes(sharedNotes, 300),
        paidByMemberId = paidByMemberId,
        dateEpochDay = safeDate,
        actorName = actorName,
        targetMemberName = payerLabel,
      )
    pendingStore.enqueueBulkBazaar(op)

    if (!connectivityProvider.isOnlineNow()) {
      _snackbarMessage.value = "Offline — saved ${validItems.size} bazaar item(s) locally. Tap Sync when online."
      return
    }

    viewModelScope.launch {
      try {
        _isBusy.value = true
        repository
          .addBulkBazaarTransactions(
            group = data.activeGroup,
            cycleId = cycle.id,
            items = validItems,
            sharedNotes = op.sharedNotes,
            paidByMemberId = paidByMemberId,
            dateEpochDay = safeDate,
            actorName = actorName,
            targetMemberName = payerLabel,
            expectedUid = currentUserId,
            opIdPrefix = op.operationId,
          )
          .onSuccess { count ->
            pendingStore.removeIfMatching(op.operationId)
            _lastSyncedMillis.value = System.currentTimeMillis()
            val formatted = MessCalculator.formatAmount(total, data.activeGroup.currencySymbol)
            _snackbarMessage.value = "Saved $count bazaar items ($formatted)"
          }
          .onFailure { err ->
            val detail = formatFirestoreActionError(err, "Bulk Bazaar save")
            val status =
              if (err.isRetryableSyncFailure()) SyncOperationStatus.PENDING
              else SyncOperationStatus.FAILED
            pendingStore.updateStatus(op.operationId, status, detail)
            _snackbarMessage.value = detail
          }
      } finally {
        _isBusy.value = false
      }
    }
  }

  fun deleteTransaction(txId: String) {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return
    if (data.activeCycle?.status == CycleStatus.CLOSED.name) {
      _snackbarMessage.value = "Closed cycles cannot be modified."
      return
    }
    if (!canCurrentUserEdit(data)) {
      _snackbarMessage.value = "You don't have permission to edit meals and expenses."
      return
    }
    val targetTx = data.allGroupTransactions.firstOrNull { it.id == txId }
    if (targetTx != null && !isCurrentUserManager(data) && targetTx.createdByUid != data.currentUserId) {
      _snackbarMessage.value = "Only the creator or group manager can delete this entry."
      return
    }
    val actorName = currentActorName(data.members)
    val currency = data.activeGroup.currencySymbol.ifBlank { "৳" }
    viewModelScope.launch {
      repository
        .deleteTransaction(
          groupId = data.activeGroup.id,
          txId = txId,
          actorName = actorName,
          currencySymbol = currency,
          groupMemberUids = data.activeGroup.memberUids,
        )
        .onSuccess { _snackbarMessage.value = "Entry deleted" }
        .onFailure { err -> _snackbarMessage.value = err.localizedMessage ?: "Delete failed." }
    }
  }

  fun settleMemberBalance(standing: MemberStanding) {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return
    val cycle = data.activeCycle ?: return
    if (cycle.status == CycleStatus.CLOSED.name) {
      _snackbarMessage.value = "Cycle is closed."
      return
    }
    val absAmount = kotlin.math.abs(standing.netBalance)
    if (absAmount < 0.01) return
    val isRefund = standing.netBalance > 0.0
    val marker =
      if (isRefund) MessTransaction.SETTLEMENT_REFUND_OUT else MessTransaction.SETTLEMENT_DUE_IN
    val title =
      if (isRefund) "Refund to ${standing.member.name}" else "Due Paid by ${standing.member.name}"
    if (!canCurrentUserEdit(data)) {
      _snackbarMessage.value = "You don't have permission to edit meals and expenses."
      return
    }
    val actorName = currentActorName(data.members)
    viewModelScope.launch {
      _isBusy.value = true
      repository
        .addTransaction(
          group = data.activeGroup,
          cycleId = cycle.id,
          type = TransactionType.SETTLEMENT,
          title = title,
          notes = "$marker · Cycle settlement",
          amount = kotlin.math.round(absAmount * 100.0) / 100.0,
          paidByMemberId = standing.member.id,
          dateEpochDay = LocalDate.now().toEpochDay(),
          actorName = actorName,
          targetMemberName = standing.member.name,
        )
        .onSuccess { _snackbarMessage.value = "Settled ${standing.member.name}'s balance" }
        .onFailure { err -> _snackbarMessage.value = err.localizedMessage ?: "Settlement failed." }
      _isBusy.value = false
    }
  }

  private fun isCurrentUserManager(data: MessDashboardData): Boolean =
    data.activeGroup.ownerUid == data.currentUserId &&
      data.members.any { it.linkedUid == data.currentUserId && it.role == MemberRole.MANAGER.name }

  fun unlockCycle(cycleId: String) {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return
    if (!isCurrentUserManager(data)) {
      _snackbarMessage.value = "Only the group manager can unlock cycles."
      return
    }
    viewModelScope.launch {
      _isBusy.value = true
      repository.unlockCycle(data.activeGroup.id, cycleId)
        .onSuccess { _snackbarMessage.value = "Cycle unlocked. The manager can edit it now." }
        .onFailure { err -> _snackbarMessage.value = err.localizedMessage ?: "Could not unlock this cycle." }
      _isBusy.value = false
    }
  }

  fun resetGroupData() {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return
    if (!isCurrentUserManager(data)) {
      _snackbarMessage.value = "Only the group manager can reset group data."
      return
    }
    viewModelScope.launch {
      _isBusy.value = true
      repository.resetGroupData(data.activeGroup.id)
        .onSuccess { _snackbarMessage.value = "Group data reset. Members and profile photos were kept." }
        .onFailure { err -> _snackbarMessage.value = err.localizedMessage ?: "Could not reset group data." }
      _isBusy.value = false
    }
  }

  fun switchCycle(cycleId: String) {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return
    viewedCycleByGroupId.value = viewedCycleByGroupId.value + (data.activeGroup.id to cycleId)
    if (canCurrentUserEdit(data)) {
      viewModelScope.launch {
        repository.switchActiveCycle(data.activeGroup.id, cycleId).onFailure { err ->
          _snackbarMessage.value = err.localizedMessage ?: "Failed to switch cycle."
        }
      }
    }
  }

  fun startNewCycle(
    cycleMode: CycleMode,
    closeCurrentCycle: Boolean,
    rolloverPositiveBalances: Boolean,
    startDateEpochDay: Long? = null,
    endDateEpochDay: Long? = null,
  ) {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return
    if (!canCurrentUserEdit(data)) {
      _snackbarMessage.value = "You don't have permission to create billing cycles."
      return
    }
    val resolvedStart =
      startDateEpochDay
        ?: CycleDatePolicy.defaultStartEpochDay(data.cycles, data.activeCycle)
    val resolvedEnd =
      endDateEpochDay
        ?: CycleDatePolicy.defaultEndEpochDay(resolvedStart, cycleMode)
    val rangeError = CycleDatePolicy.validateRange(resolvedStart, resolvedEnd, data.cycles)
    if (rangeError != null) {
      _snackbarMessage.value = rangeError
      return
    }
    val prevCycle = data.activeCycle
    val referenceDate = LocalDate.ofEpochDay(resolvedStart)
    val carryBalances =
      if (rolloverPositiveBalances) {
        data.summary.standings
          .filter { it.netBalance > 0.5 }
          .associate { it.member.id to (kotlin.math.round(it.netBalance * 100.0) / 100.0) }
      } else {
        emptyMap()
      }

    viewModelScope.launch {
      _isBusy.value = true
      repository
        .createCycle(
          group = data.activeGroup,
          cycleMode = cycleMode,
          referenceDate = referenceDate,
          closePreviousCycleId = if (closeCurrentCycle) prevCycle?.id else null,
          carryForwardBalances = carryBalances,
          startDateEpochDay = resolvedStart,
          endDateEpochDay = resolvedEnd,
        )
        .onSuccess {
          viewedCycleByGroupId.value = viewedCycleByGroupId.value - data.activeGroup.id
          _snackbarMessage.value =
            "New cycle started (${CycleDatePolicy.formatRange(resolvedStart, resolvedEnd)})"
        }
        .onFailure { err -> _snackbarMessage.value = err.localizedMessage ?: "Could not start cycle." }
      _isBusy.value = false
    }
  }

  fun updateGroupSettings(
    name: String,
    currencySymbol: String,
    cycleMode: CycleMode,
    weekStartDay: Int,
    customWeekStartEpochDay: Long,
  ) {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return
    if (!isCurrentUserManager(data)) {
      _snackbarMessage.value = "Only the group manager can update mess settings."
      return
    }
    viewModelScope.launch {
      _isBusy.value = true
      repository
        .updateGroupSettings(data.activeGroup, name, currencySymbol, cycleMode, weekStartDay, customWeekStartEpochDay)
        .onSuccess { _snackbarMessage.value = "Mess settings updated" }
        .onFailure { err -> _snackbarMessage.value = err.localizedMessage ?: "Update failed." }
      _isBusy.value = false
    }
  }

  fun regenerateInviteCode() {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return
    if (!isCurrentUserManager(data)) {
      _snackbarMessage.value = "Only the group manager can rotate the invite code."
      return
    }
    viewModelScope.launch {
      _isBusy.value = true
      repository.regenerateInviteCode(data.activeGroup)
        .onSuccess { _snackbarMessage.value = "Invite code rotated. Share the new code from Ledger." }
        .onFailure { err -> _snackbarMessage.value = err.localizedMessage ?: "Could not rotate invite code." }
      _isBusy.value = false
    }
  }

  fun openDownloadSheet(
    initialFormat: ReportFormat = ReportFormat.XLSX,
    initialScope: ExportScope = ExportScope.CURRENT_MONTH,
  ) {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return
    if (data.activeCycle == null && data.allGroupMeals.isEmpty() && data.allGroupTransactions.isEmpty()) {
      _snackbarMessage.value = "Start or select a billing cycle first."
      return
    }
    if (_downloadState.value !is DownloadUiState.InProgress) {
      _downloadState.value = DownloadUiState.ReadyToDownload(initialFormat, initialScope)
    }
  }

  fun buildSuggestedFileName(format: ReportFormat, scope: ExportScope): String {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return "MessExpense.${format.extension}"
    val snapshot =
      ReportDownloader.buildScopedSnapshot(
        scope = scope,
        activeCycle = data.activeCycle,
        members = data.members,
        allGroupMeals = data.allGroupMeals,
        allGroupTransactions = data.allGroupTransactions,
      )
    return ReportDownloader.buildDefaultFileName(
      groupName = data.activeGroup.name,
      periodTitle = snapshot.periodTitle,
      format = format,
      scope = scope,
    )
  }

  fun startDirectDownload(context: Context, format: ReportFormat, scope: ExportScope) {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return
    val cycle = data.activeCycle ?: MessCycle(groupId = data.activeGroup.id, label = "Monthly Report")
    val appContext = context.applicationContext
    val snapshot =
      ReportDownloader.buildScopedSnapshot(
        scope = scope,
        activeCycle = data.activeCycle,
        members = data.members,
        allGroupMeals = data.allGroupMeals,
        allGroupTransactions = data.allGroupTransactions,
      )
    val fileName =
      ReportDownloader.buildDefaultFileName(
        groupName = data.activeGroup.name,
        periodTitle = snapshot.periodTitle,
        format = format,
        scope = scope,
      )

    activeDownloadJob?.cancel()
    _downloadState.value =
      DownloadUiState.InProgress(
        format = format,
        scope = scope,
        fileName = fileName,
        progress = 0.04f,
        statusText = "Starting download…",
      )

    activeDownloadJob =
      viewModelScope.launch {
        try {
          val result =
            ReportDownloader.downloadToPublicDownloads(
              context = appContext,
              fileName = fileName,
              format = format,
              group = data.activeGroup,
              cycle = cycle,
              snapshot = snapshot,
            ) { update ->
              val streaming = update.phase as? DownloadPhase.Streaming
              val currentInProgress = _downloadState.value as? DownloadUiState.InProgress
              _downloadState.value =
                DownloadUiState.InProgress(
                  format = format,
                  scope = scope,
                  fileName = fileName,
                  progress = update.progress,
                  statusText = update.statusText,
                  bytesWritten = streaming?.bytesWritten ?: currentInProgress?.bytesWritten ?: 0L,
                  totalBytes = streaming?.totalBytes ?: currentInProgress?.totalBytes ?: 0L,
                )
            }
          _downloadState.value = DownloadUiState.Completed(result)
          _snackbarMessage.value = "Saved ${result.fileName} to ${result.locationLabel}"
        } catch (cancel: CancellationException) {
          _downloadState.value = DownloadUiState.Hidden
          _snackbarMessage.value = "Download cancelled"
          throw cancel
        } catch (err: Throwable) {
          Log.w(TAG, "Direct download failed: ${err.javaClass.simpleName}")
          _downloadState.value =
            DownloadUiState.Failed(
              format = format,
              scope = scope,
              message = err.localizedMessage ?: "Failed to save report to Downloads.",
            )
        } finally {
          activeDownloadJob = null
        }
      }
  }

  fun startSafDownload(context: Context, targetUri: Uri, format: ReportFormat, scope: ExportScope) {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return
    val cycle = data.activeCycle ?: MessCycle(groupId = data.activeGroup.id, label = "Monthly Report")
    val appContext = context.applicationContext
    val snapshot =
      ReportDownloader.buildScopedSnapshot(
        scope = scope,
        activeCycle = data.activeCycle,
        members = data.members,
        allGroupMeals = data.allGroupMeals,
        allGroupTransactions = data.allGroupTransactions,
      )
    val fileName =
      ReportDownloader.buildDefaultFileName(
        groupName = data.activeGroup.name,
        periodTitle = snapshot.periodTitle,
        format = format,
        scope = scope,
      )

    activeDownloadJob?.cancel()
    _downloadState.value =
      DownloadUiState.InProgress(
        format = format,
        scope = scope,
        fileName = fileName,
        progress = 0.04f,
        statusText = "Starting download…",
      )

    activeDownloadJob =
      viewModelScope.launch {
        try {
          val result =
            ReportDownloader.downloadToSafUri(
              context = appContext,
              targetUri = targetUri,
              fileName = fileName,
              format = format,
              group = data.activeGroup,
              cycle = cycle,
              snapshot = snapshot,
            ) { update ->
              val streaming = update.phase as? DownloadPhase.Streaming
              val currentInProgress = _downloadState.value as? DownloadUiState.InProgress
              _downloadState.value =
                DownloadUiState.InProgress(
                  format = format,
                  scope = scope,
                  fileName = fileName,
                  progress = update.progress,
                  statusText = update.statusText,
                  bytesWritten = streaming?.bytesWritten ?: currentInProgress?.bytesWritten ?: 0L,
                  totalBytes = streaming?.totalBytes ?: currentInProgress?.totalBytes ?: 0L,
                )
            }
          _downloadState.value = DownloadUiState.Completed(result)
          _snackbarMessage.value = "Exported ${result.fileName}"
        } catch (cancel: CancellationException) {
          _downloadState.value = DownloadUiState.Hidden
          _snackbarMessage.value = "Download cancelled"
          throw cancel
        } catch (err: Throwable) {
          Log.w(TAG, "SAF download failed: ${err.javaClass.simpleName}")
          _downloadState.value =
            DownloadUiState.Failed(
              format = format,
              scope = scope,
              message = err.localizedMessage ?: "Failed to save report.",
            )
        } finally {
          activeDownloadJob = null
        }
      }
  }

  fun cancelDownload() {
    activeDownloadJob?.cancel()
    activeDownloadJob = null
    _downloadState.value = DownloadUiState.Hidden
    _snackbarMessage.value = "Download cancelled"
  }

  fun dismissDownloadSheet() {
    if (_downloadState.value !is DownloadUiState.InProgress) {
      _downloadState.value = DownloadUiState.Hidden
    }
  }

  fun importXlsxFromStream(openStream: () -> InputStream?) {
    val data = (uiState.value as? MessUiState.Ready)?.data ?: return
    if (!canCurrentUserEdit(data)) {
      _snackbarMessage.value = "You don't have permission to import meals and expenses."
      return
    }
    val cycle = data.activeCycle ?: return
    if (cycle.status == CycleStatus.CLOSED.name) {
      _snackbarMessage.value = "Cannot import into a closed cycle."
      return
    }
    viewModelScope.launch {
      _isBusy.value = true
      val parsed =
        withContext(Dispatchers.IO) {
          runCatching {
            val stream = openStream() ?: error("Could not open selected file.")
            stream.use { XlsxCodec.readWorkbook(it) }
          }
        }
      parsed
        .onSuccess { workbook ->
          if (workbook.meals.isEmpty() && workbook.transactions.isEmpty()) {
            _isBusy.value = false
            _snackbarMessage.value = "No meal or transaction rows found in .xlsx file."
            return@onSuccess
          }
          repository
            .importWorkbookIntoCycle(data.activeGroup, cycle.id, data.members, workbook)
            .onSuccess { (mealsCount, txCount) ->
              _snackbarMessage.value = "Imported $mealsCount meal rows & $txCount transactions"
            }
            .onFailure { err ->
              _snackbarMessage.value = err.localizedMessage ?: "Import failed."
            }
          _isBusy.value = false
        }
        .onFailure { err ->
          _isBusy.value = false
          _snackbarMessage.value = err.localizedMessage ?: "Invalid .xlsx workbook."
        }
    }
  }

  private companion object {
    const val TAG = "MessViewModel"
  }
}
