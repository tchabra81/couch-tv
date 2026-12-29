package com.tchabra.couchtv.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.Sports
import com.tchabra.couchtv.data.Teams
import com.tchabra.couchtv.util.dp
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Follow any team: pick a league, then OK on a team to follow or stop following it. */
class TeamsActivity : AppCompatActivity() {
    private lateinit var list: RecyclerView
    private lateinit var state: StateView
    private var teams: List<Teams.Team> = emptyList()
    private val chips = ArrayList<TextView>()
    private var job: Job? = null
    private val adapter = Adapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        setContentView(R.layout.activity_arrange)
        state = StateView(findViewById(android.R.id.content))
        list = findViewById(R.id.arrange_list)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.itemAnimator = null
        findViewById<TextView>(R.id.arrange_title).text = "Follow teams"
        findViewById<TextView>(R.id.arrange_hint).text =
            "When a team you follow is playing, its game leads Home with the channel it's on. OK follows or stops following."
        val row = findViewById<LinearLayout>(R.id.arrange_buttons)
        row.removeAllViews()
        val first = Prefs.myTeams().firstOrNull()?.first?.substringBefore(':')?.let { id -> Sports.LEAGUES.indexOfFirst { it.id == id } }?.takeIf { it >= 0 } ?: 0
        Sports.LEAGUES.forEachIndexed { i, l ->
            val chip = TextView(this, null, 0, R.style.Chip).apply {
                text = l.short
                setPadding(dp(10), 0, dp(10), 0)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(6) }
                setOnClickListener { pick(i) }
                setOnFocusChangeListener { _, has -> if (has) pick(i) }
            }
            chips += chip
            row.addView(chip)
        }
        pick(first)
        chips.getOrNull(first)?.requestFocus()
    }

    private fun pick(i: Int) {
        val l = Sports.LEAGUES.getOrNull(i) ?: return
        if (chips.getOrNull(i)?.isSelected == true && teams.isNotEmpty()) return
        chips.forEachIndexed { j, c -> c.isSelected = j == i }
        job?.cancel()
        state.loading("Loading ${l.name} teams…")
        job = lifecycleScope.launch {
            val list = Teams.leagueTeams(l)
            teams = list
            adapter.notifyDataSetChanged()
            if (list.isEmpty()) state.error("Couldn't load ${l.name} teams.") { pick(i) } else state.hide()
        }
    }

    private inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {
        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.arr_icon)
            val name: TextView = v.findViewById(R.id.arr_name)
            val sub: TextView = v.findViewById(R.id.arr_sub)
        }

        override fun getItemCount() = teams.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val h = Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_arrange_row, parent, false))
            h.itemView.setOnClickListener {
                val t = teams.getOrNull(h.bindingAdapterPosition) ?: return@setOnClickListener
                val now = Prefs.toggleTeam(t.key, "${t.name} (${t.league.short})")
                toast(if (now) "Following ${t.short}" else "Stopped following ${t.short}")
                notifyItemChanged(h.bindingAdapterPosition)
            }
            return h
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            val t = teams[position]
            val following = Prefs.isMyTeam(t.key)
            h.icon.setImageResource(if (following) R.drawable.ic_star else R.drawable.ic_plus)
            h.name.text = t.name
            h.sub.text = if (following) "Following" else t.abbr
        }
    }
}
