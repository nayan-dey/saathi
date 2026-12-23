package com.yumelabs.saathi

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Requests offered on an empty screen. Tapping one starts a session with it. */
private val SUGGESTIONS = listOf(
    "Open YouTube and search for lo-fi music",
    "What is on my screen right now?",
    "Open Settings and turn on dark mode",
)

/**
 * The main screen: the circle that starts and stops a session, the conversation as it happens,
 * and a box for typing a request instead of saying it.
 */
@Composable
fun HomeScreen(ready: Boolean, stepsLeft: Int, onOpenSetup: () -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val phase by SessionState.phase.collectAsStateWithLifecycle()
    val log by SessionState.log.collectAsStateWithLifecycle()
    val error by SessionState.error.collectAsStateWithLifecycle()
    val active = phase != Phase.IDLE
    var draft by rememberSaveable { mutableStateOf("") }

    fun start(firstRequest: String? = null) {
        if (!ready) return onOpenSetup()
        SessionState.error.value = null
        SessionService.start(context, firstRequest)
    }

    fun send() {
        val text = draft.trim()
        if (text.isEmpty()) return
        if (active) SessionService.instance?.sendText(text) else start(text)
        if (active || ready) draft = ""
        focus.clearFocus()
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
                .padding(start = 22.dp, end = 10.dp, top = 6.dp),
        ) {
            Text(
                "Plato",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onOpenSetup) {
                Icon(
                    painterResource(R.drawable.ic_settings),
                    contentDescription = "Setup",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (!ready && !active) SetupBanner(stepsLeft, onOpenSetup)

        Stage(
            phase = phase,
            ready = ready,
            error = error,
            compact = log.isNotEmpty(),
            onOrb = { if (active) SessionService.stop() else start() },
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            if (log.isEmpty()) Suggestions(onPick = { start(it) }) else Conversation(log)
        }

        InputBar(draft = draft, onChange = { draft = it }, onSend = { send() })
    }
}

@Composable
private fun SetupBanner(stepsLeft: Int, onOpenSetup: () -> Unit) {
    Surface(
        onClick = onOpenSetup,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Finish setup", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    if (stepsLeft == 1) "1 step left before Plato can start" else "$stepsLeft steps left before Plato can start",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text("Open", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** The circle with one line under it saying what is happening, and one saying what to do. */
@Composable
private fun Stage(phase: Phase, ready: Boolean, error: String?, compact: Boolean, onOrb: () -> Unit) {
    val active = phase != Phase.IDLE
    val diameter by animateDpAsState(if (compact) 136.dp else 216.dp, label = "orb size")
    val title = when (phase) {
        Phase.IDLE -> if (ready) "Tap to talk" else "Not set up yet"
        Phase.CONNECTING -> "Connecting"
        Phase.LISTENING -> "Listening"
        Phase.SPEAKING -> "Speaking"
        Phase.ACTING -> "Working on your phone"
    }
    val hint = when {
        active -> "Tap the circle to stop"
        ready -> "Plato sees your screen and does the tapping"
        else -> "Tap the circle to finish setup"
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
    ) {
        Orb(phase = phase, enabled = ready, diameter = diameter, onClick = onOrb)
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(2.dp))
        Text(
            hint,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (error != null && !active) {
            Spacer(Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                contentColor = MaterialTheme.colorScheme.error,
            ) {
                Text(
                    error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun Suggestions(onPick: (String) -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            "Try saying",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp),
        )
        SUGGESTIONS.forEach { suggestion ->
            Surface(
                onClick = { onPick(suggestion) },
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    suggestion,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                )
            }
        }
    }
}

/** The conversation, newest at the bottom, following along as words arrive. */
@Composable
private fun Conversation(log: List<LogLine>) {
    val list = rememberLazyListState()
    val lastLength = log.lastOrNull()?.text?.length ?: 0
    LaunchedEffect(log.size, lastLength) {
        if (log.isNotEmpty()) list.scrollToItem(log.lastIndex)
    }
    LazyColumn(
        state = list,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(log) { line -> LineRow(line) }
    }
}

@Composable
private fun LineRow(line: LogLine) {
    when (line.who) {
        Who.YOU -> Bubble(
            text = line.text,
            mine = true,
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        )

        Who.PLATO -> Bubble(
            text = line.text,
            mine = false,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
        )

        // What Plato did on the phone: a quiet line with a dot, not a bubble.
        Who.ACTION -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(start = 8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(phaseColor(Phase.ACTING)),
            )
            Text(
                line.text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Who.INFO -> Text(
            line.text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun Bubble(text: String, mine: Boolean, color: Color, contentColor: Color) {
    val shape = if (mine) RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp) else RoundedCornerShape(20.dp, 20.dp, 20.dp, 6.dp)
    Row(
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Surface(shape = shape, color = color, contentColor = contentColor, modifier = Modifier.widthIn(max = 300.dp)) {
            Text(
                text,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun InputBar(draft: String, onChange: (String) -> Unit, onSend: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp),
    ) {
        TextField(
            value = draft,
            onValueChange = onChange,
            placeholder = { Text("Or type a request") },
            maxLines = 3,
            shape = RoundedCornerShape(26.dp),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
            ),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                imeAction = ImeAction.Send,
            ),
            keyboardActions = KeyboardActions(onSend = { onSend() }),
            modifier = Modifier.weight(1f),
        )
        FilledIconButton(
            onClick = onSend,
            enabled = draft.isNotBlank(),
            modifier = Modifier.size(52.dp),
        ) {
            Icon(painterResource(R.drawable.ic_send), contentDescription = "Send")
        }
    }
}
