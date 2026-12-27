package com.tchabra.couchtv.ui

import android.view.View
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.util.toast

/** Everything the user has saved, grouped into channels, movies and shows. */
class MyListScreen(host: MainActivity) : Screen(host), CardActions {
    override val root: View = host.layoutInflater.inflate(R.layout.screen_rails, host.contentFrame, false)

    private val status: TextView = root.findViewById(R.id.rails_status)
    private val list: RecyclerView = root.findViewById(R.id.rails_list)
    private val adapter = RailAdapter(this, host.lifecycleScope)
    private var signature: String? = null

    init {
        root.findViewById<TextView>(R.id.rails_heading).text = host.getString(R.string.tab_mylist)
        list.layoutManager = TopSnapLayoutManager(host)
        list.adapter = adapter
        list.itemAnimator = null
    }

    override fun onShown() = render()

    override fun onResume() {
        if (host.isCurrent(this)) render()
    }

    override fun focusContent(): Boolean {
        if (adapter.rails.isEmpty()) return false
        list.focusRail(0, 0)
        return true
    }

    private fun render() {
        val favorites = Prefs.favorites()
        val sig = favorites.joinToString(",") { it.key }
        if (sig == signature) {
            adapter.notifyDataSetChanged()
            return
        }
        signature = sig
        val rails = ArrayList<Rail>()
        favorites.filter { it.kind == Kind.LIVE }.takeIf { it.isNotEmpty() }?.let { items ->
            rails += Rail("live", "Channels", items.map { Card(it, CardStyle.WIDE, live = true) })
        }
        favorites.filter { it.kind == Kind.MOVIE }.takeIf { it.isNotEmpty() }?.let { items ->
            rails += Rail("movies", "Movies", items.map { Card(it, CardStyle.POSTER, caption = true) })
        }
        favorites.filter { it.kind == Kind.SERIES }.takeIf { it.isNotEmpty() }?.let { items ->
            rails += Rail("shows", "Shows", items.map { Card(it, CardStyle.POSTER, caption = true) })
        }
        val spot = adapter.focusedSpot(list)
        adapter.submit(rails)
        status.isVisible = rails.isEmpty()
        status.text = "Nothing saved yet. Press the Menu button (☰) on any channel, movie or show to add it here."
        if (spot != null && rails.isNotEmpty()) {
            list.post { adapter.restoreFocus(list, spot) }
        } else if (spot != null) {
            host.focusTabs()
        }
    }

    override fun onCardClick(card: Card, rail: Rail?, index: Int) {
        when (card.item.kind) {
            Kind.LIVE -> Playback.playChannels(host, rail?.cards?.map { it.item } ?: listOf(card.item), index)
            Kind.MOVIE -> MovieActivity.open(host, card.item)
            Kind.SERIES -> SeriesActivity.open(host, card.item)
            Kind.EPISODE -> Playback.resume(host, card.item)
        }
    }

    override fun onCardMenu(card: Card, rail: Rail?, index: Int) {
        if (card.item.kind == Kind.LIVE) {
            ChannelMenu.show(host, card.item) { render() }
            return
        }
        Prefs.toggleFavorite(card.item)
        host.toast("Removed ${card.item.title} from My List")
        render()
    }
}
