package dev.iptvplayer.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import dev.iptvplayer.R

/** A row in the guide's group sidebar. [icon] != 0 shows an icon before the label. */
data class GroupItem(val key: String, val label: String, val action: Boolean = false, val icon: Int = 0)

class GroupAdapter(
    private val onFocus: (GroupItem) -> Unit,
    private val onClick: (GroupItem) -> Unit,
) : RecyclerView.Adapter<GroupAdapter.VH>() {

    var items: List<GroupItem> = emptyList(); private set
    var selectedKey: String? = null; private set

    class VH(val tv: TextView) : RecyclerView.ViewHolder(tv)

    fun submit(list: List<GroupItem>, selected: String?) {
        items = list
        selectedKey = selected
        notifyDataSetChanged()
    }

    fun select(key: String) {
        val old = indexOf(selectedKey)
        selectedKey = key
        if (old >= 0) notifyItemChanged(old)
        indexOf(key).takeIf { it >= 0 }?.let { notifyItemChanged(it) }
    }

    fun indexOf(key: String?) = items.indexOfFirst { it.key == key }

    override fun getItemCount() = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val tv = LayoutInflater.from(parent.context).inflate(R.layout.item_group, parent, false) as TextView
        val vh = VH(tv)
        tv.setOnFocusChangeListener { _, has ->
            if (has) items.getOrNull(vh.bindingAdapterPosition)?.let(onFocus)
        }
        tv.setOnClickListener { items.getOrNull(vh.bindingAdapterPosition)?.let(onClick) }
        return vh
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val it = items[position]
        holder.tv.text = it.label
        holder.tv.isActivated = it.key == selectedKey
        holder.tv.alpha = if (it.action) 0.9f else 1f
        val ctx = holder.tv.context
        val d = holder.tv.resources.displayMetrics.density
        // Icons for Search/Settings; a small accent dot marks the selected group.
        val icon = when {
            it.icon != 0 -> ctx.getDrawable(it.icon)?.apply { setBounds(0, 0, (20 * d).toInt(), (20 * d).toInt()) }
            holder.tv.isActivated -> ctx.getDrawable(R.drawable.dot)?.apply { setBounds(0, 0, (6 * d).toInt(), (6 * d).toInt()) }
            else -> null
        }
        holder.tv.compoundDrawableTintList = ctx.getColorStateList(if (it.icon != 0) R.color.text_on_focus else R.color.dot_on_focus)
        holder.tv.setCompoundDrawablesRelative(icon, null, null, null)
    }
}

/** Draws a thin divider (with a little breathing room) below the item with [afterKey]. */
class GroupDivider(
    private val adapter: GroupAdapter,
    private val afterKey: String,
    color: Int,
    private val density: Float,
) : RecyclerView.ItemDecoration() {

    private val paint = android.graphics.Paint().apply { this.color = color }
    private val space = (16 * density).toInt()
    private val inset = 8 * density

    override fun getItemOffsets(out: android.graphics.Rect, view: android.view.View, parent: RecyclerView, state: RecyclerView.State) {
        val pos = parent.getChildAdapterPosition(view)
        if (pos != RecyclerView.NO_POSITION && adapter.items.getOrNull(pos)?.key == afterKey) out.bottom = space
    }

    override fun onDraw(c: android.graphics.Canvas, parent: RecyclerView, state: RecyclerView.State) {
        for (i in 0 until parent.childCount) {
            val v = parent.getChildAt(i)
            val pos = parent.getChildAdapterPosition(v)
            if (pos == RecyclerView.NO_POSITION || adapter.items.getOrNull(pos)?.key != afterKey) continue
            val y = v.bottom + v.translationY + space / 2f
            // Same horizontal extent as the row highlights (group_bg insets them 8dp each side).
            c.drawRect(v.left + inset, y - density / 2, v.right - inset, y + density / 2, paint)
        }
    }
}
