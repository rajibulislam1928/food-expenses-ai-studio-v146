package com.example.security

import android.util.Log
import com.example.BuildConfig
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale

internal object SecurityAuditLogger {
  private const val TAG = "SecurityAudit"
  private const val MAX_BUFFERED_EVENTS = 64

  private val EMAIL_REGEX = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
  private val INVITE_PATH_REGEX = Regex("messInvites/[A-Za-z0-9_-]+")
  private val INVITE_CODE_PHRASE_REGEX = Regex("(?i)(invite code\\s+)[A-Za-z0-9]{4,12}")
  private val CONTROL_CHARS_REGEX = Regex("[\\p{Cntrl}]")

  private val eventHistory = Collections.synchronizedList(mutableListOf<String>())

  fun shortDigest(raw: String): String {
    if (raw.isBlank()) return "none"
    val digest =
      MessageDigest.getInstance("SHA-256")
        .digest(raw.trim().lowercase(Locale.US).toByteArray(Charsets.UTF_8))
    return digest.take(4).joinToString("") { "%02x".format(it) }
  }

  fun redactSensitiveText(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    var clean = CONTROL_CHARS_REGEX.replace(raw, " ")
    clean = EMAIL_REGEX.replace(clean, "[REDACTED_EMAIL]")
    clean = INVITE_PATH_REGEX.replace(clean, "messInvites/[REDACTED]")
    clean = INVITE_CODE_PHRASE_REGEX.replace(clean, "$1[REDACTED]")
    return clean.trim().take(240)
  }

  fun redactPath(path: String?): String {
    if (path.isNullOrBlank()) return "unknown"
    return INVITE_PATH_REGEX.replace(path, "messInvites/[REDACTED]")
  }

  fun logEvent(eventType: String, detail: String = "") {
    val cleanType = MessInputValidator.sanitizeSingleLine(eventType, 48).ifBlank { "SECURITY_EVENT" }
    val safeDetail = redactSensitiveText(detail)
    val entry = if (safeDetail.isNotEmpty()) "$cleanType | $safeDetail" else cleanType
    synchronized(eventHistory) {
      if (eventHistory.size >= MAX_BUFFERED_EVENTS) {
        eventHistory.removeAt(0)
      }
      eventHistory.add(entry)
    }
    if (BuildConfig.DEBUG) {
      runCatching { Log.w(TAG, entry) }
    } else {
      runCatching { Log.w(TAG, cleanType) }
    }
  }

  fun logAuthFailure(email: String, locked: Boolean, attemptCount: Int) {
    val type = if (locked) "LOGIN_LOCKED" else "LOGIN_FAILED"
    logEvent(type, "acct=${shortDigest(email)} attempts=$attemptCount")
  }

  fun logInviteFailure(uid: String, locked: Boolean, attemptCount: Int) {
    val type = if (locked) "INVITE_JOIN_LOCKED" else "INVITE_JOIN_FAILED"
    logEvent(type, "uid=${shortDigest(uid)} attempts=$attemptCount")
  }

  fun logPasswordReset(code: String, email: String = "") {
    val cleanCode = code.trim().ifEmpty { "unknown" }.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    val detail = if (email.isNotBlank()) {
      "code=$cleanCode acct=${shortDigest(email.trim().lowercase())}"
    } else {
      "code=$cleanCode"
    }
    logEvent("PASSWORD_RESET", detail)
    if (BuildConfig.DEBUG) {
      runCatching { Log.d("AuthPasswordReset", "sendPasswordResetEmail result code=$cleanCode") }
    }
  }

  internal fun recentEventsSnapshot(): List<String> = synchronized(eventHistory) { eventHistory.toList() }

  internal fun clearEventsForTest() {
    synchronized(eventHistory) { eventHistory.clear() }
  }
}
