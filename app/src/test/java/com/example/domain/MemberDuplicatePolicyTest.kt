package com.example.domain

import com.example.data.model.CycleStatus
import com.example.data.model.MealEntry
import com.example.data.model.MemberRole
import com.example.data.model.MessCycle
import com.example.data.model.MessMember
import com.example.data.model.MessTransaction
import com.example.data.model.TransactionType
import com.google.firebase.Timestamp
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemberDuplicatePolicyTest {

  private val today = LocalDate.of(2026, 12, 10).toEpochDay()

  @Test
  fun findDuplicateCandidates_detectsSameUidUnderDifferentNames_andUnlinkedSameName() {
    val manager =
      MessMember(
        id = "m_mgr",
        groupId = "g1",
        name = "Alice",
        linkedUid = "uid_alice",
        role = MemberRole.MANAGER.name,
      )
    val bobPrimary =
      MessMember(
        id = "m_bob_new",
        groupId = "g1",
        name = "Bobby Verified",
        linkedUid = "uid_bob",
        role = MemberRole.MEMBER.name,
        updatedAt = Timestamp(200, 0),
      )
    val bobLegacyDifferentName =
      MessMember(
        id = "m_bob_old",
        groupId = "g1",
        name = "Bob Old",
        linkedUid = "uid_bob",
        role = MemberRole.MEMBER.name,
        updatedAt = Timestamp(100, 0),
      )
    val rahimLinked =
      MessMember(
        id = "m_rahim_linked",
        groupId = "g1",
        name = "Rahim",
        linkedUid = "uid_rahim",
        role = MemberRole.MEMBER.name,
      )
    val rahimOffline =
      MessMember(
        id = "m_rahim_offline",
        groupId = "g1",
        name = "  rahim ",
        linkedUid = "",
        role = MemberRole.MEMBER.name,
      )

    val members = listOf(manager, bobLegacyDifferentName, bobPrimary, rahimOffline, rahimLinked)
    val candidates = MemberDuplicatePolicy.findDuplicateCandidates(members, ownerUid = "uid_alice")

    assertEquals(2, candidates.size)
    val uidCandidate = candidates.first { it.duplicate.id == "m_bob_old" }
    assertEquals("m_bob_new", uidCandidate.canonical.id)
    assertEquals("Same account UID", uidCandidate.reason)

    val nameCandidate = candidates.first { it.duplicate.id == "m_rahim_offline" }
    assertEquals("m_rahim_linked", nameCandidate.canonical.id)
    assertEquals("Unlinked duplicate name", nameCandidate.reason)

    // Resolved canonical linked member ignores duplicate ordering and picks bobPrimary consistently.
    assertEquals("m_bob_new", MemberDuplicatePolicy.resolveCanonicalLinkedMember(members, "uid_bob")?.id)
  }

  @Test
  fun verifyMergePreservesTotals_verifiesExactMatch_andRejectsMissingOrLingeringRecords() {
    val cycle =
      MessCycle(
        id = "c1",
        groupId = "g1",
        label = "Dec 2026",
        startDateEpochDay = today - 5,
        endDateEpochDay = today + 20,
        status = CycleStatus.ACTIVE.name,
      )
    val alice = MessMember(id = "m1", groupId = "g1", name = "Alice", linkedUid = "u1", role = MemberRole.MANAGER.name, isActive = true)
    val bobPrimary = MessMember(id = "m2", groupId = "g1", name = "Bob New", linkedUid = "u2", isActive = true)
    val bobDup = MessMember(id = "m3", groupId = "g1", name = "Bob Old", linkedUid = "", isActive = true)

    val beforeMembers = listOf(alice, bobPrimary, bobDup)
    val beforeMeals =
      listOf(
        MealEntry(id = "e1", cycleId = "c1", memberId = alice.id, dateEpochDay = today, lunch = 1.0, dinner = 1.0),
        MealEntry(id = "e2", cycleId = "c1", memberId = bobPrimary.id, dateEpochDay = today, lunch = 1.0),
        MealEntry(id = "e3", cycleId = "c1", memberId = bobDup.id, dateEpochDay = today, dinner = 1.0, guestMeals = 2.0),
      )
    val beforeTxs =
      listOf(
        MessTransaction(id = "t1", cycleId = "c1", type = TransactionType.BAZAAR.name, title = "Market", amount = 600.0, paidByMemberId = bobDup.id, dateEpochDay = today),
        MessTransaction(id = "t2", cycleId = "c1", type = TransactionType.DEPOSIT.name, title = "Deposit", amount = 300.0, paidByMemberId = alice.id, dateEpochDay = today),
      )

    val afterMembers = listOf(alice, bobPrimary)
    val afterMeals =
      listOf(
        beforeMeals[0],
        MealEntry(id = "e2", cycleId = "c1", memberId = bobPrimary.id, dateEpochDay = today, lunch = 1.0, dinner = 1.0, guestMeals = 2.0),
        MealEntry(id = "e3", cycleId = "c1", memberId = bobDup.id, dateEpochDay = today, lunch = 0.0, dinner = 0.0, guestMeals = 0.0),
      )
    val afterTxs =
      listOf(
        beforeTxs[0].copy(paidByMemberId = bobPrimary.id),
        beforeTxs[1],
      )

    val validResult =
      MemberDuplicatePolicy.verifyMergePreservesTotals(
        cycles = listOf(cycle),
        beforeMembers = beforeMembers,
        beforeMeals = beforeMeals,
        beforeTxs = beforeTxs,
        afterMembers = afterMembers,
        afterMeals = afterMeals,
        afterTxs = afterTxs,
        canonicalId = bobPrimary.id,
        duplicateId = bobDup.id,
      )
    assertTrue(validResult.matches)

    // Missing a migrated meal fails verification before retiring duplicate.
    val brokenMealsResult =
      MemberDuplicatePolicy.verifyMergePreservesTotals(
        cycles = listOf(cycle),
        beforeMembers = beforeMembers,
        beforeMeals = beforeMeals,
        beforeTxs = beforeTxs,
        afterMembers = afterMembers,
        afterMeals = listOf(afterMeals[0], afterMeals[1].copy(guestMeals = 0.0), afterMeals[2]),
        afterTxs = afterTxs,
        canonicalId = bobPrimary.id,
        duplicateId = bobDup.id,
      )
    assertFalse(brokenMealsResult.matches)
    assertTrue(brokenMealsResult.mismatchReason!!.isNotBlank())
  }
}
