package com.example.data.sync

import android.content.Context
import android.content.SharedPreferences
import com.example.data.model.MealEntry
import com.example.data.model.MessGroup
import com.example.data.model.MessTransaction
import com.example.domain.BulkBazaarItem
import com.example.security.KeystoreAesGcmCipher
import com.example.security.LocalPayloadCipher
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class SyncOperationStatus {
  PENDING,
  SYNCING,
  FAILED,
}

sealed interface PendingSyncOp {
  val operationId: String
  val groupId: String
  val cycleId: String
  val createdAtMillis: Long
  val status: SyncOperationStatus
  val lastError: String?

  fun withStatus(status: SyncOperationStatus, lastError: String?): PendingSyncOp
}

data class UpsertMealOp(
  override val operationId: String = newOperationId(),
  override val groupId: String,
  override val cycleId: String,
  val memberId: String,
  val dateEpochDay: Long,
  val lunch: Double,
  val dinner: Double,
  val guestMeals: Double,
  val targetMemberName: String = "",
  val actorName: String = "",
  override val createdAtMillis: Long = System.currentTimeMillis(),
  override val status: SyncOperationStatus = SyncOperationStatus.PENDING,
  override val lastError: String? = null,
) : PendingSyncOp {
  fun entryId(): String = "${cycleId}_${dateEpochDay}_${memberId}"
  fun logId(): String = "log_$operationId"

  override fun withStatus(status: SyncOperationStatus, lastError: String?): PendingSyncOp =
    copy(status = status, lastError = lastError)
}

data class AddTransactionOp(
  override val operationId: String = newOperationId(),
  override val groupId: String,
  override val cycleId: String,
  val typeName: String,
  val title: String,
  val notes: String,
  val amount: Double,
  val paidByMemberId: String,
  val dateEpochDay: Long,
  val actorName: String = "",
  val targetMemberName: String = "",
  override val createdAtMillis: Long = System.currentTimeMillis(),
  override val status: SyncOperationStatus = SyncOperationStatus.PENDING,
  override val lastError: String? = null,
) : PendingSyncOp {
  fun txId(): String = "tx_$operationId"
  fun logId(): String = "log_$operationId"

  override fun withStatus(status: SyncOperationStatus, lastError: String?): PendingSyncOp =
    copy(status = status, lastError = lastError)
}

data class AddBulkBazaarOp(
  override val operationId: String = newOperationId(),
  override val groupId: String,
  override val cycleId: String,
  val items: List<BulkBazaarItem>,
  val sharedNotes: String,
  val paidByMemberId: String,
  val dateEpochDay: Long,
  val actorName: String = "",
  val targetMemberName: String = "",
  override val createdAtMillis: Long = System.currentTimeMillis(),
  override val status: SyncOperationStatus = SyncOperationStatus.PENDING,
  override val lastError: String? = null,
) : PendingSyncOp {
  fun txId(index: Int): String = "tx_${operationId}_$index"
  fun logId(): String = "log_${operationId}_0"

  override fun withStatus(status: SyncOperationStatus, lastError: String?): PendingSyncOp =
    copy(status = status, lastError = lastError)
}

data class RenameMemberOp(
  override val operationId: String = newOperationId(),
  override val groupId: String,
  val memberId: String,
  val linkedUid: String,
  val newName: String,
  override val cycleId: String = "",
  override val createdAtMillis: Long = System.currentTimeMillis(),
  override val status: SyncOperationStatus = SyncOperationStatus.PENDING,
  override val lastError: String? = null,
) : PendingSyncOp {
  override fun withStatus(status: SyncOperationStatus, lastError: String?): PendingSyncOp =
    copy(status = status, lastError = lastError)
}

fun newOperationId(): String = UUID.randomUUID().toString().replace("-", "").take(20)

interface PendingSyncPersistence {
  fun load(userId: String): List<PendingSyncOp>
  fun save(userId: String, ops: List<PendingSyncOp>)
}

class InMemoryPendingSyncPersistence : PendingSyncPersistence {
  private val byUser = mutableMapOf<String, List<PendingSyncOp>>()

  override fun load(userId: String): List<PendingSyncOp> = byUser[userId].orEmpty()

  override fun save(userId: String, ops: List<PendingSyncOp>) {
    byUser[userId] = ops
  }
}

