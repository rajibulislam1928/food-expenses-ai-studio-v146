package com.example.ui.screens

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.auth.LoginThrottlePreferences
import com.example.ui.theme.MessExpenseTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuthScreenUiTest {
  @get:Rule val composeRule = createComposeRule()

  @Test
  fun authScreen_rendersPrimaryGmailAndEmailFallbackControls() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    composeRule.setContent {
      MessExpenseTheme {
        AuthScreen(
          onAuthSuccess = {},
          loginThrottlePreferences = LoginThrottlePreferences(context),
        )
      }
    }

    composeRule.onNodeWithTag("google_sign_in_button").fetchSemanticsNode()
    composeRule.onNodeWithText("Continue with Gmail").fetchSemanticsNode()
    composeRule.onNodeWithTag("email_field").fetchSemanticsNode()
    composeRule.onNodeWithTag("password_field").fetchSemanticsNode()
    composeRule.onNodeWithTag("email_auth_button").fetchSemanticsNode()
    composeRule.onNodeWithTag("forgot_password_button").fetchSemanticsNode()
    composeRule.onNodeWithTag("auth_mode_toggle").performClick()
    composeRule.onNodeWithText("Create account with Email").fetchSemanticsNode()
  }
}
