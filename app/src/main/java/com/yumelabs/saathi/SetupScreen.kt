package com.yumelabs.saathi

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Everything Plato needs before it can start (a Gemini key, the microphone, phone control),
 * plus the few choices the user has.
 */
@Composable
fun SetupScreen(
    apiKey: String,
    onApiKeyChange: (String) -> Unit,
    micGranted: Boolean,
    notificationsGranted: Boolean,
    controlOn: Boolean,
    sessionActive: Boolean,
    onPermissionResult: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val scope = rememberCoroutineScope()

    var model by remember { mutableStateOf(prefs.model) }
    var showKey by remember { mutableStateOf(false) }
    var liveModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var modelNote by remember { mutableStateOf<String?>(null) }
    var captions by remember { mutableStateOf(prefs.captions) }
    var copied by remember { mutableStateOf(false) }
    var showGuide by remember { mutableStateOf(Demo.guideOpen) }
    var pasteNote by remember { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        onPermissionResult()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, end = 16.dp, top = 6.dp),
        ) {
            IconButton(onClick = onBack) {
                Icon(painterResource(R.drawable.ic_back), contentDescription = "Back")
            }
            Text("Setup", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }

        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            StepCard(
                number = 1,
                title = "Gemini API key",
                body = "Plato talks to Google Gemini with your own key. A key is free to create, needs no payment " +
                    "details, and is stored encrypted on this phone only.",
                done = apiKey.isNotBlank(),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { context.openSettings(Intent.ACTION_VIEW, Uri.parse(KEY_PAGE)) }) {
                        Text("Get a key")
                    }
                    OutlinedButton(
                        enabled = !sessionActive,
                        onClick = {
                            val pasted = context.clipboardText()
                            // A key is one unbroken run of letters, digits, dashes and underscores.
                            if (pasted.length in 20..200 && pasted.none { it.isWhitespace() }) {
                                onApiKeyChange(pasted)
                                pasteNote = "Pasted. Tap Check key to make sure it works."
                            } else {
                                pasteNote = "The clipboard does not hold a key. Copy the key on Google's page first."
                            }
                        },
                    ) { Text("Paste key") }
                }
                pasteNote?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "On Jio's 18-month Google AI Pro plan? It works here too. Sign in with the Google account " +
                            "your plan is on when you get the key.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
                TextButton(onClick = { showGuide = !showGuide }) {
                    Text(if (showGuide) "Hide the steps" else "Show me where to click")
                }
                AnimatedVisibility(visible = showGuide) { KeyGuide() }
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { onApiKeyChange(it.trim()) },
                    label = { Text("API key") },
                    singleLine = true,
                    enabled = !sessionActive,
                    shape = RoundedCornerShape(14.dp),
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = {
                        model = it.trim()
                        prefs.model = model
                    },
                    label = { Text("Model") },
                    singleLine = true,
                    enabled = !sessionActive,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Hide key" else "Show key") }
                    TextButton(
                        enabled = apiKey.isNotBlank() && !sessionActive,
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
                }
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
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = !sessionActive) {
                                model = name
                                prefs.model = name
                            }
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                    )
                }
            }

            StepCard(number = 2, title = "Microphone", body = "So Plato can hear you.", done = micGranted) {
                if (!micGranted) {
                    FilledTonalButton(onClick = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }) {
                        Text("Allow microphone")
                    }
                }
            }

            StepCard(
                number = 3,
                title = "Phone control",
                body = if (controlOn) {
                    "Plato can see the screen and tap, swipe and type while a session runs."
                } else {
                    "Open Accessibility, then Installed apps, then Plato phone control, and switch it on. " +
                        "If the switch is greyed out, open App info, tap the three dots at the top right and " +
                        "choose Allow restricted settings, then try again."
                },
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

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationsGranted) {
                StepCard(
                    number = 4,
                    title = "Notification (optional)",
                    body = "Shows a Stop button in the notification shade while a session runs.",
                    done = false,
                ) {
                    FilledTonalButton(onClick = { permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                        Text("Allow notifications")
                    }
                }
            }

            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Live captions", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Show what Plato hears, says and does in a small strip at the top of the screen " +
                                "while you are in other apps.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.size(12.dp))
                    Switch(
                        checked = captions,
                        onCheckedChange = {
                            captions = it
                            prefs.captions = it
                        },
                    )
                }
            }

            SectionCard {
                Text("If something goes wrong", style = MaterialTheme.typography.titleMedium)
                Text(
                    "The log of the last session shows every step Plato took and why any of them failed.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FilledTonalButton(onClick = {
                    val text = SessionState.log.value.joinToString("\n") { "${it.who.name}: ${it.text}" }
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("Plato log", text.ifEmpty { "The log is empty." }))
                    copied = true
                }) { Text(if (copied) "Copied" else "Copy log") }
            }

            Text(
                "While a session runs, your voice and pictures of your screen go to Google Gemini. " +
                    "On a free key Google may use them to improve its products, so stop the session before opening " +
                    "banking apps, passwords or private chats. A session ends by itself after 10 minutes.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** Where Google hands out Gemini API keys. */
private const val KEY_PAGE = "https://aistudio.google.com/api-keys"

/** The steps on Google's page, in the order a first-time user meets them. */
private val KEY_STEPS = listOf(
    "Tap Get a key above. Google AI Studio opens in your browser on its API Keys page.",
    "Sign in with your Google account. On the Jio plan, use the account the plan is on.",
    "The first time, Google asks you to accept its Terms of Service. Accept, and it creates a project and a " +
        "key for you by itself.",
    "If no key is listed, tap Create API key, choose the project it offers and confirm.",
    "Tap the key in the list and copy it.",
    "Come back to Plato and tap Paste key.",
    "Tap Check key and find models. Plato tells you whether the key works.",
)

@Composable
private fun KeyGuide() {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        KEY_STEPS.forEachIndexed { index, step ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "${index + 1}",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 1.dp),
                )
                Text(step, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            }
        }
        Text(
            "The free key is all Plato needs, with or without a Google plan. Google AI Pro members, including " +
                "those on the Jio plan, can also claim monthly API credits in AI Studio under Claim monthly " +
                "credits. Those need billing set up and only count on a paid key.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "Keep the key to yourself. Anyone who has it can use your Gemini allowance.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun Context.clipboardText(): String {
    val clip = getSystemService(ClipboardManager::class.java)?.primaryClip ?: return ""
    if (clip.itemCount == 0) return ""
    return clip.getItemAt(0).coerceToText(this)?.toString()?.trim().orEmpty()
}

private fun Context.openSettings(action: String, data: Uri? = null) {
    val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (data != null) intent.data = data
    runCatching { startActivity(intent) }
}

@Composable
private fun SectionCard(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            content()
        }
    }
}

/** One thing to set up. The badge shows the step number until it is done, then a tick. */
@Composable
private fun StepCard(
    number: Int,
    title: String,
    body: String,
    done: Boolean,
    content: @Composable () -> Unit,
) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(if (done) phaseColor(Phase.SPEAKING) else MaterialTheme.colorScheme.surfaceContainerHighest),
            ) {
                if (done) {
                    Icon(
                        painterResource(R.drawable.ic_check),
                        contentDescription = "Done",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                } else {
                    Text(
                        number.toString(),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        }
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}
