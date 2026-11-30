package dev.iptvplayer.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import dev.iptvplayer.R
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The guide's background: the base colour plus one faint orbit-like arc. It rises
 * from the left edge just above Search, levels out exactly in the gap between the
 * clock's time and date (so it threads through the clock without touching the
 * digits), then runs on behind the preview to leave the right edge higher up.
 * Sparkles ride along it, each in a small break in the line.
 * Rebuilt only when the screen or the clock's position changes; drawing is two paths.
 */
class GuideBackground(ctx: Context) : Drawable() {
    private val bg = ctx.getColor(R.color.bg)
    private val dp = ctx.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * dp
        strokeCap = Paint.Cap.ROUND
        color = ctx.getColor(R.color.arc)
    }
    private val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ctx.getColor(R.color.arc_sparkle) }
    private val path = Path()
    private val sparkles = Path()

    /** The clock's horizontal centre and the middle of the gap between time and date. */
    private var clockX = Float.NaN
    private var gapY = Float.NaN

    /**
     * Anchors the arc to the clock. Called after layout; a no-op unless the clock
     * actually moved (its width changes only when the hour gains or loses a digit).
     */
    fun setClock(centreX: Float, gapY: Float) {
        if (centreX == clockX && gapY == this.gapY) return
        clockX = centreX
        this.gapY = gapY
        rebuild()
        invalidateSelf()
    }

    override fun onBoundsChange(b: android.graphics.Rect) = rebuild()

    private fun rebuild() {
        val b = bounds
        if (b.isEmpty) return
        // Layout values come from a 960 × 540 dp frame, scaled to the screen.
        val sx = b.width() / 960f
        val sy = b.height() / 540f
        // The arc's crest sits level in the clock's time/date gap (a nominal spot until the
        // real clock is known), and the circle also passes the left edge just above Search.
        val crestX = if (clockX.isNaN()) b.left + 570 * sx else clockX
        val crestY = if (gapY.isNaN()) b.top + 60 * sy else gapY
        val dx = crestX - b.left
        val drop = b.top + 212 * sy - crestY
        val rad = (dx * dx + drop * drop) / (2 * drop)
        val cx = crestX
        val cy = crestY + rad
        fun yAt(x: Float) = cy - sqrt(rad * rad - (x - cx) * (x - cx))
        val xs = b.left - 40 * sx; val xe = b.right + 40 * sx
        val a0 = atan2(yAt(xs) - cy, xs - cx)
        val a1 = atan2(yAt(xe) - cy, xe - cx)

        // Sparkles placed by their x in the frame: (x, size in dp).
        val spots = listOf(30f to 5f, 290f to 7f, 330f to 3.5f, 455f to 4.5f).map { (x, size) ->
            val px = b.left + x * sx
            Triple(px, yAt(px), size * dp)
        }
        sparkles.rewind()
        for ((x, y, r) in spots) addSparkle(x, y, r)

        // The line, sampled finely and lifted around each sparkle to leave a small gap.
        val pad = 3.5f * dp
        path.rewind()
        var drawing = false
        val steps = 800
        for (i in 0..steps) {
            val a = a0 + (a1 - a0) * i / steps
            val x = cx + rad * cos(a)
            val y = cy + rad * sin(a)
            val inGap = spots.any { (px, py, pr) -> hypot(x - px, y - py) < pr + pad }
            when {
                inGap -> drawing = false
                drawing -> path.lineTo(x, y)
                else -> { path.moveTo(x, y); drawing = true }
            }
        }
    }

    /** A four-point sparkle centred on (x, y). */
    private fun addSparkle(x: Float, y: Float, r: Float) {
        val i = r * 0.26f
        sparkles.moveTo(x, y - r)
        sparkles.lineTo(x + i, y - i); sparkles.lineTo(x + r, y); sparkles.lineTo(x + i, y + i)
        sparkles.lineTo(x, y + r); sparkles.lineTo(x - i, y + i); sparkles.lineTo(x - r, y)
        sparkles.lineTo(x - i, y - i)
        sparkles.close()
    }

    override fun draw(c: Canvas) {
        c.drawColor(bg)
        c.drawPath(path, paint)
        c.drawPath(sparkles, sparkPaint)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(cf: ColorFilter?) = Unit
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.OPAQUE
}

/**
 * Paints the guide background into the four corners of its bounds, so the video
 * underneath appears to have rounded corners. The player uses a SurfaceView
 * (best for 4K and smooth playback), which can't be clipped to a shape itself.
 *
 * The corners show [source] (the guide's own background, arc included) rather than
 * a flat colour, so the arc stays continuous right up to the video's rounded edge.
 */
class CornerMask @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    var source: Drawable? = null
        set(v) { field = v; invalidate() }

    private val radius = 16 * resources.displayMetrics.density
    private val bg = ctx.getColor(R.color.bg)
    private val path = Path()
    private val rect = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        path.rewind()
        // rewind() resets the fill type, so set it each time: even-odd leaves the
        // rounded rectangle out and keeps only the four corners.
        path.fillType = Path.FillType.EVEN_ODD
        path.addRect(rect, Path.Direction.CW)
        path.addRoundRect(rect, radius, radius, Path.Direction.CW)
    }

    override fun onDraw(c: Canvas) {
        c.save()
        c.clipPath(path)
        val s = source
        if (s == null) c.drawColor(bg) else {
            // The source covers the whole guide, which starts at the window's top-left.
            c.translate(-left.toFloat(), -top.toFloat())
            s.draw(c)
        }
        c.restore()
    }
}
