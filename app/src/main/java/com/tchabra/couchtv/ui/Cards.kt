package com.tchabra.couchtv.ui

import android.content.Context
import android.graphics.Rect
import android.graphics.Typeface
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Guide
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.data.Tmdb
import com.tchabra.couchtv.util.dp
import com.tchabra.couchtv.util.formatClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

enum class CardStyle { WIDE, POSTER, POSTER_SMALL, EPISODE }

/** One tile in a row: a channel, movie, show, episode or something to resume. */
data class Card(
    val item: SavedItem,
    val style: CardStyle,
    val title: String = item.title,
    val sub: String? = null,
    val image: String? = item.image,
    val progress: Int = -1,
    val live: Boolean = false,
    val badge: String? = null,
    val watched: Boolean = false,
    val caption: Boolean = false,
    /** 1–10 for "Popular this week". */
    val rank: Int = 0,
    /** A white tag on a wide card, like NEXT. */
    val chip: String? = null
)

data class Rail(val id: String, val title: String, val cards: List<Card>)

interface CardActions {
    fun onCardClick(card: Card, rail: Rail?, index: Int)
    fun onCardMenu(card: Card, rail: Rail?, index: Int) {}
    fun onCardFocus(card: Card, rail: Rail?, index: Int) {}
}

object Fonts {
    private var bold: Typeface? = null
    private var medium: Typeface? = null

    fun bold(ctx: Context): Typeface? = bold ?: ResourcesCompat.getFont(ctx, R.font.inter_bold).also { bold = it }
    fun medium(ctx: Context): Typeface? = medium ?: ResourcesCompat.getFont(ctx, R.font.inter_medium).also { medium = it }
}

/** Two- or three-letter stand-in for a missing channel logo. */
fun initials(name: String): String {
    val words = name.replace(Regex("[^A-Za-z0-9 ]"), " ").split(" ").filter { it.isNotBlank() }
    return when {
        words.isEmpty() -> "TV"
        words.size == 1 -> words[0].take(3).uppercase()
        else -> words.take(2).joinToString("") { it.take(1) }.uppercase()
    }
}

/** Live card text from the guide, when it's known. */
fun liveCaption(card: Card): Pair<String, String?> {
    val id = card.item.id.toIntOrNull() ?: return card.item.title to card.sub
    val list = Guide.cached(id) ?: return card.item.title to (card.sub ?: card.item.subtitle)
    val now = Guide.current(list) ?: return card.item.title to (card.sub ?: card.item.subtitle)
    return now.title to "${card.item.title} · until ${formatClock(now.end)}"
}

