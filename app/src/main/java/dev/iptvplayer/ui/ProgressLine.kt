package dev.iptvplayer.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import dev.iptvplayer.R
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

/**
 * Programme progress drawn as a comet. The elapsed part is a solid bar that, just
 * behind the current position, widens smoothly into a round head; the time still to
 * come is a thinner, dimmer line.
 *
 * The widening follows h(x) = bar + a·xⁿ, which leaves the bar with zero slope and
 * meets the head exactly along its tangent, so the outline has no corners anywhere.
 * [progress] is 0..1000.
 */
class ProgressLine @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    var progress: Int = 0
        set(v) { field = v.coerceIn(0, 1000); invalidate() }

    private val dp = resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ctx.getColor(R.color.cell_row) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ctx.getColor(R.color.accent) }
    private val shape = Path()
    private val oval = RectF()

    private val headR = 4.5f * dp
    /** Half-thickness of the elapsed bar (3dp) and of the line still to come (1.5dp). */
    private val barT = 1.5f * dp
    private val trackT = 0.75f * dp
    /** Where the tail meets the head, in degrees back from its top. Smaller = longer, gentler tail. */
    private val meetDeg = 11.0
    /** Curve exponent: higher keeps the tail slim for longer before it swells. */
    private val n = 2.4

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(getDefaultSize(suggestedMinimumWidth, widthMeasureSpec), (2 * headR + 2 * dp).toInt())
    }

    override fun onDraw(c: Canvas) {
        val cy = height / 2f
        val w = width.toFloat()
        val hx = (w * progress / 1000f).coerceIn(headR + dp, w - headR - dp)
        c.drawRoundRect(hx, cy - trackT, w, cy + trackT, trackT, trackT, track)

        // Tangent point on the head and the tail length that makes h(x) meet it smoothly:
        // h(len) = ty and h'(len) = tan(phi)  =>  len = n·(ty − bar) / tan(phi).
        val phi = Math.toRadians(meetDeg)
        val tx = hx - headR * sin(phi).toFloat()
        val ty = headR * cos(phi).toFloat()
        val len = (n * (ty - barT) / tan(phi)).toFloat()
        val sx = tx - len                      // where the swell begins (may be < 0 early on)
        val a = (ty - barT) / len.toDouble().pow(n).toFloat()
        fun h(x: Float) = barT + a * max(0f, x - sx).toDouble().pow(n).toFloat()

        shape.rewind()
        val x0 = 0f
        if (sx > barT) {
            // Rounded start, then straight along the top of the bar.
            shape.moveTo(barT, cy + barT)
            oval.set(0f, cy - barT, 2 * barT, cy + barT)
            shape.arcTo(oval, 90f, 180f)
            shape.lineTo(sx, cy - barT)
        } else {
            // Early in a programme the swell already starts at the left edge.
            shape.moveTo(x0, cy + h(x0))
            shape.lineTo(x0, cy - h(x0))
        }
        // Upper edge of the swell, sampled finely enough to look perfectly smooth.
        val from = max(sx, x0)
        val steps = 24
        for (i in 1..steps) {
            val x = from + (tx - from) * i / steps
            shape.lineTo(x, cy - h(x))
        }
        // Around the front of the head, to the mirror-image tangent point below.
        oval.set(hx - headR, cy - headR, hx + headR, cy + headR)
        shape.arcTo(oval, (-90 - meetDeg).toFloat(), (180 + 2 * meetDeg).toFloat())
        // Lower edge back to the bar, then home along its underside.
        for (i in steps - 1 downTo 0) {
            val x = from + (tx - from) * i / steps
            shape.lineTo(x, cy + h(x))
        }
        shape.close()
        c.drawPath(shape, fill)
    }
}
