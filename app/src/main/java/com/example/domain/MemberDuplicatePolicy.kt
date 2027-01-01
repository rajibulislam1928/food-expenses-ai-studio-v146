package com.example.domain

import com.example.data.model.MealEntry
import com.example.data.model.MemberRole
import com.example.data.model.MessCycle
import com.example.data.model.MessMember
import com.example.data.model.MessTransaction
import java.util.Locale
import kotlin.math.abs

data class DuplicateMemberCandidate(
  val canonical: MessMember,
  val duplicate: MessMember,
  val reason: String,
)

data class MemberMergeVerificationResult(
  val matches: Boolean,
  val mismatchReason: String? = null,
)

/**
 * Pure identity resolution, duplicate detection, and pre/post-merge accounting verification
 * keyed strictly on stable memberId / linked Auth UID.
 */
object MemberDuplicatePolicy {

  private const val EPSILON = 0.001

  fun normalizeName(name: String): String =
    name.trim().replace(Regex("\\s+"), " ").lowercase(Locale.US)

  fun pickCanonicalMember(
    candidates: List<MessMember>,
    ownerUid: String = "",
  ): MessMember {
    require(candidates.isNotEmpty()) { "Candidates list must not be empty." }
    return candidates.minWith(
      compareBy<MessMember> { it.isRemoved }
        .thenBy { !(it.role == MemberRole.MANAGER.name || (ownerUid.isNotBlank() && it.linkedUid == ownerUid)) }
        .thenBy { it.linkedUid.isBlank() }
        .thenBy { it.avatarBase64.isBlank() }
        .thenByDescending { it.updatedAt?.toDate()?.time ?: 0L }
        .thenBy { it.createdAt?.toDate()?.time ?: Long.MAX_VALUE }
        .thenBy { it.id }
    )
  }

  /**
   * Resolves a signed-in user's canonical member record by Auth UID only (never by display name).
   */
  fun resolveCanonicalLinkedMember(
    members: List<MessMember>,
    uid: String,
    includeRemovedFallback: Boolean = false,
  ): MessMember? {
    if (uid.isBlank()) return null
    val activeLinked = members.filter { !it.isRemoved && it.linkedUid == uid }
    if (activeLinked.isNotEmpty()) return pickCanonicalMember(activeLinked)
    if (includeRemovedFallback) {
      val anyLinked = members.filter { it.linkedUid == uid }
      if (anyLinked.isNotEmpty()) return pickCanonicalMember(anyLinked)
    }
    return null
  }

  /**
   * Finds likely duplicate member profiles in a group:
   * 1) Multiple active profiles linked to the same Firebase Auth UID (even under different names).
   * 2) Active profiles sharing the same normalized name where at least one is an unlinked row.
   */
  fun findDuplicateCandidates(
    members: List<MessMember>,
    ownerUid: String = "",
  ): List<DuplicateMemberCandidate> {
    val activeRows = members.filter { !it.isRemoved }
    val seenDuplicateIds = linkedSetOf<String>()
    val candidates = mutableListOf<DuplicateMemberCandidate>()

    activeRows
      .filter { it.linkedUid.isNotBlank() }
      .groupBy { it.linkedUid }
      .values
      .filter { it.size > 1 }
      .forEach { sameUidGroup ->
        val canonical = pickCanonicalMember(sameUidGroup, ownerUid)
        sameUidGroup
          .filter { it.id != canonical.id && seenDuplicateIds.add(it.id) }
          .forEach { dup ->
            candidates.add(
              DuplicateMemberCandidate(
                canonical = canonical,
                duplicate = dup,
                reason = "Same account UID",
              )
            )
          }
      }

    activeRows
      .filter { it.id !in seenDuplicateIds && normalizeName(it.name).isNotEmpty() }
      .groupBy { normalizeName(it.name) }
      .values
      .filter { it.size > 1 }
      .forEach { sameNameGroup ->
        val canonical = pickCanonicalMember(sameNameGroup, ownerUid)
        sameNameGroup
          .filter { it.id != canonical.id && seenDuplicateIds.add(it.id) }
          .forEach { dup ->
            candidates.add(
              DuplicateMemberCandidate(
                canonical = canonical,
                duplicate = dup,
                reason =
                  if (dup.linkedUid.isBlank()) "Unlinked duplicate name"
                  else "Duplicate display name",
              )
            )
          }
      }

    return candidates
  }

