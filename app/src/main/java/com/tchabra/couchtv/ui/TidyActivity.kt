package com.tchabra.couchtv.ui

import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Library
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.Tidy
import com.tchabra.couchtv.util.friendlyError
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Tidy your library": pick which groups to hide, look inside one with ☰, then hide them on every device. */
class TidyActivity : AppCompatActivity() {
    private lateinit var list: RecyclerView
    private lateinit var state: StateView
    private lateinit var hideButton: TextView
    private var groups: List<Tidy.Group> = emptyList()
    private val on = HashMap<String, Boolean>()
    /** Items turned off inside a group: "LIVE:12" for a category, "ch:345" for a channel. */
    private val off = HashSet<String>()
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
        findViewById<TextView>(R.id.arrange_title).text = "Tidy your library"
        findViewById<TextView>(R.id.arrange_hint).text =
            "Hide categories you'll never browse, on every device. OK turns a group on or off; ☰ shows what's in it. You can undo it in Settings."
        hideButton = findViewById(R.id.arrange_show_all)
        hideButton.setOnClickListener { apply() }
        findViewById<TextView>(R.id.arrange_reset).apply {
            text = "Not now"
            setOnClickListener {
                Tidy.dismiss()
                finish()
            }
        }
        load()
    }

    private fun load() {
        state.loading("Looking through your library…")
        lifecycleScope.launch {
            try {
                val live = Library.live(this@TidyActivity)
                val movies = Library.movies(this@TidyActivity)
                val shows = Library.series(this@TidyActivity)
                groups = withContext(Dispatchers.Default) { Tidy.find(live, movies, shows) }
                groups.forEach { on[it.id] = it.onByDefault }
                state.hide()
                if (groups.isEmpty()) {
                    state.message("Nothing to tidy. Your library already looks neat.")
                    return@launch
                }
                adapter.notifyDataSetChanged()
                renderButton()
                list.post { list.focusRow(0) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.error(friendlyError(e)) { load() }
            }
        }
    }

    private fun picked(): Pair<List<Tidy.Cat>, List<com.tchabra.couchtv.data.LiveChannel>> {
        val chosen = groups.filter { on[it.id] == true }
        return chosen.flatMap { g -> g.cats.filter { "${it.kind.name}:${it.id}" !in off } } to
            chosen.flatMap { g -> g.channels.filter { "ch:${it.id}" !in off } }
    }

    private fun renderButton() {
        val (cats, chans) = picked()
        val n = cats.size + chans.size
        hideButton.text = if (n == 0) "Nothing picked" else "Hide $n ${if (n == 1) "item" else "items"}"
        hideButton.isEnabled = n > 0
    }

    private fun apply() {
        val (cats, chans) = picked()
        if (cats.isEmpty() && chans.isEmpty()) return
        Tidy.apply(cats, chans)
        toast("Hid ${cats.size + chans.size}. Undo anytime in Settings.")
        finish()
    }

    /** ☰ on a group: everything in it, to keep any of them. */
    private fun inside(g: Tidy.Group) {
        val keys = g.cats.map { "${it.kind.name}:${it.id}" } + g.channels.map { "ch:${it.id}" }
        val names = g.cats.map { c -> "${c.name}  ·  ${when (c.kind) { com.tchabra.couchtv.data.Kind.LIVE -> "Live"; com.tchabra.couchtv.data.Kind.MOVIE -> "Movies"; else -> "Shows" }} · ${c.count}" } +
            g.channels.map { "${it.name}  ·  channel" }
        val checked = BooleanArray(keys.size) { keys[it] !in off }
        AlertDialog.Builder(this)
            .setTitle("${g.title}: hide these")
            .setMultiChoiceItems(names.toTypedArray(), checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton("Done") { _, _ ->
                keys.forEachIndexed { i, k -> if (checked[i]) off.remove(k) else off.add(k) }
                on[g.id] = checked.any { it }
                adapter.notifyDataSetChanged()
                renderButton()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {
        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.arr_icon)
            val name: TextView = v.findViewById(R.id.arr_name)
            val sub: TextView = v.findViewById(R.id.arr_sub)
        }

        override fun getItemCount() = groups.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val h = Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_arrange_row, parent, false))
            h.itemView.layoutParams = h.itemView.layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
            h.itemView.minimumHeight = (56 * parent.resources.displayMetrics.density).toInt()
            h.itemView.setOnClickListener {
                val g = groups.getOrNull(h.bindingAdapterPosition) ?: return@setOnClickListener
                on[g.id] = on[g.id] != true
                notifyItemChanged(h.bindingAdapterPosition)
                renderButton()
            }
            h.itemView.setOnLongClickListener {
                groups.getOrNull(h.bindingAdapterPosition)?.let { inside(it) }
                true
            }
            h.itemView.setOnKeyListener { _, keyCode, event ->
                if (keyCode != KeyEvent.KEYCODE_MENU) return@setOnKeyListener false
                if (event.action == KeyEvent.ACTION_UP) groups.getOrNull(h.bindingAdapterPosition)?.let { inside(it) }
                true
            }
            return h
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            val g = groups[position]
            val isOn = on[g.id] == true
            val kept = (g.cats.map { "${it.kind.name}:${it.id}" } + g.channels.map { "ch:${it.id}" }).count { it in off }
            // Up from the first group goes to "Hide", the button that finishes the job.
            h.itemView.nextFocusUpId = if (position == 0) R.id.arrange_show_all else View.NO_ID
            h.icon.setImageResource(if (isOn) R.drawable.ic_check else R.drawable.ic_circle)
            h.name.text = "${g.title}  ·  ${g.size - kept}"
            h.sub.text = g.sub
            h.itemView.contentDescription = "${g.title}, ${g.size} items, ${if (isOn) "will be hidden" else "kept"}. ${g.sub}"
        }
    }
}
