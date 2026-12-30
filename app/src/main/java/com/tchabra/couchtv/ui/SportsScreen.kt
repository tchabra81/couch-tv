package com.tchabra.couchtv.ui

import com.tchabra.couchtv.util.clipTop
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Game
import com.tchabra.couchtv.data.GameChannel
import com.tchabra.couchtv.data.Library
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.Sports
import com.tchabra.couchtv.util.formatClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Today's scores by league, with the channel each game is on. */
class SportsScreen(host: MainActivity) : Screen(host), GameAdapter.Listener {
    override val root: View = host.layoutInflater.inflate(R.layout.screen_sports, host.contentFrame, false)

    private companion object {
        const val ALL = "all"
        const val MINE = "mine"
        const val CHOOSE = "choose"
    }

    private data class Pill(val id: String, val name: String)

    private val state = StateView(root)
    private val pills: RecyclerView = root.findViewById(R.id.sports_pills)
    private val status: TextView = root.findViewById(R.id.sports_status)
    private val grid: RecyclerView = root.findViewById(R.id.sports_grid)
    private val gameAdapter = GameAdapter(this, fill = true)
    private val pillAdapter = PillAdapter()

    private var pillList: List<Pill> = emptyList()
    private var selected = 0
    private var all: List<Game> = emptyList()
    private var matches: Map<String, List<GameChannel>> = emptyMap()
    private val loadedLeagues = HashSet<String>()
    private var loadJob: Job? = null
    private var tickJob: Job? = null
    private var pillJob: Job? = null
    private var updatedAt = 0L

    init {
        pills.layoutManager = PillLayoutManager(host)
        pills.adapter = pillAdapter
        pills.itemAnimator = null
        grid.layoutManager = GridLayoutManager(host, 3)
        gameAdapter.columns = 3
        gameAdapter.onUpFromTop = {
            pills.focusRow(selected)
            true
        }
        grid.adapter = gameAdapter
        grid.itemAnimator = null
        grid.clipTop()
        buildPills()
    }

    override fun onShown() {
        load(showSpinner = all.isEmpty())
        startTicking()
    }

    override fun onResume() {
        if (host.isCurrent(this)) {
            render()
            startTicking()
        }
    }

    override fun onPause() {
        tickJob?.cancel()
    }

    override fun onHidden() {
        tickJob?.cancel()
    }

    override fun focusContent(): Boolean {
        if (state.isShowingRetry) return state.retry.requestFocus()
        if (gameAdapter.itemCount > 0) {
            grid.focusRow(0)
            return true
        }
        if (pillList.isNotEmpty()) {
            pills.focusRow(selected)
            return true
        }
        return false
    }

    private fun buildPills() {
        val list = ArrayList<Pill>()
        list += Pill(ALL, "All")
        list += Pill(MINE, "My teams")
        Sports.LEAGUES.forEach { list += Pill(it.id, it.name) }
        list += Pill(CHOOSE, "✎  Leagues on Home")
        pillList = list
        pillAdapter.notifyDataSetChanged()
    }

    private fun leaguesToLoad(): Set<String> {
        val id = pillList.getOrNull(selected)?.id
        return when (id) {
            null, ALL, MINE, CHOOSE -> {
                val mineLeagues = Prefs.myTeams().map { it.first.substringBefore(':') }.toSet()
                Prefs.leagues() + mineLeagues
            }
            else -> setOf(id)
        }
    }

