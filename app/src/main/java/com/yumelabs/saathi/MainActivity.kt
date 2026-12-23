package com.yumelabs.saathi

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var micGranted by mutableStateOf(false)
    private var notificationsGranted by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        refreshPermissions()
        setContent {
            SaathiTheme {
                HomeScreen(
                    micGranted = micGranted,
                    notificationsGranted = notificationsGranted,
                    onPermissionResult = ::refreshPermissions,
                )
            }
        }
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
}

@Composable
private fun SaathiTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colors, content = content)
}

@Composable
private fun HomeScreen(
    micGranted: Boolean,
    notificationsGranted: Boolean,
    onPermissionResult: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val scope = rememberCoroutineScope()

    val phase by SessionState.phase.collectAsStateWithLifecycle()
    val log by SessionState.log.collectAsStateWithLifecycle()
    val error by SessionState.error.collectAsStateWithLifecycle()
    val controlOn by SessionState.controlConnected.collectAsStateWithLifecycle()

    var apiKey by remember { mutableStateOf(prefs.apiKey) }
    var model by remember { mutableStateOf(prefs.model) }
    var showKey by remember { mutableStateOf(false) }
    var liveModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var modelNote by remember { mutableStateOf<String?>(null) }
    var command by remember { mutableStateOf("") }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        onPermissionResult()
    }

    val active = phase != Phase.IDLE
    val ready = apiKey.isNotBlank() && micGranted && controlOn

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column {
                Text("Saathi", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                Text(
                    "Talk to your phone and it does the tapping.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SessionCard(
                phase = phase,
                ready = ready,
                error = error,
                onStart = {
                    prefs.apiKey = apiKey
                    prefs.model = model
                    SessionState.error.value = null
                    SessionService.start(context)
                },
                onStop = { SessionService.stop() },
            )

            if (active) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = command,
                        onValueChange = { command = it },
                        label = { Text("Or type what you want") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = {
                            SessionService.instance?.sendText(command)
                            command = ""
                        }),
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(
                        onClick = {
                            SessionService.instance?.sendText(command)
                            command = ""
                        },
                        enabled = command.isNotBlank(),
                    ) { Text("Send") }
                }
            }

            if (log.isNotEmpty()) LogCard(log)

            Text("Setup", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

            StepCard(
                title = "Gemini API key",
                body = "Create a free key at aistudio.google.com and paste it here. It is stored encrypted on this phone only.",
                done = apiKey.isNotBlank(),
            ) {
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = {
                        apiKey = it.trim()
                        prefs.apiKey = apiKey
                    },
                    label = { Text("API key") },
                    singleLine = true,
                    enabled = !active,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Hide key" else "Show key") }
                OutlinedTextField(
                    value = model,
                    onValueChange = {
                        model = it.trim()
                        prefs.model = model
                    },
                    label = { Text("Model") },
                    singleLine = true,
                    enabled = !active,
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(
                    enabled = apiKey.isNotBlank() && !active,
                    onClick = {
                        modelNote = "Asking Google…"
                        liveModels = emptyList()
                        scope.launch {
                            GeminiLive.listLiveModels(apiKey).fold(
                                onSuccess = { found ->
                                    liveModels = found
                                    modelNote = if (found.isEmpty()) {
                                        "Your key works, but it has no live voice models."
                                    } else {
                                        "Your key works. Tap a model to use it. " +
                                            "${Prefs.DEFAULT_MODEL} is the usual choice on a free key."
                                    }
                                },
                                onFailure = { modelNote = "Could not check: ${it.message}" },
                            )
                        }
                    },
                ) { Text("Check key and find models") }
                modelNote?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                liveModels.forEach { name ->
                    val selected = name == model
                    Text(
                        text = name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = !active) {
                                model = name
                                prefs.model = name
                            }
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                    )
                }
            }

            StepCard(
                title = "Microphone",
                body = "So Saathi can hear you.",
                done = micGranted,
            ) {
                if (!micGranted) {
                    FilledTonalButton(onClick = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }) {
                        Text("Allow microphone")
                    }
                }
            }

            StepCard(
                title = "Phone control",
                body = "Open Accessibility, then Installed apps, then Saathi phone control, and switch it on. " +
                    "If the switch is greyed out, open App info, tap the three dots at the top right and choose " +
                    "Allow restricted settings, then try again.",
                done = controlOn,
            ) {
                if (!controlOn) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { context.openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS) }) {
                            Text("Accessibility")
                        }
                        OutlinedButton(onClick = {
                            context.openSettings(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null),
                            )
                        }) { Text("App info") }
                    }
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                StepCard(
                    title = "Notification (optional)",
                    body = "Shows a Stop button in the notification shade while a session runs.",
                    done = notificationsGranted,
                ) {
                    if (!notificationsGranted) {
                        FilledTonalButton(onClick = { permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                            Text("Allow notifications")
                        }
                    }
                }
            }

            Text(
                "While a session runs, your voice and pictures of your screen go to Google Gemini. " +
                    "On a free key Google may use them to improve its products, so stop the session before opening " +
                    "banking apps, passwords or private chats. A session ends by itself after 10 minutes.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
        }
    }
}

