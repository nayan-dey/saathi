package com.yumelabs.saathi

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.IBinder
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * One voice session. It connects to Gemini, streams the microphone and pictures of the screen
 * up, plays the reply, and runs the actions Gemini asks for through [ControlService].
 * It is a foreground service so the session keeps going while the user is in other apps.
 */
class SessionService : Service(), GeminiLive.Listener {

    private class ToolCall(val id: String, val name: String, val args: JSONObject)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val toolCalls = Channel<ToolCall>(Channel.UNLIMITED)
    private val pendingTools = AtomicInteger(0)
    private val cancelledTools: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    private val frameMutex = Mutex()
    private val begun = AtomicBoolean(false)
    private val ended = AtomicBoolean(false)

    @Volatile private var live: GeminiLive? = null
    @Volatile private var audio: AudioIo? = null

    /** A request typed before the session existed. Sent as soon as Gemini has seen the screen. */
    @Volatile private var firstRequest: String? = null
    private var lastFrameHash = 0
    private var lastFrameAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            end(null)
            return START_NOT_STICKY
        }
        // Android wants the notification up after every start request, before anything can fail.
        try {
            startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } catch (e: Exception) {
            begun.set(true)
            end("Android did not let the session start: ${e.message ?: e.javaClass.simpleName}")
            return START_NOT_STICKY
        }
        if (ended.get()) {
            // A start request reached a session that is already shutting down.
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
            return START_NOT_STICKY
        }
        val typed = intent?.getStringExtra(EXTRA_REQUEST)?.trim().orEmpty()
        if (begun.compareAndSet(false, true)) {
            firstRequest = typed.ifEmpty { null }
            begin()
        } else if (typed.isNotEmpty()) {
            sendText(typed)
        }
        return START_NOT_STICKY
    }

    private fun begin() {
        val prefs = Prefs(this)
        val apiKey = prefs.apiKey
        when {
            apiKey.isBlank() -> return end("Add your Gemini API key first.")
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                return end("Plato needs the microphone permission.")
            ControlService.instance == null ->
                return end("Turn on \"Plato phone control\" in Accessibility settings first.")
        }
        SessionState.startFresh()
        SessionState.phase.value = Phase.CONNECTING
        SessionState.line(Who.INFO, "Connecting to ${prefs.model}")

        scope.launch {
            for (call in toolCalls) handleTool(call)
        }
        val connection = GeminiLive(apiKey, prefs.model, this)
        live = connection
        connection.connect()
    }

    // ---- Events from Gemini (network thread) ----

    override fun onReady() {
        scope.launch {
            val io = AudioIo(this@SessionService)
            if (!io.start { pcm -> live?.sendAudio(pcm) }) {
                end("The microphone could not be opened. Another app may be using it.")
                return@launch
            }
            audio = io
            if (ended.get()) {
                io.stop()
                return@launch
            }
            SessionState.phase.value = Phase.LISTENING
            SessionState.line(Who.INFO, if (firstRequest == null) "Connected. Say what you want done." else "Connected.")

            launch {
                pushFrame(force = true)
                firstRequest?.let { request ->
                    firstRequest = null
                    sendText(request)
                }
                while (isActive) {
                    delay(FRAME_PAUSE_MS)
                    pushFrame(force = false)
                }
            }
            launch {
                delay(MAX_SESSION_MS)
                SessionState.line(Who.INFO, "Session ended after 10 minutes.")
                end(null)
            }
        }
    }

    override fun onAudio(pcm: ByteArray) {
        audio?.play(pcm)
        if (SessionState.phase.value == Phase.LISTENING) SessionState.phase.value = Phase.SPEAKING
    }

    override fun onInterrupted() {
        // Shown in the log because a noise that cuts Plato off mid-task looks like it giving up.
        if (SessionState.phase.value != Phase.LISTENING) SessionState.line(Who.INFO, "Heard something and paused.")
        audio?.interrupt()
        SessionState.endTurn()
        if (SessionState.phase.value == Phase.SPEAKING) SessionState.phase.value = Phase.LISTENING
    }

    override fun onTurnComplete() {
        SessionState.endTurn()
        if (SessionState.phase.value == Phase.SPEAKING) SessionState.phase.value = Phase.LISTENING
    }

    override fun onHeard(text: String) = SessionState.speech(Who.YOU, text)

    override fun onSaid(text: String) = SessionState.speech(Who.PLATO, text)

    override fun onToolCall(id: String, name: String, args: JSONObject) {
        pendingTools.incrementAndGet()
        toolCalls.trySend(ToolCall(id, name, args))
    }

    override fun onToolCancelled(ids: List<String>) {
        SessionState.line(Who.INFO, "Gemini cancelled an action it had asked for.")
        cancelledTools.addAll(ids.filter { it.isNotEmpty() })
    }

    override fun onNotice(text: String) = SessionState.line(Who.INFO, text)

    override fun onClosed(reason: String) = end(reason)

    // ---- Screen pictures ----

    /**
     * Sends a picture of the screen. An unchanged screen is sent only every few seconds, which
     * saves data and free-tier quota. [force] sends it regardless, used right after an action.
     */
    private suspend fun pushFrame(force: Boolean) = frameMutex.withLock {
        val control = ControlService.instance ?: return@withLock
        val connection = live ?: return@withLock
        val jpeg = control.screenshotJpeg() ?: return@withLock
        val hash = jpeg.contentHashCode()
        val now = SystemClock.uptimeMillis()
        if (!force && hash == lastFrameHash && now - lastFrameAt < UNCHANGED_RESEND_MS) return@withLock
        if (connection.sendFrame(jpeg)) {
            lastFrameHash = hash
            lastFrameAt = now
        }
    }

    // ---- Actions ----

    private suspend fun handleTool(call: ToolCall) {
        try {
            if (cancelledTools.remove(call.id)) return
            SessionState.phase.value = Phase.ACTING
            val result = try {
                runTool(call.name, call.args)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure("The action failed: ${e.message ?: e.javaClass.simpleName}")
            }
            result.optString("error").takeIf { it.isNotEmpty() }?.let { SessionState.line(Who.INFO, "Did not work: $it") }
            if (!cancelledTools.remove(call.id)) live?.sendToolResponse(call.id, call.name, result)
        } finally {
            if (pendingTools.decrementAndGet() <= 0 && SessionState.phase.value == Phase.ACTING) {
                SessionState.phase.value = Phase.LISTENING
            }
        }
    }

    private fun success(note: String = "done") = JSONObject().put("result", note)

    private fun failure(reason: String) = JSONObject().put("error", reason)

    /** An action's outcome as a result for the model. [done] is what to say when it simply worked. */
    private fun result(outcome: ControlService.Outcome, done: String = "done"): JSONObject = when {
        !outcome.ok -> failure(outcome.note ?: "Android did not perform the action.")
        outcome.note != null -> success(if (done == "done") outcome.note else "$done ${outcome.note}")
        else -> success(done)
    }

    /**
     * Waits for the screen to settle after an action, then gives Gemini the new screen twice over:
     * as a picture, and as text inside the action's own result. The text matters most. Without it
     * the model can decide its next step from a picture taken before the new screen appeared, and
     * then it either stops or repeats the action.
     */
    private suspend fun afterAction(result: JSONObject, expectedPackage: String? = null): JSONObject {
        val control = ControlService.instance ?: return result
        control.waitUntilSettled(expectedPackage, if (expectedPackage != null) 4_000L else 3_000L)
        pushFrame(force = true)
        return result.put("screen_now", control.describeScreen(maxNodes = SCREEN_NOW_ITEMS))
    }

    private suspend fun runTool(name: String, args: JSONObject): JSONObject {
        val control = ControlService.instance
            ?: return failure("Phone control is switched off. Ask the user to turn it on in Accessibility settings.")
        val (width, height) = control.screenSize()

        fun pixelX(key: String) = (args.optDouble(key, -1.0).coerceIn(0.0, 1000.0) / 1000.0 * width).toFloat().coerceIn(1f, width - 1f)
        fun pixelY(key: String) = (args.optDouble(key, -1.0).coerceIn(0.0, 1000.0) / 1000.0 * height).toFloat().coerceIn(1f, height - 1f)
        fun missing(vararg keys: String) = keys.firstOrNull { !args.has(it) }

        return when (name) {
            Tools.TAP -> {
                missing("x", "y")?.let { return failure("Missing $it.") }
                val long = args.optBoolean("long_press", false)
                SessionState.line(Who.ACTION, "${if (long) "Long press" else "Tap"} at ${args.optInt("x")}, ${args.optInt("y")}")
                afterAction(result(control.tap(pixelX("x"), pixelY("y"), long)))
            }

            Tools.TAP_TEXT -> {
                val text = args.optString("text").trim()
                if (text.isEmpty()) return failure("Missing text.")
                val found = control.findText(text)
                    ?: return failure("Nothing on screen shows \"$text\". Pick an item from screen_now, or scroll.")
                        .put("screen_now", control.describeScreen(maxNodes = SCREEN_NOW_ITEMS))
                SessionState.line(Who.ACTION, "Tap \"${found.name.take(40)}\"")
                val outcome = control.tap(
                    found.area.exactCenterX(), found.area.exactCenterY(), false, found.node, floating = found.floatingIn != null,
                )
                // Saying where the item was keeps the model from mistaking a notification for part of the app.
                val where = found.floatingIn?.let { " That item is not in the app itself. $it is floating over the app and it is on that." }.orEmpty()
                afterAction(result(outcome, "Tapped \"${found.name.take(80)}\".$where"))
            }

            Tools.SWIPE -> {
                missing("from_x", "from_y", "to_x", "to_y")?.let { return failure("Missing $it.") }
                SessionState.line(Who.ACTION, "Swipe")
                afterAction(result(control.swipe(pixelX("from_x"), pixelY("from_y"), pixelX("to_x"), pixelY("to_y"))))
            }

            Tools.SCROLL -> {
                val direction = args.optString("direction")
                val midY = height / 2f
                val reachX = width * 0.30f
                val reachY = height * 0.25f
                if (direction !in Tools.DIRECTIONS) return failure("direction must be up, down, left or right.")
                // The drag runs down the middle of the screen, unless something floating there would
                // take it. Then it runs down one side instead.
                val startY = when (direction) {
                    "down" -> midY + reachY
                    "up" -> midY - reachY
                    else -> midY
                }
                val midX = listOf(0.5f, 0.3f, 0.7f).map { width * it }.let { columns ->
                    if (direction == "left" || direction == "right") columns.first()
                    else columns.firstOrNull { !control.isCovered(it, startY) } ?: columns.first()
                }
                // Seeing what is further down means dragging the content up, and so on.
                val outcome = when (direction) {
                    "down" -> control.swipe(midX, midY + reachY, midX, midY - reachY)
                    "up" -> control.swipe(midX, midY - reachY, midX, midY + reachY)
                    "right" -> control.swipe(midX + reachX, midY, midX - reachX, midY)
                    else -> control.swipe(midX - reachX, midY, midX + reachX, midY)
                }
                SessionState.line(Who.ACTION, "Scroll $direction")
                afterAction(result(outcome))
            }

            Tools.TYPE_TEXT -> {
                val text = args.optString("text")
                if (text.isEmpty()) return failure("Missing text.")
                SessionState.line(Who.ACTION, "Type \"${text.take(60)}\"")
                val problem = control.typeText(text, args.optBoolean("replace", false))
                if (problem != null) return failure(problem)
                if (args.optBoolean("submit", false)) {
                    delay(250)
                    if (!control.pressEnter()) {
                        return afterAction(success("Typed, but this field has no enter key. Tap the search or send button."))
                    }
                }
                afterAction(success())
            }

            Tools.PRESS_KEY -> {
                val key = args.optString("key")
                if (key !in Tools.KEYS) return failure("key must be one of ${Tools.KEYS.joinToString()}.")
                SessionState.line(Who.ACTION, "Press $key")
                afterAction(if (control.pressKey(key)) success() else failure("Could not press $key here."))
            }

            Tools.OPEN_APP -> {
                val wanted = args.optString("name")
                val opened = control.openApp(wanted)
                if (opened == null) {
                    // Nothing matched the whole name, so offer apps that share its first word.
                    val firstWord = wanted.trim().substringBefore(' ')
                    val close = if (firstWord.isEmpty()) emptyList() else control.findApps(firstWord).map { it.first }.take(8)
                    return failure(
                        if (close.isEmpty()) {
                            "No installed app is called \"$wanted\". Some built-in apps have no icon and " +
                                "cannot be opened this way. Use list_apps to see what is installed."
                        } else {
                            "Could not open \"$wanted\". Similar apps: ${close.joinToString()}."
                        }
                    )
                }
                SessionState.line(Who.ACTION, "Open ${opened.first}")
                afterAction(success("Opened ${opened.first}. Now carry on with the rest of the request."), opened.second)
            }

            Tools.LIST_APPS -> {
                val query = args.optString("query").trim()
                val names = control.findApps(query).map { it.first }.take(60)
                success(if (names.isEmpty()) "No apps match." else names.joinToString())
            }

            Tools.READ_SCREEN -> {
                SessionState.line(Who.ACTION, "Read the screen")
                success(control.describeScreen())
            }

            else -> failure("Unknown action $name.")
        }
    }

    // ---- From the app screen ----

    fun sendText(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        audio?.interrupt()
        SessionState.line(Who.YOU, clean)
        live?.sendText(clean)
    }

    // ---- Ending ----

    /** Ends the session once. [problem] is shown to the user as the reason, or null for a normal stop. */
    fun end(problem: String?) {
        if (!ended.compareAndSet(false, true)) return
        if (problem != null) {
            SessionState.error.value = problem
            SessionState.line(Who.INFO, problem)
        }
        SessionState.endTurn()
        SessionState.phase.value = Phase.IDLE
        live?.close()
        live = null
        toolCalls.close()
        scope.cancel()
        val io = audio
        audio = null
        io?.stop()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        end(null)
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, SessionService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stop),
                    getString(R.string.notification_stop),
                    stop,
                ).build()
            )
            .build()
    }

    companion object {
        private const val ACTION_STOP = "com.yumelabs.saathi.STOP"
        private const val EXTRA_REQUEST = "request"
        private const val CHANNEL_ID = "session"
        private const val NOTIFICATION_ID = 1
        private const val FRAME_PAUSE_MS = 250L // on top of the one second Android enforces between screenshots
        private const val UNCHANGED_RESEND_MS = 5_000L
        private const val SCREEN_NOW_ITEMS = 45
        private const val MAX_SESSION_MS = 10 * 60 * 1000L

        /** The running session, or null. */
        @Volatile
        var instance: SessionService? = null
            private set

        /** Starts a session. [firstRequest] is a typed request to act on straight away, if any. */
        fun start(context: Context, firstRequest: String? = null) {
            val intent = Intent(context, SessionService::class.java)
            if (!firstRequest.isNullOrBlank()) intent.putExtra(EXTRA_REQUEST, firstRequest)
            context.startForegroundService(intent)
        }

        fun stop() {
            instance?.end(null)
        }
    }
}
