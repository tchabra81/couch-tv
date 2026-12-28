package com.tchabra.couchtv.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Arrange
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Library
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.Category
import com.tchabra.couchtv.util.friendlyError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Show, hide and reorder the categories of Live TV, Movies or Shows,
 * or put Favorite channels in order.
 */
class ArrangeActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_FAVORITES = "favorites"

        fun categories(ctx: Context, kind: Kind) {
            ctx.startActivity(Intent(ctx, ArrangeActivity::class.java).putExtra(EXTRA_KIND, kind.name))
        }

        fun favorites(ctx: Context) {
            ctx.startActivity(Intent(ctx, ArrangeActivity::class.java).putExtra(EXTRA_FAVORITES, true))
        }
    }

    private class Entry(val id: String, val name: String, val sub: String)

    private lateinit var kind: Kind
    private var favoritesMode = false
    private lateinit var list: RecyclerView
    private lateinit var state: StateView
    private var entries = ArrayList<Entry>()
    private var hidden = HashSet<String>()
    private var moving = -1
    private val adapter = Adapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        favoritesMode = intent.getBooleanExtra(EXTRA_FAVORITES, false)
        kind = if (favoritesMode) Kind.LIVE else Kind.valueOf(intent.getStringExtra(EXTRA_KIND) ?: Kind.LIVE.name)
        setContentView(R.layout.activity_arrange)
        state = StateView(findViewById(android.R.id.content))
        list = findViewById(R.id.arrange_list)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.itemAnimator = null

        val where = when (kind) {
            Kind.MOVIE -> "Movies"
            Kind.SERIES -> "Shows"
            else -> "Live TV"
        }
        findViewById<TextView>(R.id.arrange_title).text =
            if (favoritesMode) "Order your Favorites" else "$where categories"
        findViewById<TextView>(R.id.arrange_hint).text = if (favoritesMode) {
            "OK to pick a channel up, ▲ ▼ to move it, OK again to drop it. ☰ removes it from Favorites."
        } else {
            "OK shows or hides a category. ☰ picks it up: move it with ▲ ▼, then OK to drop it."
        }
        val buttons = findViewById<View>(R.id.arrange_buttons)
        buttons.isVisible = !favoritesMode
        findViewById<View>(R.id.arrange_show_all).setOnClickListener {
            hidden.clear()
            Prefs.hiddenCategories(kind).forEach { Prefs.setCategoryHidden(kind, it, false) }
            adapter.notifyDataSetChanged()
        }
        findViewById<View>(R.id.arrange_reset).setOnClickListener {
            Prefs.resetCategories(kind)
            load()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (moving >= 0) drop() else finish()
            }
        })
        load()
    }

    private fun load() {
        if (favoritesMode) {
            entries = ArrayList(Prefs.favoritesOf(Kind.LIVE).map { Entry(it.key, it.title, it.subtitle.orEmpty()) })
            hidden = HashSet()
            adapter.notifyDataSetChanged()
            if (entries.isEmpty()) state.message("No favorite channels yet. Press ☰ on a channel in Live TV and choose Add to Favorites.")
            else list.post { list.focusRow(0) }
            return
        }
        state.loading("Loading categories…")
        lifecycleScope.launch {
            try {
                val counted: List<Pair<Category, Int>> = when (kind) {
                    Kind.MOVIE -> Library.movies(this@ArrangeActivity).let { s ->
                        Arrange.ordered(kind, s).map { it to s.itemsFor(it.id).size }
                    }
                    Kind.SERIES -> Library.series(this@ArrangeActivity).let { s ->
                        Arrange.ordered(kind, s).map { it to s.itemsFor(it.id).size }
                    }
                    else -> Library.live(this@ArrangeActivity).let { s ->
                        Arrange.ordered(kind, s).map { it to s.itemsFor(it.id).size }
                    }
                }
                state.hide()
                entries = ArrayList(counted.map { (c, n) -> Entry(c.id, c.name, "$n") })
                hidden = HashSet(Prefs.hiddenCategories(kind))
                adapter.notifyDataSetChanged()
                list.post { list.focusRow(0) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.error(friendlyError(e)) { load() }
            }
        }
    }

    private fun save() {
        if (favoritesMode) Prefs.setFavoriteOrder(Kind.LIVE, entries.map { it.id })
        else Prefs.setCategoryOrder(kind, entries.map { it.id })
    }

    private fun pickUp(index: Int) {
        moving = index
        adapter.notifyItemChanged(index)
    }

    private fun drop() {
        val was = moving
        moving = -1
        if (was >= 0) adapter.notifyItemChanged(was)
        save()
    }

    private fun moveBy(delta: Int) {
        val from = moving
        val to = from + delta
        if (from < 0 || to !in entries.indices) return
        val e = entries.removeAt(from)
        entries.add(to, e)
        moving = to
        adapter.notifyItemMoved(from, to)
        adapter.notifyItemChanged(from)
        adapter.notifyItemChanged(to)
        list.scrollToPosition(to)
        list.post { list.focusRow(to) }
    }

    private fun toggle(index: Int) {
        val e = entries.getOrNull(index) ?: return
        if (favoritesMode) {
            if (moving == index) drop() else pickUp(index)
            return
        }
        if (moving >= 0) {
            drop()
            return
        }
        val nowHidden = e.id !in hidden
        if (nowHidden) hidden.add(e.id) else hidden.remove(e.id)
        Prefs.setCategoryHidden(kind, e.id, nowHidden)
        adapter.notifyItemChanged(index)
    }

    private fun menu(index: Int) {
        val e = entries.getOrNull(index) ?: return
        if (favoritesMode) {
            if (moving >= 0) drop()
            Prefs.favoritesOf(Kind.LIVE).firstOrNull { it.key == e.id }?.let { Prefs.toggleFavorite(it) }
            entries.removeAt(index)
            adapter.notifyItemRemoved(index)
            if (entries.isNotEmpty()) list.post { list.focusRow(index.coerceAtMost(entries.size - 1)) }
            return
        }
        if (moving == index) drop() else {
            if (moving >= 0) drop()
            pickUp(index)
        }
    }

    private inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {
        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val icon: ImageView = view.findViewById(R.id.arr_icon)
            val name: TextView = view.findViewById(R.id.arr_name)
            val sub: TextView = view.findViewById(R.id.arr_sub)
        }

        override fun getItemCount(): Int = entries.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_arrange_row, parent, false)
            val h = Holder(view)
            view.setOnClickListener {
                val p = h.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) toggle(p)
            }
            view.setOnLongClickListener {
                val p = h.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) menu(p)
                true
            }
            view.setOnKeyListener { _, keyCode, event ->
                val p = h.bindingAdapterPosition
                val down = event.action == KeyEvent.ACTION_DOWN
                when {
                    keyCode == KeyEvent.KEYCODE_MENU -> {
                        if (event.action == KeyEvent.ACTION_UP && p != RecyclerView.NO_POSITION) menu(p)
                        true
                    }
                    moving >= 0 && (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) -> {
                        if (down) moveBy(if (keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1)
                        true
                    }
                    moving >= 0 && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) -> true
                    else -> false
                }
            }
            return h
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            val e = entries[position]
            val isMoving = position == moving
            h.name.text = e.name
            h.sub.text = when {
                isMoving -> "Moving · ▲ ▼"
                favoritesMode -> e.sub
                e.id in hidden -> "Hidden"
                else -> e.sub
            }
            h.icon.setImageResource(
                when {
                    isMoving || favoritesMode -> R.drawable.ic_move
                    e.id in hidden -> R.drawable.ic_circle
                    else -> R.drawable.ic_check
                }
            )
            h.name.alpha = if (!favoritesMode && e.id in hidden && !isMoving) 0.5f else 1f
            h.itemView.isActivated = isMoving
        }
    }
}