class CardAdapter(
    private val actions: CardActions,
    private val scope: CoroutineScope?
) : RecyclerView.Adapter<CardAdapter.Holder>() {

    var rail: Rail? = null
        private set
    var cards: List<Card> = emptyList()
        private set

    fun submit(rail: Rail?, list: List<Card>) {
        val same = list.size == cards.size && list.indices.all { list[it].item.key == cards[it].item.key }
        this.rail = rail
        cards = list
        // Same cards: re-bind them where they are, so the remote stays on its card.
        if (same) notifyItemRangeChanged(0, list.size) else notifyDataSetChanged()
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val card: View = view.findViewById(R.id.card)
        val image: ImageView = view.findViewById(R.id.card_image)
        val logoText: TextView? = view.findViewById(R.id.card_logo_text)
        val title: TextView? = view.findViewById(R.id.card_title)
        val sub: TextView? = view.findViewById(R.id.card_sub)
        val liveBadge: View? = view.findViewById(R.id.card_live)
        val badge: TextView? = view.findViewById(R.id.card_badge)
        val check: View? = view.findViewById(R.id.card_check)
        val progress: ProgressBar? = view.findViewById(R.id.card_progress)
        val rank: TextView? = view.findViewById(R.id.card_rank)
        val chip: TextView? = view.findViewById(R.id.card_chip)

        init {
            card.clipToOutline = true
        }
    }

    override fun getItemCount(): Int = cards.size

    // Better pictures (TMDB) arrive after the cards are drawn: redraw them in place when they do.
    private val artArrived: () -> Unit = {
        if (cards.any { it.item.kind == Kind.MOVIE || it.item.kind == Kind.SERIES }) notifyItemRangeChanged(0, cards.size)
    }

    // Listens only while the row is on screen, so rows that were replaced don't keep listening.
    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        if (recyclerView.isAttachedToWindow) Tmdb.addListener(artArrived)
        recyclerView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Tmdb.addListener(artArrived)
            override fun onViewDetachedFromWindow(v: View) = Tmdb.removeListener(artArrived)
        })
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) = Tmdb.removeListener(artArrived)

    override fun getItemViewType(position: Int): Int = cards[position].style.ordinal

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val style = CardStyle.values()[viewType]
        val layout = when (style) {
            CardStyle.WIDE -> R.layout.item_card_wide
            CardStyle.POSTER, CardStyle.POSTER_SMALL -> R.layout.item_card_poster
            CardStyle.EPISODE -> R.layout.item_card_episode
        }
        val view = LayoutInflater.from(parent.context).inflate(layout, parent, false)
        val holder = Holder(view)
        if (style == CardStyle.POSTER_SMALL) {
            val ctx = parent.context
            holder.card.layoutParams = holder.card.layoutParams.apply {
                width = ctx.dp(96)
                height = ctx.dp(144)
            }
            holder.title?.layoutParams = holder.title?.layoutParams?.apply { width = ctx.dp(96) }
        }
        return holder
    }

    override fun onBindViewHolder(h: Holder, position: Int) {
        val c = cards[position]
        val ctx = h.itemView.context
        val isChannel = c.item.kind == Kind.LIVE

        // Picture: a poster/still fills the card; a channel logo sits centred on a dark tile.
        h.image.scaleType = if (isChannel) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
        if (isChannel) {
            h.image.setPadding(ctx.dp(36), ctx.dp(18), ctx.dp(36), ctx.dp(40))
            h.card.setBackgroundResource(R.drawable.bg_logo_tile)
        } else {
            h.image.setPadding(0, 0, 0, 0)
            h.card.setBackgroundResource(R.drawable.bg_card)
        }
        val fallback = if (isChannel) initials(c.item.title) else c.title
        val art = if (c.item.kind == Kind.MOVIE || c.item.kind == Kind.SERIES) Tmdb.artFor(c.item) else null
        val better = when (c.style) {
            CardStyle.POSTER, CardStyle.POSTER_SMALL -> Tmdb.img(art?.poster)
            CardStyle.WIDE -> Tmdb.img(art?.backdrop, "w780")
            else -> null
        }
        val url = better ?: c.image
        if (url != null) {
            h.logoText?.isVisible = false
            h.image.load(url) {
                crossfade(true)
                listener(onError = { _, _ ->
                    val backup = c.image
                    if (url == better && backup != null) {
                        h.image.load(backup) { listener(onError = { _, _ -> h.logoText?.text = fallback; h.logoText?.isVisible = true }) }
                    } else {
                        h.logoText?.text = fallback
                        h.logoText?.isVisible = true
                    }
                })
            }
        } else {
            h.image.dispose()
            h.image.setImageDrawable(null)
            h.logoText?.text = fallback
            h.logoText?.isVisible = true
        }

        // Words.
        var title = c.title
        var sub = c.sub
        if (c.live) {
            val caption = liveCaption(c)
            title = caption.first
            sub = caption.second
            val id = c.item.id.toIntOrNull()
            if (id != null && Guide.cached(id) == null && scope != null) {
                scope.launch {
                    Guide.get(id)
                    val p = h.bindingAdapterPosition
                    if (p != RecyclerView.NO_POSITION && cards.getOrNull(p)?.item?.key == c.item.key) notifyItemChanged(p)
                }
            }
        }
        h.title?.text = title
        h.sub?.text = sub
        h.sub?.isVisible = !sub.isNullOrBlank()
        if (c.style == CardStyle.POSTER || c.style == CardStyle.POSTER_SMALL) {
            h.title?.isVisible = c.caption
        }

        h.liveBadge?.isVisible = c.live
        h.badge?.text = c.badge
        h.badge?.isVisible = !c.badge.isNullOrBlank()
        h.chip?.text = c.chip
        h.chip?.isVisible = !c.chip.isNullOrBlank() && !c.live
        h.rank?.let { r ->
            r.isVisible = c.rank > 0
            r.text = if (c.rank > 0) c.rank.toString() else ""
            h.title?.let { t -> (t.layoutParams as? ViewGroup.MarginLayoutParams)?.marginStart = if (c.rank > 0) r.paint.measureText(r.text.toString()).toInt() - ctx.dp(10) else 0 }
        }
        h.check?.isVisible = c.watched
        val showProgress = c.progress >= 0 || c.live
        h.progress?.isVisible = showProgress
        if (c.live) {
            val id = c.item.id.toIntOrNull()
            val now = id?.let { Guide.cached(it) }?.let { Guide.current(it) }
            h.progress?.max = 1000
            h.progress?.progress = now?.let { Guide.progress(it) } ?: 0
            h.progress?.isVisible = now != null
        } else if (c.progress >= 0) {
            h.progress?.max = 100
            h.progress?.progress = c.progress
        }
        h.image.alpha = if (c.watched) 0.6f else 1f

        h.card.contentDescription = listOfNotNull(c.item.title, sub).joinToString(", ")
        h.card.setOnClickListener {
            val p = h.bindingAdapterPosition
            cards.getOrNull(p)?.let { actions.onCardClick(it, rail, p) }
        }
        h.card.setOnLongClickListener {
            val p = h.bindingAdapterPosition
            val card = cards.getOrNull(p) ?: return@setOnLongClickListener false
            actions.onCardMenu(card, rail, p)
            true
        }
        h.card.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_MENU) {
                if (event.action == KeyEvent.ACTION_UP) {
                    val p = h.bindingAdapterPosition
                    cards.getOrNull(p)?.let { actions.onCardMenu(it, rail, p) }
                }
                true
            } else {
                false
            }
        }
        h.card.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                val p = h.bindingAdapterPosition
                cards.getOrNull(p)?.let { actions.onCardFocus(it, rail, p) }
            }
        }
    }
}

