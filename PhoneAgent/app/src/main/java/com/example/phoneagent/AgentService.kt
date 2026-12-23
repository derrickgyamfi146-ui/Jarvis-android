package com.example.phoneagent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.Manifest
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max

data class Element(
    val id: Int, val cls: String, val label: String, val rect: Rect,
    val clickable: Boolean, val editable: Boolean, val scrollable: Boolean,
    val password: Boolean, val checked: Boolean?, val enabled: Boolean, val focused: Boolean,
    val viewId: String,
)

class Snapshot(
    val pkg: String,
    val appLabel: String,
    val width: Int,
    val height: Int,
    val elements: List<Element>,
    val nodes: Map<Int, AccessibilityNodeInfo>,
) {
    val text: String by lazy {
        if (elements.isEmpty()) "(no readable elements: the screen may be loading, blank or protected)"
        else elements.joinToString("\n") { e ->
            val flags = buildList {
                if (e.clickable) add("tap")
                if (e.editable) add("input")
                if (e.scrollable) add("scroll")
                if (e.password) add("PASSWORD")
                e.checked?.let { add(if (it) "on" else "off") }
                if (!e.enabled) add("disabled")
                if (e.focused) add("focused")
            }
            "[${e.id}] ${e.cls} \"${e.label}\" ${flags.joinToString(",")} @${e.rect.centerX()},${e.rect.centerY()}"
        }
    }

    fun element(id: Int) = elements.firstOrNull { it.id == id }
    fun labelOf(id: Int) = element(id)?.label.orEmpty()
    private fun elementAt(x: Int, y: Int) = elements.filter { it.rect.contains(x, y) }
        .minByOrNull { it.rect.width().toLong() * it.rect.height() }
    fun labelAt(x: Int, y: Int) = elementAt(x, y)?.label.orEmpty()

    /** Label plus the view's resource ID words (e.g. "btn_send" -> "btn send"), for safety checks. */
    fun signalOf(id: Int): String = element(id)?.let { it.label + " " + Util.idWords(it.viewId) }.orEmpty().trim()
    fun signalAt(x: Int, y: Int): String = elementAt(x, y)?.let { it.label + " " + Util.idWords(it.viewId) }.orEmpty().trim()
}

class AgentService : AccessibilityService() {
    companion object {
        @Volatile var instance: AgentService? = null
        val connected = MutableStateFlow(false)
        val accessibilityEnabled = MutableStateFlow(false)

        fun isAccessibilityEnabled(context: android.content.Context): Boolean = try {
            val managerEnabled = Settings.Secure.getInt(
                context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0
            ) == 1
            val component = ComponentName(context, AgentService::class.java).flattenToString()
            val enabledServices = Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            managerEnabled && enabledServices.split(':').any { it.equals(component, ignoreCase = true) }
        } catch (_: Exception) { false }

        fun refreshStatus(context: android.content.Context) {
            val enabled = isAccessibilityEnabled(context)
            accessibilityEnabled.value = enabled
            connected.value = enabled && instance != null
        }
    }

