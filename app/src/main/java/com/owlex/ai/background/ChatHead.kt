package com.owlex.ai.background

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import com.owlex.ai.AppLog
import com.owlex.ai.FloatingChatActivity
import com.owlex.ai.MainActivity
import com.owlex.ai.R
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Owly's chat head, like Messenger's: a round icon floating over every app once the user
 * leaves Owlex. It can be dragged anywhere and settles on the nearest side; a tap opens the
 * conversation in a floating window (a second tap puts it away); dropped on the × at the
 * bottom, it goes away. Needs Android's "Display over other apps" permission.
 */
@SuppressLint("StaticFieldLeak")
object ChatHead {
    private const val TAG = "ChatHead"
    private var head: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var trash: View? = null
    /** Where it was left, so it comes back there. */
    private var lastX = -1
    private var lastY = -1

    fun allowed(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun permissionIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:${context.packageName}"))

    val showing: Boolean get() = head != null

    private fun dp(context: Context, v: Int) = (v * context.resources.displayMetrics.density).toInt()

    private fun overlayType() = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    fun show(context: Context) {
        val app = context.applicationContext
        if (head != null || !allowed(app)) return
        runCatching {
            val wm = app.getSystemService(WindowManager::class.java)
            val size = dp(app, 58)
            val icon = ImageView(app).apply {
                setImageResource(R.mipmap.ic_launcher)
                scaleType = ImageView.ScaleType.CENTER_CROP
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, view.width, view.height)
                }
                clipToOutline = true
                elevation = dp(app, 6).toFloat()
            }
            val frame = FrameLayout(app).apply {
                setPadding(dp(app, 4), dp(app, 4), dp(app, 4), dp(app, 8))
                addView(icon, FrameLayout.LayoutParams(size, size))
                contentDescription = "Owly"
            }
            val screen = app.resources.displayMetrics
            val p = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = if (lastX >= 0) lastX else screen.widthPixels - size - dp(app, 8)
                y = if (lastY >= 0) lastY else (screen.heightPixels * 0.28f).toInt()
            }
            frame.setOnTouchListener(Dragger(app, wm, frame, p))
            wm.addView(frame, p)
            head = frame
            params = p
            // Pops in.
            frame.scaleX = 0f; frame.scaleY = 0f
            frame.animate().scaleX(1f).scaleY(1f).setInterpolator(OvershootInterpolator()).setDuration(260).start()
            AppLog.i(TAG, "Chat head shown")
        }.onFailure { AppLog.w(TAG, "No chat head: ${it.message}") }
    }

    fun hide(context: Context) {
        val app = context.applicationContext
        val wm = app.getSystemService(WindowManager::class.java)
        head?.let { v -> params?.let { lastX = it.x; lastY = it.y }; runCatching { wm.removeView(v) } }
        head = null
        params = null
        hideTrash(app)
        FloatingChatActivity.current?.finish()
    }

    /** Where the head was before the conversation opened: it goes back there once it closes. */
    private var beforeOpen: Pair<Int, Int>? = null

    /**
     * Moves the head to the top right while the conversation is open, as Messenger does, the
     * window opening under it; [open] false takes it back where it was.
     */
    fun dock(context: Context, open: Boolean) {
        val v = head ?: return
        val p = params ?: return
        val app = context.applicationContext
        val wm = app.getSystemService(WindowManager::class.java)
        val m = app.resources.displayMetrics
        val (toX, toY) = if (open) {
            if (beforeOpen == null) beforeOpen = p.x to p.y
            val statusBar = app.resources.getIdentifier("status_bar_height", "dimen", "android").takeIf { it > 0 }?.let { app.resources.getDimensionPixelSize(it) } ?: dp(app, 24)
            (m.widthPixels - v.width + v.paddingRight - dp(app, 8)) to (statusBar + dp(app, 6))
        } else beforeOpen?.also { beforeOpen = null } ?: return
        val fromX = p.x; val fromY = p.y
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280
            interpolator = OvershootInterpolator(1.1f)
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                p.x = (fromX + (toX - fromX) * f).toInt(); p.y = (fromY + (toY - fromY) * f).toInt()
                runCatching { wm.updateViewLayout(v, p) }
            }
            start()
        }
        if (!open) { lastX = toX; lastY = toY }
    }

    /** Opens the conversation over the current app, or puts it away when it is open. */
    private fun toggle(context: Context) {
        FloatingChatActivity.current?.let { it.finish(); return }
        AppLog.i(TAG, "Chat head tapped: opening the conversation")
        dock(context, true)
        context.startActivity(
            Intent(context, FloatingChatActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(MainActivity.EXTRA_TARGET, Floating.lastTarget)
        )
    }

    private fun showTrash(context: Context) {
        if (trash != null) return
        val wm = context.getSystemService(WindowManager::class.java)
        val size = dp(context, 56)
        val v = ImageView(context).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setColorFilter(Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xCC222222.toInt()) }
            setPadding(dp(context, 14), dp(context, 14), dp(context, 14), dp(context, 14))
        }
        val p = WindowManager.LayoutParams(size, size, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(context, 72)
        }
        runCatching { wm.addView(v, p); trash = v; v.alpha = 0f; v.animate().alpha(1f).setDuration(150).start() }
    }

    private fun hideTrash(context: Context) {
        trash?.let { runCatching { context.getSystemService(WindowManager::class.java).removeView(it) } }
        trash = null
    }

    /** Drags the head; a short touch is a tap; it settles on the nearer side, or goes in the ×. */
    private class Dragger(
        val context: Context, val wm: WindowManager, val view: View, val p: WindowManager.LayoutParams
    ) : View.OnTouchListener {
        private var downX = 0f; private var downY = 0f
        private var startX = 0; private var startY = 0
        private var moved = false

        private fun overTrash(): Boolean {
            val m = context.resources.displayMetrics
            val cx = p.x + view.width / 2f
            val cy = p.y + view.height / 2f
            val tx = m.widthPixels / 2f
            val ty = m.heightPixels - (72 + 28) * m.density
            return hypot(cx - tx, cy - ty) < 90 * m.density
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y; moved = false
                    view.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).start()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!moved && hypot(dx, dy) > 12 * context.resources.displayMetrics.density) { moved = true; showTrash(context) }
                    if (moved) {
                        p.x = (startX + dx).toInt(); p.y = (startY + dy).toInt()
                        runCatching { wm.updateViewLayout(view, p) }
                        trash?.animate()?.scaleX(if (overTrash()) 1.25f else 1f)?.scaleY(if (overTrash()) 1.25f else 1f)?.setDuration(90)?.start()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.animate().scaleX(1f).scaleY(1f).setDuration(80).start()
                    if (!moved) {
                        if (e.actionMasked == MotionEvent.ACTION_UP) toggle(context)
                        return true
                    }
                    if (overTrash()) {
                        AppLog.i(TAG, "Chat head put away by the user")
                        hide(context)
                        return true
                    }
                    hideTrash(context)
                    // Settles on the nearer side.
                    val m = context.resources.displayMetrics
                    val target = if (p.x + view.width / 2 < m.widthPixels / 2) -view.paddingLeft else m.widthPixels - view.width + view.paddingRight
                    p.y = p.y.coerceIn(0, m.heightPixels - view.height)
                    ValueAnimator.ofInt(p.x, target).apply {
                        duration = 260
                        interpolator = OvershootInterpolator(1.2f)
                        addUpdateListener { a -> p.x = a.animatedValue as Int; runCatching { wm.updateViewLayout(view, p) } }
                        start()
                    }
                    lastX = target; lastY = p.y
                    beforeOpen = null
                }
            }
            return true
        }
    }
}