/** A vertical list of rows of cards (Movies, Shows, My List, Search), with an optional row of controls on top. */
class RailAdapter(
    private val actions: CardActions,
    private val scope: CoroutineScope,
    private val header: View? = null
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    val headerCount: Int get() = if (header != null) 1 else 0
    val headerView: View? get() = header

    private class HeaderHolder(view: View) : RecyclerView.ViewHolder(view)

    private val pool = RecyclerView.RecycledViewPool()

    var rails: List<Rail> = emptyList()
        private set

    fun submit(list: List<Rail>) {
        rails = list
        notifyDataSetChanged()
    }

    inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.rail_title)
        val list: RecyclerView = view.findViewById(R.id.rail_list)
        val adapter = CardAdapter(actions, scope)
        var boundId: String? = null

        init {
            list.layoutManager = LinearLayoutManager(view.context, LinearLayoutManager.HORIZONTAL, false)
            list.setRecycledViewPool(pool)
            list.itemAnimator = null
            list.adapter = adapter
        }
    }

    override fun getItemCount(): Int = rails.size + headerCount

    override fun getItemViewType(position: Int): Int = if (position < headerCount) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val h = header
        if (viewType == 1 && h != null) {
            (h.parent as? ViewGroup)?.removeView(h)
            return HeaderHolder(h).also { it.setIsRecyclable(false) }
        }
        return Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_rail, parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder !is Holder) return
        val rail = rails[position - headerCount]
        holder.title.text = rail.title
        holder.adapter.submit(rail, rail.cards)
        if (holder.boundId != rail.id) holder.list.scrollToPosition(0)
        holder.boundId = rail.id
    }

    /** Where the remote is in this list of rows, as (row id, card index). */
    fun focusedSpot(list: RecyclerView): Pair<String, Int>? {
        val focused = list.findFocus() ?: return null
        val railHolder = list.findContainingViewHolder(focused) as? Holder ?: return null
        val id = railHolder.boundId ?: return null
        val card = railHolder.list.findContainingViewHolder(focused)?.bindingAdapterPosition ?: 0
        return id to card.coerceAtLeast(0)
    }

    /** Puts the remote back on a row by id (or the nearest row) after the rows change. */
    fun restoreFocus(list: RecyclerView, spot: Pair<String, Int>, fallbackRow: Int = 0) {
        if (rails.isEmpty()) return
        val row = rails.indexOfFirst { it.id == spot.first }.takeIf { it >= 0 } ?: fallbackRow.coerceIn(0, rails.size - 1)
        list.focusRail(row, spot.second)
    }
}

/** Re-binds every row without removing any, so focus stays where the remote is. */
fun RecyclerView.Adapter<*>.refreshInPlace() = notifyItemRangeChanged(0, itemCount)

/** Focus a card in one row of a [RailAdapter] list. */
fun RecyclerView.focusRail(rail: Int, card: Int) {
    val row = rail + ((adapter as? RailAdapter)?.headerCount ?: 0)
    val holder = findViewHolderForAdapterPosition(row) as? RailAdapter.Holder
    if (holder != null) {
        holder.list.focusCard(card)
        return
    }
    scrollToPosition(row)
    post {
        (findViewHolderForAdapterPosition(row) as? RailAdapter.Holder)?.list?.focusCard(card) ?: requestFocus()
    }
}

/** Builds one row of cards into a plain container (used on Home, which isn't a list). */
fun inflateRail(parent: ViewGroup, rail: Rail, actions: CardActions, scope: CoroutineScope): RecyclerView {
    val view = LayoutInflater.from(parent.context).inflate(R.layout.item_rail, parent, false)
    view.findViewById<TextView>(R.id.rail_title).text = rail.title
    val list = view.findViewById<RecyclerView>(R.id.rail_list)
    list.layoutManager = LinearLayoutManager(parent.context, LinearLayoutManager.HORIZONTAL, false)
    list.itemAnimator = null
    val adapter = CardAdapter(actions, scope)
    list.adapter = adapter
    adapter.submit(rail, rail.cards)
    view.tag = rail.id
    parent.addView(view)
    return list
}

