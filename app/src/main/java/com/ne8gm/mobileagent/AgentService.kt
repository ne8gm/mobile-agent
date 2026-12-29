package com.ne8gm.mobileagent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.coroutines.resume

class ScreenElement(val index: Int, val node: AccessibilityNodeInfo, val bounds: Rect)

class Screen(
    val pkg: String,
    val text: String,
    val elements: List<ScreenElement>,
    val width: Int,
    val height: Int
)

class AgentService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: AgentService? = null
            private set

        /** UI callback for log lines (always invoked on the main thread). */
        var logListener: ((String) -> Unit)? = null
        val logBuffer = StringBuilder()
        private val mainHandler = Handler(Looper.getMainLooper())

        fun log(msg: String) {
            mainHandler.post {
                logBuffer.append(msg).append('\n')
                if (logBuffer.length > 30_000) logBuffer.delete(0, logBuffer.length - 20_000)
                logListener?.invoke(msg)
            }
        }

        private const val MAX_ELEMENTS = 220

        private val APP_ALIASES = mapOf(
            "whatsapp" to "com.whatsapp", "واتساب" to "com.whatsapp", "واتس" to "com.whatsapp",
            "whatsapp business" to "com.whatsapp.w4b",
            "telegram" to "org.telegram.messenger", "تليجرام" to "org.telegram.messenger",
            "youtube" to "com.google.android.youtube", "يوتيوب" to "com.google.android.youtube",
            "chrome" to "com.android.chrome", "gmail" to "com.google.android.gm",
            "maps" to "com.google.android.apps.maps", "google maps" to "com.google.android.apps.maps",
            "facebook" to "com.facebook.katana", "فيسبوك" to "com.facebook.katana",
            "messenger" to "com.facebook.orca", "instagram" to "com.instagram.android",
            "انستجرام" to "com.instagram.android", "tiktok" to "com.zhiliaoapp.musically",
            "x" to "com.twitter.android", "twitter" to "com.twitter.android",
            "spotify" to "com.spotify.music", "play store" to "com.android.vending",
            "settings" to "com.android.settings", "الإعدادات" to "com.android.settings"
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var overlay: LinearLayout? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var statusView: TextView? = null
    private var tts: TextToSpeech? = null

    val isRunning: Boolean get() = job?.isActive == true

    // ---------------------------------------------------------------- lifecycle

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                try { tts?.language = Locale("ar") } catch (_: Exception) {}
            }
        }
        log("✅ خدمة الوصول اتفعلت")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        scope.cancel()
        removeOverlay()
        tts?.shutdown()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- task control

    fun startTask(goal: String) {
        job?.cancel()
        job = scope.launch {
            showOverlay()
            try {
                Agent(this@AgentService).run(goal)
            } catch (e: CancellationException) {
                log("⏹ اتوقف")
                status("⏹ اتوقف")
            } catch (e: Exception) {
                finish(false, "حصل خطأ: ${e.message}")
            } finally {
                scope.launch {
                    delay(5000)
                    if (!isRunning) removeOverlay()
                }
            }
        }
    }

    fun stopTask() {
        job?.cancel()
    }

    fun finish(success: Boolean, message: String) {
        val icon = if (success) "✅" else "❌"
        log("$icon $message")
        status("$icon $message")
        if (Prefs(this).speak) {
            tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "agent_done")
        }
    }

    fun status(text: String) {
        statusView?.text = text
    }

    // ---------------------------------------------------------------- overlay

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun showOverlay() {
        if (overlay != null) return
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(4), dp(4))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#E60D1F1D"))
            }
        }
        val tv = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 2
            maxWidth = dp(260)
            text = "🤖 …"
        }
        val stop = TextView(this).apply {
            text = "■ وقّف"
            setTextColor(Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#F59E0B"))
            }
            setOnClickListener {
                if (isRunning) stopTask() else removeOverlay()
            }
        }
        root.addView(tv)
        root.addView(stop, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(8) })

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(2)
        }
        try {
            wm.addView(root, lp)
            overlay = root
            overlayParams = lp
            statusView = tv
        } catch (e: Exception) {
            log("overlay error: ${e.message}")
        }
    }

    private fun removeOverlay() {
        val v = overlay ?: return
        try {
            (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(v)
        } catch (_: Exception) {}
        overlay = null
        overlayParams = null
        statusView = null
    }

    /** Let injected gestures pass through the overlay. */
    private fun setOverlayTouchable(touchable: Boolean) {
        val v = overlay ?: return
        val lp = overlayParams ?: return
        lp.flags = if (touchable) lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        else lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        try {
            (getSystemService(WINDOW_SERVICE) as WindowManager).updateViewLayout(v, lp)
        } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- perception

    private fun screenSize(): Pair<Int, Int> {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    suspend fun readScreen(): Screen {
        val (w, h) = screenSize()
        var root: AccessibilityNodeInfo? = null
        for (i in 0 until 5) {
            root = rootInActiveWindow
            if (root != null) break
            delay(300)
        }
        if (root == null) return Screen("unknown", "(screen content not available)", emptyList(), w, h)

        val elements = mutableListOf<ScreenElement>()
        val sb = StringBuilder()
        walk(root, elements, sb)
        if (elements.isEmpty()) sb.append("(no readable elements – try the screenshot, wait, or scroll)")
        return Screen(root.packageName?.toString() ?: "unknown", sb.toString(), elements, w, h)
    }

    private fun walk(node: AccessibilityNodeInfo?, out: MutableList<ScreenElement>, sb: StringBuilder) {
        if (node == null || out.size >= MAX_ELEMENTS) return
        if (!node.isVisibleToUser) return

        val text = node.text?.toString()?.trim()?.replace('\n', ' ').orEmpty()
        val desc = node.contentDescription?.toString()?.trim()?.replace('\n', ' ').orEmpty()
        val hint = if (Build.VERSION.SDK_INT >= 26) node.hintText?.toString()?.trim().orEmpty() else ""
        val interactive = node.isClickable || node.isLongClickable || node.isEditable ||
            node.isScrollable || node.isCheckable

        if (interactive || text.isNotEmpty() || desc.isNotEmpty()) {
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.width() > 0 && r.height() > 0) {
                val idx = out.size
                out.add(ScreenElement(idx, node, r))
                sb.append('[').append(idx).append("] ")
                sb.append(node.className?.toString()?.substringAfterLast('.') ?: "View")
                if (text.isNotEmpty()) sb.append(" \"").append(text.take(80)).append('"')
                if (desc.isNotEmpty() && desc != text) sb.append(" desc=\"").append(desc.take(80)).append('"')
                if (hint.isNotEmpty() && hint != text) sb.append(" hint=\"").append(hint.take(50)).append('"')
                node.viewIdResourceName?.substringAfterLast('/')?.let { sb.append(" id=").append(it) }
                val flags = mutableListOf<String>()
                if (node.isClickable) flags.add("click")
                if (node.isLongClickable) flags.add("longclick")
                if (node.isEditable) flags.add("edit")
                if (node.isScrollable) flags.add("scroll")
                if (node.isCheckable) flags.add(if (node.isChecked) "checked" else "unchecked")
                if (node.isFocused) flags.add("focused")
                if (!node.isEnabled) flags.add("disabled")
                if (flags.isNotEmpty()) sb.append(" {").append(flags.joinToString(",")).append('}')
                sb.append(" @(").append(r.centerX()).append(',').append(r.centerY()).append(")\n")
            }
        }
        for (i in 0 until node.childCount) {
            walk(node.getChild(i), out, sb)
        }
    }

    @RequiresApi(30)
    suspend fun captureScreen(): String? = suspendCancellableCoroutine { cont ->
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    var out: String? = null
                    try {
                        val hb = result.hardwareBuffer
                        val hw = Bitmap.wrapHardwareBuffer(hb, result.colorSpace)
                        val soft = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        hb.close()
                        if (soft != null) {
                            val targetW = 720
                            val scaled = if (soft.width > targetW) {
                                Bitmap.createScaledBitmap(
                                    soft, targetW, (soft.height * targetW.toFloat() / soft.width).toInt(), true
                                )
                            } else soft
                            val bos = ByteArrayOutputStream()
                            scaled.compress(Bitmap.CompressFormat.JPEG, 70, bos)
                            out = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
                        }
                    } catch (_: Exception) {}
                    if (cont.isActive) cont.resume(out)
                }

                override fun onFailure(errorCode: Int) {
                    if (cont.isActive) cont.resume(null)
                }
            })
        } catch (_: Exception) {
            if (cont.isActive) cont.resume(null)
        }
    }

    // ---------------------------------------------------------------- actions

    suspend fun execute(a: JSONObject, screen: Screen): String {
        val element: ScreenElement? =
            if (a.has("index")) screen.elements.getOrNull(a.optInt("index", -1)) else null
        return when (a.optString("action")) {
            "open_app" -> openApp(a.optString("app"))
            "click" -> {
                val e = element ?: return "error: invalid index"
                click(e)
            }
            "long_press" -> {
                val e = element ?: return "error: invalid index"
                longPress(e)
            }
            "type" -> typeText(element, a.optString("text"), a.optBoolean("submit", false))
            "tap" -> {
                val ok = tap(a.optDouble("x", -1.0).toFloat(), a.optDouble("y", -1.0).toFloat(), 60)
                if (ok) "tapped" else "tap failed"
            }
            "scroll", "swipe" -> scroll(a.optString("direction", "down"), element)
            "back" -> global(GLOBAL_ACTION_BACK, "pressed back")
            "home" -> global(GLOBAL_ACTION_HOME, "went home")
            "notifications" -> global(GLOBAL_ACTION_NOTIFICATIONS, "opened notifications")
            "recents" -> global(GLOBAL_ACTION_RECENTS, "opened recents")
            "wait" -> {
                delay((a.optDouble("seconds", 2.0) * 1000).toLong().coerceIn(500, 10_000))
                "waited"
            }
            else -> "error: unknown action '${a.optString("action")}'"
        }
    }

    private fun global(action: Int, ok: String) =
        if (performGlobalAction(action)) ok else "failed"

    private suspend fun click(e: ScreenElement): String {
        var n: AccessibilityNodeInfo? = e.node
        var depth = 0
        while (n != null && !n.isClickable && depth < 6) {
            n = n.parent
            depth++
        }
        if (n != null && n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return "clicked [${e.index}]"
        }
        return if (tap(e.bounds.exactCenterX(), e.bounds.exactCenterY(), 60)) "tapped [${e.index}]"
        else "click failed"
    }

    private suspend fun longPress(e: ScreenElement): String {
        var n: AccessibilityNodeInfo? = e.node
        var depth = 0
        while (n != null && !n.isLongClickable && depth < 6) {
            n = n.parent
            depth++
        }
        if (n != null && n.isLongClickable && n.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) {
            return "long-pressed [${e.index}]"
        }
        return if (tap(e.bounds.exactCenterX(), e.bounds.exactCenterY(), 900)) "long-pressed [${e.index}]"
        else "long press failed"
    }

    private fun findEditable(node: AccessibilityNodeInfo?, depth: Int = 0): AccessibilityNodeInfo? {
        if (node == null || depth > 30) return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            findEditable(node.getChild(i), depth + 1)?.let { return it }
        }
        return null
    }

    private suspend fun typeText(e: ScreenElement?, text: String, submit: Boolean): String {
        var target: AccessibilityNodeInfo? = e?.node?.let { if (it.isEditable) it else findEditable(it) }
        if (target == null && e != null) {
            // Tapping a non-editable element often focuses a field (e.g. a search bar that expands).
            click(e)
            delay(700)
        }
        if (target == null) target = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (target == null) target = findEditable(rootInActiveWindow)
        if (target == null) return "error: no text field found – click the field first"

        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (!target.isFocused) target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!ok) return "error: could not type into this field"
        if (submit) {
            delay(300)
            if (Build.VERSION.SDK_INT >= 30) {
                target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
        }
        return "typed \"${text.take(40)}\"" + if (submit) " + enter" else ""
    }

    private suspend fun scroll(direction: String, e: ScreenElement?): String {
        var n: AccessibilityNodeInfo? = e?.node
        var depth = 0
        while (n != null && !n.isScrollable && depth < 6) {
            n = n.parent
            depth++
        }
        if (n != null && n.isScrollable) {
            val act = if (direction == "up" || direction == "left") AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            if (n.performAction(act)) return "scrolled $direction"
        }
        val (w, h) = screenSize()
        val cx = w / 2f
        val cy = h / 2f
        val path = Path()
        when (direction) {
            "up" -> { path.moveTo(cx, h * 0.3f); path.lineTo(cx, h * 0.75f) }
            "left" -> { path.moveTo(w * 0.2f, cy); path.lineTo(w * 0.85f, cy) }
            "right" -> { path.moveTo(w * 0.85f, cy); path.lineTo(w * 0.2f, cy) }
            else -> { path.moveTo(cx, h * 0.75f); path.lineTo(cx, h * 0.3f) }
        }
        return if (gesture(path, 400)) "swiped to scroll $direction" else "scroll failed"
    }

    private suspend fun tap(x: Float, y: Float, durationMs: Long): Boolean {
        if (x < 0 || y < 0) return false
        val path = Path().apply { moveTo(x, y) }
        return gesture(path, durationMs)
    }

    private suspend fun gesture(path: Path, durationMs: Long): Boolean {
        setOverlayTouchable(false)
        try {
            return suspendCancellableCoroutine { cont ->
                val g = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
                    .build()
                val dispatched = dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                }, null)
                if (!dispatched && cont.isActive) cont.resume(false)
            }
        } finally {
            setOverlayTouchable(true)
        }
    }

    private fun openApp(nameRaw: String): String {
        val name = nameRaw.trim()
        if (name.isEmpty()) return "error: app name missing"
        val pm = packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0).map {
            it.loadLabel(pm).toString() to it.activityInfo.packageName
        }
        val q = name.lowercase(Locale.ROOT)

        val pkg = APP_ALIASES[q]?.takeIf { alias -> apps.any { it.second == alias } }
            ?: apps.firstOrNull { it.second.equals(name, true) }?.second
            ?: apps.firstOrNull { it.first.equals(name, true) }?.second
            ?: apps.firstOrNull { it.first.lowercase(Locale.ROOT).startsWith(q) }?.second
            ?: apps.firstOrNull { it.first.lowercase(Locale.ROOT).contains(q) }?.second
            ?: apps.firstOrNull { q.contains(it.first.lowercase(Locale.ROOT)) && it.first.length > 2 }?.second

        if (pkg == null) {
            val list = apps.map { it.first }.distinct().sorted().joinToString(", ")
            return "error: app '$name' not found. Installed apps: $list"
        }
        val intent = pm.getLaunchIntentForPackage(pkg)
            ?: return "error: cannot launch $pkg"
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return try {
            startActivity(intent)
            "opened $pkg"
        } catch (e: Exception) {
            "error: ${e.message}"
        }
    }

    @Suppress("unused")
    private fun isInstalled(pkg: String): Boolean = try {
        packageManager.getPackageInfo(pkg, 0); true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
}