  fun verifyMergePreservesTotals(
    cycles: List<MessCycle>,
    beforeMembers: List<MessMember>,
    beforeMeals: List<MealEntry>,
    beforeTxs: List<MessTransaction>,
    afterMembers: List<MessMember>,
    afterMeals: List<MealEntry>,
    afterTxs: List<MessTransaction>,
    canonicalId: String,
    duplicateId: String,
  ): MemberMergeVerificationResult {
    val lingeringNonZeroMeals =
      afterMeals.filter { it.memberId == duplicateId && it.totalMeals() > EPSILON }
    if (lingeringNonZeroMeals.isNotEmpty()) {
      return MemberMergeVerificationResult(
        matches = false,
        mismatchReason = "${lingeringNonZeroMeals.size} meal record(s) still remain under duplicate member.",
      )
    }
    val lingeringTxs = afterTxs.filter { it.paidByMemberId == duplicateId }
    if (lingeringTxs.isNotEmpty()) {
      return MemberMergeVerificationResult(
        matches = false,
        mismatchReason = "${lingeringTxs.size} transaction record(s) still remain under duplicate member.",
      )
    }

    val cycleIds =
      (cycles.map { it.id } + beforeMeals.map { it.cycleId } + beforeTxs.map { it.cycleId })
        .filter { it.isNotBlank() }
        .distinct()
        .ifEmpty { listOf("") }

    for (cid in cycleIds) {
      val bMeals = if (cid.isEmpty()) beforeMeals else beforeMeals.filter { it.cycleId == cid }
      val bTxs = if (cid.isEmpty()) beforeTxs else beforeTxs.filter { it.cycleId == cid }
      val aMeals = if (cid.isEmpty()) afterMeals else afterMeals.filter { it.cycleId == cid }
      val aTxs = if (cid.isEmpty()) afterTxs else afterTxs.filter { it.cycleId == cid }

      val beforeSummary = MessCalculator.computeCycleSummary(beforeMembers, bMeals, bTxs)
      val afterSummary = MessCalculator.computeCycleSummary(afterMembers, aMeals, aTxs)

      val aggregateChecks =
        listOf(
          Triple("totalMeals", beforeSummary.totalMeals, afterSummary.totalMeals),
          Triple("totalOwnMeals", beforeSummary.totalOwnMeals, afterSummary.totalOwnMeals),
          Triple("totalGuestMeals", beforeSummary.totalGuestMeals, afterSummary.totalGuestMeals),
          Triple("totalBazaar", beforeSummary.totalBazaar, afterSummary.totalBazaar),
          Triple("totalFixed", beforeSummary.totalFixed, afterSummary.totalFixed),
          Triple("totalDeposits", beforeSummary.totalDeposits, afterSummary.totalDeposits),
          Triple("totalSettlementsIn", beforeSummary.totalSettlementsIn, afterSummary.totalSettlementsIn),
          Triple("totalSettlementsOut", beforeSummary.totalSettlementsOut, afterSummary.totalSettlementsOut),
          Triple("messPoolCashBalance", beforeSummary.messPoolCashBalance, afterSummary.messPoolCashBalance),
          Triple("mealRate", beforeSummary.mealRate, afterSummary.mealRate),
        )
      for ((metric, beforeVal, afterVal) in aggregateChecks) {
        if (abs(beforeVal - afterVal) > EPSILON) {
          return MemberMergeVerificationResult(
            matches = false,
            mismatchReason = "Cycle $cid metric '$metric' changed ($beforeVal -> $afterVal).",
          )
        }
      }

      val beforeCanon = beforeSummary.standings.firstOrNull { it.member.id == canonicalId }
      val beforeDup = beforeSummary.standings.firstOrNull { it.member.id == duplicateId }
      val afterCanon = afterSummary.standings.firstOrNull { it.member.id == canonicalId }
      if (afterCanon == null) {
        return MemberMergeVerificationResult(
          matches = false,
          mismatchReason = "Canonical member standing missing after merge.",
        )
      }
      val expectedCanonMeals = (beforeCanon?.totalMeals ?: 0.0) + (beforeDup?.totalMeals ?: 0.0)
      val expectedCanonGuestMeals = (beforeCanon?.guestMeals ?: 0.0) + (beforeDup?.guestMeals ?: 0.0)
      val expectedCanonCredits = (beforeCanon?.totalCredits ?: 0.0) + (beforeDup?.totalCredits ?: 0.0)
      val expectedCanonMealCost = (beforeCanon?.mealCost ?: 0.0) + (beforeDup?.mealCost ?: 0.0)
      if (abs(expectedCanonMeals - afterCanon.totalMeals) > EPSILON ||
        abs(expectedCanonGuestMeals - afterCanon.guestMeals) > EPSILON ||
        abs(expectedCanonMealCost - afterCanon.mealCost) > EPSILON ||
        abs(expectedCanonCredits - afterCanon.totalCredits) > EPSILON
      ) {
        return MemberMergeVerificationResult(
          matches = false,
          mismatchReason = "Combined canonical meal/credit standing mismatch in cycle $cid.",
        )
      }

      val dupWasActive = beforeDup?.member?.isActive == true
      val fixedShareCountShifted = beforeSummary.totalFixed > EPSILON && dupWasActive

      val totalBeforeNet = beforeSummary.standings.sumOf { it.netBalance }
      val totalAfterNet = afterSummary.standings.sumOf { it.netBalance }
      if (abs(totalBeforeNet - totalAfterNet) > EPSILON) {
        return MemberMergeVerificationResult(
          matches = false,
          mismatchReason = "Sum of dues/refunds changed in cycle $cid ($totalBeforeNet -> $totalAfterNet).",
        )
      }

      if (!fixedShareCountShifted) {
        val expectedCanonNet = (beforeCanon?.netBalance ?: 0.0) + (beforeDup?.netBalance ?: 0.0)
        if (abs(expectedCanonNet - afterCanon.netBalance) > EPSILON) {
          return MemberMergeVerificationResult(
            matches = false,
            mismatchReason = "Combined canonical net balance mismatch in cycle $cid.",
          )
        }
      }

      val afterById = afterSummary.standings.associateBy { it.member.id }
      for (bStanding in beforeSummary.standings) {
        val mid = bStanding.member.id
        if (mid == canonicalId || mid == duplicateId) continue
        val aStanding = afterById[mid]
          ?: return MemberMergeVerificationResult(
            matches = false,
            mismatchReason = "Member $mid missing after merge.",
          )
        val sameCommon =
          abs(bStanding.totalMeals - aStanding.totalMeals) <= EPSILON &&
            abs(bStanding.mealCost - aStanding.mealCost) <= EPSILON &&
            abs(bStanding.totalCredits - aStanding.totalCredits) <= EPSILON
        val sameWithFixed =
          fixedShareCountShifted ||
            (abs(bStanding.totalPayable - aStanding.totalPayable) <= EPSILON &&
              abs(bStanding.netBalance - aStanding.netBalance) <= EPSILON)
        if (!sameCommon || !sameWithFixed) {
          return MemberMergeVerificationResult(
            matches = false,
            mismatchReason = "Unaffected member $mid totals changed in cycle $cid.",
          )
        }
      }
    }
    return MemberMergeVerificationResult(matches = true)
  }
}
