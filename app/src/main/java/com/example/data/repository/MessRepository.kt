package com.example.data.repository

import android.content.Context
import android.util.Log
import com.example.R
import com.example.data.OperationType
import com.example.data.export.ImportedMemberRow
import com.example.data.export.ImportedWorkbookData
import com.example.domain.MemberDuplicatePolicy
import com.example.data.handleFirestoreError
import com.example.data.unwrapFirestoreException
import com.example.security.MessInputValidator
import com.example.security.SecurityAuditLogger
import com.example.data.model.ActivityAction
import com.example.data.model.ActivityCategory
import com.example.data.model.CycleMode
import com.example.data.model.CycleStatus
import com.example.data.model.MealEntry
import com.example.data.model.MemberRole
import com.example.data.model.MessActivityLog
import com.example.data.model.MessCycle
import com.example.data.model.MessGroup
import com.example.data.model.MessInvite
import com.example.data.model.MessMember
import com.example.data.model.MessTransaction
import com.example.data.model.TransactionType
import com.example.data.model.UserProfile
import com.example.domain.BulkBazaarItem
import com.example.domain.CycleDatePolicy
import com.example.domain.MessCalculator
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.auth.userProfileChangeRequest
import com.google.firebase.firestore.DocumentSnapshot.ServerTimestampBehavior
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.snapshots
import java.security.SecureRandom
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