    private fun load(showSpinner: Boolean, force: Boolean = false) {
        loadJob?.cancel()
        if (showSpinner) state.loading("Getting today's scores…")
        loadJob = host.lifecycleScope.launch {
            try {
                val ids = leaguesToLoad()
                val games = Sports.games(ids, force)
                loadedLeagues += ids
                all = all.filter { it.league.id !in ids } + games
                updatedAt = System.currentTimeMillis() / 1000
                render()
                state.hide()
                if (host.isCurrent(this@SportsScreen) && !host.tabsHaveFocus() && root.findFocus() == null) focusContent()
                // Which channel has each game takes longer; the scores don't wait for it.
                val live = try {
                    Library.live(host)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (live != null) {
                    matches = matches + GameActions.matchAll(games, live)
                    render()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (visibleGames().isEmpty()) state.error("Couldn't get scores right now.") { load(showSpinner = true, force = true) }
            }
        }
    }

    private fun startTicking() {
        tickJob?.cancel()
        tickJob = host.lifecycleScope.launch {
            while (isActive) {
                delay(45_000)
                if (host.isCurrent(this@SportsScreen)) load(showSpinner = false)
            }
        }
    }

    private fun visibleGames(): List<Game> {
        val id = pillList.getOrNull(selected)?.id ?: ALL
        val mine = Prefs.myTeams().map { it.first }.toSet()
        val list = when (id) {
            ALL -> all.filter { it.league.id in Prefs.leagues() || it.hasTeam(mine) }
            MINE -> all.filter { it.hasTeam(mine) }
            else -> all.filter { it.league.id == id }
        }
        return Sports.order(list)
    }

    private fun render() {
        val focusedPos = grid.findFocus()?.let { grid.findContainingViewHolder(it)?.bindingAdapterPosition }
        val list = visibleGames()
        gameAdapter.submit(list, matches)
        if (focusedPos != null && focusedPos >= 0 && list.isNotEmpty()) grid.post { grid.focusRow(focusedPos.coerceAtMost(list.size - 1)) }
        val liveCount = list.count { it.isLive }
        val id = pillList.getOrNull(selected)?.id
        status.text = when {
            list.isEmpty() && id == MINE && Prefs.myTeams().isEmpty() ->
                "You're not following any teams yet. Press ☰ on a game to follow a team."
            list.isEmpty() && leaguesToLoad().any { it !in loadedLeagues } -> "Getting scores…"
            list.isEmpty() -> "No games today."
            else -> listOfNotNull(
                if (liveCount > 0) "$liveCount live now" else null,
                "${list.size} game${if (list.size == 1) "" else "s"} today",
                if (updatedAt > 0) "updated ${formatClock(updatedAt)}" else null
            ).joinToString("  ·  ")
        }
    }

    private fun choosePill(index: Int) {
        val p = pillList.getOrNull(index) ?: return
        if (p.id == CHOOSE) {
            chooseLeagues()
            return
        }
        val previous = selected
        selected = index
        pillAdapter.notifyItemChanged(previous)
        pillAdapter.notifyItemChanged(index)
        if (state.isShowingRetry) state.hide()
        render()
        load(showSpinner = false)
    }

    private fun chooseLeagues() {
        val leagues = Sports.LEAGUES
        val chosen = Prefs.leagues()
        val checked = BooleanArray(leagues.size) { leagues[it].id in chosen }
        AlertDialog.Builder(host)
            .setTitle("Leagues on Home and in All")
            .setMultiChoiceItems(leagues.map { it.name }.toTypedArray(), checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Save") { _, _ ->
                Prefs.setLeagues(leagues.filterIndexed { i, _ -> checked[i] }.map { it.id }.toSet())
                load(showSpinner = false)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onGameClick(game: Game, index: Int) {
        GameActions.watch(host, game, matches, gameAdapter.games)
    }

    override fun onGameMenu(game: Game, index: Int) {
        GameActions.menu(host, game, matches) { render() }
    }

    private inner class PillAdapter : RecyclerView.Adapter<PillAdapter.Holder>() {
        inner class Holder(val text: TextView) : RecyclerView.ViewHolder(text)

        override fun getItemCount(): Int = pillList.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_pill, parent, false) as TextView
            view.setBackgroundResource(R.drawable.bg_pill_cat)
            view.setTextColor(ContextCompat.getColorStateList(parent.context, R.color.cat_pill_text))
            val h = Holder(view)
            view.setOnClickListener {
                val p = h.bindingAdapterPosition
                if (p == RecyclerView.NO_POSITION) return@setOnClickListener
                if (p != selected || pillList[p].id == CHOOSE) choosePill(p)
                if (pillList[p].id != CHOOSE && gameAdapter.itemCount > 0) grid.focusRow(0)
            }
            view.setOnFocusChangeListener { _, hasFocus ->
                val p = h.bindingAdapterPosition
                if (!hasFocus || p == RecyclerView.NO_POSITION || p == selected || pillList[p].id == CHOOSE) return@setOnFocusChangeListener
                pillJob?.cancel()
                pillJob = host.lifecycleScope.launch {
                    delay(300)
                    if (pills.hasFocus()) choosePill(p)
                }
            }
            view.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && event.action == KeyEvent.ACTION_DOWN) {
                    pillJob?.cancel()
                    val p = h.bindingAdapterPosition
                    if (p != RecyclerView.NO_POSITION && p != selected && pillList[p].id != CHOOSE) choosePill(p)
                    if (gameAdapter.itemCount > 0) grid.focusRow(0)
                    true
                } else {
                    false
                }
            }
            return h
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.text.text = pillList[position].name
            holder.text.isSelected = position == selected
        }
    }
}
