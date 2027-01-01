package com.example.auth

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.example.BuildConfig
import com.example.security.MessInputValidator
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.firebase.Firebase
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

private val signOutScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

tailrec fun Context.findActivity(): Activity? =
  when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
  }

fun FirebaseAuth.authStateFlow(): Flow<FirebaseUser?> = callbackFlow {
  val listener = FirebaseAuth.AuthStateListener { auth -> trySend(auth.currentUser) }
  addAuthStateListener(listener)
  awaitClose { removeAuthStateListener(listener) }
}

fun isGoogleProviderLinked(user: FirebaseUser? = Firebase.auth.currentUser): Boolean {
  val providers = user?.providerData ?: return false
  return providers.any { it.providerId == GoogleAuthProvider.PROVIDER_ID }
}

fun resolveGoogleWebClientId(context: Context): String? {
  val resId = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
  if (resId == 0) return null
  return runCatching { context.getString(resId).trim().takeIf { it.isNotEmpty() } }.getOrNull()
}

private suspend fun extractGoogleTokenCredential(
  context: Context,
  credentialManager: CredentialManager,
  clientId: String,
): Pair<AuthCredential, String?> {
  val hostContext = context.findActivity() ?: context

  // Primary: GetGoogleIdOption allows selecting ANY Google account on the device
  // and obtaining an ID token for new or existing users.
  val googleIdOption =
    GetGoogleIdOption.Builder()
      .setFilterByAuthorizedAccounts(false)
      .setServerClientId(clientId)
      .setAutoSelectEnabled(false)
      .build()
  val primaryRequest = GetCredentialRequest.Builder().addCredentialOption(googleIdOption).build()

  val result =
    try {
      credentialManager.getCredential(hostContext, primaryRequest)
    } catch (e: NoCredentialException) {
      // Fallback: GetSignInWithGoogleOption for devices with older Play Services
      val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = clientId).build()
      val fallbackRequest = GetCredentialRequest.Builder().addCredentialOption(signInOption).build()
      credentialManager.getCredential(hostContext, fallbackRequest)
    }

  val credential = result.credential
  if (credential is CustomCredential && credential.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
    val googleCred = GoogleIdTokenCredential.createFrom(credential.data)
    return GoogleAuthProvider.getCredential(googleCred.idToken, null) to googleCred.id
  }
  error("Unexpected credential type returned by Google Sign-In.")
}

suspend fun attemptAutoSignIn(
  context: Context,
  credentialManager: CredentialManager = CredentialManager.create(context),
  onAuthSuccess: () -> Unit,
  onUnauthenticated: () -> Unit,
) {
  if (Firebase.auth.currentUser != null) {
    onAuthSuccess()
    return
  }
  val clientId = resolveGoogleWebClientId(context)
  if (clientId == null) {
    onUnauthenticated()
    return
  }

  val googleIdOption =
    GetGoogleIdOption.Builder()
      .setFilterByAuthorizedAccounts(true)
      .setServerClientId(clientId)
      .setAutoSelectEnabled(true)
      .build()
  val request = GetCredentialRequest.Builder().addCredentialOption(googleIdOption).build()

  try {
    val hostContext = context.findActivity() ?: context
    val result = credentialManager.getCredential(hostContext, request)
    val credential = result.credential
    if (credential is CustomCredential && credential.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
      val idToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
      Firebase.auth.signInWithCredential(GoogleAuthProvider.getCredential(idToken, null)).await()
      onAuthSuccess()
    } else {
      onUnauthenticated()
    }
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
    onUnauthenticated()
  }
}

sealed interface GoogleSignInOutcome {
  data class SignedIn(val linkedToExisting: Boolean, val email: String) : GoogleSignInOutcome
  data object Cancelled : GoogleSignInOutcome
  data class Failed(val message: String) : GoogleSignInOutcome
}

