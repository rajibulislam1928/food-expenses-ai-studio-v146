package com.example.ui.screens

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.example.data.sync.RenameMemberOp
import com.example.data.sync.SyncOperationStatus
import com.example.ui.SyncStatusUi
import com.example.ui.theme.MessExpenseTheme
import com.example.update.AppUpdateReleaseInfo
import com.example.update.AppUpdateUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProfileScreenTest {
  @get:Rule val composeRule = createComposeRule()

  private val onePixelPng =
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a1WQAAAAASUVORK5CYII="

  @Test
  fun profileScreen_viewAndChangePhoto_editName_gmail_update_signOut() {
    var savedName: String? = null
    var pickPhotoCalls = 0
    var removePhotoCalls = 0
    var googleSignInCalls = 0
    var checkUpdateCalls = 0
    var downloadReleaseCalled: AppUpdateReleaseInfo? = null
    var signOutCalls = 0

    val release =
      AppUpdateReleaseInfo(
        tagName = "v1.4.17",
        versionName = "1.4.17",
        htmlUrl = "https://github.com/rajibulislam1928/food-expenses-ai-studio-v146/releases/tag/v1.4.17",
        releaseNotes = "Liquid Glass UI & Profile page",
        apkAssetName = "mess-expense-v1.4.17.apk",
        apkDownloadUrl = "https://github.com/rajibulislam1928/food-expenses-ai-studio-v146/releases/download/v1.4.17/mess-expense-v1.4.17.apk",
        apkSizeBytes = 10_000_000L,
        publishedAt = null,
      )

    composeRule.setContent {
      MessExpenseTheme {
        ProfileScreen(
          displayName = "Rajibul",
          email = "rajibul@gmail.com",
          photoBase64 = onePixelPng,
          isGoogleLinked = false,
          canUpdatePhoto = true,
          isBusy = false,
          currentVersionName = "1.4.16",
          appUpdateState = AppUpdateUiState.UpdateAvailable(release),
          lastSyncedMillis = 1_700_000_000_000L,
          onNavigateBack = {},
          onPickPhoto = { pickPhotoCalls++ },
          onRemovePhoto = { removePhotoCalls++ },
          onSaveName = { savedName = it },
          onSignInOrSwitchGoogle = { googleSignInCalls++ },
          onCheckForUpdates = { checkUpdateCalls++ },
          onDownloadAndInstallUpdate = { downloadReleaseCalled = it },
          onInstallReadyApk = { _, _ -> },
          onOpenReleasePage = {},
          onSignOut = { signOutCalls++ },
        )
      }
    }

    // 1. View enlarged photo & close
    composeRule.onNodeWithTag("profile_view_photo_button").performScrollTo().performClick()
    composeRule.onNodeWithTag("profile_photo_preview_image").fetchSemanticsNode()
    composeRule.onNodeWithTag("profile_photo_preview_close").performClick()
    composeRule.onAllNodesWithTag("profile_photo_preview_image").assertCountEquals(0)

    // 2. Change & remove photo
    composeRule.onNodeWithTag("profile_change_photo_button").performScrollTo().performClick()
    assertEquals(1, pickPhotoCalls)
    composeRule.onNodeWithTag("profile_remove_photo_button").performScrollTo().performClick()
    assertEquals(1, removePhotoCalls)

    // 3. Name saved state -> edit -> save
    composeRule.onNodeWithTag("profile_name_saved_badge").performScrollTo().fetchSemanticsNode()
    composeRule.onNodeWithTag("profile_save_name_button").performScrollTo().assertIsNotEnabled()
    composeRule.onNodeWithTag("profile_name_field").performScrollTo().performTextReplacement("Rajibul Updated")
    composeRule.onNodeWithTag("profile_save_name_button").performScrollTo().assertIsEnabled().performClick()
    assertEquals("Rajibul Updated", savedName)

    // 4. Sign in Gmail
    composeRule.onAllNodesWithText("rajibul@gmail.com").assertCountEquals(2)
    composeRule.onNodeWithTag("profile_google_signin_button").performScrollTo().performClick()
    assertEquals(1, googleSignInCalls)

    // 5. Update flow
    composeRule.onNodeWithTag("profile_download_update_button").performScrollTo().performClick()
    assertEquals("v1.4.17", downloadReleaseCalled?.tagName)
    assertEquals(0, checkUpdateCalls)

    // 6. Sign out
    composeRule.onNodeWithTag("profile_sign_out_button").performScrollTo().performClick()
    assertEquals(1, signOutCalls)
    assertTrue(pickPhotoCalls > 0)
  }

  @Test
  fun profileScreen_syncPillReflectsOfflineQueuedAndErrorStates() {
    composeRule.setContent {
      MessExpenseTheme {
        ProfileScreen(
          displayName = "Member A",
          email = "a@test.com",
          photoBase64 = "",
          isGoogleLinked = true,
          canUpdatePhoto = true,
          isBusy = false,
          currentVersionName = "1.4.28",
          appUpdateState = AppUpdateUiState.Idle,
          lastSyncedMillis = 1_700_000_000_000L,
          onNavigateBack = {},
          onPickPhoto = {},
          onRemovePhoto = {},
          onSaveName = {},
          onSignInOrSwitchGoogle = {},
          onCheckForUpdates = {},
          onDownloadAndInstallUpdate = {},
          onInstallReadyApk = { _, _ -> },
          onOpenReleasePage = {},
          onSignOut = {},
          syncStatus = SyncStatusUi(isOnline = false, pendingCount = 2),
        )
      }
    }

    composeRule.onAllNodesWithText("Offline · 2 queued").assertCountEquals(1)
  }

  @Test
  fun profileScreen_pendingAndFailedRename_hideSavedBadge_showErrorAndTriggerRetry() {
    var retryCalls = 0
    composeRule.setContent {
      MessExpenseTheme {
        ProfileScreen(
          displayName = "Member A",
          email = "a@test.com",
          photoBase64 = "",
          isGoogleLinked = true,
          canUpdatePhoto = true,
          isBusy = false,
          currentVersionName = "1.4.29",
          appUpdateState = AppUpdateUiState.Idle,
          lastSyncedMillis = 1_700_000_000_000L,
          onNavigateBack = {},
          onPickPhoto = {},
          onRemovePhoto = {},
          onSaveName = {},
          onSignInOrSwitchGoogle = {},
          onCheckForUpdates = {},
          onDownloadAndInstallUpdate = {},
          onInstallReadyApk = { _, _ -> },
          onOpenReleasePage = {},
          onSignOut = {},
          syncStatus = SyncStatusUi(isOnline = true, failedCount = 1, latestError = "PERMISSION_DENIED: Denied by rules"),
          pendingRenameOp =
            RenameMemberOp(
              groupId = "g1",
              memberId = "m1",
              linkedUid = "u1",
              newName = "Member A Renamed",
              status = SyncOperationStatus.FAILED,
              lastError = "PERMISSION_DENIED: Denied by rules",
            ),
          onRetryPendingRename = { retryCalls++ },
        )
      }
    }

    composeRule.onAllNodesWithTag("profile_name_saved_badge").assertCountEquals(0)
    composeRule.onNodeWithTag("profile_name_pending_badge").performScrollTo().fetchSemanticsNode()
    composeRule.onNodeWithTag("profile_name_pending_banner").performScrollTo().fetchSemanticsNode()
    composeRule.onAllNodesWithText("PERMISSION_DENIED: Denied by rules").assertCountEquals(1)
    composeRule.onNodeWithTag("profile_retry_name_button").performScrollTo().performClick()
    assertEquals(1, retryCalls)
  }
}
