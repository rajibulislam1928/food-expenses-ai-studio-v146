package com.example.data

import android.util.Log
import com.example.BuildConfig
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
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

  val auth = runCatching { FirebaseAuth.getInstance() }.getOrNull()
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

  val errorInfoJson =
    JSONObject().apply {
      put("error", rootError.message ?: rootError.toString())
      put("operationType", operationType.value)
      put("path", path)
      put("authInfo", authInfoJson)
    }

  val jsonString = errorInfoJson.toString()
  if (BuildConfig.DEBUG) {
    Log.e("FirestoreError", "Firestore Error: $jsonString")
  } else {
    Log.w("FirestoreError", "Firestore ${operationType.value} failed at $path")
  }
  return jsonString
}

fun Throwable.unwrapFirestoreException(): FirebaseFirestoreException? {
  return generateSequence(this) { it.cause }
    .filterIsInstance<FirebaseFirestoreException>()
    .firstOrNull()
}
