package com.tchabra.couchtv.ui

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Game
import com.tchabra.couchtv.data.GameChannel
import com.tchabra.couchtv.data.Guide
import com.tchabra.couchtv.data.LiveChannel
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.data.Section
import com.tchabra.couchtv.data.Sports
import com.tchabra.couchtv.data.TeamSide
import com.tchabra.couchtv.util.formatClock
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar

/** Score cards for games: used by Home's "Games on now" row and the Sports tab. */
class GameAdapter(
    private val listener: Listener,
    private val fill: Boolean = false
) : RecyclerView.Adapter<GameAdapter.Holder>() {

    interface Listener {
        fun onGameClick(game: Game, index: Int)
        fun onGameMenu(game: Game, index: Int)
        fun onGameFocus(game: Game, index: Int) {}
    }

    /** For a grid: how many cards sit in a row, and what Up from the top row does. */
    var columns = 0
    var onUpFromTop: (() -> Boolean)? = null

    var games: List<Game> = emptyList()
        private set
    var matches: Map<String, List<GameChannel>> = emptyMap()
        private set

    init {
        // Games keep their card (and the remote's place) when scores refresh.
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = games[position].key.hashCode().toLong()

    fun submit(list: List<Game>, found: Map<String, List<GameChannel>>) {
        val same = list.size == games.size && list.indices.all { list[it].key == games[it].key }
        games = list
        matches = found
        if (same) notifyItemRangeChanged(0, list.size) else notifyDataSetChanged()
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val card: View = view.findViewById(R.id.card)
        val awayLogo: ImageView = view.findViewById(R.id.g_away_logo)
        val awayName: TextView = view.findViewById(R.id.g_away_name)
        val awayScore: TextView = view.findViewById(R.id.g_away_score)
        val homeLogo: ImageView = view.findViewById(R.id.g_home_logo)
        val homeName: TextView = view.findViewById(R.id.g_home_name)
        val homeScore: TextView = view.findViewById(R.id.g_home_score)
        val live: View = view.findViewById(R.id.g_live)
        val status: TextView = view.findViewById(R.id.g_status)
        val star: View = view.findViewById(R.id.g_star)
        val channel: TextView = view.findViewById(R.id.g_channel)

        init {
            card.clipToOutline = true
        }
    }

    override fun getItemCount(): Int = games.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_game_card, parent, false)
        if (fill) {
            // In the Sports grid each card fills its column.
            (view.layoutParams as ViewGroup.MarginLayoutParams).apply {
                width = ViewGroup.LayoutParams.MATCH_PARENT
                marginStart = view.resources.getDimensionPixelSize(R.dimen.grid_gap)
                marginEnd = view.resources.getDimensionPixelSize(R.dimen.grid_gap)
                bottomMargin = view.resources.getDimensionPixelSize(R.dimen.grid_gap) * 3
            }
        }
        val h = Holder(view)
        h.card.setOnClickListener {
            val p = h.bindingAdapterPosition
            games.getOrNull(p)?.let { listener.onGameClick(it, p) }
        }
        h.card.setOnLongClickListener {
            val p = h.bindingAdapterPosition
            games.getOrNull(p)?.let { listener.onGameMenu(it, p) }
            true
        }
        h.card.setOnKeyListener { _, keyCode, event ->
            val up = onUpFromTop
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP && event.action == KeyEvent.ACTION_DOWN && up != null &&
                h.bindingAdapterPosition in 0 until columns
            ) {
                return@setOnKeyListener up()
            }
            if (keyCode == KeyEvent.KEYCODE_MENU) {
                if (event.action == KeyEvent.ACTION_UP) {
                    val p = h.bindingAdapterPosition
                    games.getOrNull(p)?.let { listener.onGameMenu(it, p) }
                }
                true
            } else {
                false
            }
        }
        h.card.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                val p = h.bindingAdapterPosition
                games.getOrNull(p)?.let { listener.onGameFocus(it, p) }
            }
        }
        return h
    }

    override fun onBindViewHolder(h: Holder, position: Int) {
        val g = games[position]
        val ctx = h.itemView.context
        bindTeam(h.awayLogo, h.awayName, h.awayScore, g, g.away, g.home)
        bindTeam(h.homeLogo, h.homeName, h.homeScore, g, g.home, g.away)
        h.live.isVisible = g.isLive
        h.status.text = statusText(g)
        h.status.setTextColor(ContextCompat.getColor(ctx, if (g.isLive) R.color.text else R.color.text_mid))
        val mine = Prefs.myTeams().map { it.first }.toSet()
        h.star.isVisible = g.hasTeam(mine)
        val best = matches[g.key]?.firstOrNull()
        h.channel.text = when {
            best != null -> "▶  " + listOfNotNull(best.channel.num.takeIf { it > 0 }?.toString(), best.channel.name).joinToString("  ")
            g.networks.isNotEmpty() -> g.networks.joinToString(" · ") + " · not found in your channels"
            else -> "No TV listing"
        }
        h.channel.setTextColor(ContextCompat.getColor(ctx, if (best != null) R.color.text_2 else R.color.text_dim))
        h.card.contentDescription = "${g.away.name} at ${g.home.name}, ${statusText(g)}"
    }

    private fun bindTeam(logo: ImageView, name: TextView, score: TextView, g: Game, t: TeamSide, other: TeamSide) {
        val college = g.league.id == "cfb" || g.league.id == "cbb"
        name.text = listOfNotNull(t.rank?.let { "#$it" }, if (college) t.short else t.nickname.ifBlank { t.short }).joinToString(" ")
        score.text = if (g.state == "pre") "" else t.score
        val lost = g.isFinal && (t.score.toIntOrNull() ?: 0) < (other.score.toIntOrNull() ?: 0)
        name.alpha = if (lost) 0.55f else 1f
        score.alpha = if (lost) 0.55f else 1f
        if (t.logo != null) logo.load(t.logo) else {
            logo.dispose()
            logo.setImageDrawable(null)
        }
    }

    companion object {
        fun statusText(g: Game): String {
            val net = g.networks.firstOrNull()
            return when {
                g.isLive -> listOfNotNull(g.detail, net).joinToString(" · ")
                g.isFinal -> g.detail.ifBlank { "Final" }
                else -> listOfNotNull(dayAndTime(g.start), net).joinToString(" · ")
            }
        }

        private fun dayAndTime(start: Long): String {
            if (start <= 0) return ""
            val now = Calendar.getInstance()
            val then = Calendar.getInstance().apply { timeInMillis = start * 1000 }
            val sameDay = now.get(Calendar.YEAR) == then.get(Calendar.YEAR) && now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
            return if (sameDay) formatClock(start) else "Tomorrow ${formatClock(start)}"
        }
    }
}

