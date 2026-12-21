package com.example.auth

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.loginThrottleDataStore: DataStore<Preferences> by
  preferencesDataStore(name = "mess_login_throttle_prefs")

data class AccountThrottleState(
  val failedCount: Int = 0,
  val cooldownUntilMillis: Long = 0L,
  val lockedUntilMillis: Long = 0L,
  val lastAttemptMillis: Long = 0L,
  val lastResetRequestMillis: Long = 0L,
)

sealed interface LoginCheckResult {
  data object Allowed : LoginCheckResult
  data class Throttled(val remainingMillis: Long, val failedCount: Int) : LoginCheckResult
  data class Locked(val remainingMillis: Long, val failedCount: Int) : LoginCheckResult
}

/**
 * Pure per-account throttling and lockout rules: progressive cooldowns on early failures and
 * a 15-minute lockout after 5 consecutive failed sign-in attempts.
 */
object LoginThrottlePolicy {
  const val MAX_FAILED_ATTEMPTS = 5
  const val GLOBAL_MAX_FAILED_ATTEMPTS = 10
  const val MAX_INVITE_FAILED_ATTEMPTS = 5
  const val LOCKOUT_DURATION_MS = 15L * 60L * 1000L
  const val ATTEMPT_WINDOW_MS = 30L * 60L * 1000L
  const val RESET_EMAIL_COOLDOWN_MS = 60L * 1000L

  fun normalizeEmail(email: String): String = email.trim().lowercase(Locale.US)

  fun accountDigest(email: String): String {
    val normalized = normalizeEmail(email)
    val bytes = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
    return bytes.joinToString("") { "%02x".format(it) }
  }

  fun cooldownDurationForFailureCount(failedCount: Int): Long =
    when {
      failedCount <= 0 -> 0L
      failedCount <= 2 -> 2_000L
      failedCount == 3 -> 5_000L
      failedCount == 4 -> 15_000L
      else -> LOCKOUT_DURATION_MS
    }

  fun evaluateSignIn(state: AccountThrottleState, nowMillis: Long): LoginCheckResult {
    if (state.lockedUntilMillis > nowMillis) {
      return LoginCheckResult.Locked(
        remainingMillis = state.lockedUntilMillis - nowMillis,
        failedCount = state.failedCount,
      )
    }
    if (state.cooldownUntilMillis > nowMillis) {
      return LoginCheckResult.Throttled(
        remainingMillis = state.cooldownUntilMillis - nowMillis,
        failedCount = state.failedCount,
      )
    }
    return LoginCheckResult.Allowed
  }

  fun recordFailure(
    state: AccountThrottleState,
    nowMillis: Long,
    forceLock: Boolean = false,
    maxAttempts: Int = MAX_FAILED_ATTEMPTS,
  ): AccountThrottleState {
    if (state.lockedUntilMillis > nowMillis) {
      return if (forceLock) {
        state.copy(
          failedCount = maxOf(state.failedCount, maxAttempts),
          lockedUntilMillis = maxOf(state.lockedUntilMillis, nowMillis + LOCKOUT_DURATION_MS),
          lastAttemptMillis = nowMillis,
        )
      } else {
        state
      }
    }

    val expiredPreviousLock = state.lockedUntilMillis > 0L && nowMillis >= state.lockedUntilMillis
    val staleWindow =
      state.lastAttemptMillis > 0L && (nowMillis - state.lastAttemptMillis) > ATTEMPT_WINDOW_MS
    val baseCount = if (expiredPreviousLock || staleWindow) 0 else state.failedCount
    val nextCount = baseCount + 1

    return if (forceLock || nextCount >= maxAttempts) {
      state.copy(
        failedCount = maxOf(nextCount, maxAttempts),
        cooldownUntilMillis = 0L,
        lockedUntilMillis = nowMillis + LOCKOUT_DURATION_MS,
        lastAttemptMillis = nowMillis,
      )
    } else {
      val cooldownMs = cooldownDurationForFailureCount(nextCount)
      state.copy(
        failedCount = nextCount,
        cooldownUntilMillis = nowMillis + cooldownMs,
        lockedUntilMillis = 0L,
        lastAttemptMillis = nowMillis,
      )
    }
  }

  fun clearSignInFailures(state: AccountThrottleState): AccountThrottleState =
    state.copy(
      failedCount = 0,
      cooldownUntilMillis = 0L,
      lockedUntilMillis = 0L,
      lastAttemptMillis = 0L,
    )

