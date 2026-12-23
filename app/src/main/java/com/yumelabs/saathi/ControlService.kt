package com.yumelabs.saathi

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.InputMethod
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The accessibility service: Plato's eyes and hands. It takes pictures of the screen, reads
 * what is on it, and performs taps, swipes, typing and system keys. It does nothing by itself;
 * [SessionService] calls it while a session is running.
 */
class ControlService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val shotExecutor = Executors.newSingleThreadExecutor()
    private val shotMutex = Mutex()
    private var lastShotAt = 0L
    private var bubbleJob: Job? = null
    private var captionJob: Job? = null

    /** True while Plato's own screen is in front, where the floating button and caption only get in the way. */
    private var inPlato = false
    private var caption: TextView? = null
    private var bubble: ImageView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        SessionState.controlConnected.value = true
        bubbleJob?.cancel()
        bubbleJob = scope.launch {
            SessionState.phase.collect {
                inPlato = foregroundPackage() == packageName
                renderBubble(it)
            }
        }
        captionJob?.cancel()
        captionJob = scope.launch {
            // Each new or growing line is shown, then cleared once nothing has changed for a while.
            SessionState.log.collectLatest { lines ->
                val line = lines.lastOrNull()
                // Inside Plato itself the same words are already on screen as the conversation.
                inPlato = foregroundPackage() == packageName
                if (line == null || inPlato || SessionState.phase.value == Phase.IDLE || !Prefs(this@ControlService).captions) {
                    removeCaption()
                } else {
                    showCaption(line)
                    delay(CAPTION_STAYS_MS)
                    removeCaption()
                }
            }
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        scope.cancel()
        shotExecutor.shutdown()
        super.onDestroy()
    }

    private fun disconnect() {
        bubbleJob?.cancel()
        bubbleJob = null
        captionJob?.cancel()
        captionJob = null
        removeBubble()
        removeCaption()
        if (instance === this) instance = null
        SessionState.controlConnected.value = false
    }

    /** The only events asked for are changes of window, which is when the app in front can change. */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) syncOverlays()
    }

    /** Shows or hides the floating button and caption to match the app that is in front now. */
    private fun syncOverlays() {
        val now = foregroundPackage() == packageName
        if (now == inPlato) return
        inPlato = now
        renderBubble(SessionState.phase.value)
        if (now) removeCaption()
    }

    override fun onInterrupt() = Unit

    // ---- Screen ----

    /** Width and height of the whole display in pixels, for the current rotation. */
    fun screenSize(): Pair<Int, Int> {
        val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        return bounds.width() to bounds.height()
    }

    /**
     * A JPEG picture of the screen, scaled so its longer side is at most [maxEdge] pixels.
     * Android allows about one screenshot a second, so calls wait their turn. Null when Android
     * refuses (for example on screens that block capture).
     */
    suspend fun screenshotJpeg(maxEdge: Int = 1280, quality: Int = 55): ByteArray? = shotMutex.withLock {
        val wait = lastShotAt + MIN_SHOT_GAP_MS - SystemClock.uptimeMillis()
        if (wait > 0) delay(wait)
        val bitmap = captureBitmap()
        lastShotAt = SystemClock.uptimeMillis()
        // A session takes a picture every second or so. Checking here as well means a missed
        // window event can never leave the stop button hidden for longer than that.
        scope.launch { syncOverlays() }
        if (bitmap == null) return@withLock null
        try {
            val scale = maxEdge.toFloat() / max(bitmap.width, bitmap.height)
            val scaled = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * scale).roundToInt().coerceAtLeast(1),
                    (bitmap.height * scale).roundToInt().coerceAtLeast(1),
                    true,
                )
            } else {
                bitmap
            }
            val out = ByteArrayOutputStream()
            val ok = scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (scaled !== bitmap) scaled.recycle()
            if (ok) out.toByteArray() else null
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun captureBitmap(): Bitmap? = suspendCancellableCoroutine { continuation ->
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, shotExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val buffer = screenshot.hardwareBuffer
                    val copy = try {
                        val hardware = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                        val software = hardware?.copy(Bitmap.Config.ARGB_8888, false)
                        hardware?.recycle()
                        software
                    } catch (_: Throwable) {
                        null
                    } finally {
                        buffer.close()
                    }
                    if (continuation.isActive) continuation.resume(copy) else copy?.recycle()
                }

                override fun onFailure(errorCode: Int) {
                    if (continuation.isActive) continuation.resume(null)
                }
            })
        } catch (_: Exception) {
            if (continuation.isActive) continuation.resume(null)
        }
    }

    /** The current screen as text: one line per button, field or label, with its 0..1000 position. */
    fun describeScreen(maxNodes: Int = 90): String {
        val root = rootInActiveWindow ?: return "The screen cannot be read right now."
        val (width, height) = screenSize()
        val lines = StringBuilder("App: ${root.packageName}\n")
        var count = 0
        val bounds = Rect()

        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || count >= maxNodes || depth > 40) return
            if (node.isVisibleToUser) {
                val text = if (node.isPassword) "" else node.text?.toString()?.trim().orEmpty().take(80)
                val label = node.contentDescription?.toString()?.trim().orEmpty().take(80)
                val name = text.ifEmpty { label }
                val actionable = node.isClickable || node.isEditable || node.isCheckable || node.isScrollable
                node.getBoundsInScreen(bounds)
                if ((actionable || name.isNotEmpty()) && !bounds.isEmpty && width > 0 && height > 0) {
                    val x = (bounds.exactCenterX() / width * 1000).roundToInt().coerceIn(0, 1000)
                    val y = (bounds.exactCenterY() / height * 1000).roundToInt().coerceIn(0, 1000)
                    val kind = node.className?.toString()?.substringAfterLast('.').orEmpty()
                    val traits = buildList {
                        if (node.isEditable) add(if (node.isPassword) "password field" else "text field")
                        if (node.isClickable) add("tappable")
                        if (node.isCheckable) add(if (node.isChecked) "on" else "off")
                        if (node.isScrollable) add("scrollable")
                        if (node.isFocused) add("has cursor")
                    }
                    // The name says more than the kind of view; the kind is kept only for unnamed items.
                    lines.append("[$x,$y] ")
                    if (name.isNotEmpty()) lines.append('"').append(name).append('"') else lines.append(kind)
                    if (traits.isNotEmpty()) lines.append(" (").append(traits.joinToString(", ")).append(')')
                    lines.append('\n')
                    count++
                }
            }
            for (index in 0 until node.childCount) visit(node.getChild(index), depth + 1)
        }

        visit(root, 0)
        if (count >= maxNodes) lines.append("(more items are not listed)\n")
        return lines.toString()
    }

    /** The package of the app that is in front right now, or null. */
    fun foregroundPackage(): String? = rootInActiveWindow?.packageName?.toString()

    /**
     * Waits until the screen has stopped changing after an action: two looks in a row that read
     * the same. With [expectedPackage] it also waits until that app is the one in front, since a
     * newly opened app takes a moment to appear. Gives up after [maxMs], because a playing video
     * or a ticking clock never settles.
     */
    suspend fun waitUntilSettled(expectedPackage: String? = null, maxMs: Long = 3_000L) {
        val deadline = SystemClock.uptimeMillis() + maxMs
        delay(350)
        var last = describeScreen(maxNodes = 40)
        while (SystemClock.uptimeMillis() < deadline) {
            delay(250)
            val now = describeScreen(maxNodes = 40)
            val inFront = expectedPackage == null || foregroundPackage() == expectedPackage
            // A screen that cannot be read yet is mid-change, however alike two failed reads look.
            if (now == last && inFront && rootInActiveWindow != null) return
            last = now
        }
    }

    /**
     * The visible item whose text or label best matches [wanted], as its place on screen and its
     * full name. Null when nothing matches. When several match equally, the one nearest the top
     * wins, which is the first result in a list.
     */
    fun findText(wanted: String): Pair<Rect, String>? {
        val query = wanted.trim().lowercase()
        val root = rootInActiveWindow
        if (query.isEmpty() || root == null) return null
        val (width, height) = screenSize()
        val bounds = Rect()
        var bestScore = 0
        var best: Pair<Rect, String>? = null
        var visited = 0

        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 40 || visited++ > 2000) return
            if (node.isVisibleToUser && !node.isPassword) {
                val text = node.text?.toString()?.trim().orEmpty()
                val label = node.contentDescription?.toString()?.trim().orEmpty()
                var score = max(textScore(text, query), textScore(label, query))
                // What was just typed into a search box also matches. The result below it is the target.
                if (node.isEditable) score /= 10
                if (score > bestScore) {
                    node.getBoundsInScreen(bounds)
                    if (!bounds.isEmpty && bounds.centerX() in 0 until width && bounds.centerY() in 0 until height) {
                        bestScore = score
                        best = Rect(bounds) to text.ifEmpty { label }
                    }
                }
            }
            for (index in 0 until node.childCount) visit(node.getChild(index), depth + 1)
        }

        visit(root, 0)
        return best
    }

    /** Exact match beats "starts with", which beats "contains". Shorter text wins within each. */
    private fun textScore(candidate: String, query: String): Int {
        if (candidate.isEmpty()) return 0
        val text = candidate.lowercase()
        val brevity = 200 - text.length.coerceAtMost(200)
        return when {
            text == query -> 3000
            text.startsWith(query) -> 2000 + brevity
            text.contains(query) -> 1000 + brevity
            else -> 0
        }
    }

    // ---- Actions ----

    suspend fun tap(x: Float, y: Float, longPress: Boolean): Boolean {
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x, y)
        }
        return gesture(path, if (longPress) 700L else 60L)
    }

    suspend fun swipe(fromX: Float, fromY: Float, toX: Float, toY: Float, durationMs: Long = 350L): Boolean {
        val path = Path().apply {
            moveTo(fromX, fromY)
            lineTo(toX, toY)
        }
        return gesture(path, durationMs)
    }

    private suspend fun gesture(path: Path, durationMs: Long): Boolean = suspendCancellableCoroutine { continuation ->
        val accepted = try {
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
            dispatchGesture(
                GestureDescription.Builder().addStroke(stroke).build(),
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (continuation.isActive) continuation.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (continuation.isActive) continuation.resume(false)
                    }
                },
                null,
            )
        } catch (_: Exception) {
            false
        }
        if (!accepted && continuation.isActive) continuation.resume(false)
    }

    /**
     * Returns null when the text went in, otherwise a sentence saying why not.
     * Adding text goes through the keyboard channel where Android offers one (13 and later), so
     * it lands at the cursor exactly as typing would. Replacing sets the field's whole text.
     */
    fun typeText(text: String, replace: Boolean): String? {
        val field = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val keyboard = keyboard()
        if (field?.isPassword == true || (field != null && isSecret(field.inputType)) ||
            isSecret(keyboard?.currentInputEditorInfo?.inputType ?: 0)
        ) {
            return "This is a password field. Ask the user to type it themselves."
        }
        val connection = keyboard?.currentInputConnection

        if (replace && field != null && field.isEditable && setText(field, text)) return null
        if (connection != null) {
            if (replace) connection.performContextMenuAction(android.R.id.selectAll)
            connection.commitText(text, 1, null)
            return null
        }
        if (field == null) return "No text field has the cursor. Tap the field first."
        if (!field.isEditable) return "The focused item is not a text field. Tap the field first."
        val existing = if (replace || field.isShowingHintText) "" else field.text?.toString().orEmpty()
        return if (setText(field, existing + text)) null else "The app did not accept the text."
    }

    private fun setText(field: AccessibilityNodeInfo, text: String): Boolean {
        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
    }

    /** The channel a keyboard uses to talk to the focused field, or null when nothing is being edited. */
    private fun keyboard(): InputMethod? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val method = try {
            inputMethod
        } catch (_: Exception) {
            null
        }
        return method?.takeIf { it.currentInputStarted }
    }

    /** Password fields of every kind: hidden, shown, on a web page, or a numeric PIN. */
    private fun isSecret(inputType: Int): Boolean {
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT ->
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    /** The keyboard's enter key: search, send, go, next, or a new line, whichever the field uses. */
    fun pressEnter(): Boolean {
        val field = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (field != null && field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) {
            return true
        }
        val keyboard = keyboard() ?: return false
        val connection = keyboard.currentInputConnection ?: return false
        val options = keyboard.currentInputEditorInfo?.imeOptions ?: 0
        val action = options and EditorInfo.IME_MASK_ACTION
        if (options and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0 &&
            action in EditorInfo.IME_ACTION_GO..EditorInfo.IME_ACTION_PREVIOUS
        ) {
            connection.performEditorAction(action)
            return true
        }
        val now = SystemClock.uptimeMillis()
        connection.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0))
        connection.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0))
        return true
    }

    fun pressKey(key: String): Boolean = when (key) {
        "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
        "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
        "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        "enter" -> pressEnter()
        else -> false
    }

    /** Every app with a launcher icon, as (name, package). */
    fun launchableApps(): List<Pair<String, String>> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(launcher, 0)
            .map { it.loadLabel(packageManager).toString() to it.activityInfo.packageName }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
    }

    /** Apps matching [query], best match first. An empty query gives every app. */
    fun findApps(query: String): List<Pair<String, String>> {
        val apps = launchableApps()
        if (query.isBlank()) return apps
        return apps.map { it to matchScore(it.first, it.second, query) }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<Pair<String, String>, Int>> { it.second }.thenBy { it.first.first.length })
            .map { it.first }
    }

    /**
     * How well an app fits what was asked for, 0 meaning not at all. Spoken names arrive in many
     * shapes ("whats app", "the YouTube app", "com.whatsapp"), so spaces and punctuation are
     * ignored and the package name is checked as well as the name under the icon.
     */
    private fun matchScore(label: String, packageName: String, wanted: String): Int {
        val query = wanted.trim().lowercase().removePrefix("the ").removeSuffix(" app").trim()
        if (query.isEmpty()) return 0
        val name = label.lowercase()
        val pkg = packageName.lowercase()
        val squashedQuery = query.filter { it.isLetterOrDigit() }
        val squashedName = name.filter { it.isLetterOrDigit() }
        return when {
            name == query || pkg == query -> 100
            squashedQuery.isEmpty() -> 0
            squashedName == squashedQuery -> 95
            name.startsWith(query) -> 85
            name.contains(query) -> 75
            squashedName.contains(squashedQuery) -> 65
            pkg.substringAfterLast('.') == squashedQuery -> 60
            pkg.filter { it.isLetterOrDigit() }.contains(squashedQuery) -> 45
            else -> 0
        }
    }

    /** Opens the best match for [name]. Returns the app opened as (name, package), or null. */
    fun openApp(name: String): Pair<String, String>? {
        val match = findApps(name).firstOrNull()?.takeIf { name.isNotBlank() } ?: return null
        val launch = packageManager.getLaunchIntentForPackage(match.second) ?: return null
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(launch)
            match
        } catch (_: Exception) {
            null
        }
    }

    // ---- The floating stop button ----

    private fun renderBubble(phase: Phase) {
        if (phase == Phase.IDLE || inPlato) {
            removeBubble()
            if (phase == Phase.IDLE) removeCaption()
            return
        }
        val color = phaseColor(phase).toArgb()
        val view = bubble ?: addBubble() ?: return
        (view.background as? GradientDrawable)?.setColor(color)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addBubble(): ImageView? {
        val windowManager = getSystemService(WindowManager::class.java)
        val density = resources.displayMetrics.density
        val size = (46 * density).roundToInt()
        val (screenWidth, screenHeight) = screenSize()

        val view = ImageView(this).apply {
            setImageResource(R.drawable.ic_stop)
            val inset = (11 * density).roundToInt()
            setPadding(inset, inset, inset, inset)
            contentDescription = getString(R.string.bubble_stop)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(phaseColor(Phase.LISTENING).toArgb())
                setStroke((1.5f * density).roundToInt(), 0xCCFFFFFF.toInt())
            }
            elevation = 6 * density
        }
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenWidth - size - (8 * density).roundToInt()
            y = (screenHeight * 0.30f).roundToInt()
        }

        // A tap stops the session. A drag moves the button out of the way.
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (dragging || abs(dx) > slop || abs(dy) > slop) {
                        dragging = true
                        params.x = startX + dx.roundToInt()
                        params.y = startY + dy.roundToInt()
                        runCatching { windowManager.updateViewLayout(view, params) }
                    }
                }
                MotionEvent.ACTION_UP -> if (!dragging) SessionService.stop()
            }
            true
        }

        return try {
            windowManager.addView(view, params)
            bubble = view
            bubbleParams = params
            view
        } catch (_: Exception) {
            null
        }
    }

    // ---- The strip of live text ----

    /**
     * Shows one line of the conversation over whatever app is open: the user's words as they are
     * recognised, Plato's reply, or the action being taken. Touches pass straight through it.
     */
    private fun showCaption(line: LogLine) {
        val (label, color) = when (line.who) {
            Who.YOU -> "You" to 0xFF9AA8FF.toInt()
            Who.PLATO -> "Plato" to 0xFF4FD6A3.toInt()
            Who.ACTION -> "Doing" to 0xFFF7B155.toInt()
            Who.INFO -> "Note" to 0xFFB5BAC6.toInt()
        }
        // The end of a long sentence is the part still being spoken, so that is what stays visible.
        val body = if (line.text.length > CAPTION_CHARS) "…" + line.text.takeLast(CAPTION_CHARS) else line.text
        val text = SpannableString("$label  $body").apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(color), 0, label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val view = caption ?: addCaption() ?: return
        view.text = text
    }

    private fun addCaption(): TextView? {
        val windowManager = getSystemService(WindowManager::class.java)
        val density = resources.displayMetrics.density
        val metrics = windowManager.maximumWindowMetrics
        val statusBar = metrics.windowInsets.getInsets(WindowInsets.Type.statusBars()).top

        val view = TextView(this).apply {
            setTextColor(0xFFF2F3F6.toInt())
            textSize = 14f
            maxLines = 3
            maxWidth = (metrics.bounds.width() * 0.86f).roundToInt()
            setLineSpacing(0f, 1.1f)
            val sideways = (16 * density).roundToInt()
            val upDown = (10 * density).roundToInt()
            setPadding(sideways, upDown, sideways, upDown)
            background = GradientDrawable().apply {
                cornerRadius = 20 * density
                setColor(0xEB14161B.toInt())
                setStroke(density.roundToInt().coerceAtLeast(1), 0x33FFFFFF)
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = statusBar + (8 * density).roundToInt()
        }
        return try {
            windowManager.addView(view, params)
            caption = view
            view
        } catch (_: Exception) {
            null
        }
    }

    private fun removeCaption() {
        val view = caption ?: return
        caption = null
        runCatching { getSystemService(WindowManager::class.java).removeView(view) }
    }

    private fun removeBubble() {
        val view = bubble ?: return
        bubble = null
        bubbleParams = null
        runCatching { getSystemService(WindowManager::class.java).removeView(view) }
    }

    companion object {
        /** The running service, or null while phone control is switched off in Android settings. */
        @Volatile
        var instance: ControlService? = null
            private set

        private const val MIN_SHOT_GAP_MS = 1_050L
        private const val CAPTION_STAYS_MS = 4_500L
        private const val CAPTION_CHARS = 150
    }
}
