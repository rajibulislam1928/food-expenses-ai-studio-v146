package com.example.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginThrottlePolicyTest {

  @Test
  fun `progressive cooldown applies on early failures and locks 15 minutes after 5 failures`() {
    var state = AccountThrottleState()
    var now = 1_000_000L

    // Failure 1 -> 2s cooldown
    state = LoginThrottlePolicy.recordFailure(state, now)
    assertEquals(1, state.failedCount)
    assertEquals(0L, state.lockedUntilMillis)
    val check1 = LoginThrottlePolicy.evaluateSignIn(state, now + 500L)
    assertTrue(check1 is LoginCheckResult.Throttled)
    assertEquals(1_500L, (check1 as LoginCheckResult.Throttled).remainingMillis)

    // Failure 2 -> 2s cooldown
    now += 2_500L
    state = LoginThrottlePolicy.recordFailure(state, now)
    assertEquals(2, state.failedCount)
    assertTrue(LoginThrottlePolicy.evaluateSignIn(state, now + 100L) is LoginCheckResult.Throttled)

    // Failure 3 -> 5s cooldown
    now += 2_500L
    state = LoginThrottlePolicy.recordFailure(state, now)
    assertEquals(3, state.failedCount)
    val check3 = LoginThrottlePolicy.evaluateSignIn(state, now)
    assertTrue(check3 is LoginCheckResult.Throttled)
    assertEquals(5_000L, (check3 as LoginCheckResult.Throttled).remainingMillis)

    // Failure 4 -> 15s cooldown
    now += 5_500L
    state = LoginThrottlePolicy.recordFailure(state, now)
    assertEquals(4, state.failedCount)
    val check4 = LoginThrottlePolicy.evaluateSignIn(state, now)
    assertTrue(check4 is LoginCheckResult.Throttled)
    assertEquals(15_000L, (check4 as LoginCheckResult.Throttled).remainingMillis)

    // Failure 5 -> 15-minute lockout
    now += 15_500L
    state = LoginThrottlePolicy.recordFailure(state, now)
    assertEquals(5, state.failedCount)
    assertEquals(now + LoginThrottlePolicy.LOCKOUT_DURATION_MS, state.lockedUntilMillis)
    val locked = LoginThrottlePolicy.evaluateSignIn(state, now + 1_000L)
    assertTrue(locked is LoginCheckResult.Locked)
    assertEquals(
      LoginThrottlePolicy.LOCKOUT_DURATION_MS - 1_000L,
      (locked as LoginCheckResult.Locked).remainingMillis,
    )

    // Still locked at 14m 59s; unlocked at 15m 00s
    assertTrue(
      LoginThrottlePolicy.evaluateSignIn(state, now + LoginThrottlePolicy.LOCKOUT_DURATION_MS - 1L)
        is LoginCheckResult.Locked
    )
    assertEquals(
      LoginCheckResult.Allowed,
      LoginThrottlePolicy.evaluateSignIn(state, now + LoginThrottlePolicy.LOCKOUT_DURATION_MS),
    )
  }

  @Test
  fun `after expired lockout next failure restarts count at 1`() {
    var state = AccountThrottleState()
    var now = 10_000L
    repeat(5) {
      state = LoginThrottlePolicy.recordFailure(state, now)
      now += 20_000L
    }
    assertTrue(state.lockedUntilMillis > 0L)

    val afterLockExpired = state.lockedUntilMillis + 1_000L
    val freshFailure = LoginThrottlePolicy.recordFailure(state, afterLockExpired)
    assertEquals(1, freshFailure.failedCount)
    assertEquals(0L, freshFailure.lockedUntilMillis)
  }

  @Test
  fun `account digest normalizes case and whitespace without exposing plain email`() {
    val a = LoginThrottlePolicy.accountDigest("  Alice@Example.com ")
    val b = LoginThrottlePolicy.accountDigest("alice@example.com")
    val c = LoginThrottlePolicy.accountDigest("bob@example.com")
    assertEquals(a, b)
    assertNotEquals(a, c)
    assertTrue(!a.contains("alice", ignoreCase = true))
  }

  @Test
  fun `password reset enforces 60s cooldown and honors account lockout`() {
    var state = AccountThrottleState()
    val now = 50_000L
    assertEquals(LoginCheckResult.Allowed, LoginThrottlePolicy.evaluatePasswordReset(state, now))

    state = LoginThrottlePolicy.recordPasswordResetRequest(state, now)
    val throttled = LoginThrottlePolicy.evaluatePasswordReset(state, now + 10_000L)
    assertTrue(throttled is LoginCheckResult.Throttled)
    assertEquals(50_000L, (throttled as LoginCheckResult.Throttled).remainingMillis)
    assertEquals(
      LoginCheckResult.Allowed,
      LoginThrottlePolicy.evaluatePasswordReset(state, now + 60_000L),
    )

    val lockedState = LoginThrottlePolicy.recordFailure(state, now + 65_000L, forceLock = true)
    assertTrue(
      LoginThrottlePolicy.evaluatePasswordReset(lockedState, now + 70_000L)
        is LoginCheckResult.Locked
    )
  }
}
