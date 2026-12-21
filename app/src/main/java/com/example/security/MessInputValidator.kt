package com.example.security

import com.example.data.model.MessCycle
import java.time.LocalDate
import java.util.Locale

internal object MessInputValidator {
  private val ID_REGEX = Regex("^[A-Za-z0-9_-]{1,128}$")
  private val INVITE_CODE_REGEX = Regex("^[A-Z0-9]{6}$")
  private val COLLAPSE_SPACES_REGEX = Regex(" +")

  // Valid operational date window: 2000-01-01 .. 2099-12-31
  val MIN_EPOCH_DAY: Long = LocalDate.of(2000, 1, 1).toEpochDay() // 10957
  val MAX_EPOCH_DAY: Long = LocalDate.of(2099, 12, 31).toEpochDay() // 47482
  private const val CYCLE_DATE_WINDOW_FLEX_DAYS = 365L

  fun isValidId(raw: String?): Boolean = !raw.isNullOrBlank() && ID_REGEX.matches(raw)

  fun requireValidId(raw: String?, fieldName: String): String {
    val clean = raw?.trim().orEmpty()
    require(ID_REGEX.matches(clean)) { "Invalid $fieldName identifier." }
    return clean
  }

  fun requireValidOptionalId(raw: String?, fieldName: String): String {
    val clean = raw?.trim().orEmpty()
    if (clean.isEmpty()) return ""
    require(ID_REGEX.matches(clean)) { "Invalid $fieldName identifier." }
    return clean
  }

  fun sanitizeSingleLine(raw: String, maxLen: Int): String {
    val stripped =
      buildString(raw.length) {
        for (ch in raw) {
          when {
            ch == '\t' || ch == '\n' || ch == '\r' -> append(' ')
            ch.code in 0x00..0x1F || ch.code == 0x7F || ch.code in 0x80..0x9F -> Unit
            else -> append(ch)
          }
        }
      }
    return stripped.trim().replace(COLLAPSE_SPACES_REGEX, " ").take(maxLen)
  }

  fun sanitizeNotes(raw: String, maxLen: Int = 300): String {
    val stripped =
      buildString(raw.length) {
        for (ch in raw) {
          when {
            ch == '\n' -> append('\n')
            ch == '\r' || ch == '\t' -> append(' ')
            ch.code in 0x00..0x1F || ch.code == 0x7F || ch.code in 0x80..0x9F -> Unit
            else -> append(ch)
          }
        }
      }
    return stripped.trim().take(maxLen)
  }

  fun normalizeEmailInput(raw: String): String {
    val stripped =
      buildString(raw.length) {
        for (ch in raw) {
          if (ch.code > 0x1F && ch.code != 0x7F && ch.code !in 0x80..0x9F) {
            append(ch)
          }
        }
      }
    return stripped.trim().take(120)
  }

  fun requireValidInviteCode(raw: String): String {
    val code = sanitizeSingleLine(raw, 16).uppercase(Locale.US)
    require(INVITE_CODE_REGEX.matches(code)) { "Invite code must be 6 letters or digits." }
    return code
  }

  fun validateMealCounts(lunch: Double, dinner: Double, guestMeals: Double) {
    require(lunch.isFinite() && lunch in 0.0..20.0) { "Lunch count must be between 0 and 20." }
    require(dinner.isFinite() && dinner in 0.0..20.0) { "Dinner count must be between 0 and 20." }
    require(guestMeals.isFinite() && guestMeals in 0.0..50.0) {
      "Guest meal count must be between 0 and 50."
    }
  }

  fun validateTransactionAmount(amount: Double) {
    require(amount.isFinite() && amount > 0.0 && amount <= 10_000_000.0) {
      "Amount must be greater than zero and within 10,000,000."
    }
  }

  fun validateEpochDay(epochDay: Long, cycle: MessCycle? = null): Long {
    require(epochDay in MIN_EPOCH_DAY..MAX_EPOCH_DAY) {
      "Selected date is outside the valid calendar range."
    }
    if (cycle != null && cycle.endDateEpochDay >= cycle.startDateEpochDay) {
      val minAllowed = cycle.startDateEpochDay - CYCLE_DATE_WINDOW_FLEX_DAYS
      val maxAllowed = cycle.endDateEpochDay + CYCLE_DATE_WINDOW_FLEX_DAYS
      require(epochDay in minAllowed..maxAllowed) {
        "Selected date is outside the active billing cycle window."
      }
    }
    return epochDay
  }
}
