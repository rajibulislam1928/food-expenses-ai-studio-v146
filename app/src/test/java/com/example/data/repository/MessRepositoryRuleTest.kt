package com.example.data.repository

import com.example.base.FirestoreEmulatorTestBase
import com.example.data.export.XlsxCodec
import com.example.data.model.CycleMode
import com.example.data.model.CycleStatus
import com.example.data.model.MealEntry
import com.example.data.model.MessCycle
import com.example.data.model.MessGroup
import com.example.data.model.MessMember
import com.example.data.model.MessTransaction
import com.example.data.model.TransactionType
import com.example.domain.MessCalculator
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessRepositoryRuleTest : FirestoreEmulatorTestBase() {

  @Test
  fun managerReset_clearsOperationalRecordsAndKeepsMemberPhotos() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(8)
    val uid = signInTestUser("reset_$suffix@test.com")
    val repo = MessRepository(firestore, auth)
    val groupId = repo.createMessGroup(
      name = "Reset Test $suffix",
      currencySymbol = "₹",
      cycleMode = CycleMode.WEEKLY,
      creatorMemberName = "Manager",
      initialMemberNames = listOf("Rahim"),
    ).getOrThrow()
    val groupRef = firestore.collection("messGroups").document(groupId)
    val group = groupRef.get().await().toObject(MessGroup::class.java)!!
    val managerMember = groupRef.collection("members")
      .whereArrayContains("memberUids", uid).whereEqualTo("linkedUid", uid).get().await()
      .documents.first().toObject(MessMember::class.java)!!
    val currentCycleId = group.activeCycleId
    repo.updateMyMemberPhoto(groupId, managerMember, "cGhvdG8=").getOrThrow()

    repo.upsertMealEntry(
      group = group,
      cycleId = currentCycleId,
      memberId = managerMember.id,
      dateEpochDay = LocalDate.now().toEpochDay(),
      lunch = 1.0,
      dinner = 1.0,
      guestMeals = 0.0,
      targetMemberName = managerMember.name,
      actorName = managerMember.name,
    ).getOrThrow()
    repo.addTransaction(
      group = group,
      cycleId = currentCycleId,
      type = TransactionType.BAZAAR,
      title = "Rice",
      notes = "",
      amount = 50.0,
      paidByMemberId = managerMember.id,
      dateEpochDay = LocalDate.now().toEpochDay(),
      actorName = managerMember.name,
      targetMemberName = managerMember.name,
    ).getOrThrow()
    repo.resetGroupData(groupId).getOrThrow()
    val savedGroup = groupRef.get().await().toObject(MessGroup::class.java)!!
    assertEquals(group.name, savedGroup.name)
    assertEquals(group.memberUids, savedGroup.memberUids)
    assertEquals("৳", savedGroup.currencySymbol)
    assertEquals(CycleMode.MONTHLY.name, savedGroup.cycleMode)
    assertEquals(6, savedGroup.weekStartDay)
    assertEquals(-1L, savedGroup.customWeekStartEpochDay)
    assertTrue(savedGroup.activeCycleId != currentCycleId)
    assertEquals(0, groupRef.collection("mealEntries").whereArrayContains("memberUids", uid).get().await().size())
    assertEquals(0, groupRef.collection("transactions").whereArrayContains("memberUids", uid).get().await().size())
    assertEquals(0, groupRef.collection("activityLogs").whereArrayContains("memberUids", uid).get().await().size())
    val cycles = groupRef.collection("cycles").whereArrayContains("memberUids", uid).get().await()
    assertEquals(1, cycles.size())
    assertEquals("ACTIVE", cycles.documents.single().getString("status"))
    val members = groupRef.collection("members").whereArrayContains("memberUids", uid).get().await()
    assertEquals(2, members.size())
    assertEquals("cGhvdG8=", members.documents.first { it.getString("linkedUid") == uid }.getString("avatarBase64"))
  }

  @Test
  fun createMessGroup_authenticatedUser_createsGroupCycleAndMember() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(8)
    val uid = signInTestUser("alice_$suffix@test.com")
    val repo = MessRepository(firestore, auth)

    withTimeout(DEFAULT_TIMEOUT_MS) { repo.ensureUserProfile("Alice", "alice@test.com").getOrThrow() }
    val groupId =
      withTimeout(DEFAULT_TIMEOUT_MS) {
        repo
          .createMessGroup(
            name = "Emerald Hostel $suffix",
            currencySymbol = "৳",
            cycleMode = CycleMode.MONTHLY,
            creatorMemberName = "Alice",
            initialMemberNames = listOf("Rahim", "Karim"),
          )
          .getOrThrow()
      }

    val groups =
      withTimeout(FLOW_TIMEOUT_MS) {
        repo.observeUserGroups(uid).first { list -> list.any { it.id == groupId } }
      }
    assertTrue(groups.any { it.id == groupId && it.ownerUid == uid })

    val members =
      withTimeout(FLOW_TIMEOUT_MS) {
        repo.observeGroupMembers(groupId, uid).first { it.size >= 3 }
      }
    assertEquals(3, members.size)
  }

  @Test
  fun joinByInviteCode_crossUserIsolationAndJoinFlow_succeedsForInvitedUser() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(8)
    val aliceUid = signInTestUser("alice_join_$suffix@test.com")
    val aliceRepo = MessRepository(firestore, auth)

    val groupId =
      withTimeout(DEFAULT_TIMEOUT_MS) {
        aliceRepo
          .createMessGroup(
            name = "North Wing $suffix",
            currencySymbol = "৳",
            cycleMode = CycleMode.WEEKLY,
            creatorMemberName = "Alice",
          )
          .getOrThrow()
      }

    val group =
      withTimeout(FLOW_TIMEOUT_MS) {
        aliceRepo.observeUserGroups(aliceUid).first { it.any { g -> g.id == groupId } }
      }.first { it.id == groupId }

    // Charlie (uninvited) cannot observe Alice's group cycles
    val charlieUid = signInTestUser("charlie_$suffix@test.com")
    val charlieRepo = MessRepository(firestore, auth)
    val charlieGroups =
      withTimeout(FLOW_TIMEOUT_MS) { charlieRepo.observeUserGroups(charlieUid).first() }
    assertTrue(charlieGroups.none { it.id == groupId })

    // Bob cannot read the group before joining, but the invite flow must still succeed.
    val bobUid = signInTestUser("bob_$suffix@test.com")
    val groupRef = firestore.collection("messGroups").document(groupId)
    val preJoinRead = runCatching { groupRef.get(Source.SERVER).await() }
    assertTrue("A non-member must not read group data before joining", preJoinRead.isFailure)
    val bobRepo = MessRepository(firestore, auth)
    val joinedId =
      withTimeout(DEFAULT_TIMEOUT_MS) {
        bobRepo.joinMessGroupByInviteCode(group.inviteCode, "Bob").getOrThrow()
      }
    assertEquals(groupId, joinedId)

    val bobGroups =
      withTimeout(FLOW_TIMEOUT_MS) {
        bobRepo.observeUserGroups(bobUid).first { it.any { g -> g.id == groupId } }
      }
    assertTrue(bobGroups.any { it.id == groupId && bobUid in it.memberUids })
    val joinedGroupSnapshot = groupRef.get(Source.SERVER).await()
    val joinedGroup = joinedGroupSnapshot.toObject(MessGroup::class.java)!!
    assertTrue(aliceUid in joinedGroup.editorUids)
    assertTrue(bobUid in joinedGroup.editorUids)
    assertTrue(joinedGroup.editPermissionsInitialized)
  }

  @Test
  fun upsertMealAndTransaction_authenticatedMember_persistsAndEmits() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(8)
    val uid = signInTestUser("meals_$suffix@test.com")
    val repo = MessRepository(firestore, auth)

    val groupId =
      withTimeout(DEFAULT_TIMEOUT_MS) {
        repo
          .createMessGroup(
            name = "Bazaar Mess $suffix",
            currencySymbol = "৳",
            cycleMode = CycleMode.MONTHLY,
            creatorMemberName = "Alice",
          )
          .getOrThrow()
      }

    val group =
      withTimeout(FLOW_TIMEOUT_MS) {
        repo.observeUserGroups(uid).first { it.any { g -> g.id == groupId } }
      }.first { it.id == groupId }

    val members =
      withTimeout(FLOW_TIMEOUT_MS) {
        repo.observeGroupMembers(groupId, uid).first { it.isNotEmpty() }
      }
    val memberId = members.first().id
    val today = LocalDate.now().toEpochDay()

    withTimeout(DEFAULT_TIMEOUT_MS) {
      repo
        .upsertMealEntry(
          group = group,
          cycleId = group.activeCycleId,
          memberId = memberId,
          dateEpochDay = today,
          lunch = 1.0,
          dinner = 1.0,
          guestMeals = 1.0,
        )
        .getOrThrow()

      repo
        .addTransaction(
          group = group,
          cycleId = group.activeCycleId,
          type = TransactionType.BAZAAR,
          title = "Chicken & Rice",
          notes = "5kg Miniket + 2kg Chicken",
          amount = 950.0,
          paidByMemberId = memberId,
          dateEpochDay = today,
        )
        .getOrThrow()
    }

    val meals =
      withTimeout(FLOW_TIMEOUT_MS) {
        repo.observeGroupMealEntries(groupId, uid).first { it.isNotEmpty() }
      }
    assertEquals(3.0, meals.first().totalMeals(), 0.001)

    val txs =
      withTimeout(FLOW_TIMEOUT_MS) {
        repo.observeGroupTransactions(groupId, uid).first { it.isNotEmpty() }
      }
    assertEquals(950.0, txs.first().amount, 0.001)
  }

  @Test
  fun mealEdit_offlineCacheMissFailsClearlyWithoutWriting() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(8)
    val uid = signInTestUser("offline_meal_$suffix@test.com")
    val repo = MessRepository(firestore, auth)
    val groupId = "offline_group_$suffix"
    val groupRef = firestore.collection("messGroups").document(groupId)
    val inviteCode = "O${suffix.take(5).uppercase()}"
    val now = com.google.firebase.Timestamp.now()
    groupRef.set(
      mapOf(
        "name" to "Offline cache test",
        "ownerUid" to uid,
        "memberUids" to listOf(uid),
        "inviteCode" to inviteCode,
        "currencySymbol" to "৳",
        "cycleMode" to CycleMode.MONTHLY.name,
        "activeCycleId" to "cycle_$suffix",
        "createdAt" to now,
        "updatedAt" to now,
      )
    ).await()
    val group = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)!!
    val date = LocalDate.now().toEpochDay()
    val memberId = "member_$suffix"
    val entryId = "${group.activeCycleId}_${date}_$memberId"
    val mealRef = firestore.collection("messGroups").document(group.id)
      .collection("mealEntries").document(entryId)

    firestore.disableNetwork().await()
    try {
      val result =
        repo.upsertMealEntry(
          group = group,
          cycleId = group.activeCycleId,
          memberId = memberId,
          dateEpochDay = date,
          lunch = 1.0,
          dinner = 0.0,
          guestMeals = 0.0,
        )
      assertTrue(result.isFailure)
      val failure = result.exceptionOrNull()
      assertTrue(
        "Unexpected offline failure: ${failure?.javaClass?.simpleName}: ${failure?.message}",
        failure?.message?.contains("isn't in the offline cache") == true,
      )
    } finally {
      firestore.enableNetwork().await()
    }

    assertFalse(mealRef.get(Source.SERVER).await().exists())
  }

  @Test
  fun applyDayPresetToMembers_mixedCreateAndUpdate_succeedsWithoutPermissionDenied() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(8)
    val aliceUid = signInTestUser("preset_alice_$suffix@test.com")
    val aliceRepo = MessRepository(firestore, auth)

    val groupId =
      withTimeout(DEFAULT_TIMEOUT_MS) {
        aliceRepo
          .createMessGroup(
            name = "Preset Mess $suffix",
            currencySymbol = "৳",
            cycleMode = CycleMode.MONTHLY,
            creatorMemberName = "Alice",
            initialMemberNames = listOf("Rahim"),
          )
          .getOrThrow()
      }

    val group =
      withTimeout(FLOW_TIMEOUT_MS) {
        aliceRepo.observeUserGroups(aliceUid).first { it.any { g -> g.id == groupId } }
      }.first { it.id == groupId }

    val members =
      withTimeout(FLOW_TIMEOUT_MS) {
        aliceRepo.observeGroupMembers(groupId, aliceUid).first { it.size >= 2 }
      }
    val today = LocalDate.now().toEpochDay()

    // Create meal entry for first member only
    withTimeout(DEFAULT_TIMEOUT_MS) {
      aliceRepo
        .upsertMealEntry(
          group = group,
          cycleId = group.activeCycleId,
          memberId = members.first().id,
          dateEpochDay = today,
          lunch = 1.0,
          dinner = 0.0,
          guestMeals = 0.0,
        )
        .getOrThrow()
    }

    // Apply day preset across all members (mix of existing + new)
    val presetEntries =
      members.map { m ->
        com.example.data.model.MealEntry(
          groupId = groupId,
          cycleId = group.activeCycleId,
          memberId = m.id,
          dateEpochDay = today,
          lunch = 1.0,
          dinner = 1.0,
          guestMeals = 0.0,
        )
      }

    withTimeout(DEFAULT_TIMEOUT_MS) {
      aliceRepo
        .applyDayPresetToMembers(group, group.activeCycleId, today, presetEntries)
        .getOrThrow()
      // Second run (all existing docs) must also succeed
      aliceRepo
        .applyDayPresetToMembers(
          group,
          group.activeCycleId,
          today,
          presetEntries.map { it.copy(guestMeals = 1.0) },
        )
        .getOrThrow()
    }

    val savedMeals =
      withTimeout(FLOW_TIMEOUT_MS) {
        aliceRepo.observeGroupMealEntries(groupId, aliceUid).first { entries ->
          entries.size == 2 && entries.all { it.guestMeals == 1.0 }
        }
      }
    assertEquals(2, savedMeals.size)

    // Newly joined roommate Bob can update Alice's existing meal entry even before Alice propagates memberUids
    signInTestUser("preset_bob_$suffix@test.com")
    val bobRepo = MessRepository(firestore, auth)
    withTimeout(DEFAULT_TIMEOUT_MS) {
      bobRepo.joinMessGroupByInviteCode(group.inviteCode, "Bob").getOrThrow()
    }
    val bobUid = auth.currentUser!!.uid
    val bobGroup =
      withTimeout(FLOW_TIMEOUT_MS) {
        bobRepo.observeUserGroups(bobUid).first { it.any { g -> g.id == groupId } }
      }.first { it.id == groupId }

    withTimeout(DEFAULT_TIMEOUT_MS) {
      bobRepo
        .applyDayPresetToMembers(
          bobGroup,
          bobGroup.activeCycleId,
          today,
          presetEntries.map { it.copy(dinner = 2.0) },
        )
        .getOrThrow()
    }
  }

  @Test
  fun activityLogs_mealsAndExpenses_recordActorAndChangeDetails() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(8)
    val aliceUid = signInTestUser("act_alice_$suffix@test.com")
    val repo = MessRepository(firestore, auth)

    val groupId =
      withTimeout(DEFAULT_TIMEOUT_MS) {
        repo
          .createMessGroup(
            name = "Activity Mess $suffix",
            currencySymbol = "৳",
            cycleMode = CycleMode.MONTHLY,
            creatorMemberName = "Alice",
            initialMemberNames = listOf("Rahim"),
          )
          .getOrThrow()
      }

    val group =
      withTimeout(FLOW_TIMEOUT_MS) {
        repo.observeUserGroups(aliceUid).first { it.any { g -> g.id == groupId } }
      }.first { it.id == groupId }

    val members =
      withTimeout(FLOW_TIMEOUT_MS) {
        repo.observeGroupMembers(groupId, aliceUid).first { it.size >= 2 }
      }
    val rahim = members.first { it.name == "Rahim" }
    val today = LocalDate.now().toEpochDay()

    withTimeout(DEFAULT_TIMEOUT_MS) {
      repo
        .upsertMealEntry(
          group = group,
          cycleId = group.activeCycleId,
          memberId = rahim.id,
          dateEpochDay = today,
          lunch = 1.0,
          dinner = 1.0,
          guestMeals = 0.0,
          targetMemberName = "Rahim",
          actorName = "Alice",
        )
        .getOrThrow()

      repo
        .upsertMealEntry(
          group = group,
          cycleId = group.activeCycleId,
          memberId = rahim.id,
          dateEpochDay = today,
          lunch = 2.0,
          dinner = 1.0,
          guestMeals = 1.0,
          targetMemberName = "Rahim",
          actorName = "Alice",
        )
        .getOrThrow()

      val txId =
        repo
          .addTransaction(
            group = group,
            cycleId = group.activeCycleId,
            type = TransactionType.BAZAAR,
            title = "Fish & Spices",
            notes = "",
            amount = 720.0,
            paidByMemberId = rahim.id,
            dateEpochDay = today,
            actorName = "Alice",
            targetMemberName = "Rahim",
          )
          .getOrThrow()

      repo
        .deleteTransaction(
          groupId = groupId,
          txId = txId,
          actorName = "Alice",
          currencySymbol = "৳",
        )
        .getOrThrow()
    }

    val logs =
      withTimeout(FLOW_TIMEOUT_MS) {
        repo.observeGroupActivityLogs(groupId, aliceUid).first { it.size >= 4 }
      }

    assertTrue(logs.all { it.actorName == "Alice" && it.actorUid == aliceUid })
    assertTrue(logs.any { it.category == "MEAL" && it.action == "UPDATED" && it.changeDetail.contains("Lunch 1 → 2") })
    assertTrue(logs.any { it.category == "EXPENSE" && it.action == "ADDED" && it.title == "Fish & Spices" })
    assertTrue(logs.any { it.category == "EXPENSE" && it.action == "REMOVED" && it.title == "Fish & Spices" })
  }

  @Test
  fun permanentlyDeleteMember_removesOnlyTargetHistoryAndKeepsGroupAndOthers() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(8)
    val uid = signInTestUser("purge_$suffix@test.com")
    val repo = MessRepository(firestore, auth)
    val groupId = repo.createMessGroup(
      name = "Purge Test $suffix",
      currencySymbol = "₹",
      cycleMode = CycleMode.MONTHLY,
      creatorMemberName = "Manager",
      initialMemberNames = listOf("Rahim"),
    ).getOrThrow()
    val groupRef = firestore.collection("messGroups").document(groupId)
    val group = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)!!
    val members = groupRef.collection("members").get(Source.SERVER).await().documents
      .mapNotNull { it.toObject(MessMember::class.java) }
    val manager = members.first { it.linkedUid == uid }
    val target = members.first { it.name == "Rahim" }
    val today = LocalDate.now().toEpochDay()

    repo.upsertMealEntry(group, group.activeCycleId, target.id, today, 1.0, 0.0, 0.0,
      targetMemberName = target.name, actorName = manager.name).getOrThrow()
    repo.upsertMealEntry(group, group.activeCycleId, manager.id, today, 0.0, 1.0, 0.0,
      targetMemberName = manager.name, actorName = manager.name).getOrThrow()
    repo.addTransaction(group, group.activeCycleId, TransactionType.BAZAAR, "Rahim rice", "", 100.0,
      target.id, today, actorName = manager.name, targetMemberName = target.name).getOrThrow()
    repo.addTransaction(group, group.activeCycleId, TransactionType.BAZAAR, "Manager vegetables", "", 50.0,
      manager.id, today, actorName = manager.name, targetMemberName = manager.name).getOrThrow()

    val deletedRecords = repo.permanentlyDeleteMember(group, target).getOrThrow()

    assertTrue("Expected target meals, transaction, and attributed activity history to be deleted", deletedRecords >= 4)
    assertEquals(group.name, groupRef.get(Source.SERVER).await().getString("name"))
    assertEquals(listOf(uid), groupRef.get(Source.SERVER).await().get("memberUids"))
    assertFalse(groupRef.collection("members").document(target.id).get(Source.SERVER).await().exists())
    assertEquals(0, groupRef.collection("mealEntries").whereEqualTo("memberId", target.id).get(Source.SERVER).await().size())
    assertEquals(1, groupRef.collection("mealEntries").whereEqualTo("memberId", manager.id).get(Source.SERVER).await().size())
    assertEquals(0, groupRef.collection("transactions").whereEqualTo("paidByMemberId", target.id).get(Source.SERVER).await().size())
    assertEquals(1, groupRef.collection("transactions").whereEqualTo("paidByMemberId", manager.id).get(Source.SERVER).await().size())
    assertEquals(0, groupRef.collection("activityLogs").whereEqualTo("targetMemberName", target.name).get(Source.SERVER).await().size())
    assertTrue(groupRef.collection("activityLogs").whereEqualTo("targetMemberName", manager.name).get(Source.SERVER).await().size() > 0)
  }

  @Test
  fun observeUserGroups_unauthenticatedUser_failsWithPermissionDenied() = runBlocking {
    auth.signOut()
    val repo = MessRepository(firestore, auth)

    var caught: Throwable? = null
    try {
      withTimeout(FLOW_TIMEOUT_MS) { repo.observeUserGroups("unauth_uid").first() }
    } catch (t: Throwable) {
      caught = t
    }
    val firestoreException = checkNotNull(caught?.unwrapFirestoreException()) {
      "Expected FirebaseFirestoreException, got $caught"
    }
    assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreException.code)
  }

  @Test
  fun removeMember_blocksRejoinWithOldInviteCode_andRegenerateInviteCodeRotatesInvite() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(8)
    val aliceUid = signInTestUser("mgr_$suffix@test.com")
    val aliceRepo = MessRepository(firestore, auth)
    val groupId = withTimeout(DEFAULT_TIMEOUT_MS) {
      aliceRepo.createMessGroup(
        name = "Invite Guard $suffix",
        currencySymbol = "৳",
        cycleMode = CycleMode.MONTHLY,
        creatorMemberName = "Alice",
      ).getOrThrow()
    }
    val initialGroup = firestore.collection("messGroups").document(groupId).get(Source.SERVER).await()
      .toObject(MessGroup::class.java)!!
    val oldCode = initialGroup.inviteCode

    val bobUid = signInTestUser("removed_bob_$suffix@test.com")
    val bobRepo = MessRepository(firestore, auth)
    withTimeout(DEFAULT_TIMEOUT_MS) {
      bobRepo.joinMessGroupByInviteCode(oldCode, "Bob").getOrThrow()
    }

    signInTestUser("mgr_$suffix@test.com")
    val updatedGroup = firestore.collection("messGroups").document(groupId).get(Source.SERVER).await()
      .toObject(MessGroup::class.java)!!
    val bobMember = firestore.collection("messGroups").document(groupId).collection("members")
      .whereEqualTo("linkedUid", bobUid).get(Source.SERVER).await().documents.single()
      .toObject(MessMember::class.java)!!

    withTimeout(DEFAULT_TIMEOUT_MS) {
      aliceRepo.removeMember(updatedGroup, bobMember).getOrThrow()
    }
    val afterRemove = firestore.collection("messGroups").document(groupId).get(Source.SERVER).await()
      .toObject(MessGroup::class.java)!!
    assertFalse(bobUid in afterRemove.memberUids)
    assertTrue(bobUid in afterRemove.blockedUids)

    signInTestUser("removed_bob_$suffix@test.com")
    val rejoinAttempt = withTimeout(DEFAULT_TIMEOUT_MS) {
      bobRepo.joinMessGroupByInviteCode(oldCode, "Bob")
    }
    assertTrue("Removed member must not rejoin using the old invite code", rejoinAttempt.isFailure)

    signInTestUser("mgr_$suffix@test.com")
    val newCode = withTimeout(DEFAULT_TIMEOUT_MS) {
      aliceRepo.regenerateInviteCode(afterRemove).getOrThrow()
    }
    assertTrue(newCode != oldCode)
    assertFalse(firestore.collection("messInvites").document(oldCode).get(Source.SERVER).await().exists())
    assertTrue(firestore.collection("messInvites").document(newCode).get(Source.SERVER).await().exists())
    assertEquals(aliceUid, firestore.collection("messGroups").document(groupId).get(Source.SERVER).await().getString("ownerUid"))
  }

  @Test
  fun updateMyProfileName_regularMemberCanRenameSelfIndependently_andCannotRenameOther() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(8)
    val aliceUid = signInTestUser("rename_mgr_$suffix@test.com")
    val aliceRepo = MessRepository(firestore, auth)
    aliceRepo.ensureUserProfile("Alice", "alice_$suffix@test.com").getOrThrow()

    val groupId = withTimeout(DEFAULT_TIMEOUT_MS) {
      aliceRepo.createMessGroup(
        name = "Rename Mess $suffix",
        currencySymbol = "৳",
        cycleMode = CycleMode.MONTHLY,
        creatorMemberName = "Alice",
      ).getOrThrow()
    }
    val group = firestore.collection("messGroups").document(groupId).get(Source.SERVER).await()
      .toObject(MessGroup::class.java)!!

    val membersCol = firestore.collection("messGroups").document(groupId).collection("members")
    val aliceMember = membersCol.whereArrayContains("memberUids", aliceUid)
      .get(Source.SERVER).await().toObjects(MessMember::class.java).first { it.linkedUid == aliceUid }

    val bobUid = signInTestUser("rename_bob_$suffix@test.com")
    val bobRepo = MessRepository(firestore, auth)
    bobRepo.ensureUserProfile("Bob", "bob_$suffix@test.com").getOrThrow()
    withTimeout(DEFAULT_TIMEOUT_MS) {
      bobRepo.joinMessGroupByInviteCode(group.inviteCode, "Bob").getOrThrow()
    }

    val bobMember = membersCol.whereArrayContains("memberUids", bobUid)
      .get(Source.SERVER).await().toObjects(MessMember::class.java).first { it.linkedUid == bobUid }

    // Regular member renames themselves independently without PERMISSION_DENIED
    withTimeout(DEFAULT_TIMEOUT_MS) {
      bobRepo.updateMyProfileName(groupId, bobMember, "Bob Self Renamed").getOrThrow()
    }

    val updatedBobMember = membersCol.document(bobMember.id).get(Source.SERVER).await()
    assertEquals("Bob Self Renamed", updatedBobMember.getString("name"))
    val updatedBobProfile = firestore.collection("users").document(bobUid).get(Source.SERVER).await()
    assertEquals("Bob Self Renamed", updatedBobProfile.getString("displayName"))

    // Regular member still cannot rename another member directly in Firestore
    val hijackAttempt = runCatching {
      membersCol.document(aliceMember.id)
        .update(mapOf("name" to "Hijacked Alice", "updatedAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()))
        .await()
    }
    assertTrue("Member must not rename another member", hijackAttempt.isFailure)
    val hijackFirestoreEx = hijackAttempt.exceptionOrNull()?.unwrapFirestoreException()
    assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, hijackFirestoreEx?.code)

    // Switch back to Alice and verify other members observe Bob's changed name
    signInTestUser("rename_mgr_$suffix@test.com")
    val membersSeenByAlice =
      withTimeout(FLOW_TIMEOUT_MS) {
        aliceRepo.observeGroupMembers(groupId, aliceUid).first { list ->
          list.any { it.id == bobMember.id && it.name == "Bob Self Renamed" }
        }
      }
    assertEquals("Bob Self Renamed", membersSeenByAlice.first { it.id == bobMember.id }.name)
  }

  @Test
  fun updateMyProfileName_multiGroupAndClaimedOfflineRow_visibleToOtherMembers() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(8)
    val aliceEmail = "multi_mgr_$suffix@test.com"
    val bobEmail = "multi_bob_$suffix@test.com"

    val aliceUid = signInTestUser(aliceEmail)
    val aliceRepo = MessRepository(firestore, auth)
    aliceRepo.ensureUserProfile("Alice", aliceEmail).getOrThrow()

    val group1Id = withTimeout(DEFAULT_TIMEOUT_MS) {
      aliceRepo.createMessGroup(
        name = "Mess One $suffix",
        currencySymbol = "৳",
        cycleMode = CycleMode.MONTHLY,
        creatorMemberName = "Alice",
        initialMemberNames = listOf("Bob"),
      ).getOrThrow()
    }
    val group2Id = withTimeout(DEFAULT_TIMEOUT_MS) {
      aliceRepo.createMessGroup(
        name = "Mess Two $suffix",
        currencySymbol = "৳",
        cycleMode = CycleMode.WEEKLY,
        creatorMemberName = "Alice",
      ).getOrThrow()
    }
    val group1 = firestore.collection("messGroups").document(group1Id).get(Source.SERVER).await()
      .toObject(MessGroup::class.java)!!
    val group2 = firestore.collection("messGroups").document(group2Id).get(Source.SERVER).await()
      .toObject(MessGroup::class.java)!!

    val bobUid = signInTestUser(bobEmail)
    val bobRepo = MessRepository(firestore, auth)
    bobRepo.ensureUserProfile("Bob", bobEmail).getOrThrow()
    withTimeout(DEFAULT_TIMEOUT_MS) {
      bobRepo.joinMessGroupByInviteCode(group1.inviteCode, "Bob").getOrThrow()
      bobRepo.joinMessGroupByInviteCode(group2.inviteCode, "Bob").getOrThrow()
    }

    val bobGroup1Member = firestore.collection("messGroups").document(group1Id).collection("members")
      .whereEqualTo("linkedUid", bobUid).get(Source.SERVER).await()
      .toObjects(MessMember::class.java).single()

    withTimeout(DEFAULT_TIMEOUT_MS) {
      bobRepo.updateMyProfileName(group1Id, bobGroup1Member, "Bob Across All Groups").getOrThrow()
    }

    // Re-running ensureUserProfile with stale OAuth name must not clobber the saved custom name
    bobRepo.ensureUserProfile("Bob", bobEmail).getOrThrow()
    val bobProfile = firestore.collection("users").document(bobUid).get(Source.SERVER).await()
    assertEquals("Bob Across All Groups", bobProfile.getString("displayName"))

    signInTestUser(aliceEmail)
    val g1SeenByAlice = withTimeout(FLOW_TIMEOUT_MS) {
      aliceRepo.observeGroupMembers(group1Id, aliceUid).first { list ->
        list.any { it.linkedUid == bobUid && it.name == "Bob Across All Groups" }
      }
    }
    val g2SeenByAlice = withTimeout(FLOW_TIMEOUT_MS) {
      aliceRepo.observeGroupMembers(group2Id, aliceUid).first { list ->
        list.any { it.linkedUid == bobUid && it.name == "Bob Across All Groups" }
      }
    }
    assertEquals("Bob Across All Groups", g1SeenByAlice.first { it.linkedUid == bobUid }.name)
    assertEquals("Bob Across All Groups", g2SeenByAlice.first { it.linkedUid == bobUid }.name)
  }

  @Test
  fun syncFromServer_pullsAllGroupCollectionsForJoinedMember() = runBlocking<Unit> {
    val suffix = UUID.randomUUID().toString().take(8)
    val mgrEmail = "sync_mgr_$suffix@test.com"
    val memberEmail = "sync_mem_$suffix@test.com"

    val mgrUid = signInTestUser(mgrEmail)
    val mgrRepo = MessRepository(firestore, auth)
    mgrRepo.ensureUserProfile("Manager", mgrEmail).getOrThrow()
    val groupId = withTimeout(DEFAULT_TIMEOUT_MS) {
      mgrRepo.createMessGroup(
        name = "Sync Mess $suffix",
        currencySymbol = "৳",
        cycleMode = CycleMode.MONTHLY,
        creatorMemberName = "Manager",
      ).getOrThrow()
    }
    val group = firestore.collection("messGroups").document(groupId).get(Source.SERVER).await()
      .toObject(MessGroup::class.java)!!
    val mgrMember = firestore.collection("messGroups").document(groupId).collection("members")
      .whereEqualTo("linkedUid", mgrUid).get(Source.SERVER).await()
      .toObjects(MessMember::class.java).single()
    withTimeout(DEFAULT_TIMEOUT_MS) {
      mgrRepo.addTransaction(
        group = group,
        cycleId = group.activeCycleId,
        type = TransactionType.BAZAAR,
        title = "Shared Rice",
        notes = "",
        amount = 120.0,
        paidByMemberId = mgrMember.id,
        dateEpochDay = LocalDate.now().toEpochDay(),
        actorName = "Manager",
        targetMemberName = "Manager",
      ).getOrThrow()
    }

    val memberUid = signInTestUser(memberEmail)
    val memberRepo = MessRepository(firestore, auth)
    memberRepo.ensureUserProfile("Member", memberEmail).getOrThrow()
    withTimeout(DEFAULT_TIMEOUT_MS) {
      memberRepo.joinMessGroupByInviteCode(group.inviteCode, "Member").getOrThrow()
    }

    val logs = withTimeout(DEFAULT_TIMEOUT_MS) {
      memberRepo.syncFromServer(groupId).getOrThrow()
      memberRepo.fetchRecentActivityLogsOnce(memberUid).getOrThrow()
    }
    assertEquals(1, logs.size)
    assertTrue(logs.single().second.any { it.title == "Shared Rice" })
  }

  @Test
  fun addTransaction_andBulkBazaar_idempotentRetryWithDeterministicIds_doNotDuplicateDocsOrLogs() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(8)
    val uid = signInTestUser("idempotent_$suffix@test.com")
    val repo = MessRepository(firestore, auth)
    val groupId = withTimeout(DEFAULT_TIMEOUT_MS) {
      repo.createMessGroup(
        name = "Idempotent Mess $suffix",
        currencySymbol = "₹",
        cycleMode = CycleMode.MONTHLY,
        creatorMemberName = "Manager",
      ).getOrThrow()
    }
    val groupRef = firestore.collection("messGroups").document(groupId)
    val group = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)!!
    val member = groupRef.collection("members").whereEqualTo("linkedUid", uid)
      .get(Source.SERVER).await().toObjects(MessMember::class.java).single()
    val today = LocalDate.now().toEpochDay()

    withTimeout(10_000L) {
      repo.addTransaction(
        group = group,
        cycleId = group.activeCycleId,
        type = TransactionType.BAZAAR,
        title = "Rice Retry Safe",
        notes = "",
        amount = 250.0,
        paidByMemberId = member.id,
        dateEpochDay = today,
        actorName = "Manager",
        targetMemberName = "Manager",
        expectedUid = uid,
        txId = "tx_det_$suffix",
        activityLogId = "log_det_$suffix",
        checkIfAlreadyExists = false,
      ).getOrThrow()

      // Replay same operationId with checkIfAlreadyExists = true -> must NOT duplicate tx or fail activityLogs update
      repo.addTransaction(
        group = group,
        cycleId = group.activeCycleId,
        type = TransactionType.BAZAAR,
        title = "Rice Retry Safe",
        notes = "",
        amount = 250.0,
        paidByMemberId = member.id,
        dateEpochDay = today,
        actorName = "Manager",
        targetMemberName = "Manager",
        expectedUid = uid,
        txId = "tx_det_$suffix",
        activityLogId = "log_det_$suffix",
        checkIfAlreadyExists = true,
      ).getOrThrow()

      val items = listOf(
        com.example.domain.BulkBazaarItem("Oil", 140.0),
        com.example.domain.BulkBazaarItem("Onion", 60.0),
      )
      repo.addBulkBazaarTransactions(
        group = group,
        cycleId = group.activeCycleId,
        items = items,
        sharedNotes = "Bulk",
        paidByMemberId = member.id,
        dateEpochDay = today,
        actorName = "Manager",
        targetMemberName = "Manager",
        expectedUid = uid,
        opIdPrefix = "bulk_$suffix",
        checkIfAlreadyExists = false,
      ).getOrThrow()

      // Replay bulk with checkIfAlreadyExists = true -> zero duplicates!
      repo.addBulkBazaarTransactions(
        group = group,
        cycleId = group.activeCycleId,
        items = items,
        sharedNotes = "Bulk",
        paidByMemberId = member.id,
        dateEpochDay = today,
        actorName = "Manager",
        targetMemberName = "Manager",
        expectedUid = uid,
        opIdPrefix = "bulk_$suffix",
        checkIfAlreadyExists = true,
      ).getOrThrow()
    }

    val allTx = groupRef.collection("transactions").get(Source.SERVER).await()
    val allLogs = groupRef.collection("activityLogs").get(Source.SERVER).await()
    assertEquals(3, allTx.size())
    assertEquals(2, allLogs.size())
  }

  @Test
  fun addMealAndTransaction_withStaleMemberUids_refreshesFromServerAndSucceeds() = runBlocking<Unit> {
    val suffix = UUID.randomUUID().toString().take(8)
    val mgrUid = signInTestUser("stale_mgr_$suffix@test.com")
    val mgrRepo = MessRepository(firestore, auth)
    val groupId = withTimeout(DEFAULT_TIMEOUT_MS) {
      mgrRepo.createMessGroup(
        name = "Stale Uids $suffix",
        currencySymbol = "₹",
        cycleMode = CycleMode.MONTHLY,
        creatorMemberName = "Manager",
      ).getOrThrow()
    }
    val groupRef = firestore.collection("messGroups").document(groupId)
    val staleGroupBeforeJoin = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)!!
    val mgrMember = groupRef.collection("members").whereEqualTo("linkedUid", mgrUid)
      .get(Source.SERVER).await().toObjects(MessMember::class.java).single()

    // Another member joins on another device, changing messGroups.memberUids on server
    signInTestUser("stale_bob_$suffix@test.com")
    val bobRepo = MessRepository(firestore, auth)
    bobRepo.joinMessGroupByInviteCode(staleGroupBeforeJoin.inviteCode, "Bob").getOrThrow()

    // Manager tries to add a meal and an expense with STALE memberUids -> auto-refreshes and succeeds!
    signInTestUser("stale_mgr_$suffix@test.com")
    val today = LocalDate.now().toEpochDay()
    withTimeout(10_000L) {
      mgrRepo.upsertMealEntry(
        group = staleGroupBeforeJoin,
        cycleId = staleGroupBeforeJoin.activeCycleId,
        memberId = mgrMember.id,
        dateEpochDay = today,
        lunch = 1.0,
        dinner = 1.0,
        guestMeals = 2.0,
        targetMemberName = "Manager",
        actorName = "Manager",
        expectedUid = mgrUid,
        activityLogId = "log_stale_meal_$suffix",
      ).getOrThrow()

      mgrRepo.addTransaction(
        group = staleGroupBeforeJoin,
        cycleId = staleGroupBeforeJoin.activeCycleId,
        type = TransactionType.BAZAAR,
        title = "Stale Synced Rice",
        notes = "",
        amount = 180.0,
        paidByMemberId = mgrMember.id,
        dateEpochDay = today,
        actorName = "Manager",
        targetMemberName = "Manager",
        expectedUid = mgrUid,
        txId = "tx_stale_$suffix",
        activityLogId = "log_stale_tx_$suffix",
      ).getOrThrow()
    }

    val savedMeal = groupRef.collection("mealEntries").document("${staleGroupBeforeJoin.activeCycleId}_${today}_${mgrMember.id}").get(Source.SERVER).await()
    assertTrue(savedMeal.exists())
    assertEquals(2.0, savedMeal.getDouble("guestMeals") ?: 0.0, 0.001)
    val savedTx = groupRef.collection("transactions").document("tx_stale_$suffix").get(Source.SERVER).await()
    assertTrue(savedTx.exists())
  }

  @Test
  fun securityAudit_repositoryRejectsInvalidInputs_andUnauthenticatedWritesBlocked() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(8)
    val mgrUid = signInTestUser("val_mgr_$suffix@test.com")
    val repo = MessRepository(firestore, auth)
    val groupId = withTimeout(DEFAULT_TIMEOUT_MS) {
      repo.createMessGroup(
        name = "Validation Group $suffix",
        currencySymbol = "₹",
        cycleMode = CycleMode.MONTHLY,
        creatorMemberName = "Manager",
      ).getOrThrow()
    }
    val group = firestore.collection("messGroups").document(groupId).get(Source.SERVER).await().toObject(MessGroup::class.java)!!
    val mgrMember = firestore.collection("messGroups").document(groupId).collection("members")
      .whereEqualTo("linkedUid", mgrUid).get(Source.SERVER).await().toObjects(MessMember::class.java).single()
    val today = LocalDate.now().toEpochDay()

    // Invalid IDs, negative/huge counts, zero amount, and out-of-range dates must fail BEFORE hitting Firestore
    assertTrue(
      repo.upsertMealEntry(group, group.activeCycleId, "bad/../id", today, 1.0, 1.0, 0.0).isFailure
    )
    assertTrue(
      repo.upsertMealEntry(group, group.activeCycleId, mgrMember.id, today, -1.0, 1.0, 0.0).isFailure
    )
    assertTrue(
      repo.upsertMealEntry(group, group.activeCycleId, mgrMember.id, 999_999_999_999L, 1.0, 1.0, 0.0).isFailure
    )
    assertTrue(
      repo.addTransaction(group, group.activeCycleId, TransactionType.BAZAAR, "Zero", "", 0.0, mgrMember.id, today).isFailure
    )

    // Signed-out user must fail clearly without crashing
    auth.signOut()
    val signedOutRes = repo.upsertMealEntry(group, group.activeCycleId, mgrMember.id, today, 1.0, 1.0, 0.0)
    assertTrue(signedOutRes.isFailure)
    assertTrue(signedOutRes.exceptionOrNull()?.message?.contains("Unauthenticated") == true)
  }

  @Test
  fun backupAndRestore_roundTripsWorkbookIntoEmulatorGroupCycle() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(8)
    val mgrUid = signInTestUser("backup_mgr_$suffix@test.com")
    val srcRepo = MessRepository(firestore, auth)
    val groupId = withTimeout(DEFAULT_TIMEOUT_MS) {
      srcRepo.createMessGroup(
        name = "Source Mess $suffix",
        currencySymbol = "৳",
        cycleMode = CycleMode.MONTHLY,
        creatorMemberName = "Alice",
        initialMemberNames = listOf("Bob"),
      ).getOrThrow()
    }
    val groupRef = firestore.collection("messGroups").document(groupId)
    val group = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)!!
    val members = groupRef.collection("members").get(Source.SERVER).await().toObjects(MessMember::class.java)
    val alice = members.first { it.linkedUid == mgrUid }
    val bob = members.first { it.name == "Bob" }
    val cycle = groupRef.collection("cycles").document(group.activeCycleId).get(Source.SERVER).await().toObject(MessCycle::class.java)!!
    val today = LocalDate.now().toEpochDay()

    val meals =
      listOf(
        MealEntry(id = "e1", groupId = groupId, cycleId = cycle.id, memberUids = group.memberUids, memberId = alice.id, dateEpochDay = today, lunch = 1.0, dinner = 1.0, guestMeals = 2.0, updatedByUid = mgrUid),
        MealEntry(id = "e2", groupId = groupId, cycleId = cycle.id, memberUids = group.memberUids, memberId = bob.id, dateEpochDay = today, lunch = 1.0, dinner = 0.0, guestMeals = 0.0, updatedByUid = mgrUid),
      )
    val transactions =
      listOf(
        MessTransaction(id = "t1", groupId = groupId, cycleId = cycle.id, memberUids = group.memberUids, type = TransactionType.BAZAAR.name, title = "Backup Rice & Fish", notes = "Restored item", amount = 500.0, paidByMemberId = alice.id, dateEpochDay = today, createdByUid = mgrUid),
      )
    val summary = MessCalculator.computeCycleSummary(members, meals, transactions)

    val out = ByteArrayOutputStream()
    XlsxCodec.writeWorkbook(out, group, cycle, summary, members, meals, transactions)
    val imported = XlsxCodec.readWorkbook(ByteArrayInputStream(out.toByteArray()))
    assertEquals(2, imported.meals.size)
    assertEquals(1, imported.transactions.size)

    // Restore exported workbook into a clean target group in Firebase Emulator
    val restoreGroupId = withTimeout(DEFAULT_TIMEOUT_MS) {
      srcRepo.createMessGroup(
        name = "Restored Mess $suffix",
        currencySymbol = "৳",
        cycleMode = CycleMode.MONTHLY,
        creatorMemberName = "Alice",
      ).getOrThrow()
    }
    val restoreGroupRef = firestore.collection("messGroups").document(restoreGroupId)
    val restoreGroup = restoreGroupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)!!
    val restoreMembers = restoreGroupRef.collection("members").get(Source.SERVER).await().toObjects(MessMember::class.java)

    val (mealCount, txCount) =
      withTimeout(10_000L) {
        srcRepo.importWorkbookIntoCycle(restoreGroup, restoreGroup.activeCycleId, restoreMembers, imported).getOrThrow()
      }
    assertEquals(2, mealCount)
    assertEquals(1, txCount)

    val restoredMeals = restoreGroupRef.collection("mealEntries").get(Source.SERVER).await().toObjects(MealEntry::class.java)
    val restoredTxs = restoreGroupRef.collection("transactions").get(Source.SERVER).await().toObjects(MessTransaction::class.java)
    assertEquals(2, restoredMeals.size)
    assertEquals(2.0, restoredMeals.sumOf { it.guestMeals }, 0.001)
    assertEquals(1, restoredTxs.size)
    assertEquals("Backup Rice & Fish", restoredTxs.single().title)
    assertEquals(500.0, restoredTxs.single().amount, 0.001)
  }

  @Test
  fun createCycle_customStartEnd_persistsExactDates_keepsExistingCyclesUnchanged_andBlocksOverlap() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(8)
    val mgrUid = signInTestUser("cycle_custom_$suffix@test.com")
    val repo = MessRepository(firestore, auth)
    val groupId = withTimeout(DEFAULT_TIMEOUT_MS) {
      repo.createMessGroup(
        name = "Cycle Group $suffix",
        currencySymbol = "৳",
        cycleMode = CycleMode.MONTHLY,
        creatorMemberName = "Manager",
      ).getOrThrow()
    }
    val groupRef = firestore.collection("messGroups").document(groupId)
    val group = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)!!
    val firstCycleId = group.activeCycleId
    val firstCycleBefore = groupRef.collection("cycles").document(firstCycleId).get(Source.SERVER).await().toObject(MessCycle::class.java)!!

    // Overlapping or inverted cycle dates must fail
    val invalidEndBeforeStart = repo.createCycle(
      group = group,
      cycleMode = CycleMode.MONTHLY,
      referenceDate = LocalDate.ofEpochDay(firstCycleBefore.endDateEpochDay + 5L),
      startDateEpochDay = firstCycleBefore.endDateEpochDay + 5L,
      endDateEpochDay = firstCycleBefore.endDateEpochDay + 2L,
    )
    assertTrue("Start > End must fail", invalidEndBeforeStart.isFailure)

    val overlappingResult = repo.createCycle(
      group = group,
      cycleMode = CycleMode.MONTHLY,
      referenceDate = LocalDate.ofEpochDay(firstCycleBefore.endDateEpochDay),
      startDateEpochDay = firstCycleBefore.endDateEpochDay,
      endDateEpochDay = firstCycleBefore.endDateEpochDay + 14L,
    )
    assertTrue("Overlapping existing cycle must fail", overlappingResult.isFailure)

    // Non-overlapping custom Start/End cycle succeeds and leaves first cycle's dates unchanged
    val customStart = firstCycleBefore.endDateEpochDay + 3L
    val customEnd = customStart + 11L
    val newCycleId = withTimeout(DEFAULT_TIMEOUT_MS) {
      repo.createCycle(
        group = group,
        cycleMode = CycleMode.MONTHLY,
        referenceDate = LocalDate.ofEpochDay(customStart),
        closePreviousCycleId = firstCycleId,
        startDateEpochDay = customStart,
        endDateEpochDay = customEnd,
      ).getOrThrow()
    }

    val persistedNew = groupRef.collection("cycles").document(newCycleId).get(Source.SERVER).await().toObject(MessCycle::class.java)!!
    assertEquals(customStart, persistedNew.startDateEpochDay)
    assertEquals(customEnd, persistedNew.endDateEpochDay)
    assertEquals(CycleStatus.ACTIVE.name, persistedNew.status)
    assertTrue(persistedNew.label.contains("–"))

    val firstCycleAfter = groupRef.collection("cycles").document(firstCycleId).get(Source.SERVER).await().toObject(MessCycle::class.java)!!
    assertEquals(firstCycleBefore.startDateEpochDay, firstCycleAfter.startDateEpochDay)
    assertEquals(firstCycleBefore.endDateEpochDay, firstCycleAfter.endDateEpochDay)
    assertEquals(CycleStatus.CLOSED.name, firstCycleAfter.status)
  }

  @Test
  fun renameOnDeviceA_updatesDeviceBListenerInPlace_withMealsExpensesTotalsUnchanged() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(8)
    val aliceEmail = "rename_sync_mgr_$suffix@test.com"
    val bobEmail = "rename_sync_bob_$suffix@test.com"

    val aliceUid = signInTestUser(aliceEmail)
    val aliceRepo = MessRepository(firestore, auth)
    aliceRepo.ensureUserProfile("Alice", aliceEmail).getOrThrow()
    val groupId = withTimeout(DEFAULT_TIMEOUT_MS) {
      aliceRepo.createMessGroup(
        name = "Rename Totals Mess $suffix",
        currencySymbol = "৳",
        cycleMode = CycleMode.MONTHLY,
        creatorMemberName = "Alice",
      ).getOrThrow()
    }
    val groupRef = firestore.collection("messGroups").document(groupId)
    val group = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)!!

    val bobUid = signInTestUser(bobEmail)
    val bobRepo = MessRepository(firestore, auth)
    bobRepo.ensureUserProfile("Bob", bobEmail).getOrThrow()
    withTimeout(DEFAULT_TIMEOUT_MS) {
      bobRepo.joinMessGroupByInviteCode(group.inviteCode, "Bob").getOrThrow()
    }
    val updatedGroup = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)!!
    val membersBefore = groupRef.collection("members").get(Source.SERVER).await().toObjects(MessMember::class.java)
    val bobMember = membersBefore.single { it.linkedUid == bobUid }

    val today = LocalDate.now().toEpochDay()
    withTimeout(DEFAULT_TIMEOUT_MS) {
      bobRepo.upsertMealEntry(updatedGroup, updatedGroup.activeCycleId, bobMember.id, today, 2.0, 2.0, 1.0, "Bob", "Bob").getOrThrow()
      bobRepo.addTransaction(updatedGroup, updatedGroup.activeCycleId, TransactionType.BAZAAR, "Fish", "", 500.0, bobMember.id, today, "Bob", "Bob").getOrThrow()
    }
    val mealsBefore = groupRef.collection("mealEntries").get(Source.SERVER).await().toObjects(MealEntry::class.java)
    val txsBefore = groupRef.collection("transactions").get(Source.SERVER).await().toObjects(MessTransaction::class.java)
    val summaryBefore = MessCalculator.computeCycleSummary(membersBefore, mealsBefore, txsBefore)

    // Device A (Bob) renames himself -> confirmed in Firestore by memberId/linkedUid
    withTimeout(DEFAULT_TIMEOUT_MS) {
      bobRepo.updateMyProfileName(groupId, bobMember, "Bobby Server Confirmed").getOrThrow()
    }
    val firstTs = groupRef.collection("members").document(bobMember.id).get(Source.SERVER).await().getTimestamp("updatedAt")!!.seconds

    // Conflict scenario: second sync write later from another client stamps latest server timestamp on the same memberId
    kotlinx.coroutines.delay(1100)
    withTimeout(DEFAULT_TIMEOUT_MS) {
      bobRepo.updateMyProfileName(groupId, bobMember, "Bobby Latest Server").getOrThrow()
    }

    // Device B (Alice) observes in-place member update on same memberId with identical meals/expenses/totals
    signInTestUser(aliceEmail)
    val membersOnAlice = withTimeout(FLOW_TIMEOUT_MS) {
      aliceRepo.observeGroupMembers(groupId, aliceUid).first { list ->
        list.any { it.id == bobMember.id && it.name == "Bobby Latest Server" }
      }
    }
    assertEquals(2, membersOnAlice.size)
    val renamedBob = membersOnAlice.single { it.id == bobMember.id }
    assertTrue((renamedBob.updatedAt?.seconds ?: 0L) >= firstTs)

    val summaryAfter = MessCalculator.computeCycleSummary(membersOnAlice, mealsBefore, txsBefore)
    assertEquals(summaryBefore.totalMeals, summaryAfter.totalMeals, 0.001)
    assertEquals(summaryBefore.totalBazaar, summaryAfter.totalBazaar, 0.001)
    assertEquals(summaryBefore.mealRate, summaryAfter.mealRate, 0.001)
    assertEquals(
      summaryBefore.standings.first { it.member.id == bobMember.id }.netBalance,
      summaryAfter.standings.first { it.member.id == bobMember.id }.netBalance,
      0.001,
    )
    assertEquals("Bobby Latest Server", summaryAfter.guestMealRecords.single().memberName)
  }

  @Test
  fun exportFromDeviceAWithNewName_importOnDeviceB_matchesByMemberId_updatesNameWithoutDuplicateAndPreservesTotals() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(8)
    val aliceEmail = "export_id_mgr_$suffix@test.com"
    val bobEmail = "export_id_bob_$suffix@test.com"

    val aliceUid = signInTestUser(aliceEmail)
    val aliceRepo = MessRepository(firestore, auth)
    aliceRepo.ensureUserProfile("Alice", aliceEmail).getOrThrow()
    val groupId = withTimeout(DEFAULT_TIMEOUT_MS) {
      aliceRepo.createMessGroup("Export Identity $suffix", "৳", CycleMode.MONTHLY, "Alice").getOrThrow()
    }
    val groupRef = firestore.collection("messGroups").document(groupId)
    val initGroup = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)!!

    val bobUid = signInTestUser(bobEmail)
    val bobRepo = MessRepository(firestore, auth)
    bobRepo.ensureUserProfile("Bob", bobEmail).getOrThrow()
    withTimeout(DEFAULT_TIMEOUT_MS) {
      bobRepo.joinMessGroupByInviteCode(initGroup.inviteCode, "Bob").getOrThrow()
    }

    val liveGroup = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)!!
    val liveMembers = groupRef.collection("members").get(Source.SERVER).await().toObjects(MessMember::class.java)
    val bobMember = liveMembers.single { it.linkedUid == bobUid }

    val today = LocalDate.now().toEpochDay()
    val cycle = groupRef.collection("cycles").document(liveGroup.activeCycleId).get(Source.SERVER).await().toObject(MessCycle::class.java)!!

    // Phone A: Bob renames himself to "Bobby Exported", logs meal + bazaar expense, and exports .xlsx
    withTimeout(DEFAULT_TIMEOUT_MS) {
      bobRepo.updateMyProfileName(groupId, bobMember, "Bobby Exported").getOrThrow()
    }
    val membersPhoneA = groupRef.collection("members").get(Source.SERVER).await().toObjects(MessMember::class.java)
    val mealsPhoneA = listOf(MealEntry(id = "${cycle.id}_${today}_${bobMember.id}", groupId = groupId, cycleId = cycle.id, memberUids = liveGroup.memberUids, memberId = bobMember.id, dateEpochDay = today, lunch = 1.0, dinner = 1.0, guestMeals = 2.0, updatedByUid = bobUid))
    val txsPhoneA = listOf(MessTransaction(id = "tx_exp_1", groupId = groupId, cycleId = cycle.id, memberUids = liveGroup.memberUids, type = TransactionType.BAZAAR.name, title = "Veggies", amount = 800.0, paidByMemberId = bobMember.id, dateEpochDay = today, createdByUid = bobUid))
    val out = ByteArrayOutputStream()
    XlsxCodec.writeWorkbook(out, liveGroup, cycle, MessCalculator.computeCycleSummary(membersPhoneA, mealsPhoneA, txsPhoneA), membersPhoneA, mealsPhoneA, txsPhoneA)
    val imported = XlsxCodec.readWorkbook(ByteArrayInputStream(out.toByteArray()))

    // Simulate Phone B still holding stale old name "Bob Old" under the same memberId before import!
    signInTestUser(aliceEmail)
    groupRef.collection("members").document(bobMember.id).update("name", "Bob Old", "updatedAt", com.google.firebase.firestore.FieldValue.serverTimestamp()).await()

    val (mealCount, txCount) = withTimeout(10_000L) {
      aliceRepo.importWorkbookIntoCycle(liveGroup, cycle.id, emptyList(), imported).getOrThrow()
    }
    assertEquals(1, mealCount)
    assertEquals(1, txCount)

    val membersAfterImport = groupRef.collection("members").get(Source.SERVER).await().toObjects(MessMember::class.java)
    // Still only 2 member profiles (no duplicate profile created for "Bobby Exported"!)
    assertEquals(2, membersAfterImport.size)
    assertEquals("Bobby Exported", membersAfterImport.single { it.id == bobMember.id }.name)

    val importedMeals = groupRef.collection("mealEntries").get(Source.SERVER).await().toObjects(MealEntry::class.java)
    val importedTxs = groupRef.collection("transactions").get(Source.SERVER).await().toObjects(MessTransaction::class.java)
    assertEquals(bobMember.id, importedMeals.single().memberId)
    assertEquals(4.0, importedMeals.single().totalMeals(), 0.001)
    assertEquals(bobMember.id, importedTxs.single().paidByMemberId)
    assertEquals(800.0, importedTxs.single().amount, 0.001)
  }

  @Test
  fun mergeDuplicateMembers_remapsMealsExpensesContributions_verifiesExactBeforeAfterTotals_neverDeletesFinancialRecords() = runBlocking {
    val suffix = UUID.randomUUID().toString().take(8)
    val aliceEmail = "merge_mgr_$suffix@test.com"
    val bobEmail = "merge_bob_$suffix@test.com"

    val aliceUid = signInTestUser(aliceEmail)
    val aliceRepo = MessRepository(firestore, auth)
    aliceRepo.ensureUserProfile("Alice", aliceEmail).getOrThrow()
    val groupId = withTimeout(DEFAULT_TIMEOUT_MS) {
      aliceRepo.createMessGroup(
        name = "Merge Test $suffix",
        currencySymbol = "৳",
        cycleMode = CycleMode.MONTHLY,
        creatorMemberName = "Alice",
        initialMemberNames = listOf("Bob Legacy"),
      ).getOrThrow()
    }
    val groupRef = firestore.collection("messGroups").document(groupId)
    val initGroup = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)!!

    // Bob joins with a different name so a second linked profile exists alongside "Bob Legacy"
    val bobUid = signInTestUser(bobEmail)
    val bobRepo = MessRepository(firestore, auth)
    bobRepo.ensureUserProfile("Bobby Primary", bobEmail).getOrThrow()
    withTimeout(DEFAULT_TIMEOUT_MS) {
      bobRepo.joinMessGroupByInviteCode(initGroup.inviteCode, "Bobby Primary").getOrThrow()
    }

    signInTestUser(aliceEmail)
    val liveGroup = groupRef.get(Source.SERVER).await().toObject(MessGroup::class.java)!!
    val beforeMembers = groupRef.collection("members").get(Source.SERVER).await().toObjects(MessMember::class.java)
    assertEquals(3, beforeMembers.size)
    val aliceMember = beforeMembers.single { it.linkedUid == aliceUid }
    val bobCanonical = beforeMembers.single { it.linkedUid == bobUid }
    val bobDuplicate = beforeMembers.single { it.name == "Bob Legacy" }

    val today = LocalDate.now().toEpochDay()
    val cycleId = liveGroup.activeCycleId
    // Create records on both Bobby Primary and Bob Legacy (including overlapping same-day meal + bazaar + deposit)
    withTimeout(DEFAULT_TIMEOUT_MS) {
      aliceRepo.upsertMealEntry(liveGroup, cycleId, aliceMember.id, today, 1.0, 1.0, 0.0, "Alice", "Alice").getOrThrow()
      aliceRepo.upsertMealEntry(liveGroup, cycleId, bobCanonical.id, today, 1.0, 0.0, 0.0, "Bobby Primary", "Alice").getOrThrow()
      aliceRepo.upsertMealEntry(liveGroup, cycleId, bobDuplicate.id, today, 0.0, 1.0, 2.0, "Bob Legacy", "Alice").getOrThrow()
      aliceRepo.addTransaction(liveGroup, cycleId, TransactionType.BAZAAR, "Old Bazaar", "", 600.0, bobDuplicate.id, today, "Alice", "Bob Legacy").getOrThrow()
      aliceRepo.addTransaction(liveGroup, cycleId, TransactionType.DEPOSIT, "Old Deposit", "", 200.0, bobDuplicate.id, today, "Alice", "Bob Legacy").getOrThrow()
    }

    val beforeCycles = groupRef.collection("cycles").get(Source.SERVER).await().toObjects(MessCycle::class.java)
    val beforeMeals = groupRef.collection("mealEntries").get(Source.SERVER).await().toObjects(MealEntry::class.java)
    val beforeTxs = groupRef.collection("transactions").get(Source.SERVER).await().toObjects(MessTransaction::class.java)
    val summaryBefore = MessCalculator.computeCycleSummary(beforeMembers, beforeMeals, beforeTxs)

    // Non-manager (Bob) must be denied from merging profiles
    signInTestUser(bobEmail)
    val unauthorizedMerge = bobRepo.mergeDuplicateMembers(liveGroup, bobCanonical.id, bobDuplicate.id)
    assertTrue("Non-manager must not merge profiles", unauthorizedMerge.isFailure)

    // Manager safely merges Bob Legacy -> Bobby Primary
    signInTestUser(aliceEmail)
    val remappedCount = withTimeout(10_000L) {
      aliceRepo.mergeDuplicateMembers(liveGroup, bobCanonical.id, bobDuplicate.id).getOrThrow()
    }
    assertTrue(remappedCount >= 3)

    val afterMembers = groupRef.collection("members").get(Source.SERVER).await().toObjects(MessMember::class.java)
    val afterMeals = groupRef.collection("mealEntries").get(Source.SERVER).await().toObjects(MealEntry::class.java)
    val afterTxs = groupRef.collection("transactions").get(Source.SERVER).await().toObjects(MessTransaction::class.java)

    // Duplicate profile retired; ONLY 2 member docs remain
    assertEquals(2, afterMembers.size)
    assertTrue(afterMembers.none { it.id == bobDuplicate.id })

    // Zero financial records deleted
    assertEquals(beforeTxs.size, afterTxs.size)
    assertTrue(afterMeals.size >= beforeMeals.size)
    assertTrue(afterTxs.all { it.paidByMemberId != bobDuplicate.id })
    assertEquals(0.0, afterMeals.filter { it.memberId == bobDuplicate.id }.sumOf { it.totalMeals() }, 0.001)

    // Before/after totals match identically across cycles and standings
    val verification =
      com.example.domain.MemberDuplicatePolicy.verifyMergePreservesTotals(
        cycles = beforeCycles,
        beforeMembers = beforeMembers,
        beforeMeals = beforeMeals,
        beforeTxs = beforeTxs,
        afterMembers = afterMembers,
        afterMeals = afterMeals,
        afterTxs = afterTxs,
        canonicalId = bobCanonical.id,
        duplicateId = bobDuplicate.id,
      )
    assertTrue(verification.mismatchReason.orEmpty(), verification.matches)
    val summaryAfter = MessCalculator.computeCycleSummary(afterMembers, afterMeals, afterTxs)
    assertEquals(summaryBefore.totalMeals, summaryAfter.totalMeals, 0.001)
    assertEquals(summaryBefore.totalBazaar, summaryAfter.totalBazaar, 0.001)
    assertEquals(summaryBefore.totalDeposits, summaryAfter.totalDeposits, 0.001)
    assertEquals(summaryBefore.mealRate, summaryAfter.mealRate, 0.001)
  }

  private companion object {
    const val DEFAULT_TIMEOUT_MS = 6000L
    const val FLOW_TIMEOUT_MS = 4000L
  }
}
