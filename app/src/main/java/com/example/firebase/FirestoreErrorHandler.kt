package com.example.firebase

import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class OperationType(val wireName: String) {
  CREATE("create"),
  UPDATE("update"),
  DELETE("delete"),
  LIST("list"),
  GET("get"),
  WRITE("write"),
}

object FirestoreErrorHandler {
  private const val TAG = "FirestoreError"

  fun logFirestoreError(
    exception: Throwable,
    operationType: OperationType,
    path: String?,
  ): String {
    val user = runCatching { Firebase.auth.currentUser }.getOrNull()
    val payload =
      JSONObject().apply {
        put("error", exception.message ?: exception.javaClass.simpleName)
        put("operationType", operationType.wireName)
        put("path", path ?: "")
        put(
          "authInfo",
          JSONObject().apply {
            put("userId", user?.uid ?: JSONObject.NULL)
            put("email", user?.email ?: JSONObject.NULL)
            put("emailVerified", user?.isEmailVerified ?: false)
            put("isAnonymous", user?.isAnonymous ?: false)
            put(
              "providerIds",
              user?.providerData?.joinToString(",") { it.providerId } ?: "",
            )
          },
        )
      }
    Log.e(TAG, payload.toString(), exception)
    return exception.localizedMessage ?: "Cloud server request failed"
  }
}

suspend fun <T> Task<T>.awaitResult(): T =
  suspendCancellableCoroutine { cont ->
    addOnSuccessListener { result ->
      if (cont.isActive) cont.resume(result)
    }
    addOnFailureListener { e ->
      if (cont.isActive) cont.resumeWithException(e)
    }
    addOnCanceledListener {
      if (cont.isActive) cont.cancel()
    }
  }
