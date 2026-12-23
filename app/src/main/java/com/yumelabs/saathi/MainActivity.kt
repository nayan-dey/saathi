package com.yumelabs.saathi

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private var micGranted by mutableStateOf(false)
    private var notificationsGranted by mutableStateOf(false)

    /** Which screen is showing. Null until the first look at what is still missing. */
    private var showSetup by mutableStateOf<Boolean?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        refreshPermissions()
        if (savedInstanceState == null) {
            Demo.apply(this, intent)?.let { showSetup = it }
        } else if (savedInstanceState.containsKey(STATE_SETUP)) {
            // Turning the phone or switching dark mode rebuilds the screen. Stay where the user was.
            showSetup = savedInstanceState.getBoolean(STATE_SETUP)
        }
        setContent {
            PlatoTheme {
                PlatoApp(
                    micGranted = micGranted,
                    notificationsGranted = notificationsGranted,
                    showSetup = showSetup,
                    onShowSetup = { showSetup = it },
                    onPermissionResult = ::refreshPermissions,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        Demo.apply(this, intent)?.let { showSetup = it }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        showSetup?.let { outState.putBoolean(STATE_SETUP, it) }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
    }

    private fun refreshPermissions() {
        micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        notificationsGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    private companion object {
        const val STATE_SETUP = "show_setup"
    }
}

/** Decides between the two screens and holds what both need to know. */
@Composable
private fun PlatoApp(
    micGranted: Boolean,
    notificationsGranted: Boolean,
    showSetup: Boolean?,
    onShowSetup: (Boolean) -> Unit,
    onPermissionResult: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    var apiKey by remember { mutableStateOf(prefs.apiKey) }
    val controlOn by SessionState.controlConnected.collectAsStateWithLifecycle()
    val phase by SessionState.phase.collectAsStateWithLifecycle()

    val stepsLeft = listOf(apiKey.isBlank(), !micGranted, !controlOn).count { it }
    val ready = stepsLeft == 0 || Demo.pretendReady
    // A first-time user lands on setup. After that the home screen is the front door. Decided
    // once, so that typing the key does not move the user off the setup screen.
    val startOnSetup = remember { prefs.apiKey.isBlank() }
    val onSetup = showSetup ?: startOnSetup

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        if (onSetup) {
            BackHandler { onShowSetup(false) }
            SetupScreen(
                apiKey = apiKey,
                onApiKeyChange = {
                    apiKey = it
                    prefs.apiKey = it
                },
                micGranted = micGranted,
                notificationsGranted = notificationsGranted,
                controlOn = controlOn,
                sessionActive = phase != Phase.IDLE,
                onPermissionResult = onPermissionResult,
                onBack = { onShowSetup(false) },
            )
        } else {
            HomeScreen(ready = ready, stepsLeft = stepsLeft, onOpenSetup = { onShowSetup(true) })
        }
    }
}
