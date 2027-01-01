package com.example.domain

import com.example.data.model.CycleMode
import com.example.data.model.CycleStatus
import com.example.data.model.MessCycle
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CycleDatePolicyTest {

  private fun epoch(year: Int, month: Int, day: Int): Long =
    LocalDate.of(year, month, day).toEpochDay()

  private val novCycle =
    MessCycle(
      id = "c_nov",
      groupId = "g1",
      label = "Nov 2026",
      cycleType = CycleMode.MONTHLY.name,
      startDateEpochDay = epoch(2026, 11, 1),
      endDateEpochDay = epoch(2026, 11, 30),
      status = CycleStatus.ACTIVE.name,
    )

  @Test
  fun `first cycle defaults start to today and end to start plus cycle length minus one`() {
    val today = epoch(2027, 1, 1)
    val monthlyDraft = CycleDatePolicy.initialDraft(CycleMode.MONTHLY, emptyList(), null, today)
    assertEquals(epoch(2027, 1, 1), monthlyDraft.startEpochDay)
    assertEquals(epoch(2027, 1, 31), monthlyDraft.endEpochDay)
    assertFalse(monthlyDraft.endManuallyEdited)

    val weeklyDraft = CycleDatePolicy.initialDraft(CycleMode.WEEKLY, emptyList(), null, today)
    assertEquals(epoch(2027, 1, 1), weeklyDraft.startEpochDay)
    assertEquals(epoch(2027, 1, 7), weeklyDraft.endEpochDay)
  }

  @Test
  fun `subsequent cycle defaults start to day after previous end`() {
    val draft =
      CycleDatePolicy.initialDraft(
        mode = CycleMode.MONTHLY,
        existingCycles = listOf(novCycle),
        activeCycle = novCycle,
        todayEpochDay = epoch(2027, 1, 1),
      )
    assertEquals(epoch(2026, 12, 1), draft.startEpochDay)
    assertEquals(epoch(2026, 12, 31), draft.endEpochDay)
  }

  @Test
  fun `changing start auto-shifts end to preserve length until end is manually edited`() {
    val initial =
      CycleDatePolicy.initialDraft(
        mode = CycleMode.MONTHLY,
        existingCycles = listOf(novCycle),
        activeCycle = novCycle,
        todayEpochDay = epoch(2027, 1, 1),
      )
    // Dec 1..31 = 31 days; moving start to Dec 5 shifts end to Jan 4, 2027
    val shifted = CycleDatePolicy.withUpdatedStart(initial, epoch(2026, 12, 5), CycleMode.MONTHLY)
    assertEquals(epoch(2026, 12, 5), shifted.startEpochDay)
    assertEquals(epoch(2027, 1, 4), shifted.endEpochDay)

    // Manually editing End locks auto-shift on subsequent Start changes
    val manualEnd = CycleDatePolicy.withManualEnd(shifted, epoch(2026, 12, 20))
    assertTrue(manualEnd.endManuallyEdited)
    assertEquals(epoch(2026, 12, 20), manualEnd.endEpochDay)

    val afterManualStartEdit =
      CycleDatePolicy.withUpdatedStart(manualEnd, epoch(2026, 12, 7), CycleMode.MONTHLY)
    assertEquals(epoch(2026, 12, 7), afterManualStartEdit.startEpochDay)
    assertEquals(epoch(2026, 12, 20), afterManualStartEdit.endEpochDay)
  }

  @Test
  fun `validateRange enforces start less than or equal to end and blocks overlaps`() {
    val inverted =
      CycleDatePolicy.validateRange(
        startEpochDay = epoch(2026, 12, 15),
        endEpochDay = epoch(2026, 12, 10),
        existingCycles = listOf(novCycle),
      )
    assertNotNull(inverted)
    assertTrue(inverted!!.contains("earlier than start date", ignoreCase = true))

    val overlapsEdge =
      CycleDatePolicy.validateRange(
        startEpochDay = epoch(2026, 11, 30),
        endEpochDay = epoch(2026, 12, 10),
        existingCycles = listOf(novCycle),
      )
    assertNotNull(overlapsEdge)
    assertTrue(overlapsEdge!!.contains("overlap", ignoreCase = true))

    val adjacentAllowed =
      CycleDatePolicy.validateRange(
        startEpochDay = epoch(2026, 12, 1),
        endEpochDay = epoch(2026, 12, 15),
        existingCycles = listOf(novCycle),
      )
    assertNull(adjacentAllowed)
  }
}
