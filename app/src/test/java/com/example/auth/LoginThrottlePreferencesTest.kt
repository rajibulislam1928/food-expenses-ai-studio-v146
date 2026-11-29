package com.example.auth

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LoginThrottlePreferencesTest {

  @Test
  fun `per-account lockout persists across instances and does not affect other accounts`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val clockMillis = AtomicLong(1_000_000L)
      val alice = "alice_${UUID.randomUUID()}@example.com"
      val bob = "bob_${UUID.randomUUID()}@example.com"

      val store1 = LoginThrottlePreferences(context, clock = { clockMillis.get() })
      repeat(5) {
        store1.recordSignInFailure(alice)
        clockMillis.addAndGet(20_000L)
      }

      // Recreating store simulates app restart; Alice must remain locked for 15 minutes
      val store2 = LoginThrottlePreferences(context, clock = { clockMillis.get() })
      val aliceCheck = store2.checkSignIn("  ${alice.uppercase()} ")
      assertTrue("Expected Alice to be locked after 5 failures", aliceCheck is LoginCheckResult.Locked)
      assertEquals(LoginCheckResult.Allowed, store2.checkSignIn(bob))

      // Advance clock past 15 minutes -> Alice is unlocked; successful login clears failures
      clockMillis.addAndGet(LoginThrottlePolicy.LOCKOUT_DURATION_MS)
      assertEquals(LoginCheckResult.Allowed, store2.checkSignIn(alice))

      store2.recordSignInFailure(alice)
      assertTrue(store2.checkSignIn(alice) is LoginCheckResult.Throttled)
      store2.clearSignInFailures(alice)
      assertEquals(LoginCheckResult.Allowed, store2.checkSignIn(alice))

      // Repeated sign-up failures lock sign-up bucket without locking sign-in
      repeat(5) {
        store2.recordSignUpFailure(bob)
        clockMillis.addAndGet(20_000L)
      }
      assertTrue(store2.checkSignUp(bob) is LoginCheckResult.Locked)
      assertEquals(LoginCheckResult.Allowed, store2.checkSignIn(bob))
    }
}
