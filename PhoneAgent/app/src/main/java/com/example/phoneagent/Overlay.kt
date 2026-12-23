package com.example.phoneagent

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs

/**
 * Status bar + approval dialog drawn above other apps by the accessibility service (needs no extra permission).
 * If Android refuses to draw it, approvals fail closed (treated as "Deny").
 */
class Overlay(private val svc: AccessibilityService) {
    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val h = Handler(Looper.getMainLooper())
    private var bar: LinearLayout? = null
    private var barText: TextView? = null
    private var barBtn: TextView? = null
    private var barLp: WindowManager.LayoutParams? = null
    private var barY = -1
    private var hideTask: Runnable? = null
    @Volatile var failed = false

    private fun dp(v: Int) = (v * svc.resources.displayMetrics.density).toInt()
    private fun width() = svc.resources.displayMetrics.widthPixels - dp(24)
    private fun shape(color: Int, r: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }
    private fun statusBarHeight(): Int {
        val id = svc.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) svc.resources.getDimensionPixelSize(id) else dp(24)
    }

    private fun pill(label: String, color: Int, onClick: () -> Unit) = TextView(svc).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        minHeight = dp(44)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        background = shape(color, 22)
        setOnClickListener { onClick() }
    }

    private fun remove(v: View?) {
        if (v == null) return
        try { wm.removeView(v) } catch (_: Exception) {}
    }

    private fun openChat() {
        try {
            svc.startActivity(
                Intent(svc, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            )
        } catch (e: Exception) {
            Diag.log("openChat blocked: ${e.javaClass.simpleName}")
            barText?.text = "Android blocked opening the chat. Open Phone Agent from your app list."
        }
    }

    private fun build() {
        try {
            val row = LinearLayout(svc).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(6), dp(6), dp(6))
                background = shape(0xEE202124.toInt(), 30)
            }
            val t = TextView(svc).apply {
                setTextColor(Color.WHITE)
                textSize = 13f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                minHeight = dp(44)
                gravity = Gravity.CENTER_VERTICAL
            }
            t.setOnTouchListener(object : View.OnTouchListener {
                var startY = 0f; var startLpY = 0; var moved = false
                override fun onTouch(v: View, e: MotionEvent): Boolean {
                    val lp = barLp ?: return false
                    when (e.actionMasked) {
                        MotionEvent.ACTION_DOWN -> { startY = e.rawY; startLpY = lp.y; moved = false }
                        MotionEvent.ACTION_MOVE -> {
                            val dy = e.rawY - startY
                            if (abs(dy) > dp(8)) moved = true
                            if (moved) {
                                lp.y = (startLpY + dy).toInt().coerceIn(0, svc.resources.displayMetrics.heightPixels - dp(90))
                                barY = lp.y
                                try { wm.updateViewLayout(bar, lp) } catch (_: Exception) {}
                            }
                        }
                        MotionEvent.ACTION_UP -> if (!moved) openChat()
                    }
                    return true
                }
            })
            val btn = pill("Stop", 0xFFD93025.toInt()) {}
            row.addView(t, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
            row.addView(btn)
            val lp = WindowManager.LayoutParams(
                width(),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = if (barY >= 0) barY else statusBarHeight() + dp(8)
            }
            wm.addView(row, lp)
            bar = row; barText = t; barBtn = btn; barLp = lp
            failed = false
        } catch (e: Exception) {
            Diag.log("overlay unavailable: ${e.javaClass.simpleName}")
            failed = true
            bar = null
        }
    }

    fun status(text: String, running: Boolean) {
        h.post {
            hideTask?.let { h.removeCallbacks(it) }
            if (bar == null) build()
            val b = bar ?: return@post
            val lp = barLp
            if (lp != null && lp.width != width()) {
                lp.width = width()
                try { wm.updateViewLayout(b, lp) } catch (_: Exception) {}
            }
            barText?.text = text
            barBtn?.apply {
                this.text = if (running) "Stop" else "Open"
                background = shape(if (running) 0xFFD93025.toInt() else 0xFF1A73E8.toInt(), 22)
                setOnClickListener { if (running) Agent.stop() else { openChat(); hide(0) } }
            }
        }
    }

    fun hide(afterMs: Long) {
        val task = Runnable { remove(bar); bar = null; barText = null; barBtn = null; barLp = null }
        hideTask?.let { h.removeCallbacks(it) }
        hideTask = task
        h.postDelayed(task, afterMs)
    }

    /** Approval dialog above whatever app is open. Auto-denies after 60 s, and denies if it cannot be shown. */
    suspend fun confirm(title: String, action: String, reason: String): Boolean =
        suspendCancellableCoroutine { c ->
            h.post {
                if (!c.isActive) return@post
                try {
                    val box = LinearLayout(svc).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(20), dp(20), dp(20), dp(16))
                        background = shape(Color.WHITE, 24)
                    }
                    fun tv(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(svc).apply {
                        text = s; textSize = size; setTextColor(color)
                        if (bold) typeface = Typeface.DEFAULT_BOLD
                        setPadding(0, 0, 0, dp(8))
                    }
                    box.addView(tv(title, 18f, 0xFF202124.toInt(), true))
                    box.addView(tv(action, 15f, 0xFF202124.toInt()))
                    if (reason.isNotBlank()) box.addView(tv(reason, 13f, 0xFFB06000.toInt()))
                    val btns = LinearLayout(svc).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
                    val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                        .apply { leftMargin = dp(8) }
                    var done = false
                    fun finish(v: Boolean) {
                        if (done) return
                        done = true
                        remove(box)
                        if (c.isActive) c.resume(v)
                    }
                    btns.addView(pill("Stop task", 0xFF5F6368.toInt()) { finish(false); Agent.stop() }, lp)
                    btns.addView(pill("Deny", 0xFF80868B.toInt()) { finish(false) }, lp)
                    btns.addView(pill("Allow", 0xFF1A73E8.toInt()) { finish(true) }, lp)
                    box.addView(btns)
                    val wl = WindowManager.LayoutParams(
                        svc.resources.displayMetrics.widthPixels - dp(40),
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_DIM_BEHIND or
                            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                        PixelFormat.TRANSLUCENT,
                    ).apply { gravity = Gravity.CENTER; dimAmount = 0.5f }
                    wm.addView(box, wl)
                    h.postDelayed({ finish(false) }, 60_000)
                    c.invokeOnCancellation { h.post { done = true; remove(box) } }
                } catch (e: Exception) {
                    Diag.log("approval dialog failed: ${e.javaClass.simpleName}; denying")
                    if (c.isActive) c.resume(false)
                }
            }
        }
}