  fun evaluatePasswordReset(state: AccountThrottleState, nowMillis: Long): LoginCheckResult {
    if (state.lockedUntilMillis > nowMillis) {
      return LoginCheckResult.Locked(
        remainingMillis = state.lockedUntilMillis - nowMillis,
        failedCount = state.failedCount,
      )
    }
    if (state.lastResetRequestMillis > 0L) {
      val elapsed = nowMillis - state.lastResetRequestMillis
      if (elapsed in 0L until RESET_EMAIL_COOLDOWN_MS) {
        return LoginCheckResult.Throttled(
          remainingMillis = RESET_EMAIL_COOLDOWN_MS - elapsed,
          failedCount = state.failedCount,
        )
      }
    }
    return LoginCheckResult.Allowed
  }

  fun recordPasswordResetRequest(state: AccountThrottleState, nowMillis: Long): AccountThrottleState =
    state.copy(lastResetRequestMillis = nowMillis)

  fun formatRemainingDuration(remainingMillis: Long): String {
    val totalSeconds = ((remainingMillis + 999L) / 1000L).coerceAtLeast(1L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return if (minutes > 0L) {
      "${minutes}m ${seconds.toString().padStart(2, '0')}s"
    } else {
      "${seconds}s"
    }
  }

  internal fun serialize(state: AccountThrottleState): String =
    "${state.failedCount}|${state.cooldownUntilMillis}|${state.lockedUntilMillis}|${state.lastAttemptMillis}|${state.lastResetRequestMillis}"

  internal fun deserialize(raw: String?): AccountThrottleState {
    if (raw.isNullOrBlank()) return AccountThrottleState()
    val parts = raw.split("|")
    if (parts.size < 5) return AccountThrottleState()
    return AccountThrottleState(
      failedCount = parts[0].toIntOrNull()?.coerceAtLeast(0) ?: 0,
      cooldownUntilMillis = parts[1].toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
      lockedUntilMillis = parts[2].toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
      lastAttemptMillis = parts[3].toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
      lastResetRequestMillis = parts[4].toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
    )
  }
}

class LoginThrottlePreferences(
  private val context: Context,
  private val clock: () -> Long = { System.currentTimeMillis() },
) {

  private fun keyFor(email: String, namespace: String = "acct"): Preferences.Key<String> =
    stringPreferencesKey("${namespace}_${LoginThrottlePolicy.accountDigest(email)}")

  private suspend fun readState(email: String, namespace: String = "acct"): AccountThrottleState {
    if (LoginThrottlePolicy.normalizeEmail(email).isBlank()) return AccountThrottleState()
    val key = keyFor(email, namespace)
    return context.loginThrottleDataStore.data
      .catch { exception ->
        if (exception is IOException) emit(emptyPreferences()) else throw exception
      }
      .map { prefs -> LoginThrottlePolicy.deserialize(prefs[key]) }
      .first()
  }

  private suspend fun checkBucket(email: String, namespace: String): LoginCheckResult {
    if (LoginThrottlePolicy.normalizeEmail(email).isBlank()) return LoginCheckResult.Allowed
    return LoginThrottlePolicy.evaluateSignIn(readState(email, namespace), clock())
  }

  private fun mostRestrictive(a: LoginCheckResult, b: LoginCheckResult): LoginCheckResult =
    when {
      a is LoginCheckResult.Locked && b is LoginCheckResult.Locked ->
        if (a.remainingMillis >= b.remainingMillis) a else b
      a is LoginCheckResult.Locked -> a
      b is LoginCheckResult.Locked -> b
      a is LoginCheckResult.Throttled && b is LoginCheckResult.Throttled ->
        if (a.remainingMillis >= b.remainingMillis) a else b
      a is LoginCheckResult.Throttled -> a
      b is LoginCheckResult.Throttled -> b
      else -> LoginCheckResult.Allowed
    }

  private suspend fun recordBucketFailure(
    email: String,
    namespace: String,
    forceLock: Boolean,
    maxAttempts: Int = LoginThrottlePolicy.MAX_FAILED_ATTEMPTS,
    applyCooldown: Boolean = true,
  ): AccountThrottleState {
    val clean = LoginThrottlePolicy.normalizeEmail(email)
    if (clean.isBlank()) return AccountThrottleState()
    val key = keyFor(clean, namespace)
    val now = clock()
    var nextState = AccountThrottleState()
    context.loginThrottleDataStore.edit { prefs ->
      val current = LoginThrottlePolicy.deserialize(prefs[key])
      val updated =
        LoginThrottlePolicy.recordFailure(
          state = current,
          nowMillis = now,
          forceLock = forceLock,
          maxAttempts = maxAttempts,
        )
      nextState =
        if (!applyCooldown && updated.lockedUntilMillis <= now) {
          updated.copy(cooldownUntilMillis = 0L)
        } else {
          updated
        }
      prefs[key] = LoginThrottlePolicy.serialize(nextState)
    }
    return nextState
  }

  private suspend fun clearBucketFailures(email: String, namespace: String) {
    val clean = LoginThrottlePolicy.normalizeEmail(email)
    if (clean.isBlank()) return
    val key = keyFor(clean, namespace)
    context.loginThrottleDataStore.edit { prefs ->
      val current = LoginThrottlePolicy.deserialize(prefs[key])
      val cleared = LoginThrottlePolicy.clearSignInFailures(current)
      if (cleared.lastResetRequestMillis == 0L) {
        prefs.remove(key)
      } else {
        prefs[key] = LoginThrottlePolicy.serialize(cleared)
      }
    }
  }

  suspend fun checkSignIn(email: String): LoginCheckResult {
    val acct = checkBucket(email, "acct")
    val global = checkBucket(GLOBAL_KEY, "global_signin")
    return mostRestrictive(acct, global)
  }

  suspend fun recordSignInFailure(
    email: String,
    forceLock: Boolean = false,
  ): AccountThrottleState {
    val acctState = recordBucketFailure(email, "acct", forceLock)
    recordBucketFailure(
      email = GLOBAL_KEY,
      namespace = "global_signin",
      forceLock = forceLock,
      maxAttempts = LoginThrottlePolicy.GLOBAL_MAX_FAILED_ATTEMPTS,
      applyCooldown = false,
    )
    return acctState
  }

  suspend fun clearSignInFailures(email: String) {
    clearBucketFailures(email, "acct")
    clearBucketFailures(GLOBAL_KEY, "global_signin")
  }

  suspend fun checkSignUp(email: String): LoginCheckResult {
    val signup = checkBucket(email, "signup")
    val global = checkBucket(GLOBAL_KEY, "global_signup")
    return mostRestrictive(signup, global)
  }

  suspend fun recordSignUpFailure(
    email: String,
    forceLock: Boolean = false,
  ): AccountThrottleState {
    val state = recordBucketFailure(email, "signup", forceLock)
    recordBucketFailure(
      email = GLOBAL_KEY,
      namespace = "global_signup",
      forceLock = forceLock,
      maxAttempts = LoginThrottlePolicy.GLOBAL_MAX_FAILED_ATTEMPTS,
      applyCooldown = false,
    )
    return state
  }

  suspend fun clearSignUpFailures(email: String) {
    clearBucketFailures(email, "signup")
    clearBucketFailures(GLOBAL_KEY, "global_signup")
  }

  internal suspend fun clearGlobalLocksForTest() {
    clearBucketFailures(GLOBAL_KEY, "global_signin")
    clearBucketFailures(GLOBAL_KEY, "global_signup")
  }

  suspend fun checkInviteJoin(uid: String): LoginCheckResult =
    checkBucket(uid.ifBlank { GLOBAL_KEY }, "invite")

  suspend fun recordInviteJoinFailure(uid: String): AccountThrottleState =
    recordBucketFailure(
      email = uid.ifBlank { GLOBAL_KEY },
      namespace = "invite",
      forceLock = false,
      maxAttempts = LoginThrottlePolicy.MAX_INVITE_FAILED_ATTEMPTS,
    )

  suspend fun clearInviteJoinFailures(uid: String) =
    clearBucketFailures(uid.ifBlank { GLOBAL_KEY }, "invite")

  private companion object {
    const val GLOBAL_KEY = "__global_device__"
  }

  suspend fun checkPasswordReset(email: String): LoginCheckResult {
    if (LoginThrottlePolicy.normalizeEmail(email).isBlank()) return LoginCheckResult.Allowed
    return LoginThrottlePolicy.evaluatePasswordReset(readState(email), clock())
  }

  suspend fun recordPasswordResetRequest(email: String) {
    val clean = LoginThrottlePolicy.normalizeEmail(email)
    if (clean.isBlank()) return
    val key = keyFor(clean)
    val now = clock()
    context.loginThrottleDataStore.edit { prefs ->
      val current = LoginThrottlePolicy.deserialize(prefs[key])
      prefs[key] =
        LoginThrottlePolicy.serialize(LoginThrottlePolicy.recordPasswordResetRequest(current, now))
    }
  }
}