suspend fun signInOrSwitchWithGoogle(
  context: Context,
  forceAccountChooser: Boolean = false,
): GoogleSignInOutcome {
  val clientId =
    resolveGoogleWebClientId(context)
      ?: return GoogleSignInOutcome.Failed(
        "Google Sign-In is not configured (missing default_web_client_id). Use Email & Password below."
      )

  val credentialManager = CredentialManager.create(context)
  return try {
    if (forceAccountChooser) {
      runCatching { credentialManager.clearCredentialState(ClearCredentialStateRequest()) }
    }
    val (authCredential, pickedEmail) =
      extractGoogleTokenCredential(context, credentialManager, clientId)
    val existingUser = Firebase.auth.currentUser
    if (
      existingUser != null &&
        !isGoogleProviderLinked(existingUser) &&
        !pickedEmail.isNullOrBlank() &&
        pickedEmail.equals(existingUser.email, ignoreCase = true)
    ) {
      try {
        existingUser.linkWithCredential(authCredential).await()
        runCatching { existingUser.reload().await() }
        GoogleSignInOutcome.SignedIn(
          linkedToExisting = true,
          email = existingUser.email ?: pickedEmail,
        )
      } catch (_: FirebaseAuthUserCollisionException) {
        val result = Firebase.auth.signInWithCredential(authCredential).await()
        GoogleSignInOutcome.SignedIn(
          linkedToExisting = false,
          email = result.user?.email ?: pickedEmail,
        )
      }
    } else {
      val result = Firebase.auth.signInWithCredential(authCredential).await()
      GoogleSignInOutcome.SignedIn(
        linkedToExisting = false,
        email = result.user?.email ?: pickedEmail.orEmpty(),
      )
    }
  } catch (_: GetCredentialCancellationException) {
    GoogleSignInOutcome.Cancelled
  } catch (e: CancellationException) {
    throw e
  } catch (e: NoCredentialException) {
    val msg =
      if (BuildConfig.DEBUG) {
        "No Google credential available (${e.javaClass.simpleName}). Check your device Google account and Firebase SHA-1 fingerprint."
      } else {
        "No Google account credential was available. Add a Google account or use Email & Password."
      }
    GoogleSignInOutcome.Failed(msg)
  } catch (e: GetCredentialException) {
    val rawMsg =
      e.errorMessage?.toString()?.takeIf { it.isNotBlank() }
        ?: e.message?.takeIf { it.isNotBlank() }
    val msg =
      when {
        rawMsg?.contains("10", ignoreCase = true) == true || rawMsg?.contains("DEVELOPER_ERROR", ignoreCase = true) == true ->
          "Google Sign-In configuration error (Code 10). Ensure SHA-1 fingerprint is registered in Firebase Console, or use Email & Password."
        !rawMsg.isNullOrBlank() -> rawMsg
        else -> "Could not complete Google Sign-In. Check Play Services or use Email & Password."
      }
    GoogleSignInOutcome.Failed(msg)
  } catch (e: Exception) {
    GoogleSignInOutcome.Failed(e.localizedMessage ?: "Google Sign-In failed. Please try again.")
  }
}

fun signOutUser(context: Context? = null) {
  if (context == null) {
    Firebase.auth.signOut()
    return
  }
  val appContext = context.applicationContext
  signOutScope.launch {
    withContext(NonCancellable) {
      runCatching {
        CredentialManager.create(appContext).clearCredentialState(ClearCredentialStateRequest())
      }
      Firebase.auth.signOut()
    }
  }
}

object PasswordResetErrorCodes {
  const val SENT = "sent"
  const val INVALID_EMAIL = "invalid-email"
  const val USER_NOT_FOUND = "user-not-found"
  const val TOO_MANY_REQUESTS = "too-many-requests"
  const val NETWORK_REQUEST_FAILED = "network-request-failed"
  const val OPERATION_NOT_ALLOWED = "operation-not-allowed"
  const val INVALID_API_KEY = "invalid-api-key"
  const val APP_NOT_AUTHORIZED = "app-not-authorized"
  const val UNKNOWN = "unknown"
}

interface AuthActionRepository {
  suspend fun sendPasswordResetEmail(email: String)
}

