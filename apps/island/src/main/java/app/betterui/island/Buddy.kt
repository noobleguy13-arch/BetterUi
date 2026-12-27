/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.BatteryManager
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/** The little companion's characters and settings. All of them are drawn here; none is anyone's mascot. */
object Buddy {
    const val BLOB = "blob"
    const val CAT = "cat"
    const val GHOST = "ghost"
    const val PICTURE = "picture"
    val DRAWN get() = listOf(BLOB to tr(R.string.blob), CAT to tr(R.string.cat), GHOST to tr(R.string.ghost))

    const val SIZE = 56
    const val X = 60
    const val Y = 160
    /** At or under this, off the charger, it sleeps. */
    const val SLEEPY = 15

    val COLORS = intArrayOf(
        0xFF8AB8FF.toInt(), 0xFF7FE0B0.toInt(), 0xFFFFD166.toInt(), 0xFFFF9E80.toInt(),
        0xFFF5A3C7.toInt(), 0xFFB9A6FF.toInt(), 0xFFF2F2F5.toInt(),
    )

    fun who(p: SharedPreferences) = p.getString(Prefs.BUDDY_WHO, BLOB) ?: BLOB

    fun file(context: Context) = File(context.filesDir, "buddy.png")

    fun load(context: Context): Bitmap? =
        file(context).takeIf { it.exists() }?.let { f -> runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull() }

    fun import(context: Context, uri: Uri): Boolean =
        StatusOverlay.importPicture(context, uri, file(context), 640f).also {
            if (it) Prefs.get(context).edit().putLong(Prefs.BUDDY_VERSION, System.currentTimeMillis()).apply()
        }

    /** The whole screen, bars included, in dp. */
    fun screenDp(context: Context): Pair<Int, Int> {
        val b = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        val dp = context.resources.displayMetrics.density
        return (b.width() / dp).toInt() to (b.height() / dp).toInt()
    }
}

/** Keeps the companion on the screen, in a small window that lets every touch through. */
class BuddyOverlay(private val service: IslandAccessibilityService) {
    private val wm = service.getSystemService(WindowManager::class.java)
    private val prefs = Prefs.get(service)
    private val dp = service.resources.displayMetrics.density
    private var view: BuddyView? = null
    private var picture: Bitmap? = null
    private var version = -1L
    private var level = 100
    private var plugged = false
    private var listening = false
    private var moving: PointF? = null

    private val battery = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = CoreLog.guard(service, "companion") {
            read(i)
            view?.mood(plugged, level)
            Unit
        }
    }

    private fun read(i: Intent) {
        level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) * 100 / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    }

    fun refresh() {
        if (!Prefs.master(prefs) || !prefs.getBoolean(Prefs.BUDDY_ON, false)) {
            stop()
            return
        }
        if (!listening) {
            listening = true
            service.registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { read(it) }
        }
        val who = Buddy.who(prefs)
        val v = prefs.getLong(Prefs.BUDDY_VERSION, 0L)
        if (v != version) {
            version = v
            picture = Buddy.load(service)
        }
        val portrait = service.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        if (!portrait || StandbyActivity.current != null || (who == Buddy.PICTURE && picture == null)) {
            remove()
            return
        }
        val side = (prefs.getInt(Prefs.BUDDY_SIZE, Buddy.SIZE) * dp * BuddyView.ROOM).toInt().coerceAtLeast(1)
        val lp = (view?.layoutParams as? WindowManager.LayoutParams) ?: WindowManager.LayoutParams(
            side, side,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        }
        lp.width = side
        lp.height = side
        val x = moving?.x ?: prefs.getInt(Prefs.BUDDY_X, Buddy.X).toFloat()
        val y = moving?.y ?: prefs.getInt(Prefs.BUDDY_Y, Buddy.Y).toFloat()
        lp.x = (x * dp - side / 2f).toInt()
        lp.y = (y * dp - side / 2f).toInt()
        val cur = view
        if (cur == null) {
            val nv = BuddyView(service)
            val added = runCatching { wm.addView(nv, lp) }
            if (added.isFailure) {
                CoreLog.guard(service, "companion window") { added.getOrThrow() }
                return
            }
            view = nv
        } else {
            runCatching { wm.updateViewLayout(cur, lp) }
        }
        view?.apply {
            look(who, prefs.getInt(Prefs.BUDDY_COLOR, Buddy.COLORS[0]), picture, prefs.getInt(Prefs.BUDDY_TURN, 0).toFloat())
            moves = prefs.getBoolean(Prefs.BUDDY_MOVES, true)
            mood(plugged, level)
        }
    }

    /** Follows a finger on the settings page (dp), leaning into the movement. */
    fun moveTo(x: Float, y: Float) {
        val dx = x - (moving?.x ?: x)
        moving = PointF(x, y)
        refresh()
        view?.nudge(dx)
    }

    fun moveEnd() {
        moving = null
    }

    fun onScreen(on: Boolean) {
        if (on) refresh() else remove()
    }

    private fun remove() {
        view?.let { runCatching { wm.removeViewImmediate(it) } }
        view = null
    }

    fun stop() {
        if (listening) runCatching { service.unregisterReceiver(battery) }
        listening = false
        remove()
    }
}

