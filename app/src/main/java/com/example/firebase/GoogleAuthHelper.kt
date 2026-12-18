package com.example.firebase

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.example.R
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext

data class GoogleSignInOutcome(
  val firebaseUser: FirebaseUser? = null,
  val idToken: String? = null,
  val cancelled: Boolean = false,
  val errorMessage: String? = null,
)

tailrec fun Context?.findActivity(): Activity? =
  when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
  }

fun FirebaseAuth.authStateFlow(): Flow<FirebaseUser?> = callbackFlow {
  val listener = FirebaseAuth.AuthStateListener { auth ->
    trySend(auth.currentUser)
  }
  addAuthStateListener(listener)
  trySend(currentUser)
  awaitClose { removeAuthStateListener(listener) }
}

object GoogleAuthHelper {

  suspend fun attemptAutoSignIn(context: Context): GoogleSignInOutcome? {
    val activity = context.findActivity() ?: return null
    return try {
      val option =
        GetGoogleIdOption.Builder()
          .setFilterByAuthorizedAccounts(true)
          .setServerClientId(context.getString(R.string.default_web_client_id))
          .setAutoSelectEnabled(true)
          .build()
      val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
      val result = CredentialManager.create(activity).getCredential(activity, request)
      signInWithGoogleCredential(result.credential)
    } catch (_: NoCredentialException) {
      null
    } catch (_: GetCredentialCancellationException) {
      null
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      null
    }
  }

  suspend fun onGoogleSignInClicked(context: Context): GoogleSignInOutcome {
    val activity =
      context.findActivity()
        ?: return GoogleSignInOutcome(errorMessage = "Unable to resolve active screen for sign-in")

    return try {
      val option =
        GetSignInWithGoogleOption.Builder(context.getString(R.string.default_web_client_id))
          .build()
      val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
      val result = CredentialManager.create(activity).getCredential(activity, request)
      signInWithGoogleCredential(result.credential)
    } catch (_: GetCredentialCancellationException) {
      GoogleSignInOutcome(cancelled = true)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      GoogleSignInOutcome(errorMessage = e.localizedMessage ?: "Google Sign-In failed")
    }
  }

  suspend fun signOut(context: Context) {
    withContext(NonCancellable) {
      runCatching {
        CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest())
      }
      Firebase.auth.signOut()
    }
  }

  private suspend fun signInWithGoogleCredential(
    credential: androidx.credentials.Credential,
  ): GoogleSignInOutcome {
    if (credential !is CustomCredential ||
      credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
    ) {
      return GoogleSignInOutcome(errorMessage = "Unexpected credential type returned")
    }
    val googleCredential = GoogleIdTokenCredential.createFrom(credential.data)
    val idToken = googleCredential.idToken
    val firebaseCredential = GoogleAuthProvider.getCredential(idToken, null)
    val authResult = Firebase.auth.signInWithCredential(firebaseCredential).awaitResult()
    return GoogleSignInOutcome(
      firebaseUser = authResult.user,
      idToken = idToken,
    )
  }
}