class FirebaseAuthActionRepository(
  private val authProvider: () -> FirebaseAuth = { Firebase.auth },
) : AuthActionRepository {
  override suspend fun sendPasswordResetEmail(email: String) {
    val cleanEmail = MessInputValidator.normalizeEmailInput(email)
    // Uses the exact shared default FirebaseAuth instance configured from google-services.json.
    authProvider().sendPasswordResetEmail(cleanEmail).await()
  }
}

fun classifyPasswordResetErrorCode(error: Throwable): String {
  var current: Throwable? = error
  val visited = HashSet<Throwable>()
  while (current != null && visited.add(current)) {
    when (current) {
      is FirebaseTooManyRequestsException -> return PasswordResetErrorCodes.TOO_MANY_REQUESTS
      is FirebaseNetworkException -> return PasswordResetErrorCodes.NETWORK_REQUEST_FAILED
      is FirebaseAuthException -> {
        when (current.errorCode.trim().uppercase(Locale.US)) {
          "ERROR_INVALID_EMAIL",
          "INVALID_EMAIL",
          "ERROR_INVALID_RECIPIENT_EMAIL",
          "INVALID_RECIPIENT_EMAIL" -> return PasswordResetErrorCodes.INVALID_EMAIL
          "ERROR_USER_NOT_FOUND",
          "USER_NOT_FOUND",
          "EMAIL_NOT_FOUND" -> return PasswordResetErrorCodes.USER_NOT_FOUND
          "ERROR_TOO_MANY_REQUESTS",
          "TOO_MANY_REQUESTS",
          "RESET_PASSWORD_EXCEED_LIMIT" -> return PasswordResetErrorCodes.TOO_MANY_REQUESTS
          "ERROR_NETWORK_REQUEST_FAILED",
          "NETWORK_REQUEST_FAILED" -> return PasswordResetErrorCodes.NETWORK_REQUEST_FAILED
          "ERROR_OPERATION_NOT_ALLOWED",
          "OPERATION_NOT_ALLOWED" -> return PasswordResetErrorCodes.OPERATION_NOT_ALLOWED
          "ERROR_INVALID_API_KEY",
          "INVALID_API_KEY" -> return PasswordResetErrorCodes.INVALID_API_KEY
          "ERROR_APP_NOT_AUTHORIZED",
          "APP_NOT_AUTHORIZED",
          "ERROR_UNAUTHORIZED_DOMAIN",
          "UNAUTHORIZED_DOMAIN" -> return PasswordResetErrorCodes.APP_NOT_AUTHORIZED
        }
        when (current) {
          is FirebaseAuthInvalidUserException -> return PasswordResetErrorCodes.USER_NOT_FOUND
          is FirebaseAuthInvalidCredentialsException -> return PasswordResetErrorCodes.INVALID_EMAIL
        }
        val msg = current.message.orEmpty()
        when {
          msg.contains("API_KEY_ANDROID_APP_BLOCKED", ignoreCase = true) ||
            msg.contains("Requests from this Android client application", ignoreCase = true) ||
            msg.contains("APP_NOT_AUTHORIZED", ignoreCase = true) ||
            msg.contains("not authorized", ignoreCase = true) ->
            return PasswordResetErrorCodes.APP_NOT_AUTHORIZED
          msg.contains("INVALID_API_KEY", ignoreCase = true) ||
            msg.contains("API key not valid", ignoreCase = true) ->
            return PasswordResetErrorCodes.INVALID_API_KEY
          msg.contains("OPERATION_NOT_ALLOWED", ignoreCase = true) ->
            return PasswordResetErrorCodes.OPERATION_NOT_ALLOWED
          msg.contains("RESET_PASSWORD_EXCEED_LIMIT", ignoreCase = true) ||
            msg.contains("TOO_MANY_REQUESTS", ignoreCase = true) ->
            return PasswordResetErrorCodes.TOO_MANY_REQUESTS
        }
      }
    }
    current = current.cause
  }
  return PasswordResetErrorCodes.UNKNOWN
}