    private var overlay: Overlay? = null
    private var wake: WakeWord? = null
    @Volatile var shotW = 0
    @Volatile var shotH = 0
    private val shotExecutor = Executors.newSingleThreadExecutor()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        if (overlay == null) overlay = Overlay(this)
        connected.value = true
        accessibilityEnabled.value = true
        wake?.stop()
        wake = WakeWord(this).also { it.start() }
        Diag.log("accessibility service connected")
    }

    // Emergency stop: press Volume Up and Volume Down together while a task is running.
    private var volDownAt = 0L
    private var volUpAt = 0L
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && Agent.running.value) {
            val now = SystemClock.uptimeMillis()
            if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) volDownAt = now
            if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) volUpAt = now
            if (volDownAt > 0 && volUpAt > 0 && abs(volDownAt - volUpAt) < 800) {
                volDownAt = 0; volUpAt = 0
                Diag.log("emergency stop (volume keys)")
                Agent.stop()
            }
        }
        return false
    }

    override fun onDestroy() {
        shotExecutor.shutdown()
        instance = null
        connected.value = false
        accessibilityEnabled.value = false
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        wake?.stop()
        wake = null
        Agent.stop()
        overlay?.hide(0)
        overlay = null
        instance = null
        connected.value = false
        accessibilityEnabled.value = false
        return super.onUnbind(intent)
    }

    // ---- overlay helpers ----
    fun overlayStatus(text: String, running: Boolean) { overlay?.status(text, running) }
    fun overlayHide(afterMs: Long = 0) { overlay?.hide(afterMs) }
    fun overlayTap(x: Float, y: Float) { overlay?.tapAt(x, y) }

    fun home() { performGlobalAction(GLOBAL_ACTION_HOME) }
    fun overlayFailed(): Boolean = overlay?.failed == true

    // ---- reading the screen ----
    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) { pkg }

    suspend fun snapshot(): Snapshot {
        var root = rootInActiveWindow
        var tries = 0
        while (root == null && tries < 8) { delay(300); root = rootInActiveWindow; tries++ }
        val dm = resources.displayMetrics
        val pkg = root?.packageName?.toString() ?: "unknown"
        val els = ArrayList<Element>()
        val nodes = HashMap<Int, AccessibilityNodeInfo>()

        fun descText(n: AccessibilityNodeInfo, depth: Int): String {
            if (depth > 3 || n.isPassword) return ""
            val parts = ArrayList<String>()
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                if (c.isPassword) continue
                val t = (c.text ?: c.contentDescription)?.toString()?.trim().orEmpty()
                if (t.isNotEmpty()) parts.add(t)
                else descText(c, depth + 1).takeIf { it.isNotEmpty() }?.let { parts.add(it) }
            }
            return parts.joinToString(" ").take(100)
        }

        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (els.size >= 220 || depth > 45 || !n.isVisibleToUser) return
            var label = if (n.isPassword) {
                "Password field (value hidden)"
            } else {
                listOfNotNull(n.text?.toString(), n.contentDescription?.toString(), n.hintText?.toString())
                    .map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(" | ").take(100)
            }
            if (label.isEmpty() && n.isClickable) label = descText(n, 0)
            if (label.isEmpty() && (n.isClickable || n.isEditable)) label = n.viewIdResourceName?.substringAfter(":id/") ?: ""
            val interesting = label.isNotEmpty() || n.isClickable || n.isEditable || n.isScrollable
            if (interesting) {
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.width() > 0 && r.height() > 0) {
                    val id = els.size + 1
                    els.add(
                        Element(
                            id, (n.className?.toString() ?: "View").substringAfterLast('.'), label, r,
                            n.isClickable, n.isEditable, n.isScrollable, n.isPassword,
                            if (n.isCheckable) n.isChecked else null, n.isEnabled, n.isFocused,
                            n.viewIdResourceName?.substringAfter(":id/") ?: "",
                        )
                    )
                    nodes[id] = n
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        if (root != null) walk(root, 0)
        return Snapshot(pkg, appLabel(pkg), dm.widthPixels, dm.heightPixels, els, nodes)
    }

    /** Optional vision input: downscaled JPEG, base64. Null if unavailable (e.g. protected screens). */
    suspend fun screenshotB64(snapshot: Snapshot? = null): String? = suspendCancellableCoroutine { c ->
        shotW = 0
        shotH = 0
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, shotExecutor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(r: AccessibilityService.ScreenshotResult) {
                    val buffer = r.hardwareBuffer
                    var source: Bitmap? = null
                    var outputBitmap: Bitmap? = null
                    try {
                        val hardwareBitmap = Bitmap.wrapHardwareBuffer(buffer, r.colorSpace)
                            ?: throw IllegalStateException("Android returned an empty screenshot")
                        val sourceBitmap = hardwareBitmap.copy(Bitmap.Config.ARGB_8888, true)
                            ?: throw IllegalStateException("Could not copy screenshot")
                        hardwareBitmap.recycle()
                        source = sourceBitmap
                        val scale = minOf(1f, 1280f / max(sourceBitmap.width, sourceBitmap.height))
                        val resultBitmap = if (scale < 1f) {
                            Bitmap.createScaledBitmap(
                                sourceBitmap,
                                (sourceBitmap.width * scale).toInt().coerceAtLeast(1),
                                (sourceBitmap.height * scale).toInt().coerceAtLeast(1),
                                true
                            )
                        } else sourceBitmap
                        outputBitmap = resultBitmap
                        shotW = resultBitmap.width
                        shotH = resultBitmap.height
                        val passwordRects = snapshot?.elements?.filter { it.password }.orEmpty()
                        if (snapshot != null && snapshot.width > 0 && snapshot.height > 0 && passwordRects.isNotEmpty()) {
                            val canvas = Canvas(resultBitmap)
                            val mask = Paint().apply {
                                color = android.graphics.Color.BLACK
                                style = Paint.Style.FILL
                            }
                            val sx = resultBitmap.width / snapshot.width.toFloat()
                            val sy = resultBitmap.height / snapshot.height.toFloat()
                            passwordRects.forEach { element ->
                                val rect = element.rect
                                canvas.drawRect(
                                    RectF(
                                        rect.left * sx - 4f,
                                        rect.top * sy - 4f,
                                        rect.right * sx + 4f,
                                        rect.bottom * sy + 4f,
                                    ),
                                    mask,
                                )
                            }
                        }
                        val out = ByteArrayOutputStream()
                        val encoded = if (resultBitmap.compress(Bitmap.CompressFormat.JPEG, 60, out)) {
                            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                        } else null
                        if (c.isActive) c.resume(encoded)
                    } catch (e: Exception) {
                        Diag.log("screenshot capture failed: ${e.javaClass.simpleName}")
                        if (c.isActive) c.resume(null)
                    } finally {
                        if (outputBitmap != null && outputBitmap !== source) outputBitmap.recycle()
                        source?.recycle()
                        try { buffer.close() } catch (_: Exception) {}
                    }
                }
                override fun onFailure(errorCode: Int) {
                    if (c.isActive) c.resume(null)
                }
            })
        } catch (e: Exception) {
            Diag.log("screenshot request failed: ${e.javaClass.simpleName}")
            if (c.isActive) c.resume(null)
        }
    }

    // ---- acting ----
    private suspend fun gesture(path: Path, dur: Long): Boolean = suspendCancellableCoroutine { c ->
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, dur)).build()
        val ok = dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { if (c.isActive) c.resume(true) }
            override fun onCancelled(gestureDescription: GestureDescription?) { if (c.isActive) c.resume(false) }
        }, null)
        if (!ok && c.isActive) c.resume(false)
    }

    private suspend fun tap(x: Float, y: Float, dur: Long = 50) = gesture(Path().apply { moveTo(x, y) }, dur)
    private suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float) =
        gesture(Path().apply { moveTo(x1, y1); lineTo(x2, y2) }, 350)

    private suspend fun clickNode(n: AccessibilityNodeInfo, long: Boolean, rowBounds: Rect? = null): Boolean {
        if (!n.refresh() || !n.isVisibleToUser || !n.isEnabled) return false
        var t: AccessibilityNodeInfo? = n
        var hops = 0
        var chosen: AccessibilityNodeInfo? = null
        // Select the nearest clickable parent of the matched title, never its avatar/status image.
        while (t != null && hops < 8) {
            if ((long && t.isLongClickable) || (!long && t.isClickable)) {
                chosen = t
                break
            }
            t = t.parent
            hops++
        }
        var fallback = rowBounds ?: Rect()
        if (chosen != null) {
            val parentBounds = Rect()
            chosen.getBoundsInScreen(parentBounds)
            if (!parentBounds.isEmpty) fallback = parentBounds
            val act = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
            overlayTap(parentBounds.centerX().toFloat(), parentBounds.centerY().toFloat())
            if (chosen.performAction(act)) return true
        }
        // dispatchGesture is enabled in accessibility_service_config.xml. Use the row centre,
        // not the small title/avatar child centre, when ACTION_CLICK fails.
        if (fallback.isEmpty) n.getBoundsInScreen(fallback)
        if (fallback.isEmpty) return false
        overlayTap(fallback.centerX().toFloat(), fallback.centerY().toFloat())
        return tap(fallback.centerX().toFloat(), fallback.centerY().toFloat(), if (long) 600 else 50)
    }

    private fun startIntent(i: Intent): String {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { startActivity(i); "ok" }
        catch (e: ActivityNotFoundException) { "ERROR: no app on this phone can handle that" }
        catch (e: SecurityException) { "ERROR: not permitted (${e.message})" }
    }

    suspend fun perform(type: String, a: JSONObject, snap: Snapshot): String = try {
        doPerform(type, a, snap)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        "ERROR: ${e.message ?: e.javaClass.simpleName}"
    }

    /** True if the node still exists, is visible and still shows the text it had when the screen was read. */
    private fun nodeStillMatches(n: AccessibilityNodeInfo, expected: Element): Boolean {
        if (!n.refresh() || !n.isVisibleToUser || !n.isEnabled) return false
        val bounds = Rect()
        n.getBoundsInScreen(bounds)
        if (bounds != expected.rect) return false
        val actualClass = (n.className?.toString() ?: "View").substringAfterLast('.')
        if (actualClass != expected.cls) return false
        val actualId = n.viewIdResourceName?.substringAfter(":id/") ?: ""
        if (expected.viewId.isNotBlank() && actualId != expected.viewId) return false
        val labels = listOfNotNull(n.text?.toString(), n.contentDescription?.toString(), n.hintText?.toString())
            .map { it.trim() }.filter { it.isNotEmpty() }
        if (expected.label.isNotBlank()) {
            if (labels.isNotEmpty() && labels.none { expected.label.contains(it, ignoreCase = true) }) return false
        } else if (expected.viewId.isBlank()) return false
        return true
    }

    private val UI_ACTIONS = setOf("click", "long_click", "tap_xy", "swipe", "type", "scroll")

    private suspend fun doPerform(type: String, a: JSONObject, snap: Snapshot): String {
        if (type in UI_ACTIONS) {
            val cur = rootInActiveWindow?.packageName?.toString()
            if (cur != null && cur != snap.pkg) {
                return "ERROR: the foreground app changed from ${snap.pkg} to $cur since the screen was read. Re-read the screen first."
            }
        }
        when (type) {
            "click", "long_click" -> {
                val id = a.optInt("id", -1)
                val expected = snap.element(id) ?: return "ERROR: no element [$id] on the last screen"
                val live = snapshot()
                if (live.pkg != snap.pkg) {
                    return "ERROR: the requested app is not in the foreground. No tap was made."
                }
                val matches = if (expected.viewId.isNotBlank()) {
                    live.elements.filter { it.viewId == expected.viewId && it.cls == expected.cls }
                } else if (expected.label.isNotBlank()) {
                    live.elements.filter { it.cls == expected.cls && it.label.equals(expected.label, ignoreCase = true) }
                } else emptyList()
                if (matches.isEmpty()) return "ERROR: I couldn't find that item on the current screen. Please try again."
                // Position is part of target identity, so repeated labels are resolved by saved bounds.
                val oldX = expected.rect.centerX()
                val oldY = expected.rect.centerY()
                val named = matches.filter { it.label == expected.label }
                if (named.isEmpty()) return "ERROR: that row changed. Read the screen again."
                val fresh = named.minByOrNull {
                    val dx = it.rect.centerX() - oldX
                    val dy = it.rect.centerY() - oldY
                    dx.toLong() * dx + dy.toLong() * dy
                } ?: return "ERROR: I couldn't find that item on the current screen."
                val dx = fresh.rect.centerX() - oldX
                val dy = fresh.rect.centerY() - oldY
                val maxDrift = (resources.displayMetrics.density * 96).toInt()
                if (dx.toLong() * dx + dy.toLong() * dy > maxDrift.toLong() * maxDrift) {
                    return "ERROR: That item moved. I'll need to read the screen again before tapping."
                }
                val node = live.nodes[fresh.id] ?: return "ERROR: I couldn't open that item."
                if (!nodeStillMatches(node, fresh)) return "ERROR: That item changed before I could tap it."
                val ok = clickNode(node, type == "long_click", fresh.rect)
                delay(900)
                return if (ok) "ok" else "ERROR: tap failed"
            }
            "tap_xy" -> {
                val x = a.optDouble("x", -1.0); val y = a.optDouble("y", -1.0)
                if (x < 0 || y < 0 || x >= snap.width || y >= snap.height) return "ERROR: tap coordinates are outside the screen"
                val live = snapshot()
                if (live.pkg != snap.pkg) {
                    return "ERROR: the requested app is not in the foreground. No tap was made."
                }
                val fresh = live.elements.filter { it.rect.contains(x.toInt(), y.toInt()) && (it.label.isNotBlank() || it.viewId.isNotBlank()) }
                    .minByOrNull { it.rect.width().toLong() * it.rect.height() }
                    ?: return "ERROR: no text/resource-ID target exists at those coordinates. Use a labeled element instead."
                val node = live.nodes[fresh.id] ?: return "ERROR: fresh target node is unavailable."
                if (!nodeStillMatches(node, fresh)) return "ERROR: target changed during the fresh screen check. Nothing was tapped."
                val ok = clickNode(node, false)
                delay(900)
                return if (ok) "ok" else "ERROR: tap failed"
            }
            "swipe" -> {
                val x1 = a.optDouble("x1", -1.0); val y1 = a.optDouble("y1", -1.0)
                val x2 = a.optDouble("x2", -1.0); val y2 = a.optDouble("y2", -1.0)
                if (listOf(x1, y1, x2, y2).any { it < 0 } || x1 >= snap.width || x2 >= snap.width || y1 >= snap.height || y2 >= snap.height)
                    return "ERROR: swipe coordinates are outside the screen"
                val ok = swipe(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat())
                delay(900)
                return if (ok) "ok" else "ERROR: swipe failed"
            }
            "type" -> {
                val text = a.optString("text")
                var n: AccessibilityNodeInfo? = null
                if (a.has("id")) {
                    val expected = snap.element(a.optInt("id")) ?: return "ERROR: no element [${a.optInt("id")}]"
                    val live = snapshot()
                    if (live.pkg != snap.pkg) {
                        return "ERROR: the requested app is not in the foreground. Nothing was typed."
                    }
                    val matches = if (expected.viewId.isNotBlank()) {
                        live.elements.filter { it.viewId == expected.viewId && it.cls == expected.cls }
                    } else if (expected.label.isNotBlank()) {
                        live.elements.filter { it.cls == expected.cls && it.label.equals(expected.label, ignoreCase = true) }
                    } else emptyList()
                    if (matches.size != 1) return "ERROR: text field could not be uniquely re-found by text or resource ID."
                    val fresh = matches.single()
                    n = live.nodes[fresh.id] ?: return "ERROR: fresh text field node is unavailable."
                    if (!nodeStillMatches(n, fresh)) return "ERROR: text field changed during the fresh screen check."
                    if (!n.isEditable) {
                        if (!clickNode(n, false)) return "ERROR: could not focus that field"
                        delay(400)
                        n = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: n
                    }
                } else {
                    n = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                }
                if (n == null) return "ERROR: no text field is focused; click a text field first"
                if (!n.isEditable || !n.isEnabled || !n.isVisibleToUser) return "ERROR: the focused control is not an enabled text field"
                if (n.isPassword) return "BLOCKED: password field. Use ask_user so the user types it themselves."
                val cur = if (a.optBoolean("append") && !n.isShowingHintText) (n.text?.toString() ?: "") else ""
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, cur + text)
                }
                n.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val ok = n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                if (ok && a.optBoolean("submit")) {
                    delay(250)
                    n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                }
                delay(700)
                return if (ok) "ok" else "ERROR: could not type into that field"
            }
            "scroll" -> {
                val r = Rect()
                val n = if (a.has("id")) {
                    val id = a.optInt("id", -1)
                    val expected = snap.element(id) ?: return "ERROR: no element [$id] on the current screen"
                    val node = snap.nodes[id] ?: return "ERROR: no element [$id] on the current screen"
                    if (!nodeStillMatches(node, expected)) {
                        return "ERROR: the screen changed; that scroll target is gone or different now. Re-read the screen."
                    }
                    node
                } else null
                if (n != null) n.getBoundsInScreen(r) else r.set(0, 0, snap.width, snap.height)
                val cx = r.centerX().toFloat(); val cy = r.centerY().toFloat()
                val dx = r.width() * 0.35f; val dy = r.height() * 0.35f
                // "down" reveals content further down, so the finger moves up.
                val p = when (a.optString("direction", "down")) {
                    "up" -> listOf(cx, cy - dy, cx, cy + dy)
                    "left" -> listOf(cx - dx, cy, cx + dx, cy)
                    "right" -> listOf(cx + dx, cy, cx - dx, cy)
                    else -> listOf(cx, cy + dy, cx, cy - dy)
                }
                val ok = swipe(p[0], p[1], p[2], p[3])
                delay(800)
                return if (ok) "ok" else "ERROR: scroll failed"
            }
            "back" -> { performGlobalAction(GLOBAL_ACTION_BACK); delay(700); return "ok" }
            "home" -> { performGlobalAction(GLOBAL_ACTION_HOME); delay(700); return "ok" }
            "recents" -> { performGlobalAction(GLOBAL_ACTION_RECENTS); delay(900); return "ok" }
            "notifications" -> { performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS); delay(900); return "ok" }
            "quick_settings" -> { performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS); delay(900); return "ok" }
            "wait" -> { delay((a.optDouble("seconds", 2.0).coerceIn(0.5, 10.0) * 1000).toLong()); return "ok" }

            "open_app" -> {
                val name = a.optString("name").trim()
                val normalized = name.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()
                val requestedPackage = when (normalized) {
                    "wa business", "whatsapp business", "whatsapp biz" -> "com.whatsapp.w4b"
                    else -> name
                }
                val pm = packageManager
                val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val apps = pm.queryIntentActivities(launcher, 0)
                    .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
                val best = apps.firstOrNull { it.second.equals(requestedPackage, true) || it.first.equals(name, true) }
                    ?: apps.firstOrNull { it.first.contains(name, true) }
                    ?: apps.firstOrNull { name.contains(it.first, true) }
                    ?: return "ERROR: no app named '$name'. Installed apps: " +
                        apps.map { it.first }.distinct().sorted().joinToString(", ")
                val i = pm.getLaunchIntentForPackage(best.second) ?: return "ERROR: cannot launch ${best.first}"
                i.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                val r = startIntent(i)
                delay(1700)
                return if (r == "ok") "opened ${best.first}" else r
            }
            "flashlight" -> {
                val enabled = a.optBoolean("enabled", true)
                val camera = getSystemService(CameraManager::class.java)
                    ?: return "ERROR: Android camera service is unavailable."
                val cameraId = camera.cameraIdList.firstOrNull { id ->
                    camera.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                } ?: return "ERROR: This phone does not expose an available camera flashlight."
                val verified = suspendCancellableCoroutine<Boolean> { continuation ->
                    val handler = Handler(Looper.getMainLooper())
                    val callback = object : CameraManager.TorchCallback() {
                        override fun onTorchModeChanged(id: String, torchModeEnabled: Boolean) {
                            if (id == cameraId && torchModeEnabled == enabled && continuation.isActive) {
                                try { camera.unregisterTorchCallback(this) } catch (_: Exception) {}
                                continuation.resume(true)
                            }
                        }
                    }
                    camera.registerTorchCallback(callback, handler)
                    continuation.invokeOnCancellation { try { camera.unregisterTorchCallback(callback) } catch (_: Exception) {} }
                    try {
                        camera.setTorchMode(cameraId, enabled)
                        handler.postDelayed({
                            try { camera.unregisterTorchCallback(callback) } catch (_: Exception) {}
                            if (continuation.isActive) continuation.resume(false)
                        }, 1200L)
                    } catch (e: Exception) {
                        try { camera.unregisterTorchCallback(callback) } catch (_: Exception) {}
                        if (continuation.isActive) continuation.resumeWith(Result.failure(e))
                    }
                }
                return if (verified) "Flashlight verified ${if (enabled) "on" else "off"}."
                    else "ERROR: Android did not confirm the flashlight state change."
            }
            "volume" -> {
                val audio = getSystemService(AudioManager::class.java)
                    ?: return "ERROR: Android audio service is unavailable."
                val stream = when (a.optString("stream", "music").lowercase()) {
                    "ring", "ringtone" -> AudioManager.STREAM_RING
                    "alarm" -> AudioManager.STREAM_ALARM
                    "notification", "notifications" -> AudioManager.STREAM_NOTIFICATION
                    else -> AudioManager.STREAM_MUSIC
                }
                val maxVolume = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
                val current = audio.getStreamVolume(stream)
                val target = if (a.has("delta")) {
                    current + (maxVolume * a.optDouble("delta").coerceIn(-100.0, 100.0) / 100.0).toInt()
                } else {
                    (maxVolume * a.optDouble("level", 50.0).coerceIn(0.0, 100.0) / 100.0).toInt()
                }.coerceIn(0, maxVolume)
                audio.setStreamVolume(stream, target, 0)
                val verified = audio.getStreamVolume(stream)
                return if (verified == target) "Volume verified at ${(verified * 100 / maxVolume)}%."
                    else "ERROR: Android did not apply the requested volume. Current level is ${(verified * 100 / maxVolume)}%."
            }
            "whatsapp_reply" -> {
                val contact = a.optString("contact").trim()
                val message = a.optString("message")
                val app = a.optString("app", "whatsapp")
                if (contact.isBlank() || message.isBlank()) return "ERROR: WhatsApp reply requires a contact and message."
                if (!WhatsAppNotificationService.hasAccess(this)) {
                    val settingsResult = startIntent(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    return "ERROR: Notification access is not enabled. Enable Phone Agent on Android's Notification access screen, return here, and retry. ${if (settingsResult == "ok") "I opened the required settings screen." else settingsResult}"
                }
                val result = WhatsAppNotificationService.reply(this, app, contact, message)
                if (result.startsWith("NO_MATCH:") || result.startsWith("AMBIGUOUS:") || result.startsWith("NO_REPLY_ACTION:") || result.contains("listener has not connected", true)) {
                    val pkg = if (app.equals("business", true) || app.contains("business", true)) "com.whatsapp.w4b" else "com.whatsapp"
                    val launch = packageManager.getLaunchIntentForPackage(pkg)
                    if (launch != null) {
                        val opened = startIntent(launch)
                        return "ERROR: $result ${if (opened == "ok") "I opened WhatsApp so you can select the chat and reply manually." else "I could not open WhatsApp: $opened"}"
                    }
                    return "ERROR: $result The requested WhatsApp app is not installed."
                }
                return result
            }
            "call" -> {
                val raw = a.optString("number").trim()
                val number = raw.replace(Regex("[^0-9+]"), "")
                val digits = number.count { it.isDigit() }
                if (!number.matches(Regex("^\\+?[0-9]{7,15}$")) || digits !in 7..15) {
                    return "ERROR: invalid phone number. Use a full number with country code when needed."
                }
                if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
                    return "ERROR: CALL_PHONE permission is not granted. Open Phone Agent and grant the phone-call permission once in the call-permission card."
                }
                val r = startIntent(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", number, null)))
                delay(1200)
                return if (r == "ok") "UNVERIFIED: Android accepted the direct call request to $number, but connection to the recipient is not confirmed." else r
            }
            "set_alarm" -> {
                val i = Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, a.getInt("hour"))
                    .putExtra(AlarmClock.EXTRA_MINUTES, a.optInt("minute", 0))
                    .putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("label"))
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                a.optJSONArray("days")?.let { arr ->
                    i.putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList((0 until arr.length()).map { arr.getInt(it) }))
                }
                val r = startIntent(i)
                delay(1000)
                return if (r == "ok") "alarm requested for %02d:%02d. UNVERIFIED: Android gives no silent way to read it back. To confirm, open the Clock app and check.".format(a.getInt("hour"), a.optInt("minute", 0)) else r
            }
            "set_timer" -> {
                val i = Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, a.getInt("seconds"))
                    .putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("label"))
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                val r = startIntent(i)
                delay(1000)
                return if (r == "ok") "timer requested. UNVERIFIED: open the Clock app to confirm it is running." else r
            }
            "create_event" -> {
                val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                val start = fmt.parse(a.getString("start"))!!.time
                val end = a.optString("end").takeIf { it.isNotBlank() }?.let { fmt.parse(it)!!.time } ?: (start + 3_600_000L)
                val i = Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
                    .putExtra(CalendarContract.Events.TITLE, a.optString("title"))
                    .putExtra(CalendarContract.Events.EVENT_LOCATION, a.optString("location"))
                    .putExtra(CalendarContract.Events.DESCRIPTION, a.optString("notes"))
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
                    .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
                val r = startIntent(i)
                delay(1600)
                return if (r == "ok") "calendar editor opened with the details filled in; tap Save to finish" else r
            }
            "open_url" -> {
                val url = a.optString("url").trim()
                if (!url.startsWith("http://") && !url.startsWith("https://")) return "ERROR: only http(s) links are allowed"
                val r = startIntent(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                delay(2000)
                return r
            }
            "web_search" -> {
                val r = startIntent(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(a.optString("query")))))
                delay(2200)
                return r
            }
            "maps" -> {
                val q = Uri.encode(a.optString("query"))
                val uri = if (a.optBoolean("navigate")) "google.navigation:q=$q" else "geo:0,0?q=$q"
                var r = startIntent(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
                if (r != "ok") r = startIntent(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/search/?api=1&query=$q")))
                delay(2200)
                return r
            }
            "open_settings" -> {
                val action = when (a.optString("panel").lowercase()) {
                    "wifi" -> Settings.ACTION_WIFI_SETTINGS
                    "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
                    "airplane" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
                    "display" -> Settings.ACTION_DISPLAY_SETTINGS
                    "sound" -> Settings.ACTION_SOUND_SETTINGS
                    "battery" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
                    "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
                    "apps" -> Settings.ACTION_APPLICATION_SETTINGS
                    "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
                    "date" -> Settings.ACTION_DATE_SETTINGS
                    "language" -> Settings.ACTION_LOCALE_SETTINGS
                    "nfc" -> Settings.ACTION_NFC_SETTINGS
                    "vpn" -> Settings.ACTION_VPN_SETTINGS
                    "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
                    else -> Settings.ACTION_SETTINGS
                }
                var r = startIntent(Intent(action))
                if (r != "ok") r = startIntent(Intent(Settings.ACTION_SETTINGS))
                delay(1400)
                return r
            }
            "open_gallery" -> {
                val r = startIntent(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY))
                delay(1800)
                return r
            }
            "share_file" -> {
                val uriText = Store.pendingAttachmentUri
                if (uriText.isBlank()) return "ERROR: there is no attached file to share"
                val uri = Uri.parse(uriText)
                val mime = Store.pendingAttachmentMime.ifBlank { "*/*" }
                val share = Intent(Intent.ACTION_SEND).apply {
                    setType(mime)
                    putExtra(Intent.EXTRA_STREAM, uri)
                    setClipData(android.content.ClipData.newRawUri(Store.pendingAttachmentName.ifBlank { "Attached file" }, uri))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val result = startIntent(Intent.createChooser(share, "Share attached file"))
                delay(700)
                return if (result == "ok") "Android share sheet opened. Continue by choosing the requested WhatsApp app and contact, then verify the file appears in that chat." else result
            }
            "open_camera" -> {
                val r = startIntent(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
                delay(1800)
                return r
            }
        }
        return "ERROR: unknown action '$type'"
    }
}
