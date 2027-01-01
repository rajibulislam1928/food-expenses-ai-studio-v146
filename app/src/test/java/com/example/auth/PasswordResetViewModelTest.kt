package com.example.auth

import com.example.security.SecurityAuditLogger
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PasswordResetViewModelTest {

  private val testDispatcher = StandardTestDispatcher()

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
    SecurityAuditLogger.clearEventsForTest()
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `known registered email awaits completion, sends exact trimmed email, logs sent, and starts 60s cooldown`() =
    runTest(testDispatcher) {
      val gate = CompletableDeferred<Unit>()
      var callCount = 0
      var capturedEmail: String? = null
      val repo =
        object : AuthActionRepository {
          override suspend fun sendPasswordResetEmail(email: String) {
            callCount++
            capturedEmail = email
            gate.await()
          }
        }
      val vm = AuthViewModel(authRepository = repo)

      vm.requestPasswordReset("  Alice.Test+1@Gmail.com  ")

      // Must NOT show success before Firebase confirms completion, and double tap must be blocked.
      assertTrue(vm.resetUiState.value.isSending)
      assertNull(vm.resetUiState.value.statusMessage)
      vm.requestPasswordReset("Alice.Test+1@Gmail.com")
      runCurrent()
      assertEquals(1, callCount)
      assertEquals("Alice.Test+1@Gmail.com", capturedEmail)
      assertNull(vm.resetUiState.value.statusMessage)

      // Complete Firebase task
      gate.complete(Unit)
      runCurrent()

      val state = vm.resetUiState.value
      assertFalse(state.isSending)
      assertTrue(state.isResetSent)
      assertNull(state.errorCode)
      assertEquals(AuthViewModel.GENERIC_RESET_SENT_MESSAGE, state.statusMessage)
      assertNull(state.errorMessage)
      assertEquals(60, state.cooldownRemainingSeconds)
      assertEquals(PasswordResetErrorCodes.SENT, state.lastDebugResultCode)

      val events = SecurityAuditLogger.recentEventsSnapshot()
      assertTrue(events.any { it.startsWith("PASSWORD_RESET | code=sent") })
      assertTrue(events.none { it.contains("Alice.Test", ignoreCase = true) })

      // Subsequent tap during 60s cooldown must be blocked
      vm.requestPasswordReset("Alice.Test+1@Gmail.com")
      runCurrent()
      assertEquals(1, callCount)

      // Verify 60s countdown ticks cleanly to 0, after which resend is allowed again
      advanceTimeBy(1_000L)
      runCurrent()
      assertEquals(59, vm.resetUiState.value.cooldownRemainingSeconds)

      advanceTimeBy(59_000L)
      runCurrent()
      assertEquals(0, vm.resetUiState.value.cooldownRemainingSeconds)
    }

  @Test
  fun `unregistered email shows generic anti-enumeration message while logging real user-not-found code`() =
    runTest(testDispatcher) {
      val repo =
        object : AuthActionRepository {
          override suspend fun sendPasswordResetEmail(email: String) {
            throw FirebaseAuthInvalidUserException("ERROR_USER_NOT_FOUND", "There is no user record.")
          }
        }
      val vm = AuthViewModel(authRepository = repo)

      vm.requestPasswordReset("missing.user@example.com")
      runCurrent()

      val state = vm.resetUiState.value
      assertEquals(AuthViewModel.GENERIC_RESET_SENT_MESSAGE, state.statusMessage)
      assertNull(state.errorMessage)
      assertEquals(PasswordResetErrorCodes.USER_NOT_FOUND, state.lastDebugResultCode)
      assertEquals(60, state.cooldownRemainingSeconds)

      val events = SecurityAuditLogger.recentEventsSnapshot()
      assertTrue(events.any { it.startsWith("PASSWORD_RESET | code=user-not-found") })
      assertTrue(events.none { it.contains("missing.user@example.com") })

      vm.stopCooldownTimer()
    }

  @Test
  fun `malformed email shows invalid-email error and logs invalid-email code without burning cooldown`() =
    runTest(testDispatcher) {
      var repoCalls = 0
      val repo =
        object : AuthActionRepository {
          override suspend fun sendPasswordResetEmail(email: String) {
            repoCalls++
          }
        }
      val vm = AuthViewModel(authRepository = repo)

      vm.requestPasswordReset("not-an-email")
      runCurrent()

      val state = vm.resetUiState.value
      assertEquals(0, repoCalls)
      assertEquals(AuthViewModel.INVALID_EMAIL_MESSAGE, state.errorMessage)
      assertNull(state.statusMessage)
      assertEquals(PasswordResetErrorCodes.INVALID_EMAIL, state.lastDebugResultCode)
      assertEquals(0, state.cooldownRemainingSeconds)
      assertTrue(
        SecurityAuditLogger.recentEventsSnapshot()
          .any { it.startsWith("PASSWORD_RESET | code=invalid-email") },
      )
    }

  @Test
  fun `firebase ERROR_INVALID_EMAIL logs invalid-email code and shows accurate user error`() =
    runTest(testDispatcher) {
      val repo =
        object : AuthActionRepository {
          override suspend fun sendPasswordResetEmail(email: String) {
            throw FirebaseAuthInvalidCredentialsException("ERROR_INVALID_EMAIL", "Malformed email")
          }
        }
      val vm = AuthViewModel(authRepository = repo, emailValidator = { true })

      vm.requestPasswordReset("bad@invalid")
      runCurrent()

      val state = vm.resetUiState.value
      assertEquals(AuthViewModel.INVALID_EMAIL_MESSAGE, state.errorMessage)
      assertNull(state.statusMessage)
      assertEquals(PasswordResetErrorCodes.INVALID_EMAIL, state.lastDebugResultCode)
      assertTrue(
        SecurityAuditLogger.recentEventsSnapshot()
          .any { it.startsWith("PASSWORD_RESET | code=invalid-email") },
      )
    }

  @Test
  fun `network failure logs network-request-failed and shows network error`() =
    runTest(testDispatcher) {
      val repo =
        object : AuthActionRepository {
          override suspend fun sendPasswordResetEmail(email: String) {
            throw FirebaseNetworkException("No internet connection")
          }
        }
      val vm = AuthViewModel(authRepository = repo)

      vm.requestPasswordReset("user@example.com")
      runCurrent()

      val state = vm.resetUiState.value
      assertEquals("Network error. Check your internet connection and try again.", state.errorMessage)
      assertNull(state.statusMessage)
      assertEquals(PasswordResetErrorCodes.NETWORK_REQUEST_FAILED, state.lastDebugResultCode)
      assertTrue(
        SecurityAuditLogger.recentEventsSnapshot()
          .any { it.startsWith("PASSWORD_RESET | code=network-request-failed") },
      )
    }

  @Test
  fun `too-many-requests exception logs too-many-requests, shows rate limit error, and engages 60s cooldown`() =
    runTest(testDispatcher) {
      val repo =
        object : AuthActionRepository {
          override suspend fun sendPasswordResetEmail(email: String) {
            throw FirebaseTooManyRequestsException("Too many requests")
          }
        }
      val vm = AuthViewModel(authRepository = repo)

      vm.requestPasswordReset("user@example.com")
      runCurrent()

      val state = vm.resetUiState.value
      assertEquals(
        "Too many password reset requests. Please wait a few minutes before trying again.",
        state.errorMessage,
      )
      assertNull(state.statusMessage)
      assertEquals(PasswordResetErrorCodes.TOO_MANY_REQUESTS, state.lastDebugResultCode)
      assertEquals(60, state.cooldownRemainingSeconds)
      assertTrue(
        SecurityAuditLogger.recentEventsSnapshot()
          .any { it.startsWith("PASSWORD_RESET | code=too-many-requests") },
      )

      vm.stopCooldownTimer()
    }

  @Test
  fun `config and authorization Firebase error codes map and log accurately`() =
    runTest(testDispatcher) {
      val cases =
        listOf(
          Triple(
            FirebaseAuthException("ERROR_APP_NOT_AUTHORIZED", "Not authorized"),
            PasswordResetErrorCodes.APP_NOT_AUTHORIZED,
            "not authorized",
          ),
          Triple(
            FirebaseAuthException("ERROR_INVALID_API_KEY", "Bad API key"),
            PasswordResetErrorCodes.INVALID_API_KEY,
            "invalid Firebase API key",
          ),
          Triple(
            FirebaseAuthException("ERROR_OPERATION_NOT_ALLOWED", "Disabled"),
            PasswordResetErrorCodes.OPERATION_NOT_ALLOWED,
            "Email/Password sign-in is not enabled",
          ),
          Triple(
            FirebaseAuthException("ERROR_TOO_MANY_REQUESTS", "Quota exceeded"),
            PasswordResetErrorCodes.TOO_MANY_REQUESTS,
            "Too many password reset requests",
          ),
        )

      for ((error, expectedCode, expectedSnippet) in cases) {
        SecurityAuditLogger.clearEventsForTest()
        val repo =
          object : AuthActionRepository {
            override suspend fun sendPasswordResetEmail(email: String) {
              throw error
            }
          }
        val vm = AuthViewModel(authRepository = repo)
        vm.requestPasswordReset("user@example.com")
        runCurrent()

        val state = vm.resetUiState.value
        assertEquals(expectedCode, state.lastDebugResultCode)
        assertEquals(expectedCode, state.errorCode)
        assertFalse(state.isResetSent)
        assertNull(state.statusMessage)
        assertTrue(
          "Expected '$expectedSnippet' in '${state.errorMessage}'",
          state.errorMessage?.contains(expectedSnippet, ignoreCase = true) == true,
        )
        assertTrue(
          SecurityAuditLogger.recentEventsSnapshot()
            .any { it.startsWith("PASSWORD_RESET | code=$expectedCode") },
        )
        vm.stopCooldownTimer()
      }
    }

  @Test
  fun `failure then email change clears errorCode errorMessage and isResetSent`() =
    runTest(testDispatcher) {
      val repo =
        object : AuthActionRepository {
          override suspend fun sendPasswordResetEmail(email: String) {
            throw FirebaseNetworkException("Offline")
          }
        }
      val vm = AuthViewModel(authRepository = repo)

      vm.requestPasswordReset("first@example.com")
      runCurrent()
      assertEquals(PasswordResetErrorCodes.NETWORK_REQUEST_FAILED, vm.resetUiState.value.errorCode)
      assertFalse(vm.resetUiState.value.isResetSent)

      vm.onEmailChanged()
      val cleared = vm.resetUiState.value
      assertNull(cleared.errorCode)
      assertNull(cleared.errorMessage)
      assertNull(cleared.statusMessage)
      assertNull(cleared.lastDebugResultCode)
      assertFalse(cleared.isResetSent)
    }

  @Test
  fun `failure then successful retry clears old errorCode and marks reset sent`() =
    runTest(testDispatcher) {
      var shouldFail = true
      val gate = CompletableDeferred<Unit>()
      val repo =
        object : AuthActionRepository {
          override suspend fun sendPasswordResetEmail(email: String) {
            if (shouldFail) throw FirebaseNetworkException("Temporary offline")
            gate.await()
          }
        }
      val vm = AuthViewModel(authRepository = repo)

      vm.requestPasswordReset("retry@example.com")
      runCurrent()
      assertEquals(PasswordResetErrorCodes.NETWORK_REQUEST_FAILED, vm.resetUiState.value.errorCode)
      assertFalse(vm.resetUiState.value.isResetSent)

      // Start retry: previous errorCode/errorMessage/isResetSent must clear immediately before completion.
      shouldFail = false
      vm.requestPasswordReset("retry@example.com")
      val inFlight = vm.resetUiState.value
      assertTrue(inFlight.isSending)
      assertNull(inFlight.errorCode)
      assertNull(inFlight.errorMessage)
      assertFalse(inFlight.isResetSent)

      gate.complete(Unit)
      runCurrent()
      val finished = vm.resetUiState.value
      assertFalse(finished.isSending)
      assertTrue(finished.isResetSent)
      assertNull(finished.errorCode)
      assertNull(finished.errorMessage)
      assertEquals(PasswordResetErrorCodes.SENT, finished.lastDebugResultCode)
      vm.stopCooldownTimer()
    }

  @Test
  fun `late previous reset job cannot overwrite newer request state or re-show stale error`() =
    runTest(testDispatcher) {
      val firstGate = CompletableDeferred<Unit>()
      val secondGate = CompletableDeferred<Unit>()
      val repo =
        object : AuthActionRepository {
          override suspend fun sendPasswordResetEmail(email: String) {
            if (email == "old@example.com") {
              try {
                firstGate.await()
              } finally {
                // Even if an underlying non-cancellable callback completes/throws late, state must ignore it.
              }
            } else {
              secondGate.await()
            }
          }
        }
      val vm = AuthViewModel(authRepository = repo)

      vm.requestPasswordReset("old@example.com")
      runCurrent()
      assertTrue(vm.resetUiState.value.isSending)

      // User changes email / starts new attempt before old job returns.
      vm.requestPasswordReset("new@example.com")
      runCurrent()
      firstGate.completeExceptionally(FirebaseNetworkException("Late failure"))
      runCurrent()

      // Still waiting on second request — late failure from old job must not overwrite state.
      assertTrue(vm.resetUiState.value.isSending)
      assertNull(vm.resetUiState.value.errorCode)
      assertNull(vm.resetUiState.value.errorMessage)

      secondGate.complete(Unit)
      runCurrent()
      assertTrue(vm.resetUiState.value.isResetSent)
      assertNull(vm.resetUiState.value.errorCode)
      vm.stopCooldownTimer()
    }
}
