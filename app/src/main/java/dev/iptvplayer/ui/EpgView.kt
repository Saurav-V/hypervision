package dev.iptvplayer.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import dev.iptvplayer.R
import dev.iptvplayer.data.Channel
import dev.iptvplayer.data.Programme
import dev.iptvplayer.data.numberText
import java.util.Date
import kotlin.math.max
import kotlin.math.min

/**
 * The TV guide grid, drawn directly on a Canvas.
 *
 * No child views, no adapters, no layout passes: a D-pad press updates a couple
 * of integers and triggers a single redraw, which keeps navigation instant even
 * with thousands of channels. Programme data comes from [EpgCache].
 */
class EpgView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    interface Listener {
        fun onFocus(channel: Channel?, programme: Programme?)
        fun onSelect(channel: Channel)
        /** Long-press OK on a programme. */
        fun onProgrammeDetails(channel: Channel, programme: Programme)
        /** Long-press OK on the channel name cell. */
        fun onToggleFavorite(channel: Channel)
        /** D-pad left at the live edge. Return true if focus moved elsewhere. */
        fun onExitLeft(): Boolean
    }

    var listener: Listener? = null
    var cache: EpgCache? = null
    var logos: LogoLoader? = null
    var playingId: Long = -1
        set(v) { field = v; invalidate() }

    private var channels: List<Channel> = emptyList()
    private var row = 0
    private var firstRow = 0
    private var focusTime = System.currentTimeMillis()
    private var windowStart = focusTime - NOW_OFFSET
    /** True while the window tracks the clock (now-line fixed, programmes slide left). */
    private var followNow = true
    private val tick = Runnable { invalidate() }
    private var lastNotified: Pair<Long, Long>? = null
    /** True when focus is on the channel name cell rather than a programme. */
    private var onChannel = false
    private var longPressed = false

    private val dp = resources.displayMetrics.density
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    private val rowH = 50 * dp
    /** Time labels sit in the upper part; the now-line's cap sits just below them. */
    private val headerH = 42 * dp
    private val chanW = 260 * dp
    private val gap = 3 * dp
    private val radius = 10 * dp
    /** Programmes are pills: fully rounded ends. */
    private val pillR = (rowH - gap) / 2
    private val pad = 16 * dp
    private val chanPad = 10 * dp
    private val logoW = 40 * dp
    private val logoH = 26 * dp
    /** The now-line is a column of small round dots. */
    private val dotR = 1.1f * dp
    private val dotStep = 5.5f * dp

    private fun col(id: Int) = context.getColor(id)
    private val cBg = col(R.color.bg)
    private val cCell = col(R.color.cell)
    private val cLive = col(R.color.cell_live)
    private val cRow = col(R.color.cell_row)
    private val cAccent = col(R.color.accent)
    private val cAccentDim = col(R.color.accent_dim)
    private val cText = col(R.color.text)
    private val cDim = col(R.color.text_dim)
    private val cOnAccent = col(R.color.on_accent)
    // Slightly transparent so the dashed now-line stays visible without competing with titles.
    private val cNow = (col(R.color.now) and 0x00FFFFFF) or (0xE6 shl 24)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f * dp; strokeJoin = Paint.Join.ROUND
    }
    private val cFav = col(R.color.favorite)
    private val cStarOff = col(R.color.star_off)
    private val starPath = Path()
    private val starR = 8 * dp
    private val jost = ResourcesCompat.getFont(ctx, R.font.jost_regular) ?: Typeface.DEFAULT
    private val jostMedium = ResourcesCompat.getFont(ctx, R.font.jost_medium) ?: Typeface.DEFAULT_BOLD
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp(16f); color = cText; typeface = jost }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp(13f); color = cDim; typeface = jost; letterSpacing = 0.03f }
    private val num = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp(14f); color = cDim; typeface = jost }
    /** Room for a 3-digit number plus a gap before the logo/name. */
    private val numW = num.measureText("000") + 12 * dp
    private val rect = RectF()
    /** The highlighted (turquoise) programme this frame, so the now-line can switch colour over it. */
    private val selRect = RectF()
    /**
     * Now-line cap: an 8-point sign-style burst — long vertical and horizontal rays,
     * short diagonals. Built once around the origin and translated into place.
     */
    private val capLong = 9 * dp
    private val capShort = 5.5f * dp
    private val capBurst = Path().apply {
        for (k in 0 until 16) {
            val a = Math.PI / 8 * k - Math.PI / 2
            val r = when {
                k % 2 == 1 -> 2.2f * dp             // the notch between rays
                (k / 2) % 2 == 0 -> capLong
                else -> capShort
            }
            val px = (r * Math.cos(a)).toFloat()
            val py = (r * Math.sin(a)).toFloat()
            if (k == 0) moveTo(px, py) else lineTo(px, py)
        }
        close()
    }
    private val src = Rect()
    private val timeFmt = android.text.format.DateFormat.getTimeFormat(ctx)

    init {
        isFocusable = true
        defaultFocusHighlightEnabled = false
    }

    // ---- public API ----------------------------------------------------------------------------

    fun setChannels(list: List<Channel>, focus: Channel?) {
        channels = list
        row = indexOf(focus).takeIf { it >= 0 } ?: 0
        firstRow = 0
        val now = System.currentTimeMillis()
        focusTime = now
        followNow = true
        windowStart = now - NOW_OFFSET
        ensureRowVisible(center = true)
        lastNotified = null
        notifyFocus()
        invalidate()
    }

    /** Finds [ch] by id, falling back to URL (ids change when the playlist reloads). */
    private fun indexOf(ch: Channel?): Int {
        if (ch == null) return -1
        val i = channels.indexOfFirst { it.id == ch.id }
        return if (i >= 0) i else channels.indexOfFirst { it.url == ch.url }
    }

    fun focusChannel(ch: Channel?): Boolean {
        val i = indexOf(ch)
        if (i < 0) return false
        row = i
        ensureRowVisible(center = true)
        notifyFocus()
        invalidate()
        return true
    }

    fun focusedChannel(): Channel? = channels.getOrNull(row)

    /** Call when programme data arrives or the clock ticks. */
    fun refresh() {
        val now = System.currentTimeMillis()
        if (focusTime < now) focusTime = now
        if (!followNow && windowStart <= now - NOW_OFFSET) followNow = true
        notifyFocus()
        invalidate()
    }

    // ---- navigation ----------------------------------------------------------------------------

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (channels.isEmpty()) return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> moveRow(-1)
            KeyEvent.KEYCODE_DPAD_DOWN -> moveRow(1)
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP -> moveRow(-visibleRows())
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> moveRow(visibleRows())
            KeyEvent.KEYCODE_MOVE_HOME -> moveRow(-row)
            KeyEvent.KEYCODE_MOVE_END -> moveRow(channels.size)
            KeyEvent.KEYCODE_DPAD_LEFT -> return moveLeft()
            KeyEvent.KEYCODE_DPAD_RIGHT -> moveRight()
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (event.repeatCount == 0) {
                    longPressed = false
                    // Long-press: favourite on the channel name, details on a programme.
                    event.startTracking()
                }
            }
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (isSelect(keyCode)) {
            longPressed = true
            val ch = focusedChannel() ?: return true
            if (onChannel) listener?.onToggleFavorite(ch)
            else programmes(row)?.let { EpgCache.at(it, focusTime) }?.let { listener?.onProgrammeDetails(ch, it) }
            return true
        }
        return super.onKeyLongPress(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (isSelect(keyCode)) {
            if (!longPressed && !event.isCanceled) focusedChannel()?.let { listener?.onSelect(it) }
            longPressed = false
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun isSelect(k: Int) =
        k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER

    private fun moveRow(delta: Int) {
        val n = (row + delta).coerceIn(0, channels.size - 1)
        if (n == row) return
        row = n
        ensureRowVisible(center = false)
        notifyFocus()
        invalidate()
    }

    private fun moveLeft(): Boolean {
        if (onChannel) return listener?.onExitLeft() ?: false
        val now = System.currentTimeMillis()
        val list = programmes(row)
        if (list.isNullOrEmpty()) return enterChannel()
        val p = EpgCache.at(list, focusTime)
        val start = p?.start ?: focusTime
        if (start <= now) return enterChannel()
        val i = EpgCache.lastStartAtOrBefore(list, start - 1)
        if (i < 0) return enterChannel()
        focusTime = max(now, list[i].start)
        ensureTimeVisible(now)
        notifyFocus()
        invalidate()
        return true
    }

    private fun enterChannel(): Boolean {
        onChannel = true
        invalidate()
        return true
    }

    private fun moveRight() {
        if (onChannel) {
            onChannel = false
            invalidate()
            return
        }
        val list = programmes(row) ?: return
        if (list.isEmpty()) return
        val p = EpgCache.at(list, focusTime)
        val from = p?.stop ?: (focusTime + 1)
        // Next programme starting at/after `from` (skips gaps in the data).
        val i = EpgCache.firstStopAfter(list, from)
        val next = list.getOrNull(i) ?: return
        focusTime = max(next.start, from)
        ensureTimeVisible(System.currentTimeMillis())
        notifyFocus()
        invalidate()
    }

    private fun ensureRowVisible(center: Boolean) {
        val vis = visibleRows()
        if (center) {
            firstRow = (row - vis / 2).coerceIn(0, max(0, channels.size - vis))
            return
        }
        if (row < firstRow + 1) firstRow = max(0, row - 1)
        if (row > firstRow + vis - 2) firstRow = min(max(0, channels.size - vis), row - vis + 2)
        firstRow = firstRow.coerceAtLeast(0)
    }

    private fun ensureTimeVisible(now: Long) {
        val start = if (followNow) now - NOW_OFFSET else windowStart
        // Only move the window when focus would leave it; then put the focused programme
        // where the now-line sits. Coming back to the present re-locks the window to the clock.
        if (focusTime < start + NOW_OFFSET || focusTime > start + SPAN - EDGE) {
            val ns = focusTime - NOW_OFFSET
            if (ns <= now - NOW_OFFSET) followNow = true else {
                followNow = false
                windowStart = ns
            }
        }
    }

    private fun visibleRows(): Int = max(1, ((height - headerH) / rowH).toInt())

    private fun programmes(r: Int): List<Programme>? {
        val id = channels.getOrNull(r)?.epgId ?: return null
        return cache?.get(id)
    }

    private fun notifyFocus() {
        val ch = channels.getOrNull(row)
        val list = programmes(row)
        val p = list?.let { EpgCache.at(it, focusTime) }
        // -1 = still loading, -2 = loaded but nothing airing; both must re-notify on change.
        val key = (ch?.id ?: -1L) to (p?.rowId ?: if (list == null && ch?.epgId != null) -1L else -2L)
        if (key != lastNotified) {
            lastNotified = key
            listener?.onFocus(ch, p)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        ensureRowVisible(center = true)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        // Arriving from the sidebar lands on the channel name; other entries land on programmes.
        if (gainFocus) onChannel = direction == View.FOCUS_RIGHT
        invalidate()
    }

    // ---- drawing -------------------------------------------------------------------------------

    override fun onDraw(c: Canvas) {
        c.drawColor(cBg)
        if (channels.isEmpty()) return
        val now = System.currentTimeMillis()
        if (followNow) windowStart = now - NOW_OFFSET
        val w = width.toFloat()
        val ppm = (w - chanW) / SPAN.toFloat()
        val wEnd = windowStart + SPAN
        val focused = hasFocus()

        // Timeline header.
        val hb = 15 * dp - (small.descent() + small.ascent()) / 2
        c.drawText(dayLabel(windowStart, now), pad, hb, small)
        // Tick marks stay on the half hour; they slide left with the programmes.
        var t = slot(windowStart)
        if (t < windowStart) t += SLOT
        fill.color = cRow
        while (t < wEnd) {
            val x = chanW + (t - windowStart) * ppm
            c.drawRect(x, 6 * dp, x + dp, 24 * dp, fill)
            val label = timeFmt.format(Date(t))
            // Skip a label that would be cut off at the right edge.
            if (x + 8 * dp + small.measureText(label) <= w) c.drawText(label, x + 8 * dp, hb, small)
            t += SLOT
        }

        val vis = visibleRows() + 1
        selRect.setEmpty()
        for (i in 0 until vis) {
            val r = firstRow + i
            if (r >= channels.size) break
            val top = headerH + i * rowH
            drawChannel(c, channels[r], r, top, top + rowH - gap, focused)
            drawProgrammes(c, channels[r], r, top, top + rowH - gap, w, ppm, now, wEnd, focused)
        }

        // Now line: thin and dashed so it doesn't compete with programme titles.
        // Drawn as short rects rather than with a PathEffect: no allocation and works on every renderer.
        if (now in windowStart until wEnd) {
            val x = chanW + (now - windowStart) * ppm
            // The burst caps the line between the time labels and the first row; dots run down from it.
            val cy = headerH - capLong - 1 * dp
            fill.color = cNow
            c.save()
            c.translate(x, cy)
            c.drawPath(capBurst, fill)
            c.restore()
            var y = cy + capLong + dotStep * 0.6f
            val bottom = height.toFloat()
            while (y < bottom) {
                // Turquoise dots would vanish on the turquoise highlight: use dark teal there.
                fill.color = if (selRect.contains(x, y)) cOnAccent else cNow
                c.drawCircle(x, y, dotR, fill)
                y += dotStep
            }
        }

        // While following the clock, redraw each time the grid has moved by about a pixel.
        removeCallbacks(tick)
        if (followNow && ppm > 0) postDelayed(tick, (1f / ppm).toLong().coerceIn(1_000L, 30_000L))

        // Warm the cache around the viewport.
        val lo = max(0, firstRow - 6)
        val hi = min(channels.size, firstRow + vis + 10)
        for (r in lo until hi) programmes(r)
    }

    private fun drawChannel(c: Canvas, ch: Channel, r: Int, top: Float, bottom: Float, focused: Boolean) {
        val isF = r == row && focused && onChannel
        rect.set(0f, top, chanW - gap, bottom)
        fill.color = if (isF) cAccent else if (r == row) cRow else cCell
        c.drawRoundRect(rect, radius, radius, fill)
        if (ch.id == playingId) {
            fill.color = cAccent
            c.drawRect(0f, top + 8 * dp, 3 * dp, bottom - 8 * dp, fill)
        }
        val mid = (top + bottom) / 2
        val base = mid - (title.descent() + title.ascent()) / 2
        num.color = if (isF) cOnAccent else if (r == row && focused) cText else cDim
        c.drawText(ch.numberText, chanPad, mid - (num.descent() + num.ascent()) / 2, num)
        var x = chanPad + numW
        val bmp = logos?.get(ch.logo)
        bmp?.let { b ->
            val scale = min(logoW / b.width, logoH / b.height)
            val bw = b.width * scale
            val bh = b.height * scale
            src.set(0, 0, b.width, b.height)
            rect.set(x + (logoW - bw) / 2, mid - bh / 2, x + (logoW + bw) / 2, mid + bh / 2)
            c.drawBitmap(b, src, rect, bmpPaint)
        }
        // Only reserve logo space for channels that have one.
        if (ch.logo != null) x += logoW + 8 * dp
        // Favourite star, right-aligned: outline normally, filled when favourited.
        val sx = chanW - gap - chanPad - starR
        star(sx, mid)
        if (ch.favorite) {
            fill.color = if (isF) cOnAccent else cFav
            c.drawPath(starPath, fill)
        } else {
            stroke.color = if (isF) cOnAccent else cStarOff
            c.drawPath(starPath, stroke)
        }
        val avail = sx - starR - 10 * dp - x
        title.color = if (isF) cOnAccent else cText
        val txt = TextUtils.ellipsize(ch.name, title, avail, TextUtils.TruncateAt.END)
        c.drawText(txt, 0, txt.length, x, base, title)
    }

    /** Rebuilds [starPath] as a four-point sparkle centred on (cx, cy). */
    private fun star(cx: Float, cy: Float) {
        starPath.rewind()
        for (k in 0 until 8) {
            val rr = if (k % 2 == 0) starR else starR * 0.32f
            val a = Math.PI / 4 * k - Math.PI / 2
            val px = cx + (rr * Math.cos(a)).toFloat()
            val py = cy + (rr * Math.sin(a)).toFloat()
            if (k == 0) starPath.moveTo(px, py) else starPath.lineTo(px, py)
        }
        starPath.close()
    }

    private fun drawProgrammes(
        c: Canvas, ch: Channel, r: Int, top: Float, bottom: Float,
        w: Float, ppm: Float, now: Long, wEnd: Long, focused: Boolean,
    ) {
        val list = ch.epgId?.let { cache?.get(it) }
        val base = (top + bottom) / 2 - (title.descent() + title.ascent()) / 2
        val isRow = r == row
        if (list.isNullOrEmpty()) {
            rect.set(chanW, top, w, bottom)
            val progF = isRow && focused && !onChannel
            fill.color = if (progF) cAccent else if (isRow) cAccentDim else cCell
            c.drawRoundRect(rect, pillR, pillR, fill)
            if (progF) selRect.set(rect)
            if (list != null || ch.epgId == null) {
                title.color = if (progF) cOnAccent else cDim
                c.drawText("No information", chanW + pad, base, title)
            }
            return
        }
        val focusedP = if (isRow && !(focused && onChannel)) EpgCache.at(list, focusTime) else null
        var i = EpgCache.firstStopAfter(list, windowStart)
        while (i < list.size) {
            val p = list[i++]
            if (p.start >= wEnd) break
            val x0 = max(chanW, chanW + (p.start - windowStart) * ppm)
            val x1 = min(w, chanW + (p.stop - windowStart) * ppm) - gap
            if (x1 - x0 < 2) continue
            val isF = p === focusedP
            val live = p.isLive(now)
            rect.set(x0, top, x1, bottom)
            fill.color = when {
                isF && focused -> cAccent
                isF -> cAccentDim
                live -> cLive
                else -> cCell
            }
            c.drawRoundRect(rect, pillR, pillR, fill)
            if (isF && focused) selRect.set(rect)
            val avail = x1 - x0 - pad * 2
            if (avail > 10 * dp) {
                val sel = isF && focused
                title.color = if (sel) cOnAccent else if (isF || live) cText else cDim
                if (sel) title.typeface = jostMedium
                val txt = TextUtils.ellipsize(p.title, title, avail, TextUtils.TruncateAt.END)
                c.drawText(txt, 0, txt.length, x0 + pad, base, title)
                if (sel) title.typeface = jost
            }
        }
    }

    private fun dayLabel(t: Long, now: Long): String {
        val d = (slotDay(t) - slotDay(now)) / DAY
        return when (d) {
            0L -> "Today"
            1L -> "Tomorrow"
            else -> android.text.format.DateFormat.format("EEE d MMM", t).toString()
        }
    }

    private fun slotDay(t: Long): Long {
        val tz = java.util.TimeZone.getDefault().getOffset(t)
        return (t + tz) / DAY * DAY
    }

    companion object {
        const val SLOT = 30 * 60_000L
        const val SPAN = 150 * 60_000L
        /** Where the now-line sits: this much past is shown to its left. */
        const val NOW_OFFSET = 30 * 60_000L
        /** Scroll forward once focus gets this close to the right edge. */
        private const val EDGE = 20 * 60_000L
        private const val DAY = 86_400_000L

        /** Floors to the half hour in local time. */
        fun slot(t: Long): Long {
            val off = java.util.TimeZone.getDefault().getOffset(t)
            return (t + off) / SLOT * SLOT - off
        }
    }
}