class MessRepository(
  private val db: FirebaseFirestore,
  private val auth: FirebaseAuth = Firebase.auth,
) : MessRepositoryApi {
  constructor(context: Context) : this(
    FirebaseFirestore.getInstance(
      context.applicationContext.getString(R.string.firestore_database_id)
    ),
    Firebase.auth,
  )

  private val mealWriteMutex = Mutex()

  /**
   * Reads a meal row from the local cache first so edits to a previously synced row can proceed
   * offline. If the row is absent from cache, only a server read can prove that it is safe to
   * create; an offline cache miss must not be mistaken for a new row and overwrite remote data.
   */
  internal suspend fun readMealDocumentForEdit(
    docRef: DocumentReference,
    serverTimeoutMs: Long = DEFAULT_WRITE_TIMEOUT_MS,
  ): DocumentSnapshot {
    val cached =
      try {
        docRef.get(Source.CACHE).await()
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        // A cache miss is normal for a row that has not been read on this device yet.
        // Fall through to the server; never treat it as proof the row does not exist.
        null
      }
    if (cached?.exists() == true) return cached

    return try {
      withTimeout(serverTimeoutMs) {
        docRef.get(Source.SERVER).await()
      }
    } catch (e: TimeoutCancellationException) {
      throw IllegalStateException(
        "UNAVAILABLE: This meal isn't in the offline cache. Reconnect to confirm its current value before editing; no changes were saved.",
        e,
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      var cause: Throwable? = e
      var isOffline = false
      while (cause != null) {
        if (
          (cause is FirebaseFirestoreException &&
            cause.code == FirebaseFirestoreException.Code.UNAVAILABLE) ||
            cause.message?.contains("offline", ignoreCase = true) == true
        ) {
          isOffline = true
          break
        }
        cause = cause.cause
      }
      if (isOffline) {
        throw IllegalStateException(
          "UNAVAILABLE: This meal isn't in the offline cache. Reconnect to confirm its current value before editing; no changes were saved.",
          e,
        )
      }
      throw e
    }
  }

  private fun requireUserId(expectedUid: String? = null): String {
    val user =
      auth.currentUser
        ?: throw IllegalStateException("Unauthenticated: sign in before accessing Firestore.")
    if (user.isAnonymous) {
      throw IllegalStateException("Unauthenticated: anonymous sessions cannot write to shared ledgers.")
    }
    if (!expectedUid.isNullOrBlank() && user.uid != expectedUid) {
      throw IllegalStateException("Unauthenticated: signed-in account changed. Please sign in again.")
    }
    return user.uid
  }

  override suspend fun wakeNetworkAndRefreshAuth(expectedUid: String?): Result<Unit> = runCatching {
    requireUserId(expectedUid)
    runCatching {
      withTimeout(4_000L) {
        auth.currentUser?.getIdToken(false)?.await()
      }
    }.onFailure { if (it is CancellationException && it !is TimeoutCancellationException) throw it }
    runCatching {
      withTimeout(2_500L) {
        db.enableNetwork().await()
      }
    }.onFailure { if (it is CancellationException && it !is TimeoutCancellationException) throw it }
    Unit
  }

  private suspend fun resolveFreshMemberUids(group: MessGroup): List<String>? =
    runCatching {
      withTimeout(4_000L) {
        db.collection("messGroups").document(group.id).get(Source.SERVER).await()
          .toObject(MessGroup::class.java)
          ?.memberUids
          ?.takeIf { it.isNotEmpty() }
      }
    }.onFailure { if (it is CancellationException && it !is TimeoutCancellationException) throw it }.getOrNull()

  private suspend fun serverDocExists(docRef: DocumentReference): Boolean =
    runCatching {
      withTimeout(3_000L) { docRef.get(Source.SERVER).await().exists() }
    }.onFailure { if (it is CancellationException && it !is TimeoutCancellationException) throw it }.getOrDefault(false)

  override fun observeUserProfile(uid: String): Flow<UserProfile?> = flow {
    val cleanUid = MessInputValidator.requireValidId(uid, "user")
    val docRef = db.collection("users").document(cleanUid)
    emitAll(
      docRef
        .snapshots()
        .map { snapshot ->
          if (snapshot.exists()) {
            snapshot.toObject(UserProfile::class.java, ServerTimestampBehavior.ESTIMATE)
          } else {
            null
          }
        }
        .catch { error ->
          if (error is CancellationException && error.cause == null) throw error
          if (auth.currentUser?.uid == uid) {
            handleFirestoreError(error, OperationType.GET, docRef.path)
          }
          throw error
        }
    )
  }

  override suspend fun ensureUserProfile(
    displayName: String,
    email: String,
  ): Result<Unit> = runCatching {
    val uid = MessInputValidator.requireValidId(requireUserId(), "user")
    val docRef = db.collection("users").document(uid)
    val cleanEmail = MessInputValidator.normalizeEmailInput(email)
    val cleanName =
      MessInputValidator.sanitizeSingleLine(
        displayName.ifBlank { cleanEmail.substringBefore("@").ifBlank { "Mess Member" } },
        80,
      ).ifBlank { "Mess Member" }
    try {
      val existing =
        try {
          withTimeout(DEFAULT_WRITE_TIMEOUT_MS) { docRef.get(Source.SERVER).await() }
        } catch (e: CancellationException) {
          if (e !is TimeoutCancellationException) throw e
          docRef.get().await()
        } catch (_: Exception) {
          docRef.get().await()
        }
      if (!existing.exists()) {
        val payload =
          mapOf(
            "userId" to uid,
            "displayName" to cleanName,
            "email" to cleanEmail,
            "activeGroupId" to "",
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        docRef.set(payload).await()
      } else {
        val existingName = existing.getString("displayName")?.trim().orEmpty()
        val resolvedName =
          MessInputValidator.sanitizeSingleLine(
            existingName.ifBlank { displayName.trim() }.ifBlank { cleanName },
            80,
          ).ifBlank { "Mess Member" }
        val payload =
          mapOf(
            "displayName" to resolvedName,
            "email" to cleanEmail,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        docRef.set(payload, SetOptions.merge()).await()
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, docRef.path)
      throw e
    }
  }

  override suspend fun setActiveGroupId(groupId: String): Result<Unit> = runCatching {
    val uid = requireUserId()
    val cleanGroupId = MessInputValidator.requireValidOptionalId(groupId, "group")
    if (cleanGroupId.isNotEmpty()) {
      val groupSnap = db.collection("messGroups").document(cleanGroupId).get().await()
      val targetGroup = groupSnap.toObject(MessGroup::class.java)
      require(targetGroup != null && uid in targetGroup.memberUids) {
        "You can only switch to a mess group you belong to."
      }
    }
    val docRef = db.collection("users").document(uid)
    try {
      docRef.update(mapOf("activeGroupId" to cleanGroupId, "updatedAt" to FieldValue.serverTimestamp())).await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, docRef.path)
      throw e
    }
  }

  override fun observeUserGroups(uid: String): Flow<List<MessGroup>> = flow {
    val cleanUid = MessInputValidator.requireValidId(uid, "user")
    val path = "messGroups"
    emitAll(
      db.collection(path)
        .whereArrayContains("memberUids", cleanUid)
        .snapshots()
        .map { snapshot ->
          snapshot.toObjects(MessGroup::class.java, ServerTimestampBehavior.ESTIMATE)
        }
        .catch { error ->
          if (error is CancellationException && error.cause == null) throw error
          if (auth.currentUser?.uid == uid) {
            handleFirestoreError(error, OperationType.LIST, path)
          }
          throw error
        }
    )
  }

  override fun observeGroupCycles(groupId: String, uid: String): Flow<List<MessCycle>> = flow {
    val cleanGroupId = MessInputValidator.requireValidId(groupId, "group")
    MessInputValidator.requireValidId(uid, "user")
    val path = "messGroups/$cleanGroupId/cycles"
    emitAll(
      db.collection("messGroups")
        .document(cleanGroupId)
        .collection("cycles")
        .snapshots()
        .map { snapshot ->
          snapshot
            .toObjects(MessCycle::class.java, ServerTimestampBehavior.ESTIMATE)
            .sortedByDescending { it.startDateEpochDay }
        }
        .catch { error ->
          if (error is CancellationException && error.cause == null) throw error
          if (auth.currentUser?.uid == uid) {
            handleFirestoreError(error, OperationType.LIST, path)
          }
          throw error
        }
    )
  }

  override fun observeGroupMembers(groupId: String, uid: String): Flow<List<MessMember>> = flow {
    val cleanGroupId = MessInputValidator.requireValidId(groupId, "group")
    MessInputValidator.requireValidId(uid, "user")
    val path = "messGroups/$cleanGroupId/members"
    emitAll(
      db.collection("messGroups")
        .document(cleanGroupId)
        .collection("members")
        .snapshots()
        .map { snapshot ->
          snapshot
            .toObjects(MessMember::class.java, ServerTimestampBehavior.ESTIMATE)
            .sortedWith(
              compareBy<MessMember> { it.role != MemberRole.MANAGER.name }
                .thenBy { it.name }
                .thenBy { it.id }
            )
        }
        .catch { error ->
          if (error is CancellationException && error.cause == null) throw error
          if (auth.currentUser?.uid == uid) {
            handleFirestoreError(error, OperationType.LIST, path)
          }
          throw error
        }
    )
  }

  override fun observeGroupMealEntries(groupId: String, uid: String): Flow<List<MealEntry>> = flow {
    val cleanGroupId = MessInputValidator.requireValidId(groupId, "group")
    MessInputValidator.requireValidId(uid, "user")
    val path = "messGroups/$cleanGroupId/mealEntries"
    emitAll(
      db.collection("messGroups")
        .document(cleanGroupId)
        .collection("mealEntries")
        .snapshots()
        .map { snapshot ->
          snapshot.toObjects(MealEntry::class.java, ServerTimestampBehavior.ESTIMATE)
        }
        .catch { error ->
          if (error is CancellationException && error.cause == null) throw error
          if (auth.currentUser?.uid == uid) {
            handleFirestoreError(error, OperationType.LIST, path)
          }
          throw error
        }
    )
  }

  override fun observeGroupTransactions(groupId: String, uid: String): Flow<List<MessTransaction>> = flow {
    val cleanGroupId = MessInputValidator.requireValidId(groupId, "group")
    MessInputValidator.requireValidId(uid, "user")
    val path = "messGroups/$cleanGroupId/transactions"
    emitAll(
      db.collection("messGroups")
        .document(cleanGroupId)
        .collection("transactions")
        .snapshots()
        .map { snapshot ->
          snapshot
            .toObjects(MessTransaction::class.java, ServerTimestampBehavior.ESTIMATE)
            .sortedByDescending { it.dateEpochDay }
        }
        .catch { error ->
          if (error is CancellationException && error.cause == null) throw error
          if (auth.currentUser?.uid == uid) {
            handleFirestoreError(error, OperationType.LIST, path)
          }
          throw error
        }
    )
  }

  override fun observeGroupActivityLogs(groupId: String, uid: String): Flow<List<MessActivityLog>> = flow {
    val cleanGroupId = MessInputValidator.requireValidId(groupId, "group")
    MessInputValidator.requireValidId(uid, "user")
    val path = "messGroups/$cleanGroupId/activityLogs"
    emitAll(
      db.collection("messGroups")
        .document(cleanGroupId)
        .collection("activityLogs")
        .snapshots()
        .map { snapshot ->
          snapshot
            .toObjects(MessActivityLog::class.java, ServerTimestampBehavior.ESTIMATE)
            .sortedWith(
              compareByDescending<MessActivityLog> { it.createdAtMillis() }
                .thenByDescending { it.dateEpochDay }
            )
            .take(150)
        }
        .catch { error ->
          if (error is CancellationException && error.cause == null) throw error
          if (auth.currentUser?.uid == uid) {
            handleFirestoreError(error, OperationType.LIST, path)
          }
          throw error
        }
    )
  }

  suspend fun fetchRecentActivityLogsOnce(uid: String): Result<List<Pair<MessGroup, List<MessActivityLog>>>> =
    runCatching {
      if (auth.currentUser?.uid != uid) return@runCatching emptyList()
      val groupsSnap =
        try {
          db.collection("messGroups")
            .whereArrayContains("memberUids", uid)
            .get(Source.SERVER)
            .await()
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          db.collection("messGroups").whereArrayContains("memberUids", uid).get().await()
        }
      val groups = groupsSnap.toObjects(MessGroup::class.java, ServerTimestampBehavior.ESTIMATE)
      coroutineScope {
        groups
          .map { group ->
            async {
              val logsCol =
                db.collection("messGroups").document(group.id).collection("activityLogs")
              val logsSnap =
                try {
                  logsCol.get(Source.SERVER).await()
                } catch (e: CancellationException) {
                  throw e
                } catch (_: Exception) {
                  logsCol.get().await()
                }
              val logs =
                logsSnap
                  .toObjects(MessActivityLog::class.java, ServerTimestampBehavior.ESTIMATE)
                  .sortedWith(
                    compareByDescending<MessActivityLog> { it.createdAtMillis() }
                      .thenByDescending { it.dateEpochDay }
                  )
                  .take(40)
              group to logs
            }
          }
          .awaitAll()
      }
    }

  override suspend fun syncFromServer(activeGroupId: String?, expectedUid: String?): Result<Unit> = runCatching {
    val uid = requireUserId(expectedUid)
    val safeRequestedGroupId = MessInputValidator.requireValidOptionalId(activeGroupId, "group").ifEmpty { null }
    wakeNetworkAndRefreshAuth(expectedUid = uid)
    val userSnap = withTimeout(DEFAULT_WRITE_TIMEOUT_MS) { db.collection("users").document(uid).get(Source.SERVER).await() }
    val groupsSnap = withTimeout(DEFAULT_WRITE_TIMEOUT_MS) { db.collection("messGroups").whereArrayContains("memberUids", uid).get(Source.SERVER).await() }
    val profileActiveId = userSnap.getString("activeGroupId")?.trim().orEmpty()
    val groupIds = groupsSnap.documents.map { it.id }.toSet()
    val targetGroupId =
      safeRequestedGroupId?.takeIf { it in groupIds }
        ?: profileActiveId.takeIf { it in groupIds }
        ?: groupsSnap.documents.firstOrNull()?.id

    if (!targetGroupId.isNullOrBlank()) {
      val groupRef = db.collection("messGroups").document(targetGroupId)
      withTimeout(DEFAULT_WRITE_TIMEOUT_MS) {
        coroutineScope {
          listOf("cycles", "members", "mealEntries", "transactions", "activityLogs")
            .map { sub -> async { groupRef.collection(sub).get(Source.SERVER).await() } }
            .awaitAll()
        }
      }
    }
  }.onFailure { err ->
    if (err !is CancellationException || err is TimeoutCancellationException) {
      handleFirestoreError(err, OperationType.LIST, activeGroupId?.let { "messGroups/$it/sync" } ?: "messGroups")
    }
  }

  override suspend fun fetchUserGroupsFromServer(expectedUid: String?): List<MessGroup> {
    val uid = requireUserId(expectedUid)
    val snap =
      withTimeout(DEFAULT_WRITE_TIMEOUT_MS) {
        db.collection("messGroups").whereArrayContains("memberUids", uid).get(Source.SERVER).await()
      }
    return snap.toObjects(MessGroup::class.java, ServerTimestampBehavior.ESTIMATE)
  }

  override suspend fun createMessGroup(
    name: String,
    currencySymbol: String,
    cycleMode: CycleMode,
    creatorMemberName: String,
    initialMemberNames: List<String>,
  ): Result<String> = runCatching {
    val uid = requireUserId()
    val groupRef = db.collection("messGroups").document()
    val cycleRef = groupRef.collection("cycles").document()
    val managerRef = groupRef.collection("members").document()
    val inviteCode = generateInviteCode()
    val inviteRef = db.collection("messInvites").document(inviteCode)

    val (label, startDay, endDay) = defaultCycleBounds(cycleMode, LocalDate.now())
    val cleanGroupName = MessInputValidator.sanitizeSingleLine(name, 80)
    require(cleanGroupName.isNotEmpty()) { "Mess name cannot be empty." }
    val cleanCurrency = MessInputValidator.sanitizeSingleLine(currencySymbol, 6).ifBlank { "৳" }
    val cleanCreatorName = MessInputValidator.sanitizeSingleLine(creatorMemberName, 60).ifBlank { "Manager" }

    val batch = db.batch()
    batch.set(
      groupRef,
      mapOf(
        "name" to cleanGroupName,
        "ownerUid" to uid,
        "memberUids" to listOf(uid),
        "editorUids" to listOf(uid),
        "editPermissionsInitialized" to true,
        "inviteCode" to inviteCode,
        "currencySymbol" to cleanCurrency,
        "cycleMode" to cycleMode.name,
        "activeCycleId" to cycleRef.id,
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp(),
      ),
    )
    batch.set(
      inviteRef,
      mapOf(
        "inviteCode" to inviteCode,
        "groupId" to groupRef.id,
        "groupName" to cleanGroupName,
        "ownerUid" to uid,
        "createdAt" to FieldValue.serverTimestamp(),
      ),
    )
    batch.set(
      cycleRef,
      mapOf(
        "groupId" to groupRef.id,
        "memberUids" to listOf(uid),
        "label" to label,
        "cycleType" to cycleMode.name,
        "startDateEpochDay" to startDay,
        "endDateEpochDay" to endDay,
        "status" to CycleStatus.ACTIVE.name,
        "createdByUid" to uid,
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp(),
      ),
    )
    batch.set(
      managerRef,
      mapOf(
        "groupId" to groupRef.id,
        "memberUids" to listOf(uid),
        "name" to cleanCreatorName,
        "linkedUid" to uid,
        "role" to MemberRole.MANAGER.name,
        "isActive" to true,
        "canEditMealsAndExpenses" to true,
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp(),
      ),
    )
    initialMemberNames
      .map { MessInputValidator.sanitizeSingleLine(it, 60) }
      .filter { it.isNotEmpty() && !it.equals(cleanCreatorName, ignoreCase = true) }
      .distinctBy { it.lowercase() }
      .take(25)
      .forEach { roommateName ->
        val memberRef = groupRef.collection("members").document()
        batch.set(
          memberRef,
          mapOf(
            "groupId" to groupRef.id,
            "memberUids" to listOf(uid),
            "name" to roommateName,
            "linkedUid" to "",
            "role" to MemberRole.MEMBER.name,
            "isActive" to true,
            "canEditMealsAndExpenses" to true,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
          ),
        )
      }
    val userRef = db.collection("users").document(uid)
    val userExists = userRef.get().await().exists()
    if (userExists) {
      batch.set(
        userRef,
        mapOf("activeGroupId" to groupRef.id, "updatedAt" to FieldValue.serverTimestamp()),
        SetOptions.merge(),
      )
    } else {
      val currentUser = auth.currentUser
      batch.set(
        userRef,
        mapOf(
          "userId" to uid,
          "displayName" to creatorMemberName.trim().ifBlank { currentUser?.displayName ?: "Mess Member" }.take(80),
          "email" to (currentUser?.email ?: "").take(120),
          "activeGroupId" to groupRef.id,
          "createdAt" to FieldValue.serverTimestamp(),
          "updatedAt" to FieldValue.serverTimestamp(),
        ),
      )
    }

    try {
      batch.commit().await()
      groupRef.id
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, groupRef.path)
      throw e
    }
  }

  override suspend fun joinMessGroupByInviteCode(
    rawInviteCode: String,
    memberDisplayName: String,
  ): Result<String> = runCatching {
    val uid = requireUserId()
    val code = MessInputValidator.requireValidInviteCode(rawInviteCode)
    val cleanDisplayName = MessInputValidator.sanitizeSingleLine(memberDisplayName, 60)

    val inviteRef = db.collection("messInvites").document(code)
    val inviteSnap =
      try {
        inviteRef.get().await()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.GET, SecurityAuditLogger.redactPath(inviteRef.path))
        throw e
      }

    if (!inviteSnap.exists()) {
      throw IllegalArgumentException("No mess group found for that invite code.")
    }
    val invite = inviteSnap.toObject(MessInvite::class.java)
      ?: throw IllegalStateException("Invalid invite record.")
    val safeGroupId = MessInputValidator.requireValidId(invite.groupId, "group")
    val groupRef = db.collection("messGroups").document(safeGroupId)

    try {
      // Non-members cannot read group documents. Join and grant the invitee editor access
      // atomically; arrayUnion preserves the owner and any existing editors. Leave the
      // permission-initialization flag unchanged so legacy groups keep their semantics.
      groupRef.update(
        mapOf(
          "memberUids" to FieldValue.arrayUnion(uid),
          "editorUids" to FieldValue.arrayUnion(invite.ownerUid, uid),
          "updatedAt" to FieldValue.serverTimestamp(),
        )
      ).await()

      val updatedGroup =
        groupRef.get().await().toObject(MessGroup::class.java, ServerTimestampBehavior.ESTIMATE)
          ?: throw IllegalStateException("Unable to load joined mess group.")

      val existingMembers =
        groupRef
          .collection("members")
          .get()
          .await()
          .toObjects(MessMember::class.java)

      val existingLinked = existingMembers.filter { !it.isRemoved && it.linkedUid == uid }
      val alreadyLinked = existingLinked.isNotEmpty()
      val matchByName = if (!alreadyLinked) {
        existingMembers.firstOrNull {
          !it.isRemoved &&
            it.linkedUid.isNullOrBlank() &&
            it.role == MemberRole.MEMBER.name &&
            it.name.trim().equals(cleanDisplayName, ignoreCase = true)
        }
      } else null

      val batch = db.batch()
      if (alreadyLinked) {
        existingLinked.forEach { linkedMember ->
          val memberRef =
            groupRef.collection("members").document(MessInputValidator.requireValidId(linkedMember.id, "member"))
          batch.update(
            memberRef,
            mapOf(
              "memberUids" to updatedGroup.memberUids,
              "updatedAt" to FieldValue.serverTimestamp(),
            ),
          )
        }
      } else if (matchByName != null) {
        val memberRef = groupRef.collection("members").document(MessInputValidator.requireValidId(matchByName.id, "member"))
        batch.update(
          memberRef,
          mapOf(
            "linkedUid" to uid,
            "memberUids" to updatedGroup.memberUids,
            "updatedAt" to FieldValue.serverTimestamp(),
          ),
        )
      } else if (!alreadyLinked) {
        val memberRef = groupRef.collection("members").document()
        batch.set(
          memberRef,
          mapOf(
            "groupId" to safeGroupId,
            "memberUids" to updatedGroup.memberUids,
            "name" to cleanDisplayName.ifBlank { "Member" },
            "linkedUid" to uid,
            "role" to MemberRole.MEMBER.name,
            "isActive" to true,
            "canEditMealsAndExpenses" to true,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
          ),
        )
      }
      val userRef = db.collection("users").document(uid)
      val userExists = userRef.get().await().exists()
      if (userExists) {
        batch.set(
          userRef,
          mapOf("activeGroupId" to safeGroupId, "updatedAt" to FieldValue.serverTimestamp()),
          SetOptions.merge(),
        )
      } else {
        val currentUser = auth.currentUser
        batch.set(
          userRef,
          mapOf(
            "userId" to uid,
            "displayName" to
              MessInputValidator.sanitizeSingleLine(
                cleanDisplayName.ifBlank { currentUser?.displayName ?: "Member" },
                80,
              ).ifBlank { "Member" },
            "email" to MessInputValidator.normalizeEmailInput(currentUser?.email ?: ""),
            "activeGroupId" to safeGroupId,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
          ),
        )
      }
      batch.commit().await()
      invite.groupId
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, groupRef.path)
      throw e
    }
  }

  override suspend fun propagateMemberUidsIfNeeded(
    group: MessGroup,
    cycles: List<MessCycle>,
    members: List<MessMember>,
    meals: List<MealEntry>,
    transactions: List<MessTransaction>,
    activityLogs: List<MessActivityLog>,
  ) {
    val targetUids = group.memberUids
    if (targetUids.isEmpty()) return
    val targetSet = targetUids.toSet()

    val refsWithTimestamp = mutableListOf<com.google.firebase.firestore.DocumentReference>()
    val activityLogRefs = mutableListOf<com.google.firebase.firestore.DocumentReference>()
    val groupRef = db.collection("messGroups").document(group.id)

    cycles.filter { it.memberUids.toSet() != targetSet }.forEach {
      refsWithTimestamp.add(groupRef.collection("cycles").document(it.id))
    }
    members.filter { it.memberUids.toSet() != targetSet }.forEach {
      refsWithTimestamp.add(groupRef.collection("members").document(it.id))
    }
    meals.filter { it.memberUids.toSet() != targetSet }.forEach {
      refsWithTimestamp.add(groupRef.collection("mealEntries").document(it.id))
    }
    transactions.filter { it.memberUids.toSet() != targetSet }.forEach {
      refsWithTimestamp.add(groupRef.collection("transactions").document(it.id))
    }
    activityLogs.filter { it.memberUids.toSet() != targetSet }.forEach {
      activityLogRefs.add(groupRef.collection("activityLogs").document(it.id))
    }

    refsWithTimestamp.chunked(350).forEach { chunk ->
      val batch = db.batch()
      chunk.forEach { ref ->
        batch.update(
          ref,
          mapOf(
            "memberUids" to targetUids,
            "updatedAt" to FieldValue.serverTimestamp(),
          ),
        )
      }
      runCatching { batch.commit().await() }.onFailure { err ->
        if (err is CancellationException) throw err
        handleFirestoreError(err, OperationType.UPDATE, "${groupRef.path}/sync")
      }
    }

    activityLogRefs.chunked(350).forEach { chunk ->
      val batch = db.batch()
      chunk.forEach { ref ->
        batch.update(ref, mapOf("memberUids" to targetUids))
      }
      runCatching { batch.commit().await() }.onFailure { err ->
        if (err is CancellationException) throw err
        handleFirestoreError(err, OperationType.UPDATE, "${groupRef.path}/activityLogsSync")
      }
    }
  }

  override suspend fun addMember(
    group: MessGroup,
    name: String,
    role: MemberRole,
  ): Result<String> = runCatching {
    val uid = requireUserId()
    val safeGroupId = MessInputValidator.requireValidId(group.id, "group")
    val groupRef = db.collection("messGroups").document(safeGroupId)
    val liveGroup = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)
      ?: error("This mess no longer exists.")
    require(uid == liveGroup.ownerUid && uid == group.ownerUid) { "Only the group manager can add members." }
    require(role == MemberRole.MEMBER) { "Only regular members can be added here." }
    val cleanName = MessInputValidator.sanitizeSingleLine(name, 60)
    require(cleanName.isNotEmpty()) { "Member name cannot be empty." }
    val memberRef = db.collection("messGroups").document(safeGroupId).collection("members").document()
    val payload =
      mapOf(
        "groupId" to safeGroupId,
        "memberUids" to liveGroup.memberUids,
        "name" to cleanName,
        "linkedUid" to "",
        "role" to role.name,
        "isActive" to true,
        "canEditMealsAndExpenses" to true,
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp(),
      )
    try {
      memberRef.set(payload).await()
      memberRef.id
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, memberRef.path)
      throw e
    }
  }

  override suspend fun updateMyProfileName(
    groupId: String?,
    member: MessMember?,
    newName: String,
    expectedUid: String?,
    serverTimeoutMs: Long,
  ): Result<Unit> = runCatching {
    val uid = requireUserId(expectedUid)
    val safeGroupId = MessInputValidator.requireValidOptionalId(groupId, "group")
    val cleanName = MessInputValidator.sanitizeSingleLine(newName, 60)
    require(cleanName.isNotEmpty()) { "Member name cannot be empty." }

    val memberTargets = linkedMapOf<String, DocumentReference>()
    if (safeGroupId.isNotEmpty() && member != null && !member.isRemoved && member.linkedUid == uid) {
      val safeMemberId = MessInputValidator.requireValidId(member.id, "member")
      val memberRef = db.collection("messGroups").document(safeGroupId).collection("members").document(safeMemberId)
      memberTargets[memberRef.path] = memberRef
    }

    val userDocRef = db.collection("users").document(uid)
    val existingUserSnap =
      try {
        withTimeout(serverTimeoutMs) { userDocRef.get(Source.SERVER).await() }
      } catch (e: CancellationException) {
        if (e is TimeoutCancellationException) {
          handleFirestoreError(e, OperationType.GET, userDocRef.path)
          throw e
        }
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.GET, userDocRef.path)
        throw e
      }
    val existingUserName = existingUserSnap.getString("displayName")?.trim().orEmpty()
    val authName = auth.currentUser?.displayName?.trim().orEmpty()

    // Update this member's linked row across every group they belong to by linkedUid/memberId only.
    val userGroupIds = linkedSetOf<String>()
    if (safeGroupId.isNotEmpty()) userGroupIds.add(safeGroupId)
    val groupsSnap =
      try {
        withTimeout(serverTimeoutMs) {
          db.collection("messGroups").whereArrayContains("memberUids", uid).get(Source.SERVER).await()
        }
      } catch (e: CancellationException) {
        if (e is TimeoutCancellationException) {
          handleFirestoreError(e, OperationType.LIST, "messGroups")
          throw e
        }
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.LIST, "messGroups")
        throw e
      }
    groupsSnap.documents.forEach { userGroupIds.add(it.id) }

    for (gid in userGroupIds) {
      val membersCol = db.collection("messGroups").document(gid).collection("members")
      val linkedSnap =
        try {
          withTimeout(serverTimeoutMs) {
            membersCol.whereEqualTo("linkedUid", uid).get(Source.SERVER).await()
          }
        } catch (e: CancellationException) {
          if (e is TimeoutCancellationException) {
            handleFirestoreError(e, OperationType.LIST, membersCol.path)
            throw e
          }
          throw e
        } catch (e: Exception) {
          handleFirestoreError(e, OperationType.LIST, membersCol.path)
          throw e
        }
      val linkedDocs = linkedSnap.documents.filter { it.getBoolean("isRemoved") != true }
      if (linkedDocs.isNotEmpty()) {
        linkedDocs.forEach { doc -> memberTargets[doc.reference.path] = doc.reference }
      } else {
        val alreadyTargetedInGroup = memberTargets.keys.any { it.startsWith("messGroups/$gid/members/") }
        if (!alreadyTargetedInGroup) {
          val candidateNames =
            listOfNotNull(member?.name?.trim(), existingUserName, authName)
              .filter { it.isNotBlank() }
              .map { it.lowercase() }
              .toSet()
          if (candidateNames.isNotEmpty()) {
            val allMembersSnap =
              runCatching {
                withTimeout(serverTimeoutMs) { membersCol.get(Source.SERVER).await() }
              }.getOrElse {
                if (it is CancellationException && it !is TimeoutCancellationException) throw it
                null
              }
            val unlinkedMatch =
              allMembersSnap?.documents?.firstOrNull { doc ->
                val linked = doc.getString("linkedUid")?.trim().orEmpty()
                val removed = doc.getBoolean("isRemoved") == true
                val role = doc.getString("role").orEmpty()
                val docName = doc.getString("name")?.trim()?.lowercase().orEmpty()
                linked.isBlank() && !removed && role == MemberRole.MEMBER.name && docName in candidateNames
              }
            if (unlinkedMatch != null) {
              val groupSnap =
                runCatching {
                  withTimeout(serverTimeoutMs) { db.collection("messGroups").document(gid).get(Source.SERVER).await() }
                }.getOrNull()
              val groupMemberUids = (groupSnap?.get("memberUids") as? List<*>)?.filterIsInstance<String>().orEmpty()
              val claimUpdates =
                mutableMapOf<String, Any>(
                  "linkedUid" to uid,
                  "updatedAt" to FieldValue.serverTimestamp(),
                )
              if (groupMemberUids.isNotEmpty()) {
                claimUpdates["memberUids"] = groupMemberUids
              }
              try {
                withTimeout(serverTimeoutMs) {
                  unlinkedMatch.reference.update(claimUpdates).await()
                }
              } catch (e: CancellationException) {
                if (e is TimeoutCancellationException) {
                  handleFirestoreError(e, OperationType.UPDATE, unlinkedMatch.reference.path)
                  throw e
                }
                throw e
              } catch (e: Exception) {
                handleFirestoreError(e, OperationType.UPDATE, unlinkedMatch.reference.path)
                val firestoreErr = e.unwrapFirestoreException()
                if (firestoreErr?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                  throw IllegalStateException(
                    "PERMISSION_DENIED: Could not link and rename your group member profile.",
                    e,
                  )
                }
                throw e
              }
              memberTargets[unlinkedMatch.reference.path] = unlinkedMatch.reference
            }
          }
        }
      }
    }

    for (memberRef in memberTargets.values) {
      try {
        withTimeout(serverTimeoutMs) {
          memberRef
            .update(
              mapOf(
                "name" to cleanName,
                "updatedAt" to FieldValue.serverTimestamp(),
              )
            )
            .await()
        }
      } catch (e: CancellationException) {
        if (e is TimeoutCancellationException) {
          handleFirestoreError(e, OperationType.UPDATE, memberRef.path)
          throw e
        }
        throw e
      } catch (e: Exception) {
        handleFirestoreError(e, OperationType.UPDATE, memberRef.path)
        val firestoreErr = e.unwrapFirestoreException()
        if (firestoreErr?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
          throw IllegalStateException(
            "PERMISSION_DENIED: Could not save your name to Firestore for other group members.",
            e,
          )
        }
        throw e
      }
    }

    try {
      withTimeout(serverTimeoutMs) {
        if (!existingUserSnap.exists()) {
          val cleanEmail = (auth.currentUser?.email ?: "").take(120)
          userDocRef
            .set(
              mapOf(
                "userId" to uid,
                "displayName" to cleanName,
                "email" to cleanEmail,
                "activeGroupId" to "",
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
              )
            )
            .await()
        } else {
          val updates =
            mutableMapOf<String, Any>(
              "displayName" to cleanName,
              "updatedAt" to FieldValue.serverTimestamp(),
            )
          if (existingUserSnap.getString("email") == null) {
            updates["email"] = (auth.currentUser?.email ?: "").take(120)
          }
          userDocRef.update(updates).await()
        }
      }
    } catch (e: CancellationException) {
      if (e is TimeoutCancellationException) {
        handleFirestoreError(e, OperationType.WRITE, userDocRef.path)
        throw e
      }
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, userDocRef.path)
      throw e
    }

    // Clear stale client Auth displayName cache only after Firestore confirms the server commit.
    runCatching {
      val currentUser = auth.currentUser
      if (currentUser != null && currentUser.uid == uid) {
        currentUser
          .updateProfile(userProfileChangeRequest { displayName = cleanName })
          .await()
        currentUser.reload().await()
      }
    }.onFailure { if (it is CancellationException && it !is TimeoutCancellationException) throw it }
  }

  override suspend fun mergeDuplicateMembers(
    group: MessGroup,
    canonicalMemberId: String,
    duplicateMemberId: String,
  ): Result<Int> = runCatching {
    val uid = requireUserId()
    val safeGroupId = MessInputValidator.requireValidId(group.id, "group")
    val safeCanonicalId = MessInputValidator.requireValidId(canonicalMemberId, "canonical member")
    val safeDuplicateId = MessInputValidator.requireValidId(duplicateMemberId, "duplicate member")
    require(safeCanonicalId != safeDuplicateId) { "Canonical and duplicate members must be different." }

    val groupRef = db.collection("messGroups").document(safeGroupId)
    val liveGroup =
      withTimeout(DEFAULT_WRITE_TIMEOUT_MS) {
        groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)
      } ?: error("This mess no longer exists.")
    require(uid == liveGroup.ownerUid && uid == group.ownerUid) {
      "Only the group manager can merge duplicate member profiles."
    }

    val membersCol = groupRef.collection("members")
    val cyclesCol = groupRef.collection("cycles")
    val mealsCol = groupRef.collection("mealEntries")
    val txsCol = groupRef.collection("transactions")

    val (beforeMembers, beforeCycles, beforeMeals, beforeTxs) =
      withTimeout(DEFAULT_WRITE_TIMEOUT_MS) {
        coroutineScope {
          val mDeferred = async { membersCol.get(Source.SERVER).await().toObjects(MessMember::class.java) }
          val cDeferred = async { cyclesCol.get(Source.SERVER).await().toObjects(MessCycle::class.java) }
          val meDeferred = async { mealsCol.get(Source.SERVER).await().toObjects(MealEntry::class.java) }
          val tDeferred = async { txsCol.get(Source.SERVER).await().toObjects(MessTransaction::class.java) }
          listOf(mDeferred.await(), cDeferred.await(), meDeferred.await(), tDeferred.await())
        }
      }.let { list ->
        @Suppress("UNCHECKED_CAST")
        MergedSnapshotQuad(
          members = list[0] as List<MessMember>,
          cycles = list[1] as List<MessCycle>,
          meals = list[2] as List<MealEntry>,
          txs = list[3] as List<MessTransaction>,
        )
      }

    val canonical = beforeMembers.firstOrNull { it.id == safeCanonicalId }
      ?: error("Canonical member profile no longer exists.")
    val duplicate = beforeMembers.firstOrNull { it.id == safeDuplicateId }
      ?: error("Duplicate member profile no longer exists.")
    require(duplicate.role != MemberRole.MANAGER.name && duplicate.linkedUid != liveGroup.ownerUid) {
      "The manager profile must remain the canonical profile."
    }
    if (canonical.linkedUid.isNotBlank() &&
      duplicate.linkedUid.isNotBlank() &&
      canonical.linkedUid != duplicate.linkedUid
    ) {
      throw IllegalStateException("Cannot merge two profiles linked to different Google/Email accounts.")
    }

    val dupMeals = beforeMeals.filter { it.memberId == safeDuplicateId && it.totalMeals() > 0.0001 }
    val dupTxs = beforeTxs.filter { it.paidByMemberId == safeDuplicateId }

    // Pre-validate same-day combined meal totals against Firestore Rules bounds before mutating anything.
    val canonicalMealByKey =
      beforeMeals
        .filter { it.memberId == safeCanonicalId }
        .groupBy { it.cycleId to it.dateEpochDay }
    dupMeals.forEach { dupMeal ->
      val sameDayCanonical = canonicalMealByKey[dupMeal.cycleId to dupMeal.dateEpochDay].orEmpty()
      val mergedLunch = sameDayCanonical.sumOf { it.lunch } + dupMeal.lunch
      val mergedDinner = sameDayCanonical.sumOf { it.dinner } + dupMeal.dinner
      val mergedGuest = sameDayCanonical.sumOf { it.guestMeals } + dupMeal.guestMeals
      MessInputValidator.validateMealCounts(mergedLunch, mergedDinner, mergedGuest)
    }

    val touchedCycleIds =
      (dupMeals.map { it.cycleId } + dupTxs.map { it.cycleId })
        .filter { it.isNotBlank() }
        .toSet()
    val temporarilyUnlockedCycleIds =
      beforeCycles
        .filter { it.id in touchedCycleIds && it.status == CycleStatus.CLOSED.name }
        .map { it.id }

    suspend fun setCycleStatuses(cycleIds: List<String>, status: CycleStatus) {
      cycleIds.forEach { cid ->
        withTimeout(DEFAULT_WRITE_TIMEOUT_MS) {
          cyclesCol.document(cid).update(
            mapOf(
              "status" to status.name,
              "updatedAt" to FieldValue.serverTimestamp(),
            )
          ).await()
        }
      }
    }

    if (temporarilyUnlockedCycleIds.isNotEmpty()) {
      setCycleStatuses(temporarilyUnlockedCycleIds, CycleStatus.ACTIVE)
    }

    var mergedCount = 0
    try {
      // Step 1: Remap all transactions (bazaar, fixed, deposits, settlements) in place without deletion.
      dupTxs.chunked(350).forEach { chunk ->
        val batch = db.batch()
        chunk.forEach { tx ->
          batch.update(
            txsCol.document(tx.id),
            mapOf(
              "paidByMemberId" to safeCanonicalId,
              "memberUids" to liveGroup.memberUids,
              "updatedAt" to FieldValue.serverTimestamp(),
            ),
          )
        }
        withTimeout(DEFAULT_WRITE_TIMEOUT_MS) { batch.commit().await() }
        mergedCount += chunk.size
      }

      // Step 2: Remap all meals onto canonical memberId first, then zero duplicate's slot (zero deletions).
      val dupMealsByTargetDay = dupMeals.groupBy { it.cycleId to it.dateEpochDay }
      for ((cycleDayKey, dayDupMeals) in dupMealsByTargetDay) {
        val (cid, day) = cycleDayKey
        val targetDocId = "${cid}_${day}_${safeCanonicalId}"
        val targetRef = mealsCol.document(targetDocId)
        val targetSnap = withTimeout(DEFAULT_WRITE_TIMEOUT_MS) { targetRef.get(Source.SERVER).await() }
        val existingLunch = if (targetSnap.exists()) targetSnap.getDouble("lunch") ?: 0.0 else 0.0
        val existingDinner = if (targetSnap.exists()) targetSnap.getDouble("dinner") ?: 0.0 else 0.0
        val existingGuest = if (targetSnap.exists()) targetSnap.getDouble("guestMeals") ?: 0.0 else 0.0
        val sumLunch = existingLunch + dayDupMeals.sumOf { it.lunch }
        val sumDinner = existingDinner + dayDupMeals.sumOf { it.dinner }
        val sumGuest = existingGuest + dayDupMeals.sumOf { it.guestMeals }
        MessInputValidator.validateMealCounts(sumLunch, sumDinner, sumGuest)

        withTimeout(DEFAULT_WRITE_TIMEOUT_MS) {
          if (targetSnap.exists()) {
            targetRef.update(
              mapOf(
                "lunch" to sumLunch,
                "dinner" to sumDinner,
                "guestMeals" to sumGuest,
                "updatedByUid" to uid,
                "memberUids" to liveGroup.memberUids,
                "updatedAt" to FieldValue.serverTimestamp(),
              )
            ).await()
          } else {
            targetRef.set(
              mapOf(
                "groupId" to safeGroupId,
                "cycleId" to cid,
                "memberUids" to liveGroup.memberUids,
                "memberId" to safeCanonicalId,
                "dateEpochDay" to day,
                "lunch" to sumLunch,
                "dinner" to sumDinner,
                "guestMeals" to sumGuest,
                "updatedByUid" to uid,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
              )
            ).await()
          }
        }

        // Only after canonical meal write is confirmed on server, zero duplicate's slot (never delete).
        dayDupMeals.forEach { dupMeal ->
          withTimeout(DEFAULT_WRITE_TIMEOUT_MS) {
            mealsCol.document(dupMeal.id).update(
              mapOf(
                "lunch" to 0.0,
                "dinner" to 0.0,
                "guestMeals" to 0.0,
                "updatedByUid" to uid,
                "memberUids" to liveGroup.memberUids,
                "updatedAt" to FieldValue.serverTimestamp(),
              )
            ).await()
          }
          mergedCount++
        }
      }

      // Step 3: Preserve linkedUid and edit access on canonical member before retiring duplicate.
      val canonicalUpdates = mutableMapOf<String, Any>()
      if (canonical.linkedUid.isBlank() &&
        duplicate.linkedUid.isNotBlank() &&
        duplicate.linkedUid in liveGroup.memberUids
      ) {
        canonicalUpdates["linkedUid"] = duplicate.linkedUid
      }
      if (!canonical.canEditMealsAndExpenses && duplicate.canEditMealsAndExpenses) {
        canonicalUpdates["canEditMealsAndExpenses"] = true
      }
      if (canonicalUpdates.isNotEmpty()) {
        canonicalUpdates["updatedAt"] = FieldValue.serverTimestamp()
        withTimeout(DEFAULT_WRITE_TIMEOUT_MS) {
          membersCol.document(safeCanonicalId).update(canonicalUpdates).await()
        }
      }

      // Step 4: Re-read server records and verify before/after totals match identically.
      val (afterMembersRaw, afterMeals, afterTxs) =
        withTimeout(DEFAULT_WRITE_TIMEOUT_MS) {
          coroutineScope {
            val mDeferred = async { membersCol.get(Source.SERVER).await().toObjects(MessMember::class.java) }
            val meDeferred = async { mealsCol.get(Source.SERVER).await().toObjects(MealEntry::class.java) }
            val tDeferred = async { txsCol.get(Source.SERVER).await().toObjects(MessTransaction::class.java) }
            Triple(mDeferred.await(), meDeferred.await(), tDeferred.await())
          }
        }
      val afterMembersWithoutRetired = afterMembersRaw.filterNot { it.id == safeDuplicateId }
      val verification =
        MemberDuplicatePolicy.verifyMergePreservesTotals(
          cycles = beforeCycles,
          beforeMembers = beforeMembers,
          beforeMeals = beforeMeals,
          beforeTxs = beforeTxs,
          afterMembers = afterMembersWithoutRetired,
          afterMeals = afterMeals,
          afterTxs = afterTxs,
          canonicalId = safeCanonicalId,
          duplicateId = safeDuplicateId,
        )
      if (!verification.matches) {
        throw IllegalStateException(
          verification.mismatchReason ?: "Merge verification failed; duplicate profile was kept intact."
        )
      }
    } finally {
      if (temporarilyUnlockedCycleIds.isNotEmpty()) {
        runCatching { setCycleStatuses(temporarilyUnlockedCycleIds, CycleStatus.CLOSED) }
      }
    }

    // Step 5: Only after totals verification succeeds, retire the duplicate member profile doc.
    withTimeout(DEFAULT_WRITE_TIMEOUT_MS) {
      membersCol.document(safeDuplicateId).delete().await()
    }
    mergedCount
  }

  override suspend fun updateMyMemberPhoto(
    groupId: String,
    member: MessMember,
    avatarBase64: String?,
  ): Result<Unit> = runCatching {
    val uid = requireUserId()
    val safeGroupId = MessInputValidator.requireValidId(groupId, "group")
    val safeMemberId = MessInputValidator.requireValidId(member.id, "member")
    require(member.linkedUid == uid) { "You can only update your own member profile photo." }
    require(avatarBase64 == null || avatarBase64.length <= 90_000) { "Photo is too large. Choose a smaller image." }
    val memberRef = db.collection("messGroups").document(safeGroupId).collection("members").document(safeMemberId)
    val updates = mutableMapOf<String, Any>("updatedAt" to FieldValue.serverTimestamp())
    if (avatarBase64 == null) updates["avatarBase64"] = FieldValue.delete()
    else updates["avatarBase64"] = avatarBase64
    try {
      memberRef.update(updates).await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, memberRef.path)
      throw e
    }
  }

  override suspend fun updateMemberEditPermission(
    group: MessGroup,
    member: MessMember,
    canEdit: Boolean,
  ): Result<Unit> = runCatching {
    val uid = requireUserId()
    val safeGroupId = MessInputValidator.requireValidId(group.id, "group")
    val safeMemberId = MessInputValidator.requireValidId(member.id, "member")
    require(!member.isRemoved) { "Removed members cannot be granted edit access." }
    val groupRef = db.collection("messGroups").document(safeGroupId)
    val liveGroup = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)
      ?: error("This mess no longer exists.")
    require(uid == liveGroup.ownerUid && uid == group.ownerUid) { "Only the group manager can change edit permissions." }
    val isManagerRow = member.role == MemberRole.MANAGER.name || member.linkedUid == liveGroup.ownerUid
    require(!isManagerRow || canEdit) { "The manager's Meals/Expenses access must stay on." }
    val editors = (if (liveGroup.editPermissionsInitialized) liveGroup.editorUids else liveGroup.memberUids)
      .toMutableSet()
    // Keep the manager in the editor set regardless of changes to other members.
    editors.add(liveGroup.ownerUid)
    if (member.linkedUid.isNotBlank() && !isManagerRow) {
      if (canEdit) editors.add(member.linkedUid) else editors.remove(member.linkedUid)
    }
    val batch = db.batch()
    val memberRef = groupRef.collection("members").document(safeMemberId)
    batch.update(memberRef, mapOf("canEditMealsAndExpenses" to canEdit, "updatedAt" to FieldValue.serverTimestamp()))
    batch.update(groupRef, mapOf(
      "editorUids" to editors.toList(),
      "editPermissionsInitialized" to true,
      "updatedAt" to FieldValue.serverTimestamp(),
    ))
    batch.commit().await()
  }

  override suspend fun updateMemberActive(
    groupId: String,
    member: MessMember,
    isActive: Boolean,
  ): Result<Unit> = runCatching {
    val uid = requireUserId()
    val safeGroupId = MessInputValidator.requireValidId(groupId, "group")
    val safeMemberId = MessInputValidator.requireValidId(member.id, "member")
    require(!member.isRemoved) { "A removed member cannot be reactivated." }
    val groupRef = db.collection("messGroups").document(safeGroupId)
    val liveGroup = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)
      ?: error("This mess no longer exists.")
    require(uid == liveGroup.ownerUid) { "Only the group manager can change member status." }
    val memberRef =
      groupRef.collection("members").document(safeMemberId)
    try {
      memberRef
        .update(mapOf("isActive" to isActive, "updatedAt" to FieldValue.serverTimestamp()))
        .await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, memberRef.path)
      throw e
    }
  }

  /** Permanently deletes one member and only records directly attributable to that member. */
  override suspend fun permanentlyDeleteMember(group: MessGroup, member: MessMember): Result<Int> = runCatching {
    val uid = requireUserId()
    val safeGroupId = MessInputValidator.requireValidId(group.id, "group")
    val safeMemberId = MessInputValidator.requireValidId(member.id, "member")
    val groupRef = db.collection("messGroups").document(safeGroupId)
    val liveGroup = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)
      ?: error("This mess no longer exists.")
    require(uid == liveGroup.ownerUid) { "Only the group manager can permanently delete a member." }
    val membersCollection = groupRef.collection("members")
    val memberRef = membersCollection.document(safeMemberId)
    val liveMember = memberRef.get(Source.SERVER).await().toObject(MessMember::class.java)
      ?: error("This member was already deleted.")
    require(liveMember.role != MemberRole.MANAGER.name) { "The group manager cannot be deleted." }
    require(liveMember.linkedUid != uid) { "You cannot delete your own account." }
    require(liveMember.name == member.name) { "The member changed. Refresh and try again." }

    val matchingNameCount = membersCollection.get(Source.SERVER).await().documents.count {
      it.id != liveMember.id && it.getString("name") == liveMember.name
    }
    val records = linkedMapOf<String, DocumentReference>()
    suspend fun collect(collection: String, field: String, value: String) {
      if (value.isBlank()) return
      groupRef.collection(collection).whereEqualTo(field, value).get(Source.SERVER).await()
        .documents.forEach { records[it.reference.path] = it.reference }
    }
    collect("mealEntries", "memberId", liveMember.id)
    collect("transactions", "paidByMemberId", liveMember.id)
    if (liveMember.linkedUid.isNotBlank()) collect("activityLogs", "actorUid", liveMember.linkedUid)
    // Legacy logs identify the target by name only. Preserve them when that name is ambiguous.
    if (matchingNameCount == 0) collect("activityLogs", "targetMemberName", liveMember.name)

    // Delete in bounded chunks. If interrupted, the member remains available for a safe retry;
    // membership is revoked only after all attributable history is gone.
    records.values.toList().chunked(400).forEach { chunk ->
      val batch = db.batch()
      chunk.forEach(batch::delete)
      runCatching {
        batch.commit().await()
      }.onFailure { err ->
        val firestoreErr = (err as? FirebaseFirestoreException) ?: (err.cause as? FirebaseFirestoreException)
        if (firestoreErr?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
          Log.w(TAG, "Chunk delete hit PERMISSION_DENIED, falling back to individual deletes", err)
          for (docRef in chunk) {
            runCatching { docRef.delete().await() }
          }
        } else {
          throw err
        }
      }
    }

    val latestGroup = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)
      ?: error("This mess no longer exists.")
    require(uid == latestGroup.ownerUid) { "Only the group manager can permanently delete a member." }
    val latestMember = memberRef.get(Source.SERVER).await()
    require(latestMember.exists()) { "This member was already deleted." }
    val remainingUids = latestGroup.memberUids.toMutableList()
    if (liveMember.linkedUid.isNotBlank()) remainingUids.remove(liveMember.linkedUid)
    require(uid in remainingUids) { "The group manager must remain a member." }
    val updatedBlocked =
      if (liveMember.linkedUid.isNotBlank()) {
        (latestGroup.blockedUids + liveMember.linkedUid).distinct().filter { it !in remainingUids }.take(100)
      } else {
        latestGroup.blockedUids
      }
    val finalBatch = db.batch()
    if (remainingUids != latestGroup.memberUids) {
      finalBatch.update(groupRef, mapOf(
        "memberUids" to remainingUids,
        "editorUids" to (if (latestGroup.editPermissionsInitialized) latestGroup.editorUids else latestGroup.memberUids).filter { it in remainingUids },
        "editPermissionsInitialized" to true,
        "blockedUids" to updatedBlocked,
        "updatedAt" to FieldValue.serverTimestamp(),
      ))
    } else if (updatedBlocked != latestGroup.blockedUids) {
      finalBatch.update(groupRef, mapOf(
        "blockedUids" to updatedBlocked,
        "updatedAt" to FieldValue.serverTimestamp(),
      ))
    }
    finalBatch.delete(memberRef)
    try {
      finalBatch.commit().await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val firestoreErr = (e as? FirebaseFirestoreException) ?: (e.cause as? FirebaseFirestoreException)
      if (firestoreErr?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
        Log.w(TAG, "Final delete batch hit PERMISSION_DENIED, falling back to direct member delete", e)
        memberRef.delete().await()
      } else {
        handleFirestoreError(e, OperationType.DELETE, memberRef.path)
        throw e
      }
    }
    records.size
  }

  /** Removes a member from current use while retaining their row and historical attribution. */
  override suspend fun removeMember(group: MessGroup, member: MessMember): Result<Unit> = runCatching {
    val uid = requireUserId()
    val safeGroupId = MessInputValidator.requireValidId(group.id, "group")
    val safeMemberId = MessInputValidator.requireValidId(member.id, "member")
    val groupRef = db.collection("messGroups").document(safeGroupId)
    val liveGroup = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)
      ?: error("This mess no longer exists.")
    require(uid == liveGroup.ownerUid && uid == group.ownerUid) { "Only the group owner can remove a member." }
    require(member.role != MemberRole.MANAGER.name) { "The group manager cannot be removed." }
    require(member.linkedUid != uid) { "You cannot remove your own account." }
    require(!member.isRemoved) { "This member has already been removed." }

    val memberRef = groupRef.collection("members").document(safeMemberId)
    val batch = db.batch()
    val targetUids = liveGroup.memberUids.toMutableList()
    val removedLinked = member.linkedUid.isNotBlank() && member.linkedUid in targetUids
    if (removedLinked) {
      targetUids.remove(member.linkedUid)
      require(uid in targetUids) { "The group owner must remain a member." }
    }
    val updatedBlocked =
      if (member.linkedUid.isNotBlank()) {
        (liveGroup.blockedUids + member.linkedUid).distinct().filter { it !in targetUids }.take(100)
      } else {
        liveGroup.blockedUids
      }
    if (removedLinked) {
      batch.update(
        groupRef,
        mapOf(
          "memberUids" to targetUids,
          "editorUids" to (if (liveGroup.editPermissionsInitialized) liveGroup.editorUids else liveGroup.memberUids).filter { it in targetUids },
          "editPermissionsInitialized" to true,
          "blockedUids" to updatedBlocked,
          "updatedAt" to FieldValue.serverTimestamp(),
        ),
      )
    } else if (updatedBlocked != liveGroup.blockedUids) {
      batch.update(
        groupRef,
        mapOf(
          "blockedUids" to updatedBlocked,
          "updatedAt" to FieldValue.serverTimestamp(),
        ),
      )
    }
    batch.update(
      memberRef,
      mapOf(
        "isActive" to false,
        "isRemoved" to true,
        "linkedUid" to "",
        "memberUids" to targetUids,
        "updatedAt" to FieldValue.serverTimestamp(),
      ),
    )
    try {
      batch.commit().await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val firestoreErr = (e as? FirebaseFirestoreException) ?: (e.cause as? FirebaseFirestoreException)
      if (firestoreErr?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
        Log.w(TAG, "Batch remove member hit PERMISSION_DENIED, falling back to direct member update", e)
        memberRef.update(
          mapOf(
            "isActive" to false,
            "isRemoved" to true,
            "linkedUid" to "",
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        ).await()
      } else {
        handleFirestoreError(e, OperationType.UPDATE, "${groupRef.path}/members/${member.id}")
        throw e
      }
    }
  }

  /** Rotates the group's 6-character invite code and invalidates the old invite lookup. */
  override suspend fun regenerateInviteCode(group: MessGroup): Result<String> = runCatching {
    val uid = requireUserId()
    val safeGroupId = MessInputValidator.requireValidId(group.id, "group")
    val groupRef = db.collection("messGroups").document(safeGroupId)
    val liveGroup = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)
      ?: error("This mess no longer exists.")
    require(uid == liveGroup.ownerUid) { "Only the group manager can rotate the invite code." }

    var newCode = generateInviteCode()
    for (attempt in 0 until 5) {
      if (newCode != liveGroup.inviteCode &&
        !db.collection("messInvites").document(newCode).get(Source.SERVER).await().exists()
      ) {
        break
      }
      newCode = generateInviteCode()
    }
    check(newCode != liveGroup.inviteCode) { "Could not generate a distinct invite code. Please retry." }

    val batch = db.batch()
    batch.update(
      groupRef,
      mapOf("inviteCode" to newCode, "updatedAt" to FieldValue.serverTimestamp()),
    )
    batch.set(
      db.collection("messInvites").document(newCode),
      mapOf(
        "inviteCode" to newCode,
        "groupId" to liveGroup.id,
        "groupName" to liveGroup.name,
        "ownerUid" to uid,
        "createdAt" to FieldValue.serverTimestamp(),
      ),
    )
    if (liveGroup.inviteCode.isNotBlank()) {
      batch.delete(db.collection("messInvites").document(liveGroup.inviteCode))
    }
    try {
      batch.commit().await()
      newCode
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, groupRef.path)
      throw e
    }
  }

  private fun resolveSafeActorName(actorName: String): String {
    val fromParam = MessInputValidator.sanitizeSingleLine(actorName, 80)
    val fromAuth = MessInputValidator.sanitizeSingleLine(auth.currentUser?.displayName.orEmpty(), 80)
    return fromParam.ifBlank { fromAuth }.ifBlank { "Roommate" }.take(80)
  }

  private fun buildActivityLogPayload(
    groupId: String,
    cycleId: String,
    memberUids: List<String>,
    category: ActivityCategory,
    action: ActivityAction,
    actorUid: String,
    actorName: String,
    targetMemberName: String,
    title: String,
    changeDetail: String,
    dateEpochDay: Long,
  ): Map<String, Any> {
    val safeTarget = MessInputValidator.sanitizeSingleLine(targetMemberName, 80)
    val safeTitle = MessInputValidator.sanitizeSingleLine(title, 120).ifBlank { category.label }
    val safeDetail = MessInputValidator.sanitizeSingleLine(changeDetail, 240).ifBlank { action.label }
    return mapOf(
      "groupId" to groupId,
      "cycleId" to cycleId,
      "memberUids" to memberUids,
      "category" to category.name,
      "action" to action.name,
      "actorUid" to actorUid,
      "actorName" to resolveSafeActorName(actorName),
      "targetMemberName" to safeTarget,
      "title" to safeTitle,
      "changeDetail" to safeDetail,
      "dateEpochDay" to dateEpochDay,
      "createdAt" to FieldValue.serverTimestamp(),
    )
  }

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
  ): Result<Unit> = runCatching {
    val uid = requireUserId(expectedUid)
    val safeGroupId = MessInputValidator.requireValidId(group.id, "group")
    val safeCycleId = MessInputValidator.requireValidId(cycleId, "cycle")
    val safeMemberId = MessInputValidator.requireValidId(memberId, "member")
    val safeDateEpochDay = MessInputValidator.validateEpochDay(dateEpochDay)
    MessInputValidator.validateMealCounts(lunch, dinner, guestMeals)

    val entryId = "${safeCycleId}_${safeDateEpochDay}_${safeMemberId}"
    val groupRef = db.collection("messGroups").document(safeGroupId)
    val docRef = groupRef.collection("mealEntries").document(entryId)
    val logsCol = groupRef.collection("activityLogs")
    val cleanLogId = MessInputValidator.requireValidOptionalId(activityLogId, "activity log").ifEmpty { null }

    val safeL = lunch
    val safeD = dinner
    val safeG = guestMeals

    try {
      mealWriteMutex.withLock {
        val existing = readMealDocumentForEdit(docRef, serverTimeoutMs = serverTimeoutMs)
        val cleanTarget = MessInputValidator.sanitizeSingleLine(targetMemberName, 80)
        val mealTitle = if (cleanTarget.isNotBlank()) "Meals for $cleanTarget" else "Meal Entry"

        suspend fun commitWithMemberUids(targetMemberUids: List<String>, checkExistingLog: Boolean) {
          val logRef = if (cleanLogId != null) logsCol.document(cleanLogId) else logsCol.document()
          val skipLog = checkExistingLog && cleanLogId != null && serverDocExists(logRef)
          val batch = db.batch()
          if (!existing.exists()) {
            val payload =
              mapOf(
                "groupId" to group.id,
                "cycleId" to cycleId,
                "memberUids" to targetMemberUids,
                "memberId" to memberId,
                "dateEpochDay" to dateEpochDay,
                "lunch" to safeL,
                "dinner" to safeD,
                "guestMeals" to safeG,
                "updatedByUid" to uid,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
              )
            batch.set(docRef, payload)
            if (!skipLog) {
              batch.set(
                logRef,
                buildActivityLogPayload(
                  groupId = group.id,
                  cycleId = cycleId,
                  memberUids = targetMemberUids,
                  category = ActivityCategory.MEAL,
                  action = ActivityAction.ADDED,
                  actorUid = uid,
                  actorName = actorName,
                  targetMemberName = cleanTarget,
                  title = mealTitle,
                  changeDetail = MessCalculator.formatMealValuesSummary(safeL, safeD, safeG),
                  dateEpochDay = dateEpochDay,
                ),
              )
            }
          } else {
            val prevL = existing.getDouble("lunch") ?: 0.0
            val prevD = existing.getDouble("dinner") ?: 0.0
            val prevG = existing.getDouble("guestMeals") ?: 0.0
            val changed =
              kotlin.math.abs(prevL - safeL) > 0.001 ||
                kotlin.math.abs(prevD - safeD) > 0.001 ||
                kotlin.math.abs(prevG - safeG) > 0.001

            batch.update(
              docRef,
              mapOf(
                "lunch" to safeL,
                "dinner" to safeD,
                "guestMeals" to safeG,
                "updatedByUid" to uid,
                "memberUids" to targetMemberUids,
                "updatedAt" to FieldValue.serverTimestamp(),
              ),
            )
            if (changed && !skipLog) {
              batch.set(
                logRef,
                buildActivityLogPayload(
                  groupId = group.id,
                  cycleId = cycleId,
                  memberUids = targetMemberUids,
                  category = ActivityCategory.MEAL,
                  action = ActivityAction.UPDATED,
                  actorUid = uid,
                  actorName = actorName,
                  targetMemberName = cleanTarget,
                  title = mealTitle,
                  changeDetail = MessCalculator.formatMealDiff(prevL, prevD, prevG, safeL, safeD, safeG),
                  dateEpochDay = dateEpochDay,
                ),
              )
            }
          }
          withTimeout(serverTimeoutMs) {
            batch.commit().await()
          }
        }

        try {
          commitWithMemberUids(group.memberUids, checkIfLogExistsOnServer)
        } catch (firstErr: Exception) {
          val fsErr = firstErr.unwrapFirestoreException()
          if (fsErr?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
            val freshUids = resolveFreshMemberUids(group)
            if (freshUids != null && freshUids.toSet() != group.memberUids.toSet()) {
              commitWithMemberUids(freshUids, checkExistingLog = true)
              return@withLock
            }
          }
          throw firstErr
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, docRef.path)
      throw e
    }
  }

  override suspend fun applyDayPresetToMembers(
    group: MessGroup,
    cycleId: String,
    targetDateEpochDay: Long,
    entriesToWrite: List<MealEntry>,
    memberNamesById: Map<String, String>,
    actorName: String,
  ): Result<Unit> = runCatching {
    val uid = requireUserId()
    if (entriesToWrite.isEmpty()) return@runCatching
    val safeGroupId = MessInputValidator.requireValidId(group.id, "group")
    val safeCycleId = MessInputValidator.requireValidId(cycleId, "cycle")
    val safeDateEpochDay = MessInputValidator.validateEpochDay(targetDateEpochDay)
    entriesToWrite.forEach { entry ->
      MessInputValidator.requireValidId(entry.memberId, "member")
      MessInputValidator.validateMealCounts(entry.lunch, entry.dinner, entry.guestMeals)
    }
    val groupRef = db.collection("messGroups").document(safeGroupId)
    val colRef = groupRef.collection("mealEntries")
    try {
      mealWriteMutex.withLock {
        val existingByEntryId = coroutineScope {
          entriesToWrite
            .map { entry ->
              val entryId = "${safeCycleId}_${safeDateEpochDay}_${entry.memberId}"
              async {
                val snap = readMealDocumentForEdit(colRef.document(entryId))
                entryId to snap
              }
            }
            .awaitAll()
            .toMap()
        }

        val firstSample = entriesToWrite.first()
        val summaryDetail =
          buildString {
            append(
              MessCalculator.formatMealValuesSummary(
                firstSample.lunch,
                firstSample.dinner,
                firstSample.guestMeals,
              )
            )
            append(" (${entriesToWrite.size} ")
            append(if (entriesToWrite.size == 1) "member)" else "members)")
          }
        val firstMemberName = MessInputValidator.sanitizeSingleLine(memberNamesById[firstSample.memberId].orEmpty(), 80)
        val presetTitle =
          if (entriesToWrite.size == 1 && firstMemberName.isNotBlank()) {
            "Meals for $firstMemberName"
          } else {
            "Meal preset applied (${entriesToWrite.size} members)"
          }

        entriesToWrite.chunked(350).forEachIndexed { chunkIdx, chunk ->
          val batch = db.batch()
          chunk.forEach { entry ->
            val entryId = "${safeCycleId}_${safeDateEpochDay}_${entry.memberId}"
            val docRef = colRef.document(entryId)
            val safeL = entry.lunch
            val safeD = entry.dinner
            val safeG = entry.guestMeals

            if (existingByEntryId[entryId]?.exists() == true) {
              batch.update(
                docRef,
                mapOf(
                  "lunch" to safeL,
                  "dinner" to safeD,
                  "guestMeals" to safeG,
                  "updatedByUid" to uid,
                  "memberUids" to group.memberUids,
                  "updatedAt" to FieldValue.serverTimestamp(),
                ),
              )
            } else {
              batch.set(
                docRef,
                mapOf(
                  "groupId" to group.id,
                  "cycleId" to cycleId,
                  "memberUids" to group.memberUids,
                  "memberId" to entry.memberId,
                  "dateEpochDay" to targetDateEpochDay,
                  "lunch" to safeL,
                  "dinner" to safeD,
                  "guestMeals" to safeG,
                  "updatedByUid" to uid,
                  "createdAt" to FieldValue.serverTimestamp(),
                  "updatedAt" to FieldValue.serverTimestamp(),
                ),
              )
            }
          }
          if (chunkIdx == 0) {
            val anyExisting = chunk.any { entry ->
              val entryId = "${cycleId}_${targetDateEpochDay}_${entry.memberId}"
              existingByEntryId[entryId]?.exists() == true
            }
            val logRef = groupRef.collection("activityLogs").document()
            batch.set(
              logRef,
              buildActivityLogPayload(
                groupId = group.id,
                cycleId = cycleId,
                memberUids = group.memberUids,
                category = ActivityCategory.MEAL,
                action = if (anyExisting) ActivityAction.UPDATED else ActivityAction.ADDED,
                actorUid = uid,
                actorName = actorName,
                targetMemberName = if (entriesToWrite.size == 1) firstMemberName else "",
                title = presetTitle,
                changeDetail = summaryDetail,
                dateEpochDay = targetDateEpochDay,
              ),
            )
          }
          withTimeout(DEFAULT_WRITE_TIMEOUT_MS) {
            batch.commit().await()
          }
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, colRef.path)
      throw e
    }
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
  ): Result<String> = runCatching {
    val uid = requireUserId(expectedUid)
    val safeGroupId = MessInputValidator.requireValidId(group.id, "group")
    val safeCycleId = MessInputValidator.requireValidId(cycleId, "cycle")
    val safePayerId = MessInputValidator.requireValidId(paidByMemberId, "payer")
    val safeDateEpochDay = MessInputValidator.validateEpochDay(dateEpochDay)
    val cleanTitle = MessInputValidator.sanitizeSingleLine(title, 100)
    require(cleanTitle.isNotEmpty()) { "Title cannot be empty." }
    val cleanNotes = MessInputValidator.sanitizeNotes(notes, 300)
    MessInputValidator.validateTransactionAmount(amount)
    val groupRef = db.collection("messGroups").document(safeGroupId)
    val txCol = groupRef.collection("transactions")
    val logCol = groupRef.collection("activityLogs")
    val cleanTxId = MessInputValidator.requireValidOptionalId(txId, "transaction").ifEmpty { txCol.document().id }
    val cleanLogId = MessInputValidator.requireValidOptionalId(activityLogId, "activity log").ifEmpty { logCol.document().id }
    val txRef = txCol.document(cleanTxId)
    val logRef = logCol.document(cleanLogId)
    val currency = MessInputValidator.sanitizeSingleLine(group.currencySymbol, 6).ifBlank { "৳" }
    val payerLabel = MessInputValidator.sanitizeSingleLine(targetMemberName, 80)
    val changeDetail =
      buildString {
        append("$currency${MessCalculator.formatMeals(amount)} • ${type.label}")
        if (payerLabel.isNotBlank()) {
          append(" • Paid by $payerLabel")
        }
      }

    suspend fun commitWithMemberUids(targetMemberUids: List<String>, verifyExistence: Boolean): String {
      if (verifyExistence && txId != null) {
        val txAlreadyOnServer =
          withTimeoutOrNull(3_000L) { txRef.get(Source.SERVER).await().exists() } == true
        if (txAlreadyOnServer) return cleanTxId
      }
      val skipLog =
        verifyExistence && activityLogId != null && serverDocExists(logRef)
      val batch = db.batch()
      batch.set(
        txRef,
        mapOf(
          "groupId" to safeGroupId,
          "cycleId" to safeCycleId,
          "memberUids" to targetMemberUids,
          "type" to type.name,
          "title" to cleanTitle,
          "notes" to cleanNotes,
          "amount" to amount,
          "paidByMemberId" to safePayerId,
          "dateEpochDay" to safeDateEpochDay,
          "createdByUid" to uid,
          "createdAt" to FieldValue.serverTimestamp(),
          "updatedAt" to FieldValue.serverTimestamp(),
        ),
      )
      if (!skipLog) {
        batch.set(
          logRef,
          buildActivityLogPayload(
            groupId = group.id,
            cycleId = cycleId,
            memberUids = targetMemberUids,
            category = ActivityCategory.EXPENSE,
            action = ActivityAction.ADDED,
            actorUid = uid,
            actorName = actorName,
            targetMemberName = payerLabel,
            title = cleanTitle,
            changeDetail = changeDetail,
            dateEpochDay = dateEpochDay,
          ),
        )
      }
      withTimeout(serverTimeoutMs) {
        batch.commit().await()
      }
      return cleanTxId
    }

    try {
      commitWithMemberUids(group.memberUids, checkIfAlreadyExists)
    } catch (e: TimeoutCancellationException) {
      handleFirestoreError(e, OperationType.CREATE, txRef.path)
      throw e
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val fsErr = e.unwrapFirestoreException()
      if (fsErr?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
        val freshUids = resolveFreshMemberUids(group)
        if (freshUids != null && freshUids.toSet() != group.memberUids.toSet()) {
          return@runCatching commitWithMemberUids(freshUids, verifyExistence = true)
        }
      }
      handleFirestoreError(e, OperationType.CREATE, txRef.path)
      throw e
    }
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
  ): Result<Int> = runCatching {
    val uid = requireUserId(expectedUid)
    val safeGroupId = MessInputValidator.requireValidId(group.id, "group")
    val safeCycleId = MessInputValidator.requireValidId(cycleId, "cycle")
    val safePayerId = MessInputValidator.requireValidId(paidByMemberId, "payer")
    val safeDateEpochDay = MessInputValidator.validateEpochDay(dateEpochDay)
    val validItems =
      items
        .map { it.copy(title = MessInputValidator.sanitizeSingleLine(it.title, 100)) }
        .filter { it.title.isNotEmpty() && it.amount.isFinite() && it.amount > 0.0 && it.amount <= 10_000_000.0 }
    require(validItems.isNotEmpty()) { "Add at least one bazaar item with an amount." }

    val cleanNotes = MessInputValidator.sanitizeNotes(sharedNotes, 300)
    val groupRef = db.collection("messGroups").document(safeGroupId)
    val txCol = groupRef.collection("transactions")
    val logCol = groupRef.collection("activityLogs")
    val currency = MessInputValidator.sanitizeSingleLine(group.currencySymbol, 6).ifBlank { "৳" }
    val payerLabel = MessInputValidator.sanitizeSingleLine(targetMemberName, 80)
    val totalAmount = validItems.sumOf { it.amount }
    val cleanPrefix = MessInputValidator.requireValidOptionalId(opIdPrefix, "operation").ifEmpty { null }
    val bulkTitle =
      if (validItems.size == 1) {
        validItems.first().title
      } else {
        "Bulk Bazaar (${validItems.size} items)"
      }
    val bulkDetail =
      buildString {
        append("$currency${MessCalculator.formatMeals(totalAmount)} • ")
        if (validItems.size == 1) {
          append(TransactionType.BAZAAR.label)
        } else {
          append(validItems.take(3).joinToString(", ") { it.title })
          if (validItems.size > 3) append(", +${validItems.size - 3} more")
        }
        if (payerLabel.isNotBlank()) {
          append(" • Paid by $payerLabel")
        }
      }

    suspend fun commitBulk(targetMemberUids: List<String>, verifyExistence: Boolean): Int {
      val indexedItems =
        validItems.mapIndexed { idx, item ->
          val docId = if (cleanPrefix != null) "tx_${cleanPrefix}_$idx" else txCol.document().id
          docId to item
        }
      val pendingItems =
        if (verifyExistence && cleanPrefix != null) {
          indexedItems.filter { (docId, _) -> !serverDocExists(txCol.document(docId)) }
        } else {
          indexedItems
        }
      if (pendingItems.isEmpty()) return validItems.size

      val logRef =
        if (cleanPrefix != null) logCol.document("log_${cleanPrefix}_0")
        else logCol.document()
      val skipLog =
        verifyExistence && cleanPrefix != null && serverDocExists(logRef)

      pendingItems.chunked(350).forEachIndexed { chunkIdx, chunk ->
        val batch = db.batch()
        chunk.forEach { (docId, item) ->
          val txRef = txCol.document(docId)
          batch.set(
            txRef,
            mapOf(
              "groupId" to safeGroupId,
              "cycleId" to safeCycleId,
              "memberUids" to targetMemberUids,
              "type" to TransactionType.BAZAAR.name,
              "title" to item.title,
              "notes" to cleanNotes,
              "amount" to item.amount,
              "paidByMemberId" to safePayerId,
              "dateEpochDay" to safeDateEpochDay,
              "createdByUid" to uid,
              "createdAt" to FieldValue.serverTimestamp(),
              "updatedAt" to FieldValue.serverTimestamp(),
            ),
          )
        }
        if (chunkIdx == 0 && !skipLog) {
          batch.set(
            logRef,
            buildActivityLogPayload(
              groupId = safeGroupId,
              cycleId = safeCycleId,
              memberUids = targetMemberUids,
              category = ActivityCategory.EXPENSE,
              action = ActivityAction.ADDED,
              actorUid = uid,
              actorName = actorName,
              targetMemberName = payerLabel,
              title = bulkTitle,
              changeDetail = bulkDetail,
              dateEpochDay = safeDateEpochDay,
            ),
          )
        }
        withTimeout(serverTimeoutMs) {
          batch.commit().await()
        }
      }
      return validItems.size
    }

    try {
      commitBulk(group.memberUids, checkIfAlreadyExists)
    } catch (e: TimeoutCancellationException) {
      handleFirestoreError(e, OperationType.CREATE, txCol.path)
      throw e
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val fsErr = e.unwrapFirestoreException()
      if (fsErr?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
        val freshUids = resolveFreshMemberUids(group)
        if (freshUids != null && freshUids.toSet() != group.memberUids.toSet()) {
          return@runCatching commitBulk(freshUids, verifyExistence = true)
        }
      }
      handleFirestoreError(e, OperationType.CREATE, txCol.path)
      throw e
    }
  }

  override suspend fun deleteTransaction(
    groupId: String,
    txId: String,
    actorName: String,
    currencySymbol: String,
    groupMemberUids: List<String>?,
  ): Result<Unit> = runCatching {
    val uid = requireUserId()
    val safeGroupId = MessInputValidator.requireValidId(groupId, "group")
    val safeTxId = MessInputValidator.requireValidId(txId, "transaction")
    val groupRef = db.collection("messGroups").document(safeGroupId)
    val txRef = groupRef.collection("transactions").document(safeTxId)
    try {
      val existing = txRef.get().await()
      if (!existing.exists()) {
        txRef.delete().await()
        return@runCatching
      }
      val existingTx = existing.toObject(MessTransaction::class.java)
      if (existingTx != null && existingTx.cycleId.isNotBlank() && existingTx.memberUids.isNotEmpty()) {
        val logMemberUids =
          groupMemberUids?.takeIf { it.isNotEmpty() }
            ?: runCatching {
              groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)?.memberUids
            }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: existingTx.memberUids
        val typeLabel =
          TransactionType.entries.firstOrNull { it.name == existingTx.type }?.label ?: existingTx.type
        val logRef = groupRef.collection("activityLogs").document()
        val batch = db.batch()
        batch.delete(txRef)
        batch.set(
          logRef,
          buildActivityLogPayload(
            groupId = groupId,
            cycleId = existingTx.cycleId,
            memberUids = logMemberUids,
            category = ActivityCategory.EXPENSE,
            action = ActivityAction.REMOVED,
            actorUid = uid,
            actorName = actorName,
            targetMemberName = "",
            title = existingTx.title.ifBlank { typeLabel },
            changeDetail = "Removed $currencySymbol${MessCalculator.formatMeals(existingTx.amount)} • $typeLabel",
            dateEpochDay = existingTx.dateEpochDay,
          ),
        )
        batch.commit().await()
      } else {
        txRef.delete().await()
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.DELETE, txRef.path)
      throw e
    }
  }

  override suspend fun unlockCycle(groupId: String, cycleId: String): Result<Unit> = runCatching {
    val uid = requireUserId()
    val safeGroupId = MessInputValidator.requireValidId(groupId, "group")
    val safeCycleId = MessInputValidator.requireValidId(cycleId, "cycle")
    val groupRef = db.collection("messGroups").document(safeGroupId)
    val group = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)
      ?: throw IllegalStateException("This group is no longer available.")
    check(group.ownerUid == uid) { "Only the group manager can unlock a closed cycle." }
    val cycleRef = groupRef.collection("cycles").document(safeCycleId)
    val cycle = cycleRef.get(Source.SERVER).await().toObject(MessCycle::class.java)
      ?: throw IllegalStateException("This cycle is no longer available.")
    check(cycle.status == CycleStatus.CLOSED.name) { "This cycle is already unlocked." }
    try {
      cycleRef.update(
        mapOf("status" to CycleStatus.ACTIVE.name, "updatedAt" to FieldValue.serverTimestamp())
      ).await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, cycleRef.path)
      throw e
    }
  }

  override suspend fun resetGroupData(groupId: String): Result<Unit> = runCatching {
    val uid = requireUserId()
    val safeGroupId = MessInputValidator.requireValidId(groupId, "group")
    val groupRef = db.collection("messGroups").document(safeGroupId)
    val group = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)
      ?: throw IllegalStateException("This group is no longer available.")
    check(group.ownerUid == uid) { "Only the group manager can reset group data." }
    check(uid in group.memberUids) { "You are no longer a member of this group." }

    // Reset settings first so missing deployed permissions stop the operation before any
    // operational records are deleted. Keep group identity, membership, and member profiles.
    val mode = CycleMode.MONTHLY
    val defaultWeekStartDay = 6 // Preserve the app's legacy Saturday default.
    val defaultCustomWeekStartEpochDay = -1L
    groupRef.update(
      mapOf(
        "currencySymbol" to "৳",
        "cycleMode" to mode.name,
        "weekStartDay" to defaultWeekStartDay,
        "customWeekStartEpochDay" to defaultCustomWeekStartEpochDay,
        "breakfastWeight" to FieldValue.delete(),
        "updatedAt" to FieldValue.serverTimestamp(),
      )
    ).await()

    // Delete audit logs first; deployed manager-only delete rules are required for a full reset.
    for (collectionName in listOf("activityLogs", "cycles", "mealEntries", "transactions")) {
      val collection = groupRef.collection(collectionName)
      var lastDocument: DocumentSnapshot? = null
      while (true) {
        val ordered = collection.whereArrayContains("memberUids", uid).orderBy(FieldPath.documentId())
        val pageQuery = (if (lastDocument == null) ordered else ordered.startAfter(lastDocument)).limit(400)
        val page = pageQuery.get(Source.SERVER).await()
        if (page.isEmpty) break
        val batch = db.batch()
        page.documents.forEach { batch.delete(it.reference) }
        batch.commit().await()
        lastDocument = page.documents.last()
        if (page.size() < 400) break
      }
    }

    // Start a fresh cycle from the reset default settings; retain the group's identity,
    // invite, membership, and member documents (including photos).
    val (label, startDay, endDay) = defaultCycleBounds(
      mode,
      LocalDate.now(),
      defaultWeekStartDay,
      defaultCustomWeekStartEpochDay,
    )
    val cycleRef = groupRef.collection("cycles").document()
    val batch = db.batch()
    batch.set(
      cycleRef,
      mapOf(
        "groupId" to group.id,
        "memberUids" to group.memberUids,
        "label" to label,
        "cycleType" to mode.name,
        "startDateEpochDay" to startDay,
        "endDateEpochDay" to endDay,
        "status" to CycleStatus.ACTIVE.name,
        "createdByUid" to uid,
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp(),
      ),
    )
    batch.update(
      groupRef,
      mapOf("activeCycleId" to cycleRef.id, "updatedAt" to FieldValue.serverTimestamp()),
    )
    batch.commit().await()
    Unit
  }.onFailure { error ->
    if (error !is CancellationException) {
      handleFirestoreError(error, OperationType.DELETE, "messGroups/$groupId/reset")
    }
  }

  override suspend fun switchActiveCycle(groupId: String, cycleId: String): Result<Unit> = runCatching {
    requireUserId()
    val safeGroupId = MessInputValidator.requireValidId(groupId, "group")
    val safeCycleId = MessInputValidator.requireValidId(cycleId, "cycle")
    val groupRef = db.collection("messGroups").document(safeGroupId)
    try {
      groupRef
        .update(mapOf("activeCycleId" to safeCycleId, "updatedAt" to FieldValue.serverTimestamp()))
        .await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, groupRef.path)
      throw e
    }
  }

  override suspend fun createCycle(
    group: MessGroup,
    cycleMode: CycleMode,
    referenceDate: LocalDate,
    closePreviousCycleId: String?,
    carryForwardBalances: Map<String, Double>,
    startDateEpochDay: Long?,
    endDateEpochDay: Long?,
  ): Result<String> = runCatching {
    val uid = requireUserId()
    val safeGroupId = MessInputValidator.requireValidId(group.id, "group")
    val safeCloseCycleId = MessInputValidator.requireValidOptionalId(closePreviousCycleId, "cycle").ifEmpty { null }
    val groupRef = db.collection("messGroups").document(safeGroupId)
    val cycleRef = groupRef.collection("cycles").document()
    val (label, startDay, endDay) =
      if (startDateEpochDay != null && endDateEpochDay != null) {
        val existingCycles =
          runCatching {
            groupRef.collection("cycles").get().await().toObjects(MessCycle::class.java)
          }.getOrElse { emptyList() }
        val validationError =
          CycleDatePolicy.validateRange(startDateEpochDay, endDateEpochDay, existingCycles)
        if (validationError != null) {
          throw IllegalArgumentException(validationError)
        }
        Triple(
          CycleDatePolicy.formatRange(startDateEpochDay, endDateEpochDay),
          startDateEpochDay,
          endDateEpochDay,
        )
      } else {
        defaultCycleBounds(cycleMode, referenceDate, group.weekStartDay, group.customWeekStartEpochDay)
      }

    val batch = db.batch()
    if (safeCloseCycleId != null) {
      batch.update(
        groupRef.collection("cycles").document(safeCloseCycleId),
        mapOf("status" to CycleStatus.CLOSED.name, "updatedAt" to FieldValue.serverTimestamp()),
      )
    }
    batch.set(
      cycleRef,
      mapOf(
        "groupId" to safeGroupId,
        "memberUids" to group.memberUids,
        "label" to label,
        "cycleType" to cycleMode.name,
        "startDateEpochDay" to startDay,
        "endDateEpochDay" to endDay,
        "status" to CycleStatus.ACTIVE.name,
        "createdByUid" to uid,
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp(),
      ),
    )
    batch.update(
      groupRef,
      mapOf("activeCycleId" to cycleRef.id, "updatedAt" to FieldValue.serverTimestamp()),
    )

    carryForwardBalances.forEach { (memberId, balance) ->
      if (balance > 0.5) {
        val txRef = groupRef.collection("transactions").document()
        batch.set(
          txRef,
          mapOf(
            "groupId" to group.id,
            "cycleId" to cycleRef.id,
            "memberUids" to group.memberUids,
            "type" to TransactionType.DEPOSIT.name,
            "title" to "Carried Forward Balance",
            "notes" to "Rollover credit from previous cycle",
            "amount" to balance,
            "paidByMemberId" to memberId,
            "dateEpochDay" to startDay,
            "createdByUid" to uid,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
          ),
        )
      }
    }

    try {
      batch.commit().await()
      cycleRef.id
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, cycleRef.path)
      throw e
    }
  }

  override suspend fun updateGroupSettings(
    group: MessGroup,
    name: String,
    currencySymbol: String,
    cycleMode: CycleMode,
    weekStartDay: Int,
    customWeekStartEpochDay: Long,
  ): Result<Unit> = runCatching {
    requireUserId()
    val safeGroupId = MessInputValidator.requireValidId(group.id, "group")
    val cleanGroupName = MessInputValidator.sanitizeSingleLine(name, 80)
    require(cleanGroupName.isNotEmpty()) { "Mess name cannot be empty." }
    val cleanCurrency = MessInputValidator.sanitizeSingleLine(currencySymbol, 6).ifBlank { "৳" }
    require(weekStartDay in 1..7) { "Choose a valid week-start day." }
    require(customWeekStartEpochDay >= -1L) { "Choose a valid custom week-start date." }
    val groupRef = db.collection("messGroups").document(safeGroupId)
    try {
      groupRef
        .update(
          mapOf(
            "name" to cleanGroupName,
            "currencySymbol" to cleanCurrency,
            "cycleMode" to cycleMode.name,
            "weekStartDay" to weekStartDay,
            "customWeekStartEpochDay" to customWeekStartEpochDay,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, groupRef.path)
      throw e
    }
  }

  override suspend fun importWorkbookIntoCycle(
    group: MessGroup,
    cycleId: String,
    existingMembers: List<MessMember>,
    imported: ImportedWorkbookData,
  ): Result<Pair<Int, Int>> = runCatching {
    val uid = requireUserId()
    val safeGroupId = MessInputValidator.requireValidId(group.id, "group")
    val safeCycleId = MessInputValidator.requireValidId(cycleId, "cycle")
    val groupRef = db.collection("messGroups").document(safeGroupId)
    val membersCol = groupRef.collection("members")

    val liveMembers =
      runCatching {
        withTimeout(DEFAULT_WRITE_TIMEOUT_MS) {
          membersCol.get(Source.SERVER).await().toObjects(MessMember::class.java)
        }
      }.getOrElse {
        if (it is CancellationException && it !is TimeoutCancellationException) throw it
        existingMembers
      }.ifEmpty { existingMembers }

    val liveById = liveMembers.associateBy { it.id }
    val liveByLinkedUid =
      liveMembers
        .filter { !it.isRemoved && it.linkedUid.isNotBlank() }
        .groupBy { it.linkedUid }
        .mapValues { (_, candidates) -> MemberDuplicatePolicy.pickCanonicalMember(candidates, group.ownerUid) }
    val memberIdByName =
      liveMembers
        .filter { !it.isRemoved }
        .groupBy { MessInputValidator.sanitizeSingleLine(it.name, 60).lowercase() }
        .filterKeys { it.isNotEmpty() }
        .mapValues { (_, candidates) -> MemberDuplicatePolicy.pickCanonicalMember(candidates, group.ownerUid).id }
        .toMutableMap()

    val importedRows: List<ImportedMemberRow> =
      if (imported.members.isNotEmpty()) {
        imported.members
      } else {
        imported.memberNames.map { ImportedMemberRow(name = it) }
      }

    val batchOps = mutableListOf<(com.google.firebase.firestore.WriteBatch) -> Unit>()
    val importedIdToResolvedId = mutableMapOf<String, String>()
    val renamedMemberIds = hashSetOf<String>()
    val pendingNewMemberIds = hashSetOf<String>()

    for (row in importedRows) {
      val cleanImportedId = row.memberId.trim()
      val cleanLinkedUid = row.linkedUid.trim()
      val cleanMemberName = MessInputValidator.sanitizeSingleLine(row.name, 60)
      val nameKey = cleanMemberName.lowercase()

      // Priority 1: match by stable memberId
      val matchedById = cleanImportedId.takeIf { it.isNotBlank() }?.let { liveById[it] }
      // Priority 2: match by linked Auth UID (cross-group restore or re-linked device)
      val matchedByUid = cleanLinkedUid.takeIf { it.isNotBlank() }?.let { liveByLinkedUid[it] }
      // Priority 3: legacy fallback by normalized name only when no stable ID/UID was matched
      val fallbackByNameId =
        if (matchedById == null && matchedByUid == null && nameKey.isNotEmpty()) {
          memberIdByName[nameKey]
        } else {
          null
        }
      val existingMatch = matchedById ?: matchedByUid ?: fallbackByNameId?.let { liveById[it] }

      if (existingMatch != null) {
        if (cleanImportedId.isNotBlank()) importedIdToResolvedId[cleanImportedId] = existingMatch.id
        if (nameKey.isNotEmpty()) memberIdByName[nameKey] = existingMatch.id

        // Different name for same memberId/linkedUid updates display name only — never creates a 2nd member.
        if ((matchedById != null || matchedByUid != null) &&
          cleanMemberName.isNotEmpty() &&
          cleanMemberName != existingMatch.name &&
          cleanMemberName != existingMatch.id &&
          renamedMemberIds.add(existingMatch.id) &&
          (uid == group.ownerUid || existingMatch.linkedUid == uid)
        ) {
          val existingRef = membersCol.document(MessInputValidator.requireValidId(existingMatch.id, "member"))
          batchOps.add { batch ->
            batch.update(
              existingRef,
              mapOf(
                "name" to cleanMemberName,
                "updatedAt" to FieldValue.serverTimestamp(),
              ),
            )
          }
        }
      } else if (cleanMemberName.isNotEmpty() || cleanImportedId.isNotEmpty()) {
        val resolvedName = cleanMemberName.ifBlank { cleanImportedId }
        val key = resolvedName.lowercase()
        val alreadyMappedByName = key.isNotEmpty() && memberIdByName.containsKey(key)
        if (!alreadyMappedByName) {
          pendingNewMemberIds.add(cleanImportedId.ifBlank { key })
          require(uid == group.ownerUid) { "Only the group manager can add new members during Excel import." }
          val newMemberRef = membersCol.document()
          if (cleanImportedId.isNotBlank()) importedIdToResolvedId[cleanImportedId] = newMemberRef.id
          if (key.isNotEmpty()) memberIdByName[key] = newMemberRef.id
          val safeRole =
            MemberRole.entries.firstOrNull { it.name == row.role }?.name ?: MemberRole.MEMBER.name
          batchOps.add { batch ->
            batch.set(
              newMemberRef,
              mapOf(
                "groupId" to safeGroupId,
                "memberUids" to group.memberUids,
                "name" to resolvedName,
                "linkedUid" to "",
                "role" to safeRole,
                "isActive" to row.isActive,
                "canEditMealsAndExpenses" to true,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
              ),
            )
          }
        } else {
          val reusedId = memberIdByName[key]!!
          if (cleanImportedId.isNotBlank()) importedIdToResolvedId[cleanImportedId] = reusedId
        }
      }
    }

    val mealColRef = groupRef.collection("mealEntries")
    val existingMealIds =
      runCatching {
        mealColRef.whereArrayContains("memberUids", uid).get().await().documents.map { it.id }.toSet()
      }.getOrElse { emptySet() }

    val resolvedMeals =
      imported.meals.mapNotNull { meal ->
        val rawId = meal.memberId.trim()
        val resolvedMemberId =
          rawId.takeIf { it.isNotBlank() }?.let { importedIdToResolvedId[it] ?: liveById[it]?.id }
            ?: memberIdByName[MessInputValidator.sanitizeSingleLine(meal.memberName, 60).lowercase()]
            ?: return@mapNotNull null
        val safeMealMemberId = MessInputValidator.requireValidId(resolvedMemberId, "member")
        val safeDay = MessInputValidator.validateEpochDay(meal.dateEpochDay)
        MessInputValidator.validateMealCounts(meal.lunch, meal.dinner, meal.guestMeals)
        val entryId = "${safeCycleId}_${safeDay}_${safeMealMemberId}"
        Triple(meal.copy(dateEpochDay = safeDay), safeMealMemberId, entryId)
      }

    val unindexedExistingIds =
      if (group.memberUids.size > 1) {
        coroutineScope {
          resolvedMeals
            .map { it.third }
            .distinct()
            .filter { it !in existingMealIds }
            .map { entryId ->
              async {
                val exists = runCatching { mealColRef.document(entryId).get().await().exists() }.getOrDefault(false)
                if (exists) entryId else null
              }
            }
            .awaitAll()
            .filterNotNull()
            .toSet()
        }
      } else {
        emptySet()
      }
    val allExistingMealIds = existingMealIds + unindexedExistingIds

    resolvedMeals.forEach { (meal, memberId, entryId) ->
      val mealRef = mealColRef.document(entryId)
      if (entryId in allExistingMealIds) {
        batchOps.add { batch ->
          batch.update(
            mealRef,
            mapOf(
              "lunch" to meal.lunch,
              "dinner" to meal.dinner,
              "guestMeals" to meal.guestMeals,
              "updatedByUid" to uid,
              "memberUids" to group.memberUids,
              "updatedAt" to FieldValue.serverTimestamp(),
            ),
          )
        }
      } else {
        batchOps.add { batch ->
          batch.set(
            mealRef,
            mapOf(
              "groupId" to safeGroupId,
              "cycleId" to safeCycleId,
              "memberUids" to group.memberUids,
              "memberId" to memberId,
              "dateEpochDay" to meal.dateEpochDay,
              "lunch" to meal.lunch,
              "dinner" to meal.dinner,
              "guestMeals" to meal.guestMeals,
              "updatedByUid" to uid,
              "createdAt" to FieldValue.serverTimestamp(),
              "updatedAt" to FieldValue.serverTimestamp(),
            ),
          )
        }
      }
    }

    imported.transactions.forEach { tx ->
      MessInputValidator.validateTransactionAmount(tx.amount)
      val safeTxDay = MessInputValidator.validateEpochDay(tx.dateEpochDay)
      val safeTxType =
        TransactionType.entries.firstOrNull { it.name == tx.type }?.name ?: TransactionType.BAZAAR.name
      val cleanTxTitle = MessInputValidator.sanitizeSingleLine(tx.title, 100).ifBlank { safeTxType }
      val cleanTxNotes = MessInputValidator.sanitizeNotes(tx.notes, 300)
      val rawPayerId = tx.paidByMemberId.trim()
      val payerId =
        if (rawPayerId == MessTransaction.POOL_PAYER_ID ||
          (rawPayerId.isBlank() && (tx.payerName.isBlank() || tx.payerName.equals("Mess Pool", ignoreCase = true)))
        ) {
          MessTransaction.POOL_PAYER_ID
        } else {
          rawPayerId.takeIf { it.isNotBlank() }?.let { importedIdToResolvedId[it] ?: liveById[it]?.id }
            ?: memberIdByName[MessInputValidator.sanitizeSingleLine(tx.payerName, 60).lowercase()]
            ?: MessTransaction.POOL_PAYER_ID
        }
      val txRef = groupRef.collection("transactions").document()
      batchOps.add { batch ->
        batch.set(
          txRef,
          mapOf(
            "groupId" to safeGroupId,
            "cycleId" to safeCycleId,
            "memberUids" to group.memberUids,
            "type" to safeTxType,
            "title" to cleanTxTitle,
            "notes" to cleanTxNotes,
            "amount" to tx.amount,
            "paidByMemberId" to payerId,
            "dateEpochDay" to safeTxDay,
            "createdByUid" to uid,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
          ),
        )
      }
    }

    try {
      batchOps.chunked(350).forEach { chunk ->
        val batch = db.batch()
        chunk.forEach { op -> op(batch) }
        batch.commit().await()
      }
      imported.meals.size to imported.transactions.size
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, groupRef.path)
      throw e
    }
  }

  private data class MergedSnapshotQuad(
    val members: List<MessMember>,
    val cycles: List<MessCycle>,
    val meals: List<MealEntry>,
    val txs: List<MessTransaction>,
  )

  companion object {
    private const val TAG = "MessRepository"
    internal const val DEFAULT_WRITE_TIMEOUT_MS = 10_000L
    private val INVITE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray()
    private val RANDOM = SecureRandom()

    fun generateInviteCode(): String =
      CharArray(6) { INVITE_CHARS[RANDOM.nextInt(INVITE_CHARS.size)] }.concatToString()

    fun defaultCycleBounds(
      mode: CycleMode,
      referenceDate: LocalDate,
      weekStartDay: Int = DayOfWeek.SATURDAY.value,
      customWeekStartEpochDay: Long = -1L,
    ): Triple<String, Long, Long> {
      return when (mode) {
        CycleMode.MONTHLY -> {
          val start = referenceDate.withDayOfMonth(1)
          val end = referenceDate.withDayOfMonth(referenceDate.lengthOfMonth())
          val label = start.format(DateTimeFormatter.ofPattern("MMM yyyy", Locale.US))
          Triple(label, start.toEpochDay(), end.toEpochDay())
        }
        CycleMode.WEEKLY -> {
          val start = if (customWeekStartEpochDay >= 0L) {
            val weeksFromAnchor = Math.floorDiv(referenceDate.toEpochDay() - customWeekStartEpochDay, 7L)
            LocalDate.ofEpochDay(customWeekStartEpochDay + weeksFromAnchor * 7L)
          } else {
            val safeDay = weekStartDay.coerceIn(1, 7)
            referenceDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.of(safeDay)))
          }
          val end = start.plusDays(6)
          val fmt = DateTimeFormatter.ofPattern("MMM d", Locale.US)
          val label = "${start.format(fmt)} – ${end.format(fmt)}"
          Triple(label, start.toEpochDay(), end.toEpochDay())
        }
      }
    }
  }
}
