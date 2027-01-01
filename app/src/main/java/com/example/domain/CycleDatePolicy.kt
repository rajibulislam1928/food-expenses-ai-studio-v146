package com.example.domain

import com.example.data.model.CycleMode
import com.example.data.model.MessCycle
import com.example.security.MessInputValidator
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

data class NewCycleDateDraft(
  val startEpochDay: Long,
  val endEpochDay: Long,
  val endManuallyEdited: Boolean = false,
)

/**
 * Pure date calculation and validation rules for creating billing cycles with editable Start/End dates.
 */
object CycleDatePolicy {
  private val SHORT_DAY_FORMAT = DateTimeFormatter.ofPattern("MMM d", Locale.US)
  private val FULL_DAY_FORMAT = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

  fun defaultStartEpochDay(
    existingCycles: List<MessCycle>,
    activeCycle: MessCycle? = null,
    todayEpochDay: Long = LocalDate.now().toEpochDay(),
  ): Long {
    val latestValidCycle =
      existingCycles
        .filter {
          it.endDateEpochDay >= it.startDateEpochDay &&
            it.endDateEpochDay >= MessInputValidator.MIN_EPOCH_DAY
        }
        .maxByOrNull { it.endDateEpochDay }
        ?: activeCycle?.takeIf {
          it.endDateEpochDay >= it.startDateEpochDay &&
            it.endDateEpochDay >= MessInputValidator.MIN_EPOCH_DAY
        }
    val candidate = latestValidCycle?.let { it.endDateEpochDay + 1L } ?: todayEpochDay
    return candidate.coerceIn(MessInputValidator.MIN_EPOCH_DAY, MessInputValidator.MAX_EPOCH_DAY)
  }

  fun defaultCycleLengthDays(mode: CycleMode, startEpochDay: Long): Long =
    when (mode) {
      CycleMode.WEEKLY -> 7L
      CycleMode.MONTHLY ->
        LocalDate.ofEpochDay(
          startEpochDay.coerceIn(MessInputValidator.MIN_EPOCH_DAY, MessInputValidator.MAX_EPOCH_DAY)
        ).lengthOfMonth().toLong()
    }

  fun defaultEndEpochDay(startEpochDay: Long, mode: CycleMode): Long {
    val lengthDays = defaultCycleLengthDays(mode, startEpochDay).coerceAtLeast(1L)
    return (startEpochDay + lengthDays - 1L).coerceIn(startEpochDay, MessInputValidator.MAX_EPOCH_DAY)
  }

  fun initialDraft(
    mode: CycleMode,
    existingCycles: List<MessCycle>,
    activeCycle: MessCycle? = null,
    todayEpochDay: Long = LocalDate.now().toEpochDay(),
  ): NewCycleDateDraft {
    val start = defaultStartEpochDay(existingCycles, activeCycle, todayEpochDay)
    val end = defaultEndEpochDay(start, mode)
    return NewCycleDateDraft(startEpochDay = start, endEpochDay = end, endManuallyEdited = false)
  }

  fun withUpdatedStart(
    current: NewCycleDateDraft,
    newStartEpochDay: Long,
    mode: CycleMode,
  ): NewCycleDateDraft {
    val cleanStart =
      newStartEpochDay.coerceIn(MessInputValidator.MIN_EPOCH_DAY, MessInputValidator.MAX_EPOCH_DAY)
    if (current.endManuallyEdited) {
      return current.copy(startEpochDay = cleanStart)
    }
    val previousLength =
      if (current.endEpochDay >= current.startEpochDay) {
        (current.endEpochDay - current.startEpochDay + 1L).coerceAtLeast(1L)
      } else {
        defaultCycleLengthDays(mode, cleanStart)
      }
    val shiftedEnd =
      (cleanStart + previousLength - 1L).coerceIn(cleanStart, MessInputValidator.MAX_EPOCH_DAY)
    return current.copy(startEpochDay = cleanStart, endEpochDay = shiftedEnd)
  }

  fun withManualEnd(current: NewCycleDateDraft, newEndEpochDay: Long): NewCycleDateDraft {
    val cleanEnd =
      newEndEpochDay.coerceIn(MessInputValidator.MIN_EPOCH_DAY, MessInputValidator.MAX_EPOCH_DAY)
    return current.copy(endEpochDay = cleanEnd, endManuallyEdited = true)
  }

  fun withCycleMode(current: NewCycleDateDraft, newMode: CycleMode): NewCycleDateDraft {
    if (current.endManuallyEdited) return current
    return current.copy(endEpochDay = defaultEndEpochDay(current.startEpochDay, newMode))
  }

  fun validateRange(
    startEpochDay: Long,
    endEpochDay: Long,
    existingCycles: List<MessCycle>,
  ): String? {
    if (
      startEpochDay !in MessInputValidator.MIN_EPOCH_DAY..MessInputValidator.MAX_EPOCH_DAY ||
        endEpochDay !in MessInputValidator.MIN_EPOCH_DAY..MessInputValidator.MAX_EPOCH_DAY
    ) {
      return "Cycle dates must be between 2000-01-01 and 2099-12-31."
    }
    if (endEpochDay < startEpochDay) {
      return "End date cannot be earlier than start date."
    }
    val conflict =
      existingCycles.firstOrNull { existing ->
        existing.endDateEpochDay >= existing.startDateEpochDay &&
          startEpochDay <= existing.endDateEpochDay &&
          endEpochDay >= existing.startDateEpochDay
      }
    if (conflict != null) {
      val conflictRange = formatRange(conflict.startDateEpochDay, conflict.endDateEpochDay)
      val conflictName = conflict.label.ifBlank { conflictRange }
      return "Dates overlap with existing cycle \"$conflictName\" ($conflictRange)."
    }
    return null
  }

  fun formatRange(startEpochDay: Long, endEpochDay: Long): String {
    val start = LocalDate.ofEpochDay(startEpochDay)
    val end = LocalDate.ofEpochDay(endEpochDay)
    return if (start.year == end.year) {
      "${start.format(SHORT_DAY_FORMAT)} – ${end.format(FULL_DAY_FORMAT)}"
    } else {
      "${start.format(FULL_DAY_FORMAT)} – ${end.format(FULL_DAY_FORMAT)}"
    }
  }
}