/** Keeps the row the remote is on at the top of the list, like streaming apps do. */
class TopSnapLayoutManager(context: Context) : LinearLayoutManager(context) {
    override fun requestChildRectangleOnScreen(
        parent: RecyclerView,
        child: View,
        rect: Rect,
        immediate: Boolean,
        focusedChildVisible: Boolean
    ): Boolean {
        // The first row of a list with a controls row on top also brings the controls into view.
        val rails = parent.adapter as? RailAdapter
        var top = child.top
        if (rails != null && rails.headerCount == 1 && getPosition(child) == 1) {
            top = findViewByPosition(0)?.top ?: (child.top - (rails.headerView?.height ?: 0))
        }
        val dy = top - parent.paddingTop
        if (dy == 0) return false
        // Stop any scroll still running first, or two requests add up and overshoot by a row.
        parent.stopScroll()
        if (immediate) parent.scrollBy(0, dy) else parent.smoothScrollBy(0, dy)
        return true
    }
}

/**
 * A row of buttons (seasons, categories, leagues). Left and Right always go to the next one along and stop at
 * the ends, however long the row is and however fast the remote is pressed: the default could lose its place at
 * the edge of the screen and jump to another part of the page.
 */
class PillLayoutManager(private val context: Context) : LinearLayoutManager(context, HORIZONTAL, false) {
    override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
        val step = when (direction) {
            View.FOCUS_RIGHT -> 1
            View.FOCUS_LEFT -> -1
            else -> return super.onInterceptFocusSearch(focused, direction)
        }
        val item = findContainingItemView(focused) ?: return super.onInterceptFocusSearch(focused, direction)
        val next = findViewByPosition(getPosition(item) + step)
        android.util.Log.w("PILLS", "search $direction from ${getPosition(item)} next=${next != null} | ${st()}")
        return next ?: focused
    }

    private fun st(): String = "first=${if (childCount > 0) getPosition(getChildAt(0)!!) else -1}@${getChildAt(0)?.left} n=$childCount focus=${focusedChild?.let { "${getPosition(it)}@${it.left}" }} w=$width"
    override fun scrollHorizontallyBy(dx: Int, recycler: RecyclerView.Recycler, state: RecyclerView.State): Int {
        val before = st()
        val r = super.scrollHorizontallyBy(dx, recycler, state)
        android.util.Log.w("PILLS", "scroll $dx -> $r | $before | ${st()} | " + Throwable().stackTrace.drop(1).take(14).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" })
        return r
    }
    override fun onLayoutChildren(recycler: RecyclerView.Recycler, state: RecyclerView.State) {
        val before = st()
        super.onLayoutChildren(recycler, state)
        android.util.Log.w("PILLS", "layout | $before | ${st()} | target=${state.targetScrollPosition}")
    }
    override fun scrollToPosition(position: Int) {
        android.util.Log.w("PILLS", "scrollToPosition $position " + Throwable().stackTrace.drop(1).take(8).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}" })
        super.scrollToPosition(position)
    }

    /** Keeps buttons ready past both edges, so there's always a next one to go to. */
    override fun calculateExtraLayoutSpace(state: RecyclerView.State, extraLayoutSpace: IntArray) {
        extraLayoutSpace[0] = context.dp(480)
        extraLayoutSpace[1] = context.dp(480)
    }

    /** Scrolls straight away: a held button would outrun a smooth scroll. */
    override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: Rect, immediate: Boolean, focusedChildVisible: Boolean): Boolean =
        super.requestChildRectangleOnScreen(parent, child, rect, true, focusedChildVisible)
}

/** Focus a card inside a horizontal row once it's laid out. */
fun RecyclerView.focusCard(position: Int) {
    val count = adapter?.itemCount ?: 0
    if (count == 0) {
        requestFocus()
        return
    }
    val p = position.coerceIn(0, count - 1)
    val holder = findViewHolderForAdapterPosition(p)
    val target = holder?.itemView?.findViewById<View>(R.id.card) ?: holder?.itemView
    if (target != null) {
        target.requestFocus()
    } else {
        scrollToPosition(p)
        post {
            val h = findViewHolderForAdapterPosition(p)
            (h?.itemView?.findViewById<View>(R.id.card) ?: h?.itemView)?.requestFocus() ?: requestFocus()
        }
    }
}
