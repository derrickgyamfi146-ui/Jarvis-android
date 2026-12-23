package com.example.phoneagent

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.LinearGradient
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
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
import kotlin.math.abs

/**
 * Persistent status bar and Stop control drawn above other apps by the accessibility service (needs no extra permission).
 * If Android refuses to draw it, the in-app Stop control remains available.
 */
class Overlay(private val svc: AccessibilityService) {
    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val h = Handler(Looper.getMainLooper())
    private var glow: GlowView? = null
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

    private inner class GlowView(context: Context) : View(context) {
        private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        var running = false
        var cursorX = -1f
        var cursorY = -1f
        var ripple = 0f
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!running) return
            val edge = dp(34).toFloat()
            val blue = 0x553B9FE8
            val clear = 0x003B9FE8
            edgePaint.shader = LinearGradient(0f, 0f, 0f, edge, blue, clear, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, width.toFloat(), edge, edgePaint)
            edgePaint.shader = LinearGradient(0f, height.toFloat(), 0f, height - edge, blue, clear, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, height - edge, width.toFloat(), height.toFloat(), edgePaint)
            edgePaint.shader = LinearGradient(0f, 0f, edge, 0f, blue, clear, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, edge, height.toFloat(), edgePaint)
            edgePaint.shader = LinearGradient(width.toFloat(), 0f, width - edge, 0f, blue, clear, Shader.TileMode.CLAMP)
            canvas.drawRect(width - edge, 0f, width.toFloat(), height.toFloat(), edgePaint)
            edgePaint.shader = null
            if (cursorX >= 0f && cursorY >= 0f) {
                cursorPaint.color = 0xCCB7E9FF.toInt().toInt()
                cursorPaint.style = Paint.Style.STROKE
                cursorPaint.strokeWidth = dp(2).toFloat()
                canvas.drawCircle(cursorX, cursorY, dp(10).toFloat(), cursorPaint)
                cursorPaint.color = 0x443B9FE8
                cursorPaint.style = Paint.Style.FILL
                canvas.drawCircle(cursorX, cursorY, dp(6).toFloat(), cursorPaint)
                cursorPaint.color = 0x883B9FE8.toInt()
                cursorPaint.style = Paint.Style.STROKE
                cursorPaint.strokeWidth = dp(2).toFloat()
                canvas.drawCircle(cursorX, cursorY, dp(12).toFloat() + ripple, cursorPaint)
            }
        }
    }

    private fun ensureGlow() {
        if (glow != null) return
        try {
            val view = GlowView(svc).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                contentDescription = null
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply { gravity = Gravity.TOP or Gravity.START }
            wm.addView(view, lp)
            glow = view
        } catch (e: Exception) {
            Diag.log("activity indicator unavailable: ${e.javaClass.simpleName}")
        }
    }

    fun tapAt(x: Float, y: Float) {
        h.post {
            ensureGlow()
            glow?.let {
                it.cursorX = x; it.cursorY = y; it.ripple = 0f; it.invalidate()
                val start = SystemClock.uptimeMillis()
                val tick = object : Runnable {
                    override fun run() {
                        val elapsed = SystemClock.uptimeMillis() - start
                        it.ripple = (elapsed / 24f).coerceAtMost(dp(22).toFloat())
                        it.invalidate()
                        if (elapsed < 520 && glow === it) h.postDelayed(this, 24)
                    }
                }
                h.post(tick)
            }
        }
    }

    private fun setWorking(active: Boolean) {
        if (active) { ensureGlow(); glow?.let { it.running = true; it.invalidate() } }
        else glow?.let { it.running = false; it.invalidate() }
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
            setWorking(running)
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
        val task = Runnable { remove(bar); bar = null; barText = null; barBtn = null; barLp = null; remove(glow); glow = null }
        hideTask?.let { h.removeCallbacks(it) }
        hideTask = task
        h.postDelayed(task, afterMs)
    }

}