/**
 * Draws the companion. It is still nearly all the time and only asks for frames while it blinks,
 * looks around, hops or sways, so it costs next to nothing to keep on the screen.
 */
class BuddyView(context: Context) : View(context) {
    private enum class Act(val seconds: Float) { BLINK(0.18f), LOOK(1.7f), HOP(0.75f), BREATHE(2.4f) }

    private var who = Buddy.BLOB
    private var color = Buddy.COLORS[0]
    private var picture: Bitmap? = null
    private var turn = 0f
    private var charging = false
    private var asleep = false
    var moves = true
        set(v) {
            if (field == v) return
            field = v
            if (!v) act = null
            plan()
            invalidate()
        }

    private var act: Act? = null
    private var t = 0f
    private var side = 1f
    private val lean = Spring(0f, epsilon = 0.05f).apply { tune(0.45f, 0.55f) }

    private var last = 0L
    private var looping = false
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = INK
    }
    private val letters = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.DEFAULT_BOLD
        setShadowLayer(3f, 0f, 0f, 0x99000000.toInt())
    }
    private val path = Path()
    private val rect = RectF()

    fun look(who: String, color: Int, picture: Bitmap?, turn: Float) {
        if (who == this.who && color == this.color && picture === this.picture && turn == this.turn) return
        this.who = who
        this.color = color
        this.picture = picture
        this.turn = turn
        invalidate()
    }

    fun mood(charging: Boolean, level: Int) {
        val sleepy = !charging && level <= Buddy.SLEEPY
        if (charging == this.charging && sleepy == asleep) return
        val pluggedIn = charging && !this.charging
        this.charging = charging
        asleep = sleepy
        invalidate()
        if (pluggedIn) hop() else plan()
    }

    /** A push sideways, in dp. */
    fun nudge(dx: Float) {
        if (!moves) return
        lean.velocity = (lean.velocity + dx * 22f).coerceIn(-420f, 420f)
        run()
    }

    fun hop() = start(Act.HOP)

    private fun start(a: Act) {
        if (!moves || !ValueAnimator.areAnimatorsEnabled()) return
        act = a
        t = 0f
        if (a == Act.LOOK) side = if (Random.nextBoolean()) 1f else -1f
        run()
    }

    private val next = Runnable {
        start(
            when {
                asleep -> Act.BREATHE
                charging -> if (Random.nextInt(3) > 0) Act.HOP else Act.BLINK
                else -> when (Random.nextInt(8)) {
                    in 0..4 -> Act.BLINK
                    in 5..6 -> Act.LOOK
                    else -> Act.HOP
                }
            },
        )
    }

    /** Lines up the next little movement. */
    private fun plan() {
        removeCallbacks(next)
        if (moves && isAttachedToWindow) postDelayed(next, if (asleep) 3500L else Random.nextLong(2200L, 5500L))
    }

    private val frame = object : Runnable {
        override fun run() {
            val now = System.nanoTime()
            val dt = ((now - last) / 1e9f).coerceIn(0f, 0.05f)
            last = now
            if (advance(dt)) postOnAnimation(this) else {
                looping = false
                plan()
            }
        }
    }

    private fun run() {
        removeCallbacks(next)
        if (looping || !isAttachedToWindow) return
        looping = true
        last = System.nanoTime()
        postOnAnimation(frame)
    }

    /** One step; false once nothing moves any more. */
    fun advance(dt: Float): Boolean {
        act?.let {
            t += dt
            if (t >= it.seconds) act = null
        }
        val swaying = lean.step(dt)
        invalidate()
        return act != null || swaying
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        plan()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(next)
        removeCallbacks(frame)
        looping = false
        act = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val u = minOf(width, height) / ROOM / 100f
        val p = act?.let { (t / it.seconds).coerceIn(0f, 1f) } ?: 0f
        var up = 0f
        var squash = 0f
        when (act) {
            Act.HOP -> when {
                p < 0.2f -> squash = sin(p / 0.2f * PI.toFloat() / 2f) * 0.16f
                p < 0.7f -> {
                    val q = (p - 0.2f) / 0.5f
                    up = 4f * q * (1f - q) * 20f
                    // Low on the ground, tall as it leaves, then ready to land.
                    squash = 0.16f - 0.26f * CoreUi.seg(q, 0f, 0.3f) + 0.1f * CoreUi.seg(q, 0.6f, 1f)
                }
                else -> {
                    val q = (p - 0.7f) / 0.3f
                    squash = sin(q * 2f * PI.toFloat()) * 0.12f * (1f - q)
                }
            }
            Act.BREATHE -> squash = -sin(p * PI.toFloat()) * 0.05f
            else -> {}
        }
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.rotate(turn)
        canvas.scale(u, u)
        // From here one unit is a hundredth of its size, with 0,0 in its middle and its feet at 50.
        canvas.translate(0f, 50f - up)
        canvas.rotate(lean.value.coerceIn(-35f, 35f))
        canvas.save()
        canvas.scale(1f + squash, 1f - squash)
        canvas.translate(0f, -50f)
        if (who == Buddy.PICTURE) picture(canvas) else {
            body(canvas)
            face(canvas, p)
        }
        canvas.restore()
        canvas.translate(0f, -50f)
        if (asleep) snore(canvas, p)
        if (charging) bolt(canvas)
        canvas.restore()
    }

    private fun picture(canvas: Canvas) {
        val b = picture ?: return
        val k = 100f / maxOf(b.width, b.height)
        rect.set(-b.width * k / 2f, 50f - b.height * k, b.width * k / 2f, 50f)
        fill.color = Color.BLACK
        canvas.drawBitmap(b, null, rect, fill)
    }

    private fun body(canvas: Canvas) {
        path.rewind()
        when (who) {
            Buddy.CAT -> {
                // Tail behind, then ears, then the round body over their feet.
                line.color = shade(color, 0.82f)
                line.strokeWidth = 11f
                path.moveTo(30f, 40f)
                path.cubicTo(56f, 42f, 50f, 14f, 44f, 4f)
                canvas.drawPath(path, line)
                line.color = INK
                path.rewind()
                for (s in intArrayOf(-1, 1)) {
                    path.moveTo(s * 40f, 4f)
                    path.lineTo(s * 36f, -42f)
                    path.quadTo(s * 34f, -50f, s * 27f, -45f)
                    path.lineTo(s * 4f, -22f)
                    path.close()
                }
                fill.color = color
                canvas.drawPath(path, fill)
                path.rewind()
                for (s in intArrayOf(-1, 1)) {
                    path.moveTo(s * 33f, -14f)
                    path.lineTo(s * 31f, -36f)
                    path.lineTo(s * 17f, -23f)
                    path.close()
                }
                fill.color = 0x66FF8FA8
                canvas.drawPath(path, fill)
                fill.color = color
                rect.set(-42f, -30f, 42f, 50f)
                canvas.drawRoundRect(rect, 38f, 36f, fill)
            }
            Buddy.GHOST -> {
                path.moveTo(-38f, 44f)
                path.lineTo(-38f, -8f)
                path.cubicTo(-38f, -62f, 38f, -62f, 38f, -8f)
                path.lineTo(38f, 44f)
                // Three soft waves for a hem.
                path.quadTo(31f, 56f, 25.3f, 44f)
                path.quadTo(19f, 34f, 12.7f, 44f)
                path.quadTo(0f, 60f, -12.7f, 44f)
                path.quadTo(-19f, 34f, -25.3f, 44f)
                path.quadTo(-31f, 56f, -38f, 44f)
                path.close()
                fill.color = color
                canvas.drawPath(path, fill)
            }
            else -> {
                // A drop of jelly: round on top, sitting wide on the ground.
                path.moveTo(-34f, 50f)
                path.cubicTo(-58f, 48f, -44f, -42f, 0f, -44f)
                path.cubicTo(44f, -42f, 58f, 48f, 34f, 50f)
                path.close()
                fill.color = color
                canvas.drawPath(path, fill)
            }
        }
        fill.color = 0x40FFFFFF
        rect.set(-24f, -30f, -8f, -20f)
        canvas.save()
        canvas.rotate(-24f, -16f, -25f)
        if (who != Buddy.CAT) canvas.drawOval(rect, fill)
        canvas.restore()
    }

    private fun face(canvas: Canvas, p: Float) {
        val dx = if (act == Act.LOOK) side * 7f * CoreUi.seg(p, 0f, 0.15f) * CoreUi.seg(p, 1f, 0.85f) else 0f
        val open = if (act == Act.BLINK) 1f - sin(p * PI.toFloat()) else 1f
        val y = 4f
        line.strokeWidth = 5f
        for (s in intArrayOf(-1, 1)) {
            val x = s * 16f + dx
            when {
                asleep -> { rect.set(x - 7f, y - 6f, x + 7f, y + 5f); canvas.drawArc(rect, 20f, 140f, false, line) }
                charging -> { rect.set(x - 7f, y - 5f, x + 7f, y + 8f); canvas.drawArc(rect, 200f, 140f, false, line) }
                open < 0.25f -> canvas.drawLine(x - 6f, y, x + 6f, y, line)
                else -> {
                    fill.color = INK
                    rect.set(x - 6.5f, y - 9f * open, x + 6.5f, y + 9f * open)
                    canvas.drawOval(rect, fill)
                    fill.color = Color.WHITE
                    if (open > 0.7f) canvas.drawCircle(x + 2f, y - 4f, 2.4f, fill)
                }
            }
            fill.color = 0x55FF6F91
            canvas.drawCircle(s * 29f + dx * 0.6f, y + 13f, 5.5f, fill)
        }
        line.strokeWidth = 4f
        if (who == Buddy.CAT) {
            rect.set(dx - 8f, y + 6f, dx, y + 14f)
            canvas.drawArc(rect, 10f, 160f, false, line)
            rect.offset(8f, 0f)
            canvas.drawArc(rect, 10f, 160f, false, line)
        } else if (!asleep) {
            rect.set(dx - 6f, y + 5f, dx + 6f, y + 15f)
            canvas.drawArc(rect, 20f, 140f, false, line)
        }
    }

    private fun snore(canvas: Canvas, p: Float) {
        val lift = if (act == Act.BREATHE) p else 0f
        letters.textSize = 20f
        canvas.drawText("z", 38f, -38f - 5f * lift, letters)
        letters.textSize = 14f
        canvas.drawText("z", 52f, -54f - 8f * lift, letters)
    }

    private fun bolt(canvas: Canvas) {
        path.rewind()
        path.moveTo(52f, -62f)
        path.lineTo(40f, -42f)
        path.lineTo(48f, -42f)
        path.lineTo(44f, -26f)
        path.lineTo(58f, -48f)
        path.lineTo(50f, -48f)
        path.close()
        fill.color = 0xFFFFD54A.toInt()
        canvas.drawPath(path, fill)
    }

    private fun shade(c: Int, k: Float) =
        Color.rgb((Color.red(c) * k).toInt(), (Color.green(c) * k).toInt(), (Color.blue(c) * k).toInt())

    companion object {
        /** The window is this much bigger than the companion, for hops, sways and turns. */
        const val ROOM = 1.8f
        private const val INK = 0xFF1B1B22.toInt()
    }
}

