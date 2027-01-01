package com.example.data.repository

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
import com.example.domain.BulkBazaarItem
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow

interface MessRepositoryApi {
  fun observeUserProfile(uid: String): Flow<UserProfile?>

  suspend fun ensureUserProfile(displayName: String, email: String): Result<Unit>

  suspend fun setActiveGroupId(groupId: String): Result<Unit>

  fun observeUserGroups(uid: String): Flow<List<MessGroup>>

  fun observeGroupCycles(groupId: String, uid: String): Flow<List<MessCycle>>

  fun observeGroupMembers(groupId: String, uid: String): Flow<List<MessMember>>

  fun observeGroupMealEntries(groupId: String, uid: String): Flow<List<MealEntry>>

  fun observeGroupTransactions(groupId: String, uid: String): Flow<List<MessTransaction>>

  fun observeGroupActivityLogs(groupId: String, uid: String): Flow<List<MessActivityLog>>

  suspend fun wakeNetworkAndRefreshAuth(expectedUid: String? = null): Result<Unit>

  suspend fun syncFromServer(activeGroupId: String?, expectedUid: String? = null): Result<Unit>

  suspend fun fetchUserGroupsFromServer(expectedUid: String? = null): List<MessGroup>

  suspend fun createMessGroup(
    name: String,
    currencySymbol: String,
    cycleMode: CycleMode,
    creatorMemberName: String,
    initialMemberNames: List<String> = emptyList(),
  ): Result<String>

  suspend fun joinMessGroupByInviteCode(
    rawInviteCode: String,
    memberDisplayName: String,
  ): Result<String>

  suspend fun propagateMemberUidsIfNeeded(
    group: MessGroup,
    cycles: List<MessCycle>,
    members: List<MessMember>,
    meals: List<MealEntry>,
    transactions: List<MessTransaction>,
    activityLogs: List<MessActivityLog> = emptyList(),
  )

  suspend fun addMember(
    group: MessGroup,
    name: String,
    role: MemberRole = MemberRole.MEMBER,
  ): Result<String>

  suspend fun updateMyProfileName(
    groupId: String?,
    member: MessMember?,
    newName: String,
    expectedUid: String? = null,
    serverTimeoutMs: Long = 10_000L,
  ): Result<Unit>

  suspend fun mergeDuplicateMembers(
    group: MessGroup,
    canonicalMemberId: String,
    duplicateMemberId: String,
  ): Result<Int>

  suspend fun updateMyMemberPhoto(
    groupId: String,
    member: MessMember,
    avatarBase64: String?,
  ): Result<Unit>

  suspend fun updateMemberEditPermission(
    group: MessGroup,
    member: MessMember,
    canEdit: Boolean,
  ): Result<Unit>

  suspend fun updateMemberActive(
    groupId: String,
    member: MessMember,
    isActive: Boolean,
  ): Result<Unit>

  suspend fun permanentlyDeleteMember(group: MessGroup, member: MessMember): Result<Int>

  suspend fun removeMember(group: MessGroup, member: MessMember): Result<Unit>

  suspend fun regenerateInviteCode(group: MessGroup): Result<String>

  suspend fun upsertMealEntry(
    group: MessGroup,
    cycleId: String,
    memberId: String,
    dateEpochDay: Long,
    lunch: Double,
    dinner: Double,
    guestMeals: Double,
    targetMemberName: String = "",
    actorName: String = "",
    expectedUid: String? = null,
    activityLogId: String? = null,
    checkIfLogExistsOnServer: Boolean = false,
    serverTimeoutMs: Long = MessRepository.DEFAULT_WRITE_TIMEOUT_MS,
  ): Result<Unit>

  suspend fun applyDayPresetToMembers(
    group: MessGroup,
    cycleId: String,
    targetDateEpochDay: Long,
    entriesToWrite: List<MealEntry>,
    memberNamesById: Map<String, String> = emptyMap(),
    actorName: String = "",
  ): Result<Unit>

  suspend fun addTransaction(
    group: MessGroup,
    cycleId: String,
    type: TransactionType,
    title: String,
    notes: String,
    amount: Double,
    paidByMemberId: String,
    dateEpochDay: Long,
    actorName: String = "",
    targetMemberName: String = "",
    expectedUid: String? = null,
    txId: String? = null,
    activityLogId: String? = null,
    checkIfAlreadyExists: Boolean = false,
    serverTimeoutMs: Long = MessRepository.DEFAULT_WRITE_TIMEOUT_MS,
  ): Result<String>

  suspend fun addBulkBazaarTransactions(
    group: MessGroup,
    cycleId: String,
    items: List<BulkBazaarItem>,
    sharedNotes: String,
    paidByMemberId: String,
    dateEpochDay: Long,
    actorName: String = "",
    targetMemberName: String = "",
    expectedUid: String? = null,
    opIdPrefix: String? = null,
    checkIfAlreadyExists: Boolean = false,
    serverTimeoutMs: Long = MessRepository.DEFAULT_WRITE_TIMEOUT_MS,
  ): Result<Int>

  suspend fun deleteTransaction(
    groupId: String,
    txId: String,
    actorName: String = "",
    currencySymbol: String = "৳",
    groupMemberUids: List<String>? = null,
  ): Result<Unit>

  suspend fun unlockCycle(groupId: String, cycleId: String): Result<Unit>

  suspend fun resetGroupData(groupId: String): Result<Unit>

  suspend fun switchActiveCycle(groupId: String, cycleId: String): Result<Unit>

  suspend fun createCycle(
    group: MessGroup,
    cycleMode: CycleMode,
    referenceDate: LocalDate,
    closePreviousCycleId: String? = null,
    carryForwardBalances: Map<String, Double> = emptyMap(),
    startDateEpochDay: Long? = null,
    endDateEpochDay: Long? = null,
  ): Result<String>

  suspend fun updateGroupSettings(
    group: MessGroup,
    name: String,
    currencySymbol: String,
    cycleMode: CycleMode,
    weekStartDay: Int = group.weekStartDay,
    customWeekStartEpochDay: Long = group.customWeekStartEpochDay,
  ): Result<Unit>

  suspend fun importWorkbookIntoCycle(
    group: MessGroup,
    cycleId: String,
    existingMembers: List<MessMember>,
    imported: ImportedWorkbookData,
  ): Result<Pair<Int, Int>>
}
