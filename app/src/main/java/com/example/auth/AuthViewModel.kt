package com.example.auth

import android.util.Patterns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.security.MessInputValidator
import com.example.security.SecurityAuditLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PasswordResetUiState(
  val isSending: Boolean = false,
  val isResetSent: Boolean = false,
  val errorCode: String? = null,
  val errorMessage: String? = null,
  val statusMessage: String? = null,
  val cooldownRemainingSeconds: Int = 0,
  val lastDebugResultCode: String? = null,
)

private val FALLBACK_EMAIL_REGEX =
  Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

internal fun defaultResetEmailValidator(email: String): Boolean {
  val androidPattern = Patterns.EMAIL_ADDRESS
  return androidPattern?.matcher(email)?.matches() ?: FALLBACK_EMAIL_REGEX.matches(email)
}

class AuthViewModel(
  private val authRepository: AuthActionRepository = FirebaseAuthActionRepository(),
  private val throttlePreferences: LoginThrottlePreferences? = null,
  private val emailValidator: (String) -> Boolean = ::defaultResetEmailValidator,
) : ViewModel() {

  private val _resetUiState = MutableStateFlow(PasswordResetUiState())
  val resetUiState: StateFlow<PasswordResetUiState> = _resetUiState.asStateFlow()

  private var resetJob: Job? = null
  private var activeResetEmail: String? = null
  private var attemptCounter: Long = 0L

  private var cooldownJob: Job? = null
  private var activeCooldownEmail: String? = null

  fun clearResetState() {
    attemptCounter++
    resetJob?.cancel()
    resetJob = null
    activeResetEmail = null
    _resetUiState.update {
      it.copy(
        isSending = false,
        isResetSent = false,
        errorCode = null,
        errorMessage = null,
        statusMessage = null,
        lastDebugResultCode = null,
      )
    }
  }

  fun onEmailChanged() {
    clearResetState()
  }

  suspend fun syncPersistedCooldown(rawEmail: String) {
    val cleanEmail = MessInputValidator.normalizeEmailInput(rawEmail)
    if (cleanEmail.isBlank()) {
      stopCooldownTimer()
      _resetUiState.update { it.copy(cooldownRemainingSeconds = 0) }
      return
    }
    val prefs = throttlePreferences
    if (prefs == null) {
      if (activeCooldownEmail != cleanEmail) {
        stopCooldownTimer()
        _resetUiState.update { it.copy(cooldownRemainingSeconds = 0) }
      }
      return
    }
    when (val gate = prefs.checkPasswordReset(cleanEmail)) {
      is LoginCheckResult.Throttled ->
        startCooldownTicker(millisToCeilSeconds(gate.remainingMillis), cleanEmail)
      is LoginCheckResult.Locked,
      LoginCheckResult.Allowed -> {
        if (activeCooldownEmail != cleanEmail) {
          stopCooldownTimer()
          _resetUiState.update { it.copy(cooldownRemainingSeconds = 0) }
        }
      }
    }
  }

  fun requestPasswordReset(rawEmail: String) {
    val cleanEmail = MessInputValidator.normalizeEmailInput(rawEmail)
    // Ignore duplicate taps while a reset request for the same email is already in progress.
    if (resetJob?.isActive == true && activeResetEmail == cleanEmail) {
      return
    }

    // Cancel any previous reset Job and bump generation token so a late old result cannot overwrite state.
    resetJob?.cancel()
    resetJob = null
    activeResetEmail = null
    val attemptToken = ++attemptCounter

    if (cleanEmail.isBlank() || !emailValidator(cleanEmail)) {
      SecurityAuditLogger.logPasswordReset(PasswordResetErrorCodes.INVALID_EMAIL, cleanEmail)
      _resetUiState.update {
        it.copy(
          isSending = false,
          isResetSent = false,
          errorCode = PasswordResetErrorCodes.INVALID_EMAIL,
          errorMessage = INVALID_EMAIL_MESSAGE,
          statusMessage = null,
          lastDebugResultCode = PasswordResetErrorCodes.INVALID_EMAIL,
        )
      }
      return
    }

    val activeCooldown =
      if (activeCooldownEmail == cleanEmail) _resetUiState.value.cooldownRemainingSeconds else 0
    if (activeCooldown > 0) {
      _resetUiState.update {
        it.copy(
          isSending = false,
          isResetSent = false,
          errorCode = PasswordResetErrorCodes.TOO_MANY_REQUESTS,
          errorMessage = "Please wait ${activeCooldown}s before requesting another reset email.",
          statusMessage = null,
          lastDebugResultCode = PasswordResetErrorCodes.TOO_MANY_REQUESTS,
        )
      }
      return
    }

    activeResetEmail = cleanEmail
    _resetUiState.update {
      it.copy(
        isSending = true,
        isResetSent = false,
        errorCode = null,
        errorMessage = null,
        statusMessage = null,
        lastDebugResultCode = null,
      )
    }

    resetJob =
      viewModelScope.launch {
        try {
          when (val gate = throttlePreferences?.checkPasswordReset(cleanEmail) ?: LoginCheckResult.Allowed) {
            is LoginCheckResult.Locked -> {
              if (attemptToken != attemptCounter) return@launch
              val remainingSec = millisToCeilSeconds(gate.remainingMillis)
              _resetUiState.update {
                it.copy(
                  isSending = false,
                  isResetSent = false,
                  errorCode = PasswordResetErrorCodes.TOO_MANY_REQUESTS,
                  errorMessage =
                    "Account temporarily locked. Try again in ${LoginThrottlePolicy.formatRemainingDuration(gate.remainingMillis)}.",
                  statusMessage = null,
                  lastDebugResultCode = PasswordResetErrorCodes.TOO_MANY_REQUESTS,
                )
              }
              if (remainingSec > 0) startCooldownTicker(remainingSec, cleanEmail)
              return@launch
            }
            is LoginCheckResult.Throttled -> {
              if (attemptToken != attemptCounter) return@launch
              val remainingSec = millisToCeilSeconds(gate.remainingMillis)
              _resetUiState.update {
                it.copy(
                  isSending = false,
                  isResetSent = false,
                  errorCode = PasswordResetErrorCodes.TOO_MANY_REQUESTS,
                  errorMessage =
                    "Please wait ${LoginThrottlePolicy.formatRemainingDuration(gate.remainingMillis)} before requesting another reset email.",
                  statusMessage = null,
                  lastDebugResultCode = PasswordResetErrorCodes.TOO_MANY_REQUESTS,
                )
              }
              if (remainingSec > 0) startCooldownTicker(remainingSec, cleanEmail)
              return@launch
            }
            LoginCheckResult.Allowed -> Unit
          }

          // Await Firebase confirmation before showing any success message or recording cooldown.
          authRepository.sendPasswordResetEmail(cleanEmail)
          if (attemptToken != attemptCounter) return@launch

          SecurityAuditLogger.logPasswordReset(PasswordResetErrorCodes.SENT, cleanEmail)
          recordResetCooldown(cleanEmail)
          startCooldownTicker(RESEND_COOLDOWN_SECONDS, cleanEmail)
          _resetUiState.update {
            it.copy(
              isSending = false,
              isResetSent = true,
              errorCode = null,
              errorMessage = null,
              statusMessage = GENERIC_RESET_SENT_MESSAGE,
              lastDebugResultCode = PasswordResetErrorCodes.SENT,
            )
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          if (attemptToken != attemptCounter) return@launch
          val code = classifyPasswordResetErrorCode(e)
          SecurityAuditLogger.logPasswordReset(code, cleanEmail)
          if (code == PasswordResetErrorCodes.USER_NOT_FOUND) {
            // Keep UI generic so accounts cannot be enumerated, while debug logs show `user-not-found`.
            recordResetCooldown(cleanEmail)
            startCooldownTicker(RESEND_COOLDOWN_SECONDS, cleanEmail)
            _resetUiState.update {
              it.copy(
                isSending = false,
                isResetSent = true,
                errorCode = null,
                errorMessage = null,
                statusMessage = GENERIC_RESET_SENT_MESSAGE,
                lastDebugResultCode = code,
              )
            }
          } else {
            if (code == PasswordResetErrorCodes.TOO_MANY_REQUESTS) {
              recordResetCooldown(cleanEmail)
              startCooldownTicker(RESEND_COOLDOWN_SECONDS, cleanEmail)
            }
            _resetUiState.update {
              it.copy(
                isSending = false,
                isResetSent = false,
                errorCode = code,
                errorMessage = mapUserErrorMessage(code),
                statusMessage = null,
                lastDebugResultCode = code,
              )
            }
          }
        } finally {
          if (attemptToken == attemptCounter) {
            activeResetEmail = null
            _resetUiState.update { it.copy(isSending = false) }
          }
        }
      }
  }

  private suspend fun recordResetCooldown(cleanEmail: String) {
    val prefs = throttlePreferences ?: return
    prefs.recordPasswordResetRequest(cleanEmail)
  }

  private fun startCooldownTicker(seconds: Int, email: String) {
    val cleanSeconds = seconds.coerceAtLeast(0)
    cooldownJob?.cancel()
    activeCooldownEmail = email
    _resetUiState.update { it.copy(cooldownRemainingSeconds = cleanSeconds) }
    if (cleanSeconds <= 0) return
    cooldownJob =
      viewModelScope.launch {
        var remaining = cleanSeconds
        while (remaining > 0) {
          delay(1_000L)
          remaining--
          _resetUiState.update { it.copy(cooldownRemainingSeconds = remaining) }
        }
      }
  }

  fun stopCooldownTimer() {
    cooldownJob?.cancel()
    cooldownJob = null
    activeCooldownEmail = null
  }

  override fun onCleared() {
    resetJob?.cancel()
    stopCooldownTimer()
    super.onCleared()
  }

  companion object {
    const val RESEND_COOLDOWN_SECONDS = 60
    const val GENERIC_RESET_SENT_MESSAGE =
      "If an account exists for this email, a reset link has been sent"
    const val INVALID_EMAIL_MESSAGE = "Please enter a valid email address."

    fun mapUserErrorMessage(code: String): String =
      when (code) {
        PasswordResetErrorCodes.INVALID_EMAIL -> INVALID_EMAIL_MESSAGE
        PasswordResetErrorCodes.NETWORK_REQUEST_FAILED ->
          "Network error. Check your internet connection and try again."
        PasswordResetErrorCodes.TOO_MANY_REQUESTS ->
          "Too many password reset requests. Please wait a few minutes before trying again."
        PasswordResetErrorCodes.APP_NOT_AUTHORIZED ->
          "This app build is not authorized to send password reset emails for this Firebase project."
        PasswordResetErrorCodes.INVALID_API_KEY ->
          "Password reset failed due to an invalid Firebase API key configuration."
        PasswordResetErrorCodes.OPERATION_NOT_ALLOWED ->
          "Password reset is disabled because Email/Password sign-in is not enabled in Firebase."
        else -> "Could not send the reset email right now ($code). Please try again later."
      }

    private fun millisToCeilSeconds(remainingMillis: Long): Int =
      ((remainingMillis + 999L) / 1_000L).coerceAtLeast(1L).toInt()

    fun factory(throttlePreferences: LoginThrottlePreferences): ViewModelProvider.Factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
          return AuthViewModel(throttlePreferences = throttlePreferences) as T
        }
      }
  }
}
