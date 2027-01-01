package com.example.auth

import android.util.Patterns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.security.MessInputValidator
import com.example.security.SecurityAuditLogger
import java.util.concurrent.atomic.AtomicBoolean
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
  val statusMessage: String? = null,
  val errorMessage: String? = null,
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

  private val inFlightReset = AtomicBoolean(false)
  private var cooldownJob: Job? = null

  fun clearResetMessages() {
    _resetUiState.update {
      it.copy(
        statusMessage = null,
        errorMessage = null,
      )
    }
  }

  suspend fun syncPersistedCooldown(rawEmail: String) {
    val prefs = throttlePreferences ?: return
    val cleanEmail = MessInputValidator.normalizeEmailInput(rawEmail)
    if (cleanEmail.isBlank()) {
      stopCooldownTimer()
      _resetUiState.update { it.copy(cooldownRemainingSeconds = 0) }
      return
    }
    when (val gate = prefs.checkPasswordReset(cleanEmail)) {
      is LoginCheckResult.Throttled -> startCooldownTicker(millisToCeilSeconds(gate.remainingMillis))
      is LoginCheckResult.Locked -> Unit
      LoginCheckResult.Allowed -> Unit
    }
  }

  fun requestPasswordReset(rawEmail: String) {
    val cleanEmail = MessInputValidator.normalizeEmailInput(rawEmail)
    if (cleanEmail.isBlank() || !emailValidator(cleanEmail)) {
      SecurityAuditLogger.logPasswordReset(PasswordResetErrorCodes.INVALID_EMAIL, cleanEmail)
      _resetUiState.update {
        it.copy(
          isSending = false,
          statusMessage = null,
          errorMessage = INVALID_EMAIL_MESSAGE,
          lastDebugResultCode = PasswordResetErrorCodes.INVALID_EMAIL,
        )
      }
      return
    }

    val activeCooldown = _resetUiState.value.cooldownRemainingSeconds
    if (activeCooldown > 0) {
      _resetUiState.update {
        it.copy(
          statusMessage = null,
          errorMessage = "Please wait ${activeCooldown}s before requesting another reset email.",
        )
      }
      return
    }

    // Synchronous guard prevents concurrent double taps before coroutine dispatch.
    if (!inFlightReset.compareAndSet(false, true)) {
      return
    }

    _resetUiState.update {
      it.copy(
        isSending = true,
        statusMessage = null,
        errorMessage = null,
      )
    }

    viewModelScope.launch {
      try {
        when (val gate = throttlePreferences?.checkPasswordReset(cleanEmail) ?: LoginCheckResult.Allowed) {
          is LoginCheckResult.Locked -> {
            val remainingSec = millisToCeilSeconds(gate.remainingMillis)
            _resetUiState.update {
              it.copy(
                statusMessage = null,
                errorMessage =
                  "Account temporarily locked. Try again in ${LoginThrottlePolicy.formatRemainingDuration(gate.remainingMillis)}.",
              )
            }
            if (remainingSec > 0) startCooldownTicker(remainingSec)
            return@launch
          }
          is LoginCheckResult.Throttled -> {
            val remainingSec = millisToCeilSeconds(gate.remainingMillis)
            _resetUiState.update {
              it.copy(
                statusMessage = null,
                errorMessage =
                  "Please wait ${LoginThrottlePolicy.formatRemainingDuration(gate.remainingMillis)} before requesting another reset email.",
              )
            }
            if (remainingSec > 0) startCooldownTicker(remainingSec)
            return@launch
          }
          LoginCheckResult.Allowed -> Unit
        }

        // Await Firebase confirmation before showing any success message or recording cooldown.
        authRepository.sendPasswordResetEmail(cleanEmail)

        SecurityAuditLogger.logPasswordReset(PasswordResetErrorCodes.SENT, cleanEmail)
        runCatching { throttlePreferences?.recordPasswordResetRequest(cleanEmail) }
        startCooldownTicker(RESEND_COOLDOWN_SECONDS)
        _resetUiState.update {
          it.copy(
            statusMessage = GENERIC_RESET_SENT_MESSAGE,
            errorMessage = null,
            lastDebugResultCode = PasswordResetErrorCodes.SENT,
          )
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        val code = classifyPasswordResetErrorCode(e)
        SecurityAuditLogger.logPasswordReset(code, cleanEmail)
        when (code) {
          PasswordResetErrorCodes.USER_NOT_FOUND -> {
            // Keep UI generic so accounts cannot be enumerated, while debug logs show `user-not-found`.
            runCatching { throttlePreferences?.recordPasswordResetRequest(cleanEmail) }
            startCooldownTicker(RESEND_COOLDOWN_SECONDS)
            _resetUiState.update {
              it.copy(
                statusMessage = GENERIC_RESET_SENT_MESSAGE,
                errorMessage = null,
                lastDebugResultCode = code,
              )
            }
          }
          PasswordResetErrorCodes.TOO_MANY_REQUESTS -> {
            runCatching { throttlePreferences?.recordPasswordResetRequest(cleanEmail) }
            startCooldownTicker(RESEND_COOLDOWN_SECONDS)
            _resetUiState.update {
              it.copy(
                statusMessage = null,
                errorMessage = mapUserErrorMessage(code),
                lastDebugResultCode = code,
              )
            }
          }
          else -> {
            _resetUiState.update {
              it.copy(
                statusMessage = null,
                errorMessage = mapUserErrorMessage(code),
                lastDebugResultCode = code,
              )
            }
          }
        }
      } finally {
        inFlightReset.set(false)
        _resetUiState.update { it.copy(isSending = false) }
      }
    }
  }

  private fun startCooldownTicker(seconds: Int) {
    val cleanSeconds = seconds.coerceAtLeast(0)
    cooldownJob?.cancel()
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
  }

  override fun onCleared() {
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
