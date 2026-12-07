package app.betterui.island

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader

/**
 * A still, realistic camera lens drawn in a side punch: a dark metal barrel ring, deep glass,
 * a coloured anti-reflection coating catching the light, the inner element rings and one soft
 * specular highlight from the top left. Drawn in code (no images), never animated.
 *
 * Styles:
 *  - main: a wide lens, big aperture, purple-green coating.
 *  - tele: a telephoto, deeper and narrower, more element rings, blue coating.
 *  - sensor: a flat depth/flash sensor: dark matte window with a small emitter.
 * [tint] 0..1 sets how strongly the coating colour shows.
 */
class CameraLens {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    fun draw(canvas: Canvas, x: Float, y: Float, r: Float, fade: Float, style: String, tint: Float, left: Boolean) {
        if (r < 1f || fade <= 0.01f) return
        val a = (255 * fade).toInt()
        canvas.save()
        canvas.translate(x, y)
        when (style) {
            Prefs.LENS_SENSOR -> sensor(canvas, r, a, tint)
            Prefs.LENS_TELE -> glass(canvas, r, a, tint, aperture = 0.52f, rings = 3, coat = 0xFF3D6BFF.toInt(), coat2 = 0xFF34C6D8.toInt())
            else -> glass(canvas, r, a, tint, aperture = 0.66f, rings = 2, coat = 0xFF8A4DFF.toInt(), coat2 = 0xFF3BD68A.toInt())
        }
        canvas.restore()
        fill.shader = null
        ring.shader = null
    }

    private fun glass(canvas: Canvas, r: Float, a: Int, tint: Float, aperture: Float, rings: Int, coat: Int, coat2: Int) {
        // Barrel: a dark brushed-metal ring, lit a touch at the top.
        val br = r * 0.86f
        ring.strokeWidth = r * 0.10f
        ring.shader = RadialGradient(0f, -br, br * 2f, intArrayOf(Color.rgb(70, 72, 78), Color.rgb(22, 23, 26)), null, Shader.TileMode.CLAMP)
        ring.alpha = a
        canvas.drawCircle(0f, 0f, br, ring)
        ring.shader = null

        // Deep glass: near black at the centre, a cold dark grey towards the barrel.
        val gr = r * 0.80f
        fill.shader = RadialGradient(0f, 0f, gr, intArrayOf(Color.rgb(3, 3, 6), Color.rgb(10, 11, 16), Color.rgb(26, 28, 36)), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        fill.alpha = a
        canvas.drawCircle(0f, 0f, gr, fill)

        // The inner element rings, very faint.
        ring.strokeWidth = r * 0.025f
        for (i in 0 until rings) {
            val rr = gr * (aperture + (1f - aperture) * (i + 1) / (rings + 1f))
            ring.color = Color.argb((40 * a / 255f).toInt(), 150, 160, 185)
            canvas.drawCircle(0f, 0f, rr, ring)
        }

        // Aperture: the darkest disc, edged by the coating colour.
        val ar = gr * aperture
        fill.shader = RadialGradient(
            -ar * 0.25f, -ar * 0.25f, ar * 1.3f,
            intArrayOf(withAlpha(coat, 0.55f * tint * a / 255f), withAlpha(coat2, 0.35f * tint * a / 255f), Color.argb(a, 2, 2, 4)),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
        )
        fill.alpha = 255
        canvas.drawCircle(0f, 0f, ar, fill)
        // The pupil.
        fill.shader = RadialGradient(0f, 0f, ar * 0.45f, intArrayOf(Color.argb(a, 0, 0, 0), Color.argb(0, 0, 0, 0)), null, Shader.TileMode.CLAMP)
        canvas.drawCircle(0f, 0f, ar * 0.45f, fill)

        // Coating reflection: a soft crescent of colour low on the right.
        fill.shader = RadialGradient(gr * 0.35f, gr * 0.4f, gr * 0.55f, intArrayOf(withAlpha(coat2, 0.35f * tint * a / 255f), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        canvas.drawCircle(0f, 0f, gr, fill)

        // One soft highlight top left and a small sharp glint.
        fill.shader = RadialGradient(-gr * 0.38f, -gr * 0.42f, gr * 0.42f, intArrayOf(Color.argb((70 * a / 255f).toInt(), 255, 255, 255), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        canvas.drawCircle(0f, 0f, gr, fill)
        fill.shader = null
        fill.color = Color.argb((200 * a / 255f).toInt(), 255, 255, 255)
        canvas.drawCircle(-gr * 0.36f, -gr * 0.40f, r * 0.06f, fill)
    }

    private fun sensor(canvas: Canvas, r: Float, a: Int, tint: Float) {
        val gr = r * 0.80f
        ring.strokeWidth = r * 0.08f
        ring.color = Color.argb(a, 34, 35, 40)
        canvas.drawCircle(0f, 0f, r * 0.86f, ring)
        fill.shader = RadialGradient(0f, 0f, gr, intArrayOf(Color.rgb(14, 12, 16), Color.rgb(24, 20, 26)), null, Shader.TileMode.CLAMP)
        fill.alpha = a
        canvas.drawCircle(0f, 0f, gr, fill)
        // A small emitter behind a red-tinted filter.
        fill.shader = RadialGradient(0f, 0f, gr * 0.32f, intArrayOf(withAlpha(0xFF7A1F2E.toInt(), (0.3f + 0.7f * tint) * a / 255f), Color.argb(a, 10, 8, 12)), null, Shader.TileMode.CLAMP)
        fill.alpha = 255
        canvas.drawCircle(0f, 0f, gr * 0.32f, fill)
        fill.shader = RadialGradient(-gr * 0.35f, -gr * 0.4f, gr * 0.5f, intArrayOf(Color.argb((40 * a / 255f).toInt(), 255, 255, 255), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
        canvas.drawCircle(0f, 0f, gr, fill)
    }

    private fun withAlpha(c: Int, a: Float) = (c and 0x00FFFFFF) or ((255 * a.coerceIn(0f, 1f)).toInt() shl 24)
}
