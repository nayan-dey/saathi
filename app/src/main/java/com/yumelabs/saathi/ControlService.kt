package com.yumelabs.saathi

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
 * The accessibility service: Saathi's eyes and hands. It takes pictures of the screen, reads
 * what is on it, and performs taps, swipes, typing and system keys. It does nothing by itself;
 * [SessionService] calls it while a session is running.
 */
class ControlService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val shotExecutor = Executors.newSingleThreadExecutor()
    private val shotMutex = Mutex()
    private var lastShotAt = 0L
    private var bubbleJob: Job? = null
    private var bubble: ImageView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        SessionState.controlConnected.value = true
        bubbleJob?.cancel()
        bubbleJob = scope.launch { SessionState.phase.collect { renderBubble(it) } }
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
        removeBubble()
        if (instance === this) instance = null
        SessionState.controlConnected.value = false
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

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
                    lines.append("[$x,$y] $kind")
                    if (name.isNotEmpty()) lines.append(" \"").append(name).append('"')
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

    /** Returns null when the text went in, otherwise a sentence saying why not. */
    fun typeText(text: String, replace: Boolean): String? {
        val field = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: return "No text field has the cursor. Tap the field first."
        if (!field.isEditable) return "The focused item is not a text field. Tap the field first."
        if (field.isPassword) return "This is a password field. Ask the user to type it themselves."
        val existing = if (replace || field.isShowingHintText) "" else field.text?.toString().orEmpty()
        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, existing + text)
        }
        return if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) null
        else "The app did not accept the text."
    }

    fun pressEnter(): Boolean {
        val field = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        return field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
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

    /** Opens the best match for [name]. Returns the name of the app opened, or null. */
    fun openApp(name: String): String? {
        val wanted = name.trim()
        if (wanted.isEmpty()) return null
        val apps = launchableApps()
        val match = apps.firstOrNull { it.second.equals(wanted, ignoreCase = true) }
            ?: apps.firstOrNull { it.first.equals(wanted, ignoreCase = true) }
            ?: apps.firstOrNull { it.first.startsWith(wanted, ignoreCase = true) }
            ?: apps.firstOrNull { it.first.contains(wanted, ignoreCase = true) }
            ?: return null
        val launch = packageManager.getLaunchIntentForPackage(match.second) ?: return null
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(launch)
            match.first
        } catch (_: Exception) {
            null
        }
    }

    // ---- The floating stop button ----

    private fun renderBubble(phase: Phase) {
        if (phase == Phase.IDLE) {
            removeBubble()
            return
        }
        val color = when (phase) {
            Phase.SPEAKING -> 0xFF00A86B.toInt()
            Phase.ACTING -> 0xFFF57C00.toInt()
            Phase.CONNECTING -> 0xFF6B7280.toInt()
            else -> 0xFF1B4DFF.toInt()
        }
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
                setColor(0xFF1B4DFF.toInt())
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
    }
}
