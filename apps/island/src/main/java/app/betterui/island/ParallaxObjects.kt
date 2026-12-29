/*
 * Copyright 2026, BetterUi contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package app.betterui.island

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * Finds the outline of the thing at a point of a picture, on the phone and offline.
 *
 * The model is MagicTouch from MediaPipe (Google, Apache License 2.0), its weights stored in 8 bits.
 */
class ObjectFinder(context: Context, picture: Bitmap) : AutoCloseable {
    private val image = PictureDepth.pixels(picture, IN, IN)
    private val model = Interpreter(PictureDepth.asset(context, MODEL), Interpreter.Options().setNumThreads(4))
    private val input = ByteBuffer.allocateDirect(IN * IN * 4 * 4).order(ByteOrder.nativeOrder())
    private val output = ByteBuffer.allocateDirect(IN * IN * 4).order(ByteOrder.nativeOrder())

    /** What is at ([x], [y]), 0..1 each way, as a [w] x [h] mask. */
    fun at(x: Float, y: Float, w: Int, h: Int): BooleanArray {
        val cx = (x * IN).toInt()
        val cy = (y * IN).toInt()
        input.rewind()
        for (i in image.indices) {
            val p = image[i]
            input.putFloat((p shr 16 and 255) / 255f)
            input.putFloat((p shr 8 and 255) / 255f)
            input.putFloat((p and 255) / 255f)
            val dx = i % IN - cx
            val dy = i / IN - cy
            input.putFloat(if (dx * dx + dy * dy <= DOT * DOT) 1f else 0f)
        }
        input.rewind()
        output.rewind()
        model.run(input, output)
        output.rewind()
        val out = FloatArray(IN * IN).also { output.asFloatBuffer().get(it) }
        val m = PictureDepth.scale(out, IN, IN, w, h)
        return BooleanArray(w * h) { m[it] > 0.5f }
    }

    override fun close() = model.close()

    private companion object {
        const val MODEL = "depth/magic_touch_int8.tflite"
        const val IN = 512
        /** The finger's spot, in points of the model's picture. */
        const val DOT = 5
    }
}

/**
 * The user's picture, to tap things in. Each tap adds the thing under it to the selection; a tap on
 * something selected takes it out again. [apply] then marks the selection as near or far.
 */
@SuppressLint("ViewConstructor")
class ObjectPicker(context: Context, private val onChange: (Boolean) -> Unit) : View(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val at = RectF()
    private val clip = Path()
    private var picture: Bitmap? = null
    private var w = 0
    private var h = 0
    private var marks = ByteArray(0)
    private var overlay: Bitmap? = null

    // Only touched on the main thread.
    private val chosen = ArrayList<BooleanArray>()
    private var looking = false

    // Only touched on the worker.
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var finder: ObjectFinder? = null

    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            tap((e.x - at.left) / at.width(), (e.y - at.top) / at.height())
            return true
        }
    })

    init {
        contentDescription = tr(R.string.objects_picture)
    }

    private fun background(work: () -> Unit) = runCatching {
        worker.execute {
            try {
                work()
            } catch (e: RuntimeException) {
                failed(e)
            } catch (e: java.io.IOException) {
                failed(e)
            } catch (e: LinkageError) {
                // No native library for this phone's processor.
                failed(e)
            }
        }
    }

    private fun failed(e: Throwable) {
        CoreLog.error(context, "object finder", e)
        post {
            looking = false
            invalidate()
            android.widget.Toast.makeText(context, tr(R.string.objects_failed), android.widget.Toast.LENGTH_LONG).show()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (picture != null) return
        background {
            val p = BitmapFactory.decodeFile(Parallax.picture(context).path) ?: return@background
            val pw = PictureDepth.WIDTH
            val ph = PictureDepth.height(p)
            val m = Parallax.marks(context, pw, ph) ?: ByteArray(pw * ph)
            post {
                picture = p
                w = pw
                h = ph
                marks = m
                redraw()
                requestLayout()
            }
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        background {
            finder?.close()
            finder = null
        }
        worker.shutdown()
    }

    private fun tap(x: Float, y: Float) {
        val p = picture ?: return
        if (looking || x !in 0f..1f || y !in 0f..1f) return
        val i = (y * h).toInt().coerceAtMost(h - 1) * w + (x * w).toInt().coerceAtMost(w - 1)
        if (chosen.removeAll { it[i] }) {
            redraw()
            return
        }
        looking = true
        invalidate()
        background {
            val f = finder ?: ObjectFinder(context, p).also { finder = it }
            val m = f.at(x, y, w, h)
            post {
                looking = false
                if (m.any { it }) {
                    chosen += m
                    redraw()
                } else {
                    invalidate()
                    android.widget.Toast.makeText(context, tr(R.string.objects_nothing), android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /** The marks with the selection set to [mark], one of [PictureDepth.NEAR], [PictureDepth.FAR] and 0. */
    fun marked(mark: Byte) = ByteArray(marks.size) { i -> if (chosen.any { it[i] }) mark else marks[i] }

    private fun redraw() {
        val accent = AppTheme.accent.color and 0xFFFFFF
        val some = chosen.isNotEmpty()
        val px = IntArray(w * h) { i ->
            when {
                some && chosen.any { it[i] } -> 0x66000000 or accent
                some -> 0x80000000.toInt()
                marks[i] == PictureDepth.NEAR -> 0x66000000 or accent
                marks[i] == PictureDepth.FAR -> 0x99000000.toInt()
                else -> 0
            }
        }
        // Colours with alpha: createBitmap takes them unmultiplied.
        overlay = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        onChange(some)
        invalidate()
    }

    override fun onMeasure(ws: Int, hs: Int) {
        val across = MeasureSpec.getSize(ws)
        val p = picture
        val tall = if (p == null) 300 * dp else min((across - 32 * dp) * p.height / p.width, resources.displayMetrics.heightPixels * 0.6f)
        setMeasuredDimension(across, (tall + 24 * dp).toInt())
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent) = taps.onTouchEvent(e)

    override fun onDraw(canvas: Canvas) {
        val p = picture ?: return
        val s = min((width - 32 * dp) / p.width, (height - 24 * dp) / p.height)
        val dw = p.width * s
        val dh = p.height * s
        at.set((width - dw) / 2f, (height - dh) / 2f, (width + dw) / 2f, (height + dh) / 2f)
        canvas.save()
        clip.rewind()
        clip.addRoundRect(at, 16 * dp, 16 * dp, Path.Direction.CW)
        canvas.clipPath(clip)
        paint.alpha = if (looking) 150 else 255
        canvas.drawBitmap(p, null, at, paint)
        paint.alpha = 255
        overlay?.let { canvas.drawBitmap(it, null, at, paint) }
        canvas.restore()
    }
}