/** What happens when a game card is chosen, shared by Home and Sports. */
object GameActions {

    /** Finds channels for games that aren't over, checking the TV guide of the top guesses for live ones. */
    suspend fun matchAll(games: List<Game>, s: Section<LiveChannel>): Map<String, List<GameChannel>> {
        val out = HashMap<String, List<GameChannel>>()
        val todo = games.filter { !it.isFinal }
        withContext(Dispatchers.Default) {
            todo.forEach { g -> out[g.key] = Sports.channelsFor(g, s) }
        }
        // For live games whose best guess isn't confirmed, look at what the top channels' guides say.
        val unsure = todo.filter { g -> g.isLive && out[g.key]?.firstOrNull()?.confirmed != true }
        coroutineScope {
            // Together: the guide itself keeps it to a few at a time. A missing one leaves the guess as it was.
            unsure.take(8).flatMap { g -> out[g.key].orEmpty().take(3) }.map { it.channel.id }.distinct()
                .map { id -> async { Guide.get(id) } }.awaitAll()
        }
        if (unsure.isNotEmpty()) {
            withContext(Dispatchers.Default) { unsure.forEach { g -> out[g.key] = Sports.channelsFor(g, s) } }
        }
        out.forEach { (key, list) -> Sports.cachedGame(key)?.let { Sports.remember(it, list) } }
        return out
    }

    fun watch(host: MainActivity, g: Game, matches: Map<String, List<GameChannel>>, row: List<Game>) {
        val best = matches[g.key]?.firstOrNull()
        if (best == null) {
            notFound(host, g)
            return
        }
        // Up and down in the player then move between the other games' channels.
        val channels = ArrayList<SavedItem>()
        row.forEach { other -> matches[other.key]?.firstOrNull()?.let { c -> channels += SavedItem.of(c.channel) } }
        val list = channels.distinctBy { it.key }
        val index = list.indexOfFirst { it.id == best.channel.id.toString() }.coerceAtLeast(0)
        Playback.playChannels(host, list, index)
    }

    private fun notFound(host: MainActivity, g: Game) {
        val net = g.networks.firstOrNull()
        val b = AlertDialog.Builder(host)
            .setTitle("${g.away.short} at ${g.home.short}")
            .setMessage(
                if (net != null) "It's on $net, but I couldn't find a matching channel in your list."
                else "There's no TV listing for this game yet."
            )
            .setNegativeButton("Close", null)
        if (net != null) b.setPositiveButton("Search for $net") { _, _ -> host.openSearch(net) }
        b.show()
    }

    fun menu(host: MainActivity, g: Game, matches: Map<String, List<GameChannel>>, onChanged: () -> Unit) {
        val options = ArrayList<Pair<String, () -> Unit>>()
        matches[g.key].orEmpty().take(5).forEach { m ->
            val c = m.channel
            val label = listOfNotNull(c.num.takeIf { it > 0 }?.toString(), c.name).joinToString(" ")
            options += "Watch on $label" to { Playback.playChannels(host, listOf(SavedItem.of(c)), 0) }
        }
        for (t in listOf(g.away, g.home)) {
            val key = g.teamKey(t)
            val following = Prefs.isMyTeam(key)
            options += (if (following) "Stop following ${t.name}" else "Follow ${t.name}") to {
                val now = Prefs.toggleTeam(key, t.name)
                host.toast(if (now) "Following ${t.name}" else "Stopped following ${t.name}")
                onChanged()
            }
        }
        matches[g.key]?.firstOrNull()?.takeIf { !Prefs.oneStream }?.let { m ->
            options += "Watch in Multiview" to {
                MultiViewActivity.open(host, listOf(SavedItem.of(m.channel)), pickNext = true)
            }
        }
        AlertDialog.Builder(host)
            .setTitle("${g.away.short} at ${g.home.short}")
            .setItems(options.map { it.first }.toTypedArray()) { _, which -> options[which].second() }
            .show()
    }
}
