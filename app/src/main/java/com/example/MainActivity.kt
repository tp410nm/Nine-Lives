package com.example

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.credentials.CredentialManager
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.firebase.NineLivesFirestoreRepository
import com.example.data.local.NineLivesDatabase
import com.example.data.network.GoogleOAuthManager
import com.example.data.security.CredentialVault
import com.example.data.security.GuestSessionStore
import com.example.ui.NineLivesApp
import com.example.ui.NineLivesViewModel
import com.example.ui.auth.AuthScreen
import com.example.ui.auth.attemptAutoSignIn
import com.example.ui.auth.getFirebaseAuthOrNull
import com.example.ui.theme.NineLivesTheme
import com.google.firebase.auth.FirebaseAuth

private data class SessionSnapshot(
    val uid: String,
    val isGuest: Boolean,
    val isLocalGuest: Boolean,
    val version: Int
)

class MainActivity : ComponentActivity() {

    private var pendingOAuthUri by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        captureOAuthIntent(intent)

        setContent {
            NineLivesTheme {
                val context = LocalContext.current
                val appCtx = remember(context) { context.applicationContext }
                val scope = rememberCoroutineScope()
                val credentialManager = remember(context) { CredentialManager.create(context) }
                val guestStore = remember(appCtx) { GuestSessionStore(appCtx) }
                val firebaseAuth = remember { getFirebaseAuthOrNull() }

                var authRevision by remember { mutableIntStateOf(0) }
                var userInteractedWithAuth by remember { mutableStateOf(false) }

                fun computeSession(): SessionSnapshot? {
                    val fbUser = firebaseAuth?.currentUser
                    return when {
                        fbUser != null -> SessionSnapshot(
                            uid = fbUser.uid,
                            isGuest = fbUser.isAnonymous,
                            isLocalGuest = false,
                            version = authRevision
                        )
                        guestStore.isLocalGuestActive -> SessionSnapshot(
                            uid = GuestSessionStore.LOCAL_GUEST_UID,
                            isGuest = true,
                            isLocalGuest = true,
                            version = authRevision
                        )
                        else -> null
                    }
                }

                var session by remember { mutableStateOf(computeSession()) }
                var pendingBanner by remember { mutableStateOf<String?>(null) }

                DisposableEffect(firebaseAuth) {
                    if (firebaseAuth == null) {
                        onDispose { }
                    } else {
                        val listener = FirebaseAuth.AuthStateListener {
                            authRevision++
                            session = computeSession()
                        }
                        firebaseAuth.addAuthStateListener(listener)
                        onDispose { firebaseAuth.removeAuthStateListener(listener) }
                    }
                }

                // Silent auto sign-in attempt only when signed out and user hasn't picked Guest
                LaunchedEffect(Unit) {
                    if (session == null && !guestStore.isLocalGuestActive) {
                        attemptAutoSignIn(
                            context = context,
                            credentialManager = credentialManager,
                            shouldProceed = { !userInteractedWithAuth && !guestStore.isLocalGuestActive },
                            onAuthSuccess = {
                                guestStore.clearGuestSession()
                                authRevision++
                                session = computeSession()
                            },
                            onUnauthenticated = { },
                            scope = scope
                        )
                    }
                }

                val activeSession = session
                if (activeSession == null) {
                    AuthScreen(
                        onUserActionStarted = { userInteractedWithAuth = true },
                        onGoogleAuthSuccess = {
                            guestStore.clearGuestSession()
                            authRevision++
                            session = computeSession()
                        },
                        onGuestAuthSuccess = { isLocalFallback ->
                            if (isLocalFallback) {
                                guestStore.isLocalGuestActive = true
                            } else {
                                guestStore.clearGuestSession()
                            }
                            authRevision++
                            session = computeSession()
                        }
                    )
                } else {
                    val uid = activeSession.uid
                    key(uid) {
                        val vm: NineLivesViewModel = viewModel(
                            key = uid,
                            factory = viewModelFactory {
                                initializer {
                                    val vault = CredentialVault(appCtx)
                                    val oAuth = GoogleOAuthManager(vault)
                                    val db = NineLivesDatabase.getInstance(appCtx)
                                    val repo = if (activeSession.isLocalGuest) {
                                        null
                                    } else {
                                        runCatching { NineLivesFirestoreRepository(appCtx) }.getOrNull()
                                    }
                                    NineLivesViewModel(
                                        appContext = appCtx,
                                        currentUserId = uid,
                                        isLocalGuest = activeSession.isLocalGuest || repo == null,
                                        guestStore = guestStore,
                                        firestoreRepo = repo,
                                        oAuthManager = oAuth,
                                        vault = vault,
                                        database = db
                                    )
                                }
                            }
                        )
                        LaunchedEffect(pendingBanner) {
                            pendingBanner?.let { msg ->
                                vm.showBanner(msg)
                                pendingBanner = null
                            }
                        }
                        NineLivesApp(
                            viewModel = vm,
                            isGuest = activeSession.isGuest,
                            isLocalGuest = activeSession.isLocalGuest,
                            pendingOAuthUri = pendingOAuthUri,
                            onOAuthUriConsumed = { pendingOAuthUri = null },
                            onGoogleConnected = { message ->
                                guestStore.clearGuestSession()
                                pendingBanner = message
                                authRevision++
                                session = computeSession()
                                vm.syncProfileAfterGoogleLink()
                            },
                            onSignOutComplete = {
                                pendingOAuthUri = null
                                pendingBanner = null
                                userInteractedWithAuth = true
                                guestStore.clearGuestSession()
                                authRevision++
                                session = computeSession()
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureOAuthIntent(intent)
    }

    private fun captureOAuthIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == GoogleOAuthManager.REDIRECT_SCHEME && data.path == GoogleOAuthManager.REDIRECT_PATH) {
            pendingOAuthUri = data
        }
    }
}
