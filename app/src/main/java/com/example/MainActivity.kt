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
import com.example.ui.NineLivesApp
import com.example.ui.NineLivesViewModel
import com.example.ui.auth.AuthScreen
import com.example.ui.auth.attemptAutoSignIn
import com.example.ui.theme.NineLivesTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth

class MainActivity : ComponentActivity() {

    private var pendingOAuthUri by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        captureOAuthIntent(intent)

        setContent {
            NineLivesTheme {
                val context = LocalContext.current
                val scope = rememberCoroutineScope()
                val credentialManager = remember(context) { CredentialManager.create(context) }

                var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }

                DisposableEffect(Unit) {
                    val listener = FirebaseAuth.AuthStateListener { auth ->
                        currentUser = auth.currentUser
                    }
                    Firebase.auth.addAuthStateListener(listener)
                    onDispose { Firebase.auth.removeAuthStateListener(listener) }
                }

                // Silent auto sign-in attempt on cold start (single-option GetGoogleIdOption)
                LaunchedEffect(Unit) {
                    if (currentUser == null) {
                        attemptAutoSignIn(
                            context = context,
                            credentialManager = credentialManager,
                            onAuthSuccess = { currentUser = Firebase.auth.currentUser },
                            onUnauthenticated = { },
                            scope = scope
                        )
                    }
                }

                val user = currentUser
                if (user == null) {
                    AuthScreen(onAuthSuccess = { currentUser = Firebase.auth.currentUser })
                } else {
                    val uid = user.uid
                    key(uid) {
                        val vm: NineLivesViewModel = viewModel(
                            key = uid,
                            factory = viewModelFactory {
                                initializer {
                                    val appCtx = context.applicationContext
                                    val vault = CredentialVault(appCtx)
                                    val oAuth = GoogleOAuthManager(vault)
                                    val db = NineLivesDatabase.getInstance(appCtx)
                                    val repo = NineLivesFirestoreRepository(appCtx)
                                    NineLivesViewModel(
                                        appContext = appCtx,
                                        currentUserId = uid,
                                        firestoreRepo = repo,
                                        oAuthManager = oAuth,
                                        vault = vault,
                                        database = db
                                    )
                                }
                            }
                        )
                        NineLivesApp(
                            viewModel = vm,
                            pendingOAuthUri = pendingOAuthUri,
                            onOAuthUriConsumed = { pendingOAuthUri = null },
                            onSignOutComplete = { currentUser = null }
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
