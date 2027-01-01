package com.example.data

import android.util.Log
import com.example.BuildConfig
import com.example.security.SecurityAuditLogger
import com.google.firebase.Firebase
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestoreException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import org.json.JSONArray
import org.json.JSONObject

enum class OperationType(val value: String) {
  CREATE("create"),
  UPDATE("update"),
  DELETE("delete"),
  LIST("list"),
  GET("get"),
  WRITE("write"),
}

fun handleFirestoreError(
  exception: Throwable,
  operationType: OperationType,
  path: String?,
): String {
  val causes = generateSequence(exception) { it.cause }
  val rootError =
    causes.firstOrNull { it is FirebaseFirestoreException }
      ?: causes.firstOrNull { it !is CancellationException }
      ?: exception

  val auth = runCatching { Firebase.auth }.getOrNull()
  val currentUser = auth?.currentUser

  val providerIds =
    currentUser?.providerData?.map { it.providerId } ?: emptyList()

  val authInfoJson =
    JSONObject().apply {
      put("isSignedIn", currentUser != null)
      if (BuildConfig.DEBUG && currentUser != null) {
        put("userId", currentUser.uid)
      }
      put("providerIds", JSONArray(providerIds))
    }

  val safePath = SecurityAuditLogger.redactPath(path)
  val rawMsg = SecurityAuditLogger.redactSensitiveText(rootError.message ?: rootError.toString())

  if (rootError is FirebaseFirestoreException &&
    (rootError.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
      rootError.code == FirebaseFirestoreException.Code.UNAUTHENTICATED)
  ) {
    SecurityAuditLogger.logEvent(rootError.code.name, "op=${operationType.value} path=$safePath")
  }

  val errorInfoJson =
    JSONObject().apply {
      put("error", rawMsg)
      put("operationType", operationType.value)
      put("path", safePath)
      put("authInfo", authInfoJson)
    }

  val jsonString = errorInfoJson.toString()
  if (BuildConfig.DEBUG) {
    Log.e("FirestoreError", "Firestore Error: $jsonString")
  } else {
    Log.w("FirestoreError", "Firestore ${operationType.value} failed at $safePath")
  }
  return jsonString
}

fun Throwable.unwrapFirestoreException(): FirebaseFirestoreException? {
  return generateSequence(this) { it.cause }
    .filterIsInstance<FirebaseFirestoreException>()
    .firstOrNull()
}

fun Throwable.isRetryableSyncFailure(): Boolean {
  val fsErr = unwrapFirestoreException()
  if (fsErr != null) {
    return fsErr.code in setOf(
      FirebaseFirestoreException.Code.UNAVAILABLE,
      FirebaseFirestoreException.Code.DEADLINE_EXCEEDED,
      FirebaseFirestoreException.Code.ABORTED,
      FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED,
      FirebaseFirestoreException.Code.UNKNOWN,
    )
  }
  return generateSequence(this) { it.cause }.any { cause ->
    cause is TimeoutCancellationException ||
      cause is FirebaseNetworkException ||
      cause is IOException ||
      cause.message?.contains("offline", ignoreCase = true) == true ||
      cause.message?.contains("unavailable", ignoreCase = true) == true
  }
}

fun formatFirestoreActionError(error: Throwable, actionLabel: String): String {
  val fsErr = error.unwrapFirestoreException()
  if (fsErr != null) {
    val detail = fsErr.localizedMessage?.trim().orEmpty()
    val base =
      when (fsErr.code) {
        FirebaseFirestoreException.Code.PERMISSION_DENIED ->
          "$actionLabel denied by Firestore rules (PERMISSION_DENIED). Check edit permissions or deployed rules"
        FirebaseFirestoreException.Code.UNAUTHENTICATED ->
          "$actionLabel failed (UNAUTHENTICATED). Your session expired; sign in again"
        FirebaseFirestoreException.Code.UNAVAILABLE ->
          "$actionLabel waiting for cloud connection (UNAVAILABLE)"
        FirebaseFirestoreException.Code.DEADLINE_EXCEEDED,
        FirebaseFirestoreException.Code.ABORTED ->
          "$actionLabel timed out (${fsErr.code.name})"
        FirebaseFirestoreException.Code.FAILED_PRECONDITION,
        FirebaseFirestoreException.Code.INVALID_ARGUMENT,
        FirebaseFirestoreException.Code.NOT_FOUND,
        FirebaseFirestoreException.Code.ALREADY_EXISTS ->
          "$actionLabel rejected (${fsErr.code.name})"
        else -> "$actionLabel failed (${fsErr.code.name})"
      }
    return if (detail.isNotEmpty() && !detail.equals(base, ignoreCase = true)) {
      "$base: $detail"
    } else {
      base
    }
  }

  val causes = generateSequence(error) { it.cause }.toList()
  val root = causes.lastOrNull() ?: error
  if (causes.any { it is TimeoutCancellationException }) {
    return "$actionLabel timed out waiting for Firestore server."
  }
  if (causes.any { it is FirebaseNetworkException || it is IOException }) {
    val msg = SecurityAuditLogger.redactSensitiveText(root.localizedMessage)
    return if (msg.isNotEmpty()) "$actionLabel network error: $msg"
    else "$actionLabel network error. Check internet connection."
  }
  return SecurityAuditLogger.redactSensitiveText(root.localizedMessage).takeIf { it.isNotEmpty() }
    ?: "$actionLabel failed."
}
