package com.tchabra.couchtv.ui

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.tchabra.couchtv.R

/** A focusable text list (categories, channels, seasons, episodes). */
class RowAdapter<T>(
    private val bind: (T) -> Row,
    private val onClick: (T, Int) -> Unit,
    private val onFocus: ((T, Int) -> Unit)? = null,
    private val onMenu: ((T, Int) -> Unit)? = null,
    private val onLeft: (() -> Boolean)? = null
) : RecyclerView.Adapter<RowAdapter.Holder>() {

    data class Row(
        val title: String,
        val sub: String? = null,
        val num: String? = null,
        val icon: String? = null,
        val badge: Boolean = false,
        val iconSlot: Boolean = false
    )

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val num: TextView = view.findViewById(R.id.row_num)
        val icon: ImageView = view.findViewById(R.id.row_icon)
        val title: TextView = view.findViewById(R.id.row_title)
        val sub: TextView = view.findViewById(R.id.row_sub)
        val badge: TextView = view.findViewById(R.id.row_badge)
    }

    var items: List<T> = emptyList()
        private set

    var selectedIndex: Int = -1
        private set

    fun submit(list: List<T>, selected: Int = -1) {
        items = list
        selectedIndex = selected
        notifyDataSetChanged()
    }

    fun select(index: Int) {
        val old = selectedIndex
        selectedIndex = index
        if (old in items.indices) notifyItemChanged(old)
        if (index in items.indices) notifyItemChanged(index)
    }

    fun refresh(index: Int) {
        if (index in items.indices) notifyItemChanged(index)
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_row, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = bind(items[position])
        holder.title.text = row.title
        holder.sub.text = row.sub
        holder.sub.isVisible = !row.sub.isNullOrBlank()
        holder.num.text = row.num
        holder.num.isVisible = row.num != null
        holder.badge.isVisible = row.badge
        if (row.iconSlot) {
            holder.icon.isVisible = true
            val url = row.icon
            if (url != null) {
                holder.icon.load(url) {
                    crossfade(false)
                    error(R.drawable.ph_logo)
                }
            } else {
                holder.icon.dispose()
                holder.icon.setImageResource(R.drawable.ph_logo)
            }
        } else {
            holder.icon.isVisible = false
        }
        holder.itemView.isSelected = position == selectedIndex

        holder.itemView.setOnClickListener {
            val p = holder.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) onClick(items[p], p)
        }
        holder.itemView.setOnLongClickListener {
            val p = holder.bindingAdapterPosition
            val menu = onMenu
            if (p != RecyclerView.NO_POSITION && menu != null) {
                menu(items[p], p)
                true
            } else {
                false
            }
        }
        holder.itemView.setOnKeyListener { _, keyCode, event ->
            when {
                keyCode == KeyEvent.KEYCODE_MENU && onMenu != null -> {
                    if (event.action == KeyEvent.ACTION_UP) {
                        val p = holder.bindingAdapterPosition
                        if (p != RecyclerView.NO_POSITION) onMenu.invoke(items[p], p)
                    }
                    true
                }
                keyCode == KeyEvent.KEYCODE_DPAD_LEFT && event.action == KeyEvent.ACTION_DOWN && onLeft != null ->
                    onLeft.invoke()
                else -> false
            }
        }
        holder.itemView.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                val p = holder.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) onFocus?.invoke(items[p], p)
            }
        }
    }
}

/** Requests focus on a list row, scrolling to it first if needed. */
fun RecyclerView.focusRow(position: Int) {
    if (adapter == null || position < 0 || position >= (adapter?.itemCount ?: 0)) {
        requestFocus()
        return
    }
    val holder = findViewHolderForAdapterPosition(position)
    if (holder != null) {
        holder.itemView.requestFocus()
    } else {
        scrollToPosition(position)
        post { findViewHolderForAdapterPosition(position)?.itemView?.requestFocus() ?: requestFocus() }
    }
}