class SharedPrefsPendingSyncPersistence(
  context: Context,
  private val cipher: LocalPayloadCipher? =
    if (KeystoreAesGcmCipher.isAvailable()) KeystoreAesGcmCipher() else null,
  prefsName: String = PREFS_NAME,
) : PendingSyncPersistence {
  private val prefs: SharedPreferences =
    context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

  override fun load(userId: String): List<PendingSyncOp> {
    if (userId.isBlank()) return emptyList()
    val raw = prefs.getString(keyFor(userId), null) ?: return emptyList()
    val jsonText =
      if (raw.startsWith(KeystoreAesGcmCipher.ENCRYPTED_PREFIX)) {
        runCatching { cipher?.decrypt(raw) }.getOrNull() ?: return emptyList()
      } else {
        // Legacy plaintext entry from earlier builds: read once then re-encrypt on next save.
        raw
      }
    return runCatching { decodeOpsJson(jsonText) }.getOrDefault(emptyList())
  }

  override fun save(userId: String, ops: List<PendingSyncOp>) {
    if (userId.isBlank()) return
    val encoded = encodeOpsJson(ops)
    val activeCipher = cipher
    val stored =
      activeCipher?.let { safeCipher ->
        runCatching { safeCipher.encrypt(encoded) }.getOrNull()
      } ?: encoded
    prefs.edit().putString(keyFor(userId), stored).apply()
  }

  private fun keyFor(userId: String): String = "queue_$userId"

  companion object {
    private const val PREFS_NAME = "mess_pending_sync_queue_v1"

    internal fun encodeOpsJson(ops: List<PendingSyncOp>): String {
      val arr = JSONArray()
      ops.forEach { op ->
        val obj = JSONObject()
        obj.put("operationId", op.operationId)
        obj.put("groupId", op.groupId)
        obj.put("cycleId", op.cycleId)
        obj.put("createdAtMillis", op.createdAtMillis)
        obj.put("status", op.status.name)
        if (op.lastError != null) obj.put("lastError", op.lastError)
        when (op) {
          is UpsertMealOp -> {
            obj.put("kind", "MEAL")
            obj.put("memberId", op.memberId)
            obj.put("dateEpochDay", op.dateEpochDay)
            obj.put("lunch", op.lunch)
            obj.put("dinner", op.dinner)
            obj.put("guestMeals", op.guestMeals)
            obj.put("targetMemberName", op.targetMemberName)
            obj.put("actorName", op.actorName)
          }
          is AddTransactionOp -> {
            obj.put("kind", "TX")
            obj.put("typeName", op.typeName)
            obj.put("title", op.title)
            obj.put("notes", op.notes)
            obj.put("amount", op.amount)
            obj.put("paidByMemberId", op.paidByMemberId)
            obj.put("dateEpochDay", op.dateEpochDay)
            obj.put("actorName", op.actorName)
            obj.put("targetMemberName", op.targetMemberName)
          }
          is AddBulkBazaarOp -> {
            obj.put("kind", "BULK_BAZAAR")
            obj.put("sharedNotes", op.sharedNotes)
            obj.put("paidByMemberId", op.paidByMemberId)
            obj.put("dateEpochDay", op.dateEpochDay)
            obj.put("actorName", op.actorName)
            obj.put("targetMemberName", op.targetMemberName)
            val itemsArr = JSONArray()
            op.items.forEach { item ->
              val itemObj = JSONObject()
              itemObj.put("title", item.title)
              itemObj.put("amount", item.amount)
              itemsArr.put(itemObj)
            }
            obj.put("items", itemsArr)
          }
          is RenameMemberOp -> {
            obj.put("kind", "RENAME_MEMBER")
            obj.put("memberId", op.memberId)
            obj.put("linkedUid", op.linkedUid)
            obj.put("newName", op.newName)
          }
        }
        arr.put(obj)
      }
      return arr.toString()
    }

    internal fun decodeOpsJson(raw: String): List<PendingSyncOp> {
      val arr = JSONArray(raw)
      return buildList {
        for (i in 0 until arr.length()) {
          val obj = arr.optJSONObject(i) ?: continue
          val kind = obj.optString("kind")
          val opId = obj.optString("operationId").takeIf { it.isNotBlank() } ?: continue
          val groupId = obj.optString("groupId").orEmpty()
          val cycleId = obj.optString("cycleId").orEmpty()
          if (kind != "RENAME_MEMBER" && (groupId.isBlank() || cycleId.isBlank())) continue
          val createdAt = obj.optLong("createdAtMillis", 0L)
          val rawStatus = obj.optString("status")
          val status =
            SyncOperationStatus.entries.firstOrNull { it.name == rawStatus }
              ?.let { if (it == SyncOperationStatus.SYNCING) SyncOperationStatus.PENDING else it }
              ?: SyncOperationStatus.PENDING
          val lastError = obj.optString("lastError", "").takeIf { it.isNotBlank() }

          when (kind) {
            "MEAL" -> {
              val memberId = obj.optString("memberId").takeIf { it.isNotBlank() } ?: continue
              add(
                UpsertMealOp(
                  operationId = opId,
                  groupId = groupId,
                  cycleId = cycleId,
                  memberId = memberId,
                  dateEpochDay = obj.optLong("dateEpochDay", 0L),
                  lunch = obj.optDouble("lunch", 0.0),
                  dinner = obj.optDouble("dinner", 0.0),
                  guestMeals = obj.optDouble("guestMeals", 0.0),
                  targetMemberName = obj.optString("targetMemberName"),
                  actorName = obj.optString("actorName"),
                  createdAtMillis = createdAt,
                  status = status,
                  lastError = lastError,
                )
              )
            }
            "TX" -> {
              val title = obj.optString("title").takeIf { it.isNotBlank() } ?: continue
              add(
                AddTransactionOp(
                  operationId = opId,
                  groupId = groupId,
                  cycleId = cycleId,
                  typeName = obj.optString("typeName"),
                  title = title,
                  notes = obj.optString("notes"),
                  amount = obj.optDouble("amount", 0.0),
                  paidByMemberId = obj.optString("paidByMemberId"),
                  dateEpochDay = obj.optLong("dateEpochDay", 0L),
                  actorName = obj.optString("actorName"),
                  targetMemberName = obj.optString("targetMemberName"),
                  createdAtMillis = createdAt,
                  status = status,
                  lastError = lastError,
                )
              )
            }
            "BULK_BAZAAR" -> {
              val itemsArr = obj.optJSONArray("items") ?: continue
              val items =
                buildList {
                  for (j in 0 until itemsArr.length()) {
                    val itemObj = itemsArr.optJSONObject(j) ?: continue
                    val title = itemObj.optString("title").takeIf { it.isNotBlank() } ?: continue
                    val amount = itemObj.optDouble("amount", 0.0)
                    if (amount > 0.0) add(BulkBazaarItem(title = title, amount = amount))
                  }
                }
              if (items.isNotEmpty()) {
                add(
                  AddBulkBazaarOp(
                    operationId = opId,
                    groupId = groupId,
                    cycleId = cycleId,
                    items = items,
                    sharedNotes = obj.optString("sharedNotes"),
                    paidByMemberId = obj.optString("paidByMemberId"),
                    dateEpochDay = obj.optLong("dateEpochDay", 0L),
                    actorName = obj.optString("actorName"),
                    targetMemberName = obj.optString("targetMemberName"),
                    createdAtMillis = createdAt,
                    status = status,
                    lastError = lastError,
                  )
                )
              }
            }
            "RENAME_MEMBER" -> {
              val newName = obj.optString("newName").takeIf { it.isNotBlank() } ?: continue
              add(
                RenameMemberOp(
                  operationId = opId,
                  groupId = groupId,
                  memberId = obj.optString("memberId"),
                  linkedUid = obj.optString("linkedUid"),
                  newName = newName,
                  cycleId = cycleId,
                  createdAtMillis = createdAt,
                  status = status,
                  lastError = lastError,
                )
              )
            }
          }
        }
      }
    }
  }
}