private fun Context.openSettings(action: String, data: Uri? = null) {
    val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (data != null) intent.data = data
    runCatching { startActivity(intent) }
}

private fun phaseColor(phase: Phase): Color = when (phase) {
    Phase.IDLE -> Color(0xFF6B7280)
    Phase.CONNECTING -> Color(0xFF6B7280)
    Phase.LISTENING -> Color(0xFF1B4DFF)
    Phase.SPEAKING -> Color(0xFF00A86B)
    Phase.ACTING -> Color(0xFFF57C00)
}

@Composable
private fun SessionCard(
    phase: Phase,
    ready: Boolean,
    error: String?,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val active = phase != Phase.IDLE
    val status = when (phase) {
        Phase.IDLE -> if (ready) "Ready when you are" else "Finish the setup below to start"
        Phase.CONNECTING -> "Connecting…"
        Phase.LISTENING -> "Listening"
        Phase.SPEAKING -> "Speaking"
        Phase.ACTING -> "Working on your phone"
    }
    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(phaseColor(phase)),
                )
                Text(status, style = MaterialTheme.typography.titleMedium)
            }
            if (error != null && !active) {
                Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
            if (active) {
                Button(
                    onClick = onStop,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_stop), contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Stop", style = MaterialTheme.typography.titleMedium)
                }
            } else {
                Button(
                    onClick = onStart,
                    enabled = ready,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_mic), contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Start", style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
private fun LogCard(log: List<LogLine>) {
    val context = LocalContext.current
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            log.takeLast(30).forEach { line ->
                val (label, color) = when (line.who) {
                    Who.YOU -> "You" to MaterialTheme.colorScheme.primary
                    Who.SAATHI -> "Saathi" to Color(0xFF00A86B)
                    Who.ACTION -> "Did" to Color(0xFFF57C00)
                    Who.INFO -> "Note" to MaterialTheme.colorScheme.onSurfaceVariant
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = color,
                        modifier = Modifier
                            .width(48.dp)
                            .padding(top = 2.dp),
                    )
                    Text(line.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                }
            }
            // The whole log, not only the lines shown, so a session that went wrong can be passed on.
            TextButton(onClick = {
                val text = log.joinToString("\n") { "${it.who.name}: ${it.text}" }
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Saathi log", text))
            }) { Text("Copy log") }
        }
    }
}

@Composable
private fun StepCard(
    title: String,
    body: String,
    done: Boolean,
    content: @Composable () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(if (done) Color(0xFF00A86B) else MaterialTheme.colorScheme.outlineVariant),
                ) {
                    if (done) {
                        Icon(
                            painterResource(R.drawable.ic_check),
                            contentDescription = "Done",
                            tint = Color.White,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            content()
        }
    }
}
