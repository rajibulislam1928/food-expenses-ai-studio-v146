package com.example.auth

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.example.security.SecurityAuditLogger
import com.example.ui.screens.AuthScreen
import com.example.ui.theme.MessExpenseTheme
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PasswordResetUiTest {
  @get:Rule val composeRule = createComposeRule()

  private lateinit var context: Context
  private val testDispatcher = UnconfinedTestDispatcher()

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    Dispatchers.setMain(testDispatcher)
    SecurityAuditLogger.clearEventsForTest()
    ShadowLog.clear()
  }

  @After
  fun tearDown() {
    runBlocking { LoginThrottlePreferences(context).clearGlobalLocksForTest() }
    Dispatchers.resetMain()
  }

  @Test
  fun forgotPassword_awaitsCompletion_disablesButtonFor60s_andLogsDebugCode() {
    val resetGate = CompletableDeferred<Unit>()
    var sendCalls = 0
    var capturedEmail: String? = null
    val throttle = LoginThrottlePreferences(context, clock = { 10_000_000L })

    composeRule.setContent {
      MessExpenseTheme {
        AuthScreen(
          onAuthSuccess = {},
          loginThrottlePreferences = throttle,
          sendPasswordResetAction = { email ->
            sendCalls++
            capturedEmail = email
            resetGate.await()
          },
        )
      }
    }

    composeRule.onNodeWithTag("email_field").performScrollTo().performTextReplacement("  Member.One@Example.com  ")
    composeRule.onNodeWithTag("forgot_password_button").performScrollTo().performClick()
    composeRule.waitForIdle()

    // While in-flight: no premature success banner and button is disabled against double tap
    assertTrue(composeRule.onAllNodesWithTag("auth_status_banner").fetchSemanticsNodes().isEmpty())
    composeRule.onNodeWithTag("forgot_password_button").assertIsNotEnabled()
    assertEquals(1, sendCalls)
    assertEquals("Member.One@Example.com", capturedEmail)

    resetGate.complete(Unit)
    composeRule.waitUntil(3_000L) {
      composeRule.onAllNodesWithTag("auth_status_banner").fetchSemanticsNodes().isNotEmpty()
    }

    composeRule.onNodeWithTag("auth_status_banner")
      .assertTextContains(AuthViewModel.GENERIC_RESET_SENT_MESSAGE, substring = true)
    composeRule.onNodeWithTag("forgot_password_button")
      .assertIsNotEnabled()
      .assertTextContains("Resend in", substring = true)

    val debugLogs = ShadowLog.getLogsForTag("AuthPasswordReset")
    assertTrue(debugLogs.any { it.msg.contains("code=sent") })
    assertTrue(debugLogs.none { it.msg.contains("Member.One@Example.com", ignoreCase = true) })
  }

  @Test
  fun forgotPassword_unregisteredEmail_showsGenericBannerAndLogsUserNotFoundCode() {
    val throttle = LoginThrottlePreferences(context, clock = { 20_000_000L })

    composeRule.setContent {
      MessExpenseTheme {
        AuthScreen(
          onAuthSuccess = {},
          loginThrottlePreferences = throttle,
          sendPasswordResetAction = {
            throw FirebaseAuthInvalidUserException("ERROR_USER_NOT_FOUND", "No user")
          },
        )
      }
    }

    composeRule.onNodeWithTag("email_field").performScrollTo().performTextReplacement("ghost@example.com")
    composeRule.onNodeWithTag("forgot_password_button").performScrollTo().performClick()
    composeRule.waitUntil(3_000L) {
      composeRule.onAllNodesWithTag("auth_status_banner").fetchSemanticsNodes().isNotEmpty()
    }

    composeRule.onNodeWithTag("auth_status_banner")
      .assertTextContains(AuthViewModel.GENERIC_RESET_SENT_MESSAGE, substring = true)
    composeRule.onNodeWithTag("forgot_password_button").assertIsNotEnabled()
    assertTrue(ShadowLog.getLogsForTag("AuthPasswordReset").any { it.msg.contains("code=user-not-found") })
  }

  @Test
  fun forgotPassword_errorStates_showAccurateUserMessagesAndDebugCodes() {
    var mode = "network"
    val throttle = LoginThrottlePreferences(context, clock = { 30_000_000L })

    composeRule.setContent {
      MessExpenseTheme {
        AuthScreen(
          onAuthSuccess = {},
          loginThrottlePreferences = throttle,
          sendPasswordResetAction = {
            when (mode) {
              "network" -> throw FirebaseNetworkException("Offline")
              "too_many" -> throw FirebaseTooManyRequestsException("Throttled")
              "app_auth" -> throw FirebaseAuthException("ERROR_APP_NOT_AUTHORIZED", "Bad SHA")
            }
          },
        )
      }
    }

    // 1. Malformed email
    composeRule.onNodeWithTag("email_field").performScrollTo().performTextReplacement("invalid-email")
    composeRule.onNodeWithTag("forgot_password_button").performScrollTo().performClick()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("auth_error_banner")
      .assertTextContains(AuthViewModel.INVALID_EMAIL_MESSAGE, substring = true)
    assertTrue(ShadowLog.getLogsForTag("AuthPasswordReset").any { it.msg.contains("code=invalid-email") })

    // 2. Network error
    mode = "network"
    composeRule.onNodeWithTag("email_field").performScrollTo().performTextReplacement("valid1@example.com")
    composeRule.onNodeWithTag("forgot_password_button").performScrollTo().performClick()
    composeRule.waitUntil(3_000L) {
      composeRule.onAllNodesWithTag("auth_error_banner").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("auth_error_banner").assertTextContains("Network error", substring = true)
    assertTrue(
      ShadowLog.getLogsForTag("AuthPasswordReset").any { it.msg.contains("code=network-request-failed") },
    )

    // 3. App not authorized
    mode = "app_auth"
    composeRule.onNodeWithTag("email_field").performScrollTo().performTextReplacement("valid2@example.com")
    composeRule.onNodeWithTag("forgot_password_button").performScrollTo().performClick()
    composeRule.waitUntil(3_000L) {
      composeRule.onAllNodesWithTag("auth_error_banner").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("auth_error_banner").assertTextContains("not authorized", substring = true)
    assertTrue(
      ShadowLog.getLogsForTag("AuthPasswordReset").any { it.msg.contains("code=app-not-authorized") },
    )

    // 4. Too many requests
    mode = "too_many"
    composeRule.onNodeWithTag("email_field").performScrollTo().performTextReplacement("valid3@example.com")
    composeRule.onNodeWithTag("forgot_password_button").performScrollTo().performClick()
    composeRule.waitUntil(3_000L) {
      composeRule.onAllNodesWithTag("auth_error_banner").fetchSemanticsNodes().isNotEmpty()
    }
    composeRule.onNodeWithTag("auth_error_banner")
      .assertTextContains("Too many password reset requests", substring = true)
    composeRule.onNodeWithTag("forgot_password_button").assertIsNotEnabled()
    assertTrue(
      ShadowLog.getLogsForTag("AuthPasswordReset").any { it.msg.contains("code=too-many-requests") },
    )
  }

  @Test
  fun forgotPassword_failureThenEmailChangeAndScreenReentry_clearsErrorState() {
    var shouldFail = true
    var showAuth by mutableStateOf(true)
    val throttle = LoginThrottlePreferences(context, clock = { 40_000_000L })
    val sharedVm =
      AuthViewModel(
        authRepository =
          object : AuthActionRepository {
            override suspend fun sendPasswordResetEmail(email: String) {
              if (shouldFail) throw FirebaseNetworkException("Offline")
            }
          },
        throttlePreferences = throttle,
      )

    composeRule.setContent {
      MessExpenseTheme {
        if (showAuth) {
          AuthScreen(
            onAuthSuccess = {},
            loginThrottlePreferences = throttle,
            authViewModel = sharedVm,
          )
        }
      }
    }

    composeRule.onNodeWithTag("email_field").performScrollTo().performTextReplacement("first@example.com")
    composeRule.onNodeWithTag("forgot_password_button").performScrollTo().performClick()
    composeRule.waitUntil(3_000L) {
      composeRule.onAllNodesWithTag("auth_error_banner").fetchSemanticsNodes().isNotEmpty()
    }

    // Typing a new email clears previous error banner & ViewModel errorCode
    composeRule.onNodeWithTag("email_field").performScrollTo().performTextReplacement("second@example.com")
    composeRule.waitForIdle()
    assertTrue(composeRule.onAllNodesWithTag("auth_error_banner").fetchSemanticsNodes().isEmpty())

    // Retry and succeed -> old errorCode cleared, sent banner shown
    shouldFail = false
    composeRule.onNodeWithTag("forgot_password_button").performScrollTo().performClick()
    composeRule.waitUntil(3_000L) {
      composeRule.onAllNodesWithTag("auth_status_banner").fetchSemanticsNodes().isNotEmpty()
    }

    // Leaving and returning to AuthScreen clears reset sent/error state on shared ViewModel
    showAuth = false
    composeRule.waitForIdle()
    showAuth = true
    composeRule.waitForIdle()
    assertTrue(composeRule.onAllNodesWithTag("auth_status_banner").fetchSemanticsNodes().isEmpty())
    assertTrue(composeRule.onAllNodesWithTag("auth_error_banner").fetchSemanticsNodes().isEmpty())
  }
}