class PendingSyncStore(
  private val userId: String,
  private val persistence: PendingSyncPersistence = InMemoryPendingSyncPersistence(),
) {
  private val lock = Any()
  private val _ops = MutableStateFlow(persistence.load(userId))
  val ops: StateFlow<List<PendingSyncOp>> = _ops.asStateFlow()

  fun currentOps(): List<PendingSyncOp> = synchronized(lock) { _ops.value }

  fun enqueueMeal(op: UpsertMealOp) {
    synchronized(lock) {
      val updated =
        _ops.value.filterNot { existing ->
          existing is UpsertMealOp &&
            existing.groupId == op.groupId &&
            existing.cycleId == op.cycleId &&
            existing.memberId == op.memberId &&
            existing.dateEpochDay == op.dateEpochDay
        } + op
      commitLocked(updated)
    }
  }

  fun enqueueTransaction(op: AddTransactionOp) {
    synchronized(lock) {
      commitLocked(_ops.value + op)
    }
  }

  fun enqueueBulkBazaar(op: AddBulkBazaarOp) {
    synchronized(lock) {
      commitLocked(_ops.value + op)
    }
  }

  fun enqueueRename(op: RenameMemberOp) {
    synchronized(lock) {
      val updated =
        _ops.value.filterNot { existing ->
          existing is RenameMemberOp &&
            existing.groupId == op.groupId &&
            (existing.memberId == op.memberId ||
              (op.linkedUid.isNotBlank() && existing.linkedUid == op.linkedUid))
        } + op
      commitLocked(updated)
    }
  }

  fun updateStatus(operationId: String, status: SyncOperationStatus, lastError: String?) {
    synchronized(lock) {
      val updated =
        _ops.value.map { op ->
          if (op.operationId == operationId) op.withStatus(status, lastError) else op
        }
      commitLocked(updated)
    }
  }

  fun removeIfMatching(operationId: String) {
    synchronized(lock) {
      val updated = _ops.value.filterNot { it.operationId == operationId }
      if (updated.size != _ops.value.size) {
        commitLocked(updated)
      }
    }
  }

  fun dismissFailedForGroup(groupId: String) {
    synchronized(lock) {
      val updated =
        _ops.value.filterNot {
          it.groupId == groupId && it.status == SyncOperationStatus.FAILED
        }
      if (updated.size != _ops.value.size) {
        commitLocked(updated)
      }
    }
  }

  private fun commitLocked(updated: List<PendingSyncOp>) {
    _ops.value = updated
    persistence.save(userId, updated)
  }

  companion object {
    fun applyPendingMeals(
      remoteMeals: List<MealEntry>,
      pendingOps: List<PendingSyncOp>,
      group: MessGroup,
      currentUserId: String,
    ): List<MealEntry> {
      val mealOps =
        pendingOps
          .filterIsInstance<UpsertMealOp>()
          .filter { it.groupId == group.id }
      if (mealOps.isEmpty()) return remoteMeals

      val merged = remoteMeals.toMutableList()
      mealOps.forEach { op ->
        val entryId = op.entryId()
        val overlayEntry =
          MealEntry(
            id = entryId,
            groupId = op.groupId,
            cycleId = op.cycleId,
            memberUids = group.memberUids,
            memberId = op.memberId,
            dateEpochDay = op.dateEpochDay,
            lunch = op.lunch,
            dinner = op.dinner,
            guestMeals = op.guestMeals,
            updatedByUid = currentUserId,
          )
        val idx =
          merged.indexOfFirst {
            it.id == entryId ||
              (it.cycleId == op.cycleId &&
                it.dateEpochDay == op.dateEpochDay &&
                it.memberId == op.memberId)
          }
        if (idx >= 0) {
          merged[idx] = overlayEntry
        } else {
          merged.add(overlayEntry)
        }
      }
      return merged
    }

    fun applyPendingTransactions(
      remoteTransactions: List<MessTransaction>,
      pendingOps: List<PendingSyncOp>,
      group: MessGroup,
      currentUserId: String,
    ): List<MessTransaction> {
      val txOps =
        pendingOps.filter {
          it.groupId == group.id && (it is AddTransactionOp || it is AddBulkBazaarOp)
        }
      if (txOps.isEmpty()) return remoteTransactions

      val existingIds = remoteTransactions.map { it.id }.toHashSet()
      val overlays = mutableListOf<MessTransaction>()

      txOps.forEach { op ->
        when (op) {
          is AddTransactionOp -> {
            val id = op.txId()
            if (id !in existingIds) {
              existingIds.add(id)
              overlays.add(
                MessTransaction(
                  id = id,
                  groupId = op.groupId,
                  cycleId = op.cycleId,
                  memberUids = group.memberUids,
                  type = op.typeName,
                  title = op.title,
                  notes = op.notes,
                  amount = op.amount,
                  paidByMemberId = op.paidByMemberId,
                  dateEpochDay = op.dateEpochDay,
                  createdByUid = currentUserId,
                )
              )
            }
          }
          is AddBulkBazaarOp -> {
            op.items.forEachIndexed { index, item ->
              val id = op.txId(index)
              if (id !in existingIds) {
                existingIds.add(id)
                overlays.add(
                  MessTransaction(
                    id = id,
                    groupId = op.groupId,
                    cycleId = op.cycleId,
                    memberUids = group.memberUids,
                    type = "BAZAAR",
                    title = item.title,
                    notes = op.sharedNotes,
                    amount = item.amount,
                    paidByMemberId = op.paidByMemberId,
                    dateEpochDay = op.dateEpochDay,
                    createdByUid = currentUserId,
                  )
                )
              }
            }
          }
          is UpsertMealOp, is RenameMemberOp -> Unit
        }
      }

      return if (overlays.isEmpty()) {
        remoteTransactions
      } else {
        (overlays + remoteTransactions).sortedByDescending { it.dateEpochDay }
      }
    }
  }
}