/** The drawn companions side by side; the chosen one sits in a ring. */
@SuppressLint("ViewConstructor")
class BuddyPicker(context: Context, private val prefs: SharedPreferences, private val onPick: (String) -> Unit) : View(context) {
    private val dp = resources.displayMetrics.density
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG)
    private val name = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13f * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
    }
    private val views = Buddy.DRAWN.map { BuddyView(context) }
    private val rect = RectF()
    private val colorListener = SharedPreferences.OnSharedPreferenceChangeListener { _, k -> if (k == Prefs.BUDDY_COLOR) invalidate() }

    init { contentDescription = tr(R.string.choose_a_companion, Buddy.DRAWN.joinToString { it.second }) }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        prefs.registerOnSharedPreferenceChangeListener(colorListener)
    }

    override fun onDetachedFromWindow() {
        prefs.unregisterOnSharedPreferenceChangeListener(colorListener)
        super.onDetachedFromWindow()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val i = (event.x / (width / views.size.toFloat())).toInt().coerceIn(0, views.size - 1)
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onPick(Buddy.DRAWN[i].first)
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val who = Buddy.who(prefs)
        val color = prefs.getInt(Prefs.BUDDY_COLOR, Buddy.COLORS[0])
        val slot = width / views.size.toFloat()
        val side = (56f * dp * BuddyView.ROOM).toInt()
        for ((i, v) in views.withIndex()) {
            val (id, label) = Buddy.DRAWN[i]
            val cx = slot * (i + 0.5f)
            rect.set(cx - 44f * dp, 10f * dp, cx + 44f * dp, 94f * dp)
            if (id == who) {
                ring.style = Paint.Style.FILL
                ring.color = 0x1FFFFFFF
                canvas.drawRoundRect(rect, 24f * dp, 24f * dp, ring)
                ring.style = Paint.Style.STROKE
                ring.strokeWidth = 2f * dp
                ring.color = OneUi.BLUE
                canvas.drawRoundRect(rect, 24f * dp, 24f * dp, ring)
            }
            v.look(id, color, null, 0f)
            v.layout(0, 0, side, side)
            canvas.save()
            canvas.translate(cx - side / 2f, rect.centerY() - side / 2f)
            v.draw(canvas)
            canvas.restore()
            name.color = if (id == who) Color.WHITE else OneUi.SUMMARY
            canvas.drawText(label, cx, 113f * dp, name)
        }
    }
}
