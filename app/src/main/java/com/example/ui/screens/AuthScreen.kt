package com.example.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.auth.AuthActionRepository
import com.example.auth.AuthViewModel
import com.example.auth.FirebaseAuthActionRepository
import com.example.auth.GoogleSignInOutcome
import com.example.auth.LoginCheckResult
import com.example.auth.LoginThrottlePolicy
import com.example.auth.LoginThrottlePreferences
import com.example.auth.attemptAutoSignIn
import com.example.auth.findActivity
import com.example.auth.signInOrSwitchWithGoogle
import com.example.security.MessInputValidator
import com.example.security.SecurityAuditLogger
import com.example.ui.theme.GlassDivider
import com.example.ui.theme.LiquidGlassBackdrop
import com.example.ui.theme.LiquidGlassCard
import com.example.ui.theme.LiquidGlassPill
import com.google.firebase.Firebase
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

@Composable
fun AuthScreen(
  onAuthSuccess: () -> Unit,
  loginThrottlePreferences: LoginThrottlePreferences? = null,
  signInWithEmailAction: (suspend (String, String) -> Unit)? = null,
  createAccountWithEmailAction: (suspend (String, String) -> Unit)? = null,
  authViewModel: AuthViewModel? = null,
  sendPasswordResetAction: (suspend (String) -> Unit)? = null,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val throttle = remember(context, loginThrottlePreferences) {
    loginThrottlePreferences ?: LoginThrottlePreferences(context.applicationContext)
  }
  val viewModelStoreOwner = LocalViewModelStoreOwner.current
  val useViewModelStore =
    authViewModel == null &&
      sendPasswordResetAction == null &&
      loginThrottlePreferences == null &&
      viewModelStoreOwner != null
  val resolvedAuthViewModel =
    when {
      authViewModel != null -> authViewModel
      useViewModelStore ->
        viewModel(
          viewModelStoreOwner = viewModelStoreOwner!!,
          factory = AuthViewModel.factory(throttle),
        )
      else ->
        remember(throttle, sendPasswordResetAction) {
          AuthViewModel(
            authRepository =
              if (sendPasswordResetAction != null) {
                object : AuthActionRepository {
                  override suspend fun sendPasswordResetEmail(email: String) {
                    sendPasswordResetAction(email)
                  }
                }
              } else {
                FirebaseAuthActionRepository()
              },
            throttlePreferences = throttle,
          )
        }
    }
  val resetUiState by resolvedAuthViewModel.resetUiState.collectAsStateWithLifecycle()
  DisposableEffect(resolvedAuthViewModel) {
    resolvedAuthViewModel.clearResetState()
    onDispose {
      resolvedAuthViewModel.clearResetState()
      resolvedAuthViewModel.stopCooldownTimer()
    }
  }
  var isLoading by remember { mutableStateOf(false) }
  var isGoogleLoading by remember { mutableStateOf(false) }
  var isCreatingAccount by remember { mutableStateOf(false) }
  var email by remember { mutableStateOf("") }
  var password by remember { mutableStateOf("") }
  var passwordVisible by remember { mutableStateOf(false) }
  var errorMessage by remember { mutableStateOf<String?>(null) }
  var statusMessage by remember { mutableStateOf<String?>(null) }
  var throttleCheck by remember { mutableStateOf<LoginCheckResult>(LoginCheckResult.Allowed) }
  var throttleRefreshTick by remember { mutableIntStateOf(0) }

  LaunchedEffect(Unit) {
    if (context.findActivity() != null) {
      runCatching {
        attemptAutoSignIn(
          context = context,
          onAuthSuccess = onAuthSuccess,
          onUnauthenticated = {},
        )
      }
    }
  }

  LaunchedEffect(email, resolvedAuthViewModel) {
    resolvedAuthViewModel.syncPersistedCooldown(email)
  }

  LaunchedEffect(email, isCreatingAccount, throttleRefreshTick) {
    val cleanEmailInput = email.trim()
    if (cleanEmailInput.isBlank()) {
      throttleCheck = LoginCheckResult.Allowed
    } else {
      suspend fun currentGate(): LoginCheckResult =
        if (isCreatingAccount) throttle.checkSignUp(cleanEmailInput)
        else throttle.checkSignIn(cleanEmailInput)
      var current = currentGate()
      throttleCheck = current
      while (current !is LoginCheckResult.Allowed) {
        val waitMs =
          when (val activeGate = current) {
            is LoginCheckResult.Throttled -> minOf(activeGate.remainingMillis, 1000L).coerceAtLeast(100L)
            is LoginCheckResult.Locked -> minOf(activeGate.remainingMillis, 1000L).coerceAtLeast(100L)
            LoginCheckResult.Allowed -> 1000L
          }
        delay(waitMs)
        current = currentGate()
        throttleCheck = current
      }
    }
  }

  val heroBitmap by
    produceState<ImageBitmap?>(initialValue = null, context) {
      value = withContext(Dispatchers.IO) {
        runCatching {
          val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
          BitmapFactory.decodeResource(context.resources, R.drawable.img_mess_hero, options)?.asImageBitmap()
        }.getOrNull()
      }
    }

  val busy = isLoading || isGoogleLoading || resetUiState.isSending

  LiquidGlassBackdrop(modifier = Modifier.fillMaxSize()) {
    Box(
      modifier =
        Modifier
          .fillMaxSize()
          .statusBarsPadding()
          .navigationBarsPadding(),
      contentAlignment = Alignment.Center,
    ) {
      Column(
        modifier =
          Modifier
            .fillMaxWidth()
            .widthIn(max = 520.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        // Hero Showcase Card
        LiquidGlassCard(
          modifier = Modifier.fillMaxWidth(),
          cornerRadius = 18.dp,
          contentPadding = PaddingValues(0.dp),
          emphasized = true,
        ) {
          Box(
            modifier =
              Modifier
                .fillMaxWidth()
                .height(144.dp)
                .background(
                  Brush.linearGradient(
                    listOf(
                      MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                      MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                    )
                  )
                ),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              Icons.Filled.Restaurant,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
              modifier = Modifier.size(48.dp),
            )
            val loadedBitmap = heroBitmap
            androidx.compose.animation.AnimatedVisibility(
              visible = loadedBitmap != null,
              enter = fadeIn(tween(220)),
              modifier = Modifier.fillMaxSize(),
            ) {
              if (loadedBitmap != null) {
                Image(
                  bitmap = loadedBitmap,
                  contentDescription = "Food Expenses shared kitchen ledger illustration",
                  modifier = Modifier.fillMaxSize(),
                  contentScale = ContentScale.Crop,
                )
              }
            }
          }
          Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            LiquidGlassPill(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
              Text(
                text = "Hostel & Roommate Ledger",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
              )
            }
            Text(
              text = stringResource(R.string.app_name),
              style = MaterialTheme.typography.headlineMedium,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
              text = stringResource(R.string.tagline_subtitle),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }

        // Primary Sign-In Card (Gmail primary + Email/Password fallback)
        LiquidGlassCard(
          modifier = Modifier.fillMaxWidth(),
          cornerRadius = 18.dp,
          contentPadding = PaddingValues(18.dp),
          emphasized = true,
        ) {
          Text(
            text = "Sign in to continue",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
          )
          Text(
            text = "Use your Gmail account for instant sync, or sign in with email & password.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
          )

          Spacer(modifier = Modifier.height(14.dp))

          // Primary Google / Gmail Sign-In
          Button(
            onClick = {
              isGoogleLoading = true
              errorMessage = null
              statusMessage = null
              resolvedAuthViewModel.clearResetState()
              scope.launch {
                try {
                  val activityContext = context.findActivity() ?: context
                  when (val outcome = signInOrSwitchWithGoogle(activityContext)) {
                    is GoogleSignInOutcome.SignedIn -> onAuthSuccess()
                    GoogleSignInOutcome.Cancelled -> Unit
                    is GoogleSignInOutcome.Failed -> errorMessage = outcome.message
                  }
                } finally {
                  isGoogleLoading = false
                }
              }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().height(54.dp).testTag("google_sign_in_button"),
            shape = RoundedCornerShape(18.dp),
            colors =
              ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
              ),
          ) {
            if (isGoogleLoading) {
              CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.4.dp,
                color = MaterialTheme.colorScheme.onPrimary,
              )
              Spacer(modifier = Modifier.width(10.dp))
              Text("Connecting Gmail…", style = MaterialTheme.typography.titleSmall)
            } else {
              Box(
                modifier =
                  Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(Color.White)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                contentAlignment = Alignment.Center,
              ) {
                Text(
                  text = "G",
                  color = MaterialTheme.colorScheme.primary,
                  style = MaterialTheme.typography.labelLarge,
                  fontWeight = FontWeight.ExtraBold,
                )
              }
              Spacer(modifier = Modifier.width(10.dp))
              Text(
                text = "Continue with Gmail",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
              )
            }
          }

          Spacer(modifier = Modifier.height(16.dp))

          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            GlassDivider(modifier = Modifier.weight(1f))
            Text(
              text = if (isCreatingAccount) "or create with email" else "or use email",
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            GlassDivider(modifier = Modifier.weight(1f))
          }

          Spacer(modifier = Modifier.height(14.dp))

          OutlinedTextField(
            value = email,
            onValueChange = { raw ->
              val normalized = MessInputValidator.normalizeEmailInput(raw)
              if (normalized != email) {
                email = normalized
                errorMessage = null
                statusMessage = null
                resolvedAuthViewModel.onEmailChanged()
              }
            },
            modifier = Modifier.fillMaxWidth().testTag("email_field"),
            label = { Text("Email") },
            singleLine = true,
            enabled = !busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
          )

          Spacer(modifier = Modifier.height(10.dp))

          OutlinedTextField(
            value = password,
            onValueChange = {
              if (it.length <= 128) password = it
              errorMessage = null
            },
            modifier = Modifier.fillMaxWidth().testTag("password_field"),
            label = { Text("Password") },
            singleLine = true,
            enabled = !busy,
            visualTransformation =
              if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
              IconButton(
                onClick = { passwordVisible = !passwordVisible },
                modifier = Modifier.testTag("password_visibility_toggle"),
              ) {
                Icon(
                  imageVector =
                    if (passwordVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                  contentDescription = if (passwordVisible) "Hide password" else "Show password",
                )
              }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
          )

          Spacer(modifier = Modifier.height(12.dp))

          when (val gate = throttleCheck) {
            is LoginCheckResult.Locked -> {
              Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag("auth_throttle_banner"),
              ) {
                Text(
                  text =
                    "Too many failed attempts (${LoginThrottlePolicy.MAX_FAILED_ATTEMPTS}). Try again in ${LoginThrottlePolicy.formatRemainingDuration(gate.remainingMillis)}.",
                  color = MaterialTheme.colorScheme.onErrorContainer,
                  style = MaterialTheme.typography.bodyMedium,
                  modifier = Modifier.padding(14.dp),
                )
              }
              Spacer(modifier = Modifier.height(10.dp))
            }
            is LoginCheckResult.Throttled -> {
              Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag("auth_throttle_banner"),
              ) {
                Text(
                  text =
                    "Too many attempts. Please wait ${LoginThrottlePolicy.formatRemainingDuration(gate.remainingMillis)} before trying again.",
                  color = MaterialTheme.colorScheme.onSecondaryContainer,
                  style = MaterialTheme.typography.bodyMedium,
                  modifier = Modifier.padding(14.dp),
                )
              }
              Spacer(modifier = Modifier.height(10.dp))
            }
            LoginCheckResult.Allowed -> Unit
          }

          val displayedError = resetUiState.errorMessage ?: errorMessage
          val displayedStatus =
            if (resetUiState.isResetSent) resetUiState.statusMessage ?: statusMessage
            else statusMessage

          displayedError?.let {
            Surface(
              color = MaterialTheme.colorScheme.errorContainer,
              shape = RoundedCornerShape(14.dp),
              modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag("auth_error_banner"),
            ) {
              Text(
                text = it,
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(14.dp),
              )
            }
            Spacer(modifier = Modifier.height(10.dp))
          }

          displayedStatus?.let {
            Surface(
              color = MaterialTheme.colorScheme.primaryContainer,
              shape = RoundedCornerShape(14.dp),
              modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag("auth_status_banner"),
            ) {
              Text(
                text = it,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(14.dp),
              )
            }
            Spacer(modifier = Modifier.height(10.dp))
          }

          OutlinedButton(
            onClick = {
              val cleanEmail = MessInputValidator.normalizeEmailInput(email)
              when {
                cleanEmail.isBlank() -> errorMessage = "Enter your email address."
                !android.util.Patterns.EMAIL_ADDRESS.matcher(cleanEmail).matches() ->
                  errorMessage = "Enter a valid email address."
                password.isBlank() -> errorMessage = "Enter your password."
                isCreatingAccount && password.length < 6 ->
                  errorMessage = "Use a password with at least 6 characters."
                else -> {
                  isLoading = true
                  errorMessage = null
                  statusMessage = null
                  resolvedAuthViewModel.clearResetState()
                  scope.launch {
                    try {
                      if (isCreatingAccount) {
                        val gate = throttle.checkSignUp(cleanEmail)
                        throttleCheck = gate
                        if (gate !is LoginCheckResult.Allowed) {
                          errorMessage = null
                          return@launch
                        }
                        if (createAccountWithEmailAction != null) {
                          createAccountWithEmailAction(cleanEmail, password)
                        } else {
                          Firebase.auth.createUserWithEmailAndPassword(cleanEmail, password).await()
                        }
                        throttle.clearSignUpFailures(cleanEmail)
                        throttle.clearSignInFailures(cleanEmail)
                        throttleRefreshTick++
                        onAuthSuccess()
                      } else {
                        val gate = throttle.checkSignIn(cleanEmail)
                        throttleCheck = gate
                        if (gate !is LoginCheckResult.Allowed) {
                          errorMessage = null
                          return@launch
                        }
                        if (signInWithEmailAction != null) {
                          signInWithEmailAction(cleanEmail, password)
                        } else {
                          Firebase.auth.signInWithEmailAndPassword(cleanEmail, password).await()
                        }
                        throttle.clearSignInFailures(cleanEmail)
                        throttleRefreshTick++
                        onAuthSuccess()
                      }
                    } catch (e: CancellationException) {
                      throw e
                    } catch (e: Exception) {
                      if (e is FirebaseNetworkException) {
                        errorMessage =
                          "Network error. Check your internet connection and try again."
                      } else if (
                        e is FirebaseTooManyRequestsException ||
                          (e is FirebaseAuthException && e.errorCode == "ERROR_TOO_MANY_REQUESTS")
                      ) {
                        if (isCreatingAccount) {
                          val locked = throttle.recordSignUpFailure(cleanEmail, forceLock = true)
                          SecurityAuditLogger.logAuthFailure(cleanEmail, locked = true, attemptCount = locked.failedCount)
                        } else {
                          val locked = throttle.recordSignInFailure(cleanEmail, forceLock = true)
                          SecurityAuditLogger.logAuthFailure(cleanEmail, locked = true, attemptCount = locked.failedCount)
                        }
                        throttleRefreshTick++
                        errorMessage = null
                      } else if (isCreatingAccount) {
                        val updated = throttle.recordSignUpFailure(cleanEmail)
                        SecurityAuditLogger.logAuthFailure(
                          cleanEmail,
                          locked = updated.lockedUntilMillis > 0L,
                          attemptCount = updated.failedCount,
                        )
                        throttleRefreshTick++
                        errorMessage =
                          when (e) {
                            is FirebaseAuthWeakPasswordException ->
                              "Use a stronger password with at least 6 characters."
                            else ->
                              "Could not create account. Please verify your details or try signing in."
                          }
                      } else if (
                        e is FirebaseAuthInvalidCredentialsException ||
                          e is FirebaseAuthInvalidUserException ||
                          e is FirebaseAuthException
                      ) {
                        val updated = throttle.recordSignInFailure(cleanEmail)
                        SecurityAuditLogger.logAuthFailure(
                          cleanEmail,
                          locked = updated.lockedUntilMillis > 0L,
                          attemptCount = updated.failedCount,
                        )
                        throttleRefreshTick++
                        errorMessage =
                          if (updated.lockedUntilMillis > 0L) {
                            null
                          } else {
                            "Email or password is incorrect"
                          }
                      } else {
                        val updated = throttle.recordSignInFailure(cleanEmail)
                        SecurityAuditLogger.logAuthFailure(
                          cleanEmail,
                          locked = updated.lockedUntilMillis > 0L,
                          attemptCount = updated.failedCount,
                        )
                        throttleRefreshTick++
                        errorMessage =
                          if (updated.lockedUntilMillis > 0L) null else "Email or password is incorrect"
                      }
                    } finally {
                      isLoading = false
                    }
                  }
                }
              }
            },
            enabled = !busy && throttleCheck is LoginCheckResult.Allowed,
            modifier = Modifier.fillMaxWidth().height(50.dp).testTag("email_auth_button"),
            shape = RoundedCornerShape(16.dp),
          ) {
            if (isLoading) {
              CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.2.dp)
            } else {
              Text(
                text = if (isCreatingAccount) "Create account with Email" else "Sign in with Email",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
              )
            }
          }

          Spacer(modifier = Modifier.height(4.dp))

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            if (!isCreatingAccount) {
              val cooldownRemaining = resetUiState.cooldownRemainingSeconds
              val isLocked = throttleCheck is LoginCheckResult.Locked
              val resetLabel =
                when {
                  resetUiState.isSending -> "Sending..."
                  cooldownRemaining > 0 -> "Resend in ${cooldownRemaining}s"
                  else -> "Forgot password?"
                }
              TextButton(
                onClick = {
                  errorMessage = null
                  statusMessage = null
                  resolvedAuthViewModel.requestPasswordReset(email)
                },
                enabled = !busy && cooldownRemaining == 0 && !isLocked,
                modifier = Modifier.testTag("forgot_password_button"),
              ) {
                Text(resetLabel)
              }
            } else {
              Spacer(modifier = Modifier.width(1.dp))
            }

            TextButton(
              onClick = {
                isCreatingAccount = !isCreatingAccount
                passwordVisible = false
                errorMessage = null
                statusMessage = null
                resolvedAuthViewModel.clearResetState()
              },
              enabled = !busy,
              modifier = Modifier.testTag("auth_mode_toggle"),
            ) {
              Text(if (isCreatingAccount) "Use existing account" else "Create account")
            }
          }
        }

        // Highlights Card
        LiquidGlassCard(
          modifier = Modifier.fillMaxWidth(),
          cornerRadius = 18.dp,
          contentPadding = PaddingValues(16.dp),
        ) {
          Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FeatureRow(
              Icons.Filled.Restaurant,
              "Daily Meal Matrix & Live Rate",
              "Track lunch, dinner & guests with automatic per-meal rate math.",
            )
            FeatureRow(
              Icons.Filled.CloudSync,
              "Real-Time Roommate Sync",
              "Invite hostel mates with a 6-character code so everyone sees live balances.",
            )
            FeatureRow(
              Icons.Filled.TableChart,
              "Excel (.xlsx) Backup & Restore",
              "Export multi-sheet monthly or weekly reports directly to your device.",
            )
          }
        }
      }
    }
  }
}

@Composable
private fun FeatureRow(
  icon: ImageVector,
  title: String,
  subtitle: String,
) {
  Row(
    verticalAlignment = Alignment.Top,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Box(
      modifier =
        Modifier
          .size(38.dp)
          .clip(CircleShape)
          .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f))
          .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), CircleShape),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = icon,
        contentDescription = title,
        tint = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.size(20.dp),
      )
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
      )
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}
