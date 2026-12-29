package com.example.ui.auth

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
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
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

tailrec fun Context?.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

fun getFirebaseAuthOrNull(): FirebaseAuth? = runCatching { Firebase.auth }.getOrNull()

fun attemptAutoSignIn(
    context: Context,
    credentialManager: CredentialManager,
    shouldProceed: () -> Boolean = { true },
    onAuthSuccess: () -> Unit,
    onUnauthenticated: () -> Unit,
    scope: CoroutineScope
) {
    val auth = getFirebaseAuthOrNull() ?: run {
        onUnauthenticated()
        return
    }
    if (!shouldProceed()) {
        onUnauthenticated()
        return
    }
    if (auth.currentUser != null) {
        onAuthSuccess()
        return
    }
    val activity = context.findActivity() ?: run {
        onUnauthenticated()
        return
    }
    val clientId = try {
        context.getString(R.string.default_web_client_id)
    } catch (_: Exception) {
        onUnauthenticated()
        return
    }
    val googleIdOption = GetGoogleIdOption.Builder()
        .setFilterByAuthorizedAccounts(true)
        .setServerClientId(clientId)
        .setAutoSelectEnabled(true)
        .build()
    val request = GetCredentialRequest.Builder()
        .addCredentialOption(googleIdOption)
        .build()

    scope.launch {
        try {
            val cred = credentialManager.getCredential(activity, request).credential
            if (!shouldProceed() || auth.currentUser != null) return@launch
            if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
                auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await()
                onAuthSuccess()
            } else {
                onUnauthenticated()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: NoCredentialException) {
            onUnauthenticated()
        } catch (_: Exception) {
            onUnauthenticated()
        }
    }
}

/**
 * Signs in as a Guest: tries Firebase Anonymous Auth first so cloud sync works seamlessly
 * and can later be linked to Google with the same UID; falls back to a local guest session
 * if offline or Anonymous Auth is disabled in Firebase Console.
 */
fun signInAsGuest(
    scope: CoroutineScope,
    onFirebaseAnonymousSuccess: () -> Unit,
    onLocalGuestFallback: () -> Unit
) {
    val auth = getFirebaseAuthOrNull()
    if (auth == null) {
        onLocalGuestFallback()
        return
    }
    scope.launch {
        try {
            auth.signInAnonymously().await()
            onFirebaseAnonymousSuccess()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Auth", "Anonymous auth unavailable, using local guest mode: ${e.message}")
            onLocalGuestFallback()
        }
    }
}

/**
 * Signs in with Google or upgrades/links the current anonymous Guest session to Google.
 * If the chosen Google account already exists in Firebase (`FirebaseAuthUserCollisionException`),
 * signs into that existing Google account cleanly and reports `mergedExisting = true`.
 */
fun onGoogleSignInClicked(
    context: Context,
    credentialManager: CredentialManager,
    linkExistingAnonymous: Boolean = false,
    onAuthSuccess: (linkedFromGuest: Boolean) -> Unit,
    onAuthError: (String) -> Unit,
    scope: CoroutineScope,
    onAuthCancelled: () -> Unit = {}
) {
    val auth = getFirebaseAuthOrNull() ?: run {
        onAuthError("Firebase not configured.")
        return
    }
    val activity = context.findActivity() ?: run {
        onAuthError("Activity unavailable.")
        return
    }
    val clientId = try {
        context.getString(R.string.default_web_client_id)
    } catch (_: Exception) {
        onAuthError("Google Sign-In config missing.")
        return
    }
    val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = clientId).build()
    val request = GetCredentialRequest.Builder()
        .addCredentialOption(signInOption)
        .build()

    scope.launch {
        try {
            val cred = credentialManager.getCredential(activity, request).credential
            if (cred is CustomCredential && cred.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
                val firebaseCred = GoogleAuthProvider.getCredential(token, null)
                val current = auth.currentUser
                if (linkExistingAnonymous && current != null && current.isAnonymous) {
                    try {
                        current.linkWithCredential(firebaseCred).await()
                        onAuthSuccess(true)
                    } catch (_: FirebaseAuthUserCollisionException) {
                        // Account already exists — sign into it cleanly
                        auth.signInWithCredential(firebaseCred).await()
                        onAuthSuccess(false)
                    }
                } else {
                    auth.signInWithCredential(firebaseCred).await()
                    onAuthSuccess(false)
                }
            } else {
                onAuthError("Unexpected credential.")
            }
        } catch (e: GetCredentialCancellationException) {
            Log.w("Auth", "Google Sign-In cancelled: ${e.message}", e)
            onAuthCancelled()
        } catch (_: NoCredentialException) {
            onAuthError("No Google account on device.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("Auth", "Google Sign-In failed", e)
            onAuthError(e.localizedMessage ?: "Sign-in failed.")
        }
    }
}

fun signOutFromNineLives(
    credentialManager: CredentialManager,
    scope: CoroutineScope,
    onSignOutComplete: () -> Unit = {}
) {
    scope.launch {
        withContext(NonCancellable) {
            try {
                credentialManager.clearCredentialState(ClearCredentialStateRequest())
            } catch (e: Exception) {
                Log.w("Auth", "Failed to clear credential state: ${e.message}")
            } finally {
                getFirebaseAuthOrNull()?.signOut()
                onSignOutComplete()
            }
        }
    }
}
