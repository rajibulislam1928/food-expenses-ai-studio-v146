package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Mail
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoSizeSelectLarge
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.sync.RenameMemberOp
import com.example.data.sync.SyncOperationStatus
import com.example.ui.SyncStatusUi
import com.example.ui.theme.LiquidGlassCard
import com.example.ui.theme.LiquidGlassPill
import com.example.ui.theme.NegativeCrimson
import com.example.ui.theme.NegativeCrimsonDark
import com.example.ui.theme.PositiveEmerald
import com.example.ui.theme.PositiveEmeraldDark
import com.example.ui.theme.glassIconButtonColors
import com.example.ui.theme.isLiquidGlassDarkTheme
import com.example.update.AppUpdateReleaseInfo
import com.example.update.AppUpdateUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ProfileScreen(
  displayName: String,
  email: String,
  photoBase64: String,
  isGoogleLinked: Boolean,
  canUpdatePhoto: Boolean,
  isBusy: Boolean,
  currentVersionName: String,
  appUpdateState: AppUpdateUiState,
  lastSyncedMillis: Long,
  onNavigateBack: () -> Unit,
  onPickPhoto: () -> Unit,
  onRemovePhoto: () -> Unit,
  onSaveName: (String) -> Unit,
  onSignInOrSwitchGoogle: () -> Unit,
  onCheckForUpdates: () -> Unit,
  onDownloadAndInstallUpdate: (AppUpdateReleaseInfo) -> Unit,
  onInstallReadyApk: (AppUpdateReleaseInfo, String) -> Unit,
  onOpenReleasePage: (String) -> Unit,
  onSignOut: () -> Unit,
  syncStatus: SyncStatusUi = SyncStatusUi(),
  pendingRenameOp: RenameMemberOp? = null,
  onRetryPendingRename: () -> Unit = {},
) {
  BackHandler(onBack = onNavigateBack)

  val isDark = isLiquidGlassDarkTheme()
  val positiveColor = if (isDark) PositiveEmeraldDark else PositiveEmerald
  val negativeColor = if (isDark) NegativeCrimsonDark else NegativeCrimson
  val bitmap = remember(photoBase64) { decodeAvatarImageBitmap(photoBase64) }
  var showPhotoViewer by remember { mutableStateOf(false) }

  var nameDraft by rememberSaveable(displayName) { mutableStateOf(displayName) }
  val trimmedDraft = nameDraft.trim().replace(Regex("\\s+"), " ")
  val trimmedSaved = displayName.trim().replace(Regex("\\s+"), " ")
  val hasUnsavedNameChanges = trimmedDraft != trimmedSaved && trimmedDraft.isNotEmpty()
  val formattedSync =
    remember(lastSyncedMillis) {
      SimpleDateFormat("h:mm a", Locale.US).format(Date(lastSyncedMillis))
    }

  if (showPhotoViewer && bitmap != null) {
    EnlargedPhotoDialog(
      label = trimmedSaved.ifBlank { "Member" },
      bitmap = bitmap,
      onDismiss = { showPhotoViewer = false },
    )
  }

  Column(
    modifier =
      Modifier
        .fillMaxSize()
        .statusBarsPadding()
        .navigationBarsPadding(),
  ) {
    // Liquid Glass Header Bar
    Row(
      modifier =
        Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 12.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      FilledTonalIconButton(
        onClick = onNavigateBack,
        colors = glassIconButtonColors(),
        modifier = Modifier.testTag("profile_back_button"),
      ) {
        Icon(
          imageVector = Icons.AutoMirrored.Filled.ArrowBack,
          contentDescription = "Back",
        )
      }
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = "Profile & Account",
          style = MaterialTheme.typography.titleLarge,
          fontWeight = FontWeight.Bold,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = "Synced $formattedSync • v$currentVersionName",
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
      val (pillTint, pillIcon) =
        when {
          syncStatus.failedCount > 0 -> negativeColor to Icons.Filled.ErrorOutline
          !syncStatus.isOnline -> MaterialTheme.colorScheme.tertiary to Icons.Filled.CloudOff
          syncStatus.isSyncing || syncStatus.pendingCount > 0 ->
            MaterialTheme.colorScheme.primary to Icons.Filled.CloudSync
          else -> positiveColor to Icons.Filled.CloudDone
        }
      LiquidGlassPill(
        tint = pillTint,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        modifier = Modifier.testTag("profile_sync_status_pill"),
      ) {
        Icon(
          imageVector = pillIcon,
          contentDescription = null,
          tint = pillTint,
          modifier = Modifier.size(14.dp),
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
          text = syncStatus.pillLabel,
          style = MaterialTheme.typography.labelSmall,
          fontWeight = FontWeight.SemiBold,
          color = pillTint,
        )
      }
    }

    Box(
      modifier =
        Modifier
          .weight(1f)
          .fillMaxWidth()
          .verticalScroll(rememberScrollState())
          .padding(horizontal = 16.dp, vertical = 6.dp),
      contentAlignment = Alignment.TopCenter,
    ) {
      Column(
        modifier = Modifier.widthIn(max = 600.dp).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        // 1. Profile Photo Card (View + Change + Remove)
        LiquidGlassCard(
          modifier = Modifier.fillMaxWidth(),
          cornerRadius = 18.dp,
          emphasized = true,
        ) {
          Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            MemberAvatar(
              name = trimmedSaved.ifBlank { email.substringBefore("@").ifBlank { "Member" } },
              photoBase64 = photoBase64,
              size = 96.dp,
              openPhotoOnTap = true,
              modifier = Modifier.testTag("profile_page_avatar"),
            )

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
              Text(
                text = trimmedSaved.ifBlank { "Mess Member" },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
              if (email.isNotBlank()) {
                Text(
                  text = email,
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            }

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            ) {
              if (bitmap != null) {
                OutlinedButton(
                  onClick = { showPhotoViewer = true },
                  modifier = Modifier.testTag("profile_view_photo_button"),
                ) {
                  Icon(
                    imageVector = Icons.Filled.PhotoSizeSelectLarge,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                  )
                  Spacer(modifier = Modifier.width(6.dp))
                  Text("View Photo")
                }
              }
              Button(
                onClick = onPickPhoto,
                enabled = canUpdatePhoto && !isBusy,
                modifier = Modifier.testTag("profile_change_photo_button"),
              ) {
                Icon(
                  imageVector = Icons.Filled.PhotoCamera,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (bitmap != null) "Change Photo" else "Add Photo")
              }
            }

            if (bitmap != null && canUpdatePhoto) {
              TextButton(
                onClick = onRemovePhoto,
                enabled = !isBusy,
                modifier = Modifier.testTag("profile_remove_photo_button"),
              ) {
                Icon(
                  imageVector = Icons.Filled.DeleteOutline,
                  contentDescription = null,
                  tint = negativeColor,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Remove Photo", color = negativeColor)
              }
            }

            if (!canUpdatePhoto) {
              Text(
                text = "Join or create a mess group to save a group profile photo.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
        }

        // 2. Member Name Card (Change Name + Saved state)
        LiquidGlassCard(
          modifier = Modifier.fillMaxWidth(),
          cornerRadius = 18.dp,
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Filled.Edit,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
              )
              Text(
                text = "Member Name",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
              )
            }
            when {
              pendingRenameOp != null -> {
                val isFailedRename = pendingRenameOp.status == SyncOperationStatus.FAILED
                val badgeTint = if (isFailedRename) negativeColor else MaterialTheme.colorScheme.tertiary
                val badgeLabel = if (isFailedRename) "Sync failed" else "Pending sync"
                LiquidGlassPill(
                  tint = badgeTint,
                  contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                  modifier = Modifier.testTag("profile_name_pending_badge"),
                ) {
                  Icon(
                    imageVector =
                      if (isFailedRename) Icons.Filled.ErrorOutline else Icons.Filled.CloudSync,
                    contentDescription = null,
                    tint = badgeTint,
                    modifier = Modifier.size(14.dp),
                  )
                  Spacer(modifier = Modifier.width(4.dp))
                  Text(
                    text = badgeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = badgeTint,
                  )
                }
              }
              !hasUnsavedNameChanges && trimmedSaved.isNotEmpty() -> {
                LiquidGlassPill(
                  tint = positiveColor,
                  contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                  modifier = Modifier.testTag("profile_name_saved_badge"),
                ) {
                  Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = positiveColor,
                    modifier = Modifier.size(14.dp),
                  )
                  Spacer(modifier = Modifier.width(4.dp))
                  Text(
                    text = "Saved",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = positiveColor,
                  )
                }
              }
            }
          }

          if (pendingRenameOp != null) {
            Spacer(modifier = Modifier.height(8.dp))
            val isFailedRename = pendingRenameOp.status == SyncOperationStatus.FAILED
            Surface(
              color =
                if (isFailedRename) negativeColor.copy(alpha = 0.14f)
                else MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f),
              shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
              modifier = Modifier.fillMaxWidth().testTag("profile_name_pending_banner"),
            ) {
              Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
              ) {
                Text(
                  text = "Pending rename: \"${pendingRenameOp.newName}\" (waiting for Firestore confirmation)",
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.SemiBold,
                  color = if (isFailedRename) negativeColor else MaterialTheme.colorScheme.onSurface,
                )
                pendingRenameOp.lastError?.takeIf { it.isNotBlank() }?.let { errText ->
                  Text(
                    text = errText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isFailedRename) negativeColor else MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.End,
                ) {
                  TextButton(
                    onClick = onRetryPendingRename,
                    enabled = !isBusy,
                    modifier = Modifier.testTag("profile_retry_name_button"),
                  ) {
                    Text("Retry Sync")
                  }
                }
              }
            }
          }

          Spacer(modifier = Modifier.height(10.dp))

          OutlinedTextField(
            value = nameDraft,
            onValueChange = { if (it.length <= 60) nameDraft = it },
            label = { Text("Name of the member") },
            singleLine = true,
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth().testTag("profile_name_field"),
            supportingText = {
              Text("Visible on meals, bazaar expenses, and ledger settlements.")
            },
          )

          Spacer(modifier = Modifier.height(10.dp))

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
          ) {
            Button(
              onClick = { onSaveName(trimmedDraft) },
              enabled = !isBusy && trimmedDraft.isNotEmpty() && trimmedDraft != trimmedSaved,
              modifier = Modifier.testTag("profile_save_name_button"),
            ) {
              Text(if (hasUnsavedNameChanges) "Save Name" else "Saved")
            }
          }
        }

        // 3. Gmail Account / Sign In with Gmail Card
        LiquidGlassCard(
          modifier = Modifier.fillMaxWidth(),
          cornerRadius = 18.dp,
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(
                imageVector = Icons.Filled.Mail,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
              )
              Text(
                text = "Gmail Account",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
              )
            }
            LiquidGlassPill(
              tint = if (isGoogleLinked) positiveColor else MaterialTheme.colorScheme.secondary,
              contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
              Icon(
                imageVector = if (isGoogleLinked) Icons.Filled.VerifiedUser else Icons.Filled.AccountCircle,
                contentDescription = null,
                tint = if (isGoogleLinked) positiveColor else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
              )
              Spacer(modifier = Modifier.width(4.dp))
              Text(
                text = if (isGoogleLinked) "Gmail Linked" else "Email Login",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
              )
            }
          }

          Spacer(modifier = Modifier.height(8.dp))

          Text(
            text = email.ifBlank { "No Gmail address attached to this session" },
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
          )
          Text(
            text =
              if (isGoogleLinked) {
                "Sign in with a different Gmail account anytime, or manage this session."
              } else {
                "Connect your Gmail account for one-tap Google Sign-In across devices."
              },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
          )

          Spacer(modifier = Modifier.height(12.dp))

          FilledTonalButton(
            onClick = onSignInOrSwitchGoogle,
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth().testTag("profile_google_signin_button"),
          ) {
            Icon(
              imageVector = Icons.Filled.AccountCircle,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(if (isGoogleLinked) "Switch Gmail Account" else "Sign in with Gmail")
          }
        }

        // 4. App Update Flow Card
        LiquidGlassCard(
          modifier = Modifier.fillMaxWidth(),
          cornerRadius = 18.dp,
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Icon(
              imageVector = Icons.Filled.SystemUpdate,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = "App Updates",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
              )
              Text(
                text = "Installed: v$currentVersionName",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }

          Spacer(modifier = Modifier.height(10.dp))

          when (appUpdateState) {
            AppUpdateUiState.Idle -> {
              Text(
                text = "Check GitHub Releases for the latest signed APK update.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Spacer(modifier = Modifier.height(10.dp))
              OutlinedButton(
                onClick = onCheckForUpdates,
                enabled = !isBusy,
                modifier = Modifier.fillMaxWidth().testTag("profile_check_update_button"),
              ) {
                Text("Check for Updates")
              }
            }

            AppUpdateUiState.Checking -> {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Text("Checking GitHub Releases…", style = MaterialTheme.typography.bodyMedium)
              }
            }

            is AppUpdateUiState.UpToDate -> {
              Text(
                text = "You're running the latest release (v${appUpdateState.currentVersion}).",
                style = MaterialTheme.typography.bodyMedium,
                color = positiveColor,
                fontWeight = FontWeight.Medium,
              )
              Spacer(modifier = Modifier.height(10.dp))
              OutlinedButton(
                onClick = onCheckForUpdates,
                enabled = !isBusy,
                modifier = Modifier.fillMaxWidth().testTag("profile_check_update_button"),
              ) {
                Text("Check Again")
              }
            }

            is AppUpdateUiState.UpdateAvailable -> {
              val release = appUpdateState.release
              Text(
                text = "New update available: ${release.tagName}",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
              )
              if (release.releaseNotes.isNotBlank()) {
                Text(
                  text = release.releaseNotes,
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 4,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.padding(top = 4.dp),
                )
              }
              Spacer(modifier = Modifier.height(10.dp))
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
              ) {
                Button(
                  onClick = { onDownloadAndInstallUpdate(release) },
                  modifier = Modifier.weight(1f).testTag("profile_download_update_button"),
                ) {
                  Icon(
                    imageVector = Icons.Filled.Download,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                  )
                  Spacer(modifier = Modifier.width(6.dp))
                  Text(if (release.apkDownloadUrl != null) "Update APK" else "Get Release")
                }
                OutlinedButton(
                  onClick = { onOpenReleasePage(release.htmlUrl) },
                ) {
                  Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = "Open release notes",
                    modifier = Modifier.size(18.dp),
                  )
                }
              }
            }

            is AppUpdateUiState.Downloading -> {
              val release = appUpdateState.release
              val pct = appUpdateState.progress?.let { "${(it * 100).toInt()}%" } ?: ""
              Text(
                text = "Downloading ${release.tagName} $pct",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
              )
              Spacer(modifier = Modifier.height(8.dp))
              if (appUpdateState.progress != null) {
                LinearProgressIndicator(
                  progress = { appUpdateState.progress },
                  modifier = Modifier.fillMaxWidth(),
                )
              } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
              }
            }

            is AppUpdateUiState.ReadyToInstall -> {
              val release = appUpdateState.release
              Text(
                text = "Downloaded ${release.tagName} APK. Tap below to install.",
                style = MaterialTheme.typography.bodyMedium,
                color = positiveColor,
                fontWeight = FontWeight.Medium,
              )
              Spacer(modifier = Modifier.height(10.dp))
              Button(
                onClick = { onInstallReadyApk(release, appUpdateState.apkPath) },
                modifier = Modifier.fillMaxWidth().testTag("profile_install_update_button"),
              ) {
                Icon(
                  imageVector = Icons.Filled.SystemUpdate,
                  contentDescription = null,
                  modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Install ${release.tagName}")
              }
            }

            is AppUpdateUiState.Error -> {
              Text(
                text = appUpdateState.message,
                style = MaterialTheme.typography.bodySmall,
                color = negativeColor,
              )
              Spacer(modifier = Modifier.height(10.dp))
              OutlinedButton(
                onClick = onCheckForUpdates,
                enabled = !isBusy,
                modifier = Modifier.fillMaxWidth().testTag("profile_check_update_button"),
              ) {
                Text("Retry Update Check")
              }
            }
          }
        }

        // 5. Sign Out Card
        LiquidGlassCard(
          modifier = Modifier.fillMaxWidth(),
          cornerRadius = 18.dp,
          tint = negativeColor,
        ) {
          Button(
            onClick = onSignOut,
            colors =
              ButtonDefaults.buttonColors(
                containerColor = negativeColor.copy(alpha = 0.14f),
                contentColor = negativeColor,
              ),
            modifier = Modifier.fillMaxWidth().testTag("profile_sign_out_button"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.Logout,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = "Sign Out",
              fontWeight = FontWeight.SemiBold,
            )
          }
        }

        Spacer(modifier = Modifier.height(16.dp))
      }
    }
  }
}
