package com.tchabra.couchtv.ui

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.util.dp

sealed class GridEntry {
    data class Header(val text: String) : GridEntry()
    data class Tile(val item: SavedItem, val sub: String? = null, val progress: Int = -1) : GridEntry()
}

/** Poster / logo grid with optional section headers. */
class TileAdapter(
    private val onClick: (GridEntry.Tile, Int) -> Unit,
    private val onMenu: ((GridEntry.Tile, Int) -> Unit)? = null,
    private val onLeft: ((Int) -> Boolean)? = null
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    var entries: List<GridEntry> = emptyList()
        private set

    fun submit(list: List<GridEntry>) {
        entries = list
        notifyDataSetChanged()
    }

    fun refresh(position: Int) {
        if (position in entries.indices) notifyItemChanged(position)
    }

    fun spanLookup(lm: GridLayoutManager) = object : GridLayoutManager.SpanSizeLookup() {
        override fun getSpanSize(position: Int): Int =
            if (entries.getOrNull(position) is GridEntry.Header) lm.spanCount else 1
    }

    fun firstTilePosition(): Int = entries.indexOfFirst { it is GridEntry.Tile }

    class HeaderHolder(view: View) : RecyclerView.ViewHolder(view) {
        val text: TextView = view.findViewById(R.id.header_text)
    }

    class TileHolder(view: View) : RecyclerView.ViewHolder(view) {
        val frame: FrameLayout = view.findViewById(R.id.tile_frame)
        val image: ImageView = view.findViewById(R.id.tile_image)
        val placeholder: TextView = view.findViewById(R.id.tile_placeholder)
        val badge: TextView = view.findViewById(R.id.tile_badge)
        val progress: ProgressBar = view.findViewById(R.id.tile_progress)
        val title: TextView = view.findViewById(R.id.tile_title)
        val sub: TextView = view.findViewById(R.id.tile_sub)
    }

    override fun getItemCount(): Int = entries.size

    override fun getItemViewType(position: Int): Int = if (entries[position] is GridEntry.Header) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == 0) {
            HeaderHolder(inflater.inflate(R.layout.item_header, parent, false))
        } else {
            TileHolder(inflater.inflate(R.layout.item_tile, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val entry = entries[position]) {
            is GridEntry.Header -> (holder as HeaderHolder).text.text = entry.text
            is GridEntry.Tile -> bindTile(holder as TileHolder, entry)
        }
    }

    private fun bindTile(h: TileHolder, entry: GridEntry.Tile) {
        val item = entry.item
        val ctx = h.itemView.context
        val isLive = item.kind == Kind.LIVE
        val lp = h.frame.layoutParams
        lp.height = ctx.dp(if (isLive) 90 else 180)
        h.frame.layoutParams = lp
        h.image.scaleType = if (isLive) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
        val pad = if (isLive) ctx.dp(12) else 0
        h.image.setPadding(pad, pad, pad, pad)

        val url = item.image
        if (url != null) {
            h.placeholder.isVisible = false
            h.image.load(url) {
                crossfade(true)
                listener(onError = { _, _ ->
                    h.placeholder.text = item.title
                    h.placeholder.isVisible = true
                })
            }
        } else {
            h.image.dispose()
            h.image.setImageDrawable(null)
            h.placeholder.text = item.title
            h.placeholder.isVisible = true
        }

        h.title.text = item.title
        h.sub.text = entry.sub
        h.sub.isVisible = !entry.sub.isNullOrBlank()
        h.badge.isVisible = Prefs.isFavorite(item.key)
        h.progress.isVisible = entry.progress >= 0
        if (entry.progress >= 0) h.progress.progress = entry.progress

        h.itemView.setOnClickListener {
            val p = h.bindingAdapterPosition
            val e = entries.getOrNull(p) as? GridEntry.Tile
            if (e != null) onClick(e, p)
        }
        h.itemView.setOnLongClickListener {
            val p = h.bindingAdapterPosition
            val e = entries.getOrNull(p) as? GridEntry.Tile
            val menu = onMenu
            if (e != null && menu != null) {
                menu(e, p)
                true
            } else {
                false
            }
        }
        h.itemView.setOnKeyListener { _, keyCode, event ->
            val p = h.bindingAdapterPosition
            when {
                keyCode == KeyEvent.KEYCODE_MENU && onMenu != null -> {
                    if (event.action == KeyEvent.ACTION_UP) {
                        (entries.getOrNull(p) as? GridEntry.Tile)?.let { onMenu.invoke(it, p) }
                    }
                    true
                }
                keyCode == KeyEvent.KEYCODE_DPAD_LEFT && event.action == KeyEvent.ACTION_DOWN && onLeft != null ->
                    onLeft.invoke(p)
                else -> false
            }
        }
    }
}
