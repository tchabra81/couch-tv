package com.tchabra.couchtv.ui

import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Prefs

/** Edit Home: OK shows or hides a row; ☰ picks it up, ▲ ▼ move it, OK drops it. For this profile, on every device. */
class EditHomeActivity : AppCompatActivity() {
    private lateinit var list: RecyclerView
    private var order = ArrayList<String>()
    private var hidden = HashSet<String>()
    private var moving = -1
    private val adapter = Adapter()
    private val names = HomeScreen.ROWS.toMap()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        setContentView(R.layout.activity_arrange)
        list = findViewById(R.id.arrange_list)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.itemAnimator = null
        findViewById<TextView>(R.id.arrange_title).text = "Edit Home"
        findViewById<TextView>(R.id.arrange_hint).text =
            "OK shows or hides a row. ☰ picks it up: move it with ▲ ▼, then OK to drop it. Just for ${Prefs.currentProfile().name}, on every device."
        findViewById<TextView>(R.id.arrange_show_all).setOnClickListener {
            hidden.clear()
            save()
        }
        findViewById<TextView>(R.id.arrange_reset).setOnClickListener {
            Prefs.resetHomeLayout()
            load()
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (moving >= 0) drop() else finish()
            }
        })
        load()
        list.post { list.focusRow(0) }
    }

    private fun load() {
        val (saved, hide) = Prefs.homeLayout()
        val ids = HomeScreen.ROWS.map { it.first }
        order = ArrayList(saved.filter { it in ids } + ids.filter { it !in saved })
        hidden = HashSet(hide.filter { it in ids })
        moving = -1
        if (adapter.shownCount == order.size) adapter.refreshInPlace() else adapter.notifyDataSetChanged()
        adapter.shownCount = order.size
    }

    private fun save() {
        Prefs.setHomeLayout(order, hidden)
        // In place: a full refresh would throw the remote's focus somewhere else.
        adapter.refreshInPlace()
    }

    private fun drop() {
        moving = -1
        save()
    }

    private fun move(by: Int) {
        val to = moving + by
        if (moving < 0 || to !in order.indices) return
        java.util.Collections.swap(order, moving, to)
        adapter.notifyItemMoved(moving, to)
        moving = to
        list.scrollToPosition(to)
        list.post { list.focusRow(to) }
    }

    private inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {
        var shownCount = 0

        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.arr_icon)
            val name: TextView = v.findViewById(R.id.arr_name)
            val sub: TextView = v.findViewById(R.id.arr_sub)
        }

        override fun getItemCount() = order.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val h = Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_arrange_row, parent, false))
            h.itemView.setOnClickListener {
                val p = h.bindingAdapterPosition
                if (p == RecyclerView.NO_POSITION) return@setOnClickListener
                if (moving >= 0) return@setOnClickListener drop()
                val id = order[p]
                if (!hidden.remove(id)) hidden.add(id)
                save()
            }
            h.itemView.setOnKeyListener { _, keyCode, event ->
                val p = h.bindingAdapterPosition
                if (p == RecyclerView.NO_POSITION) return@setOnKeyListener false
                when {
                    keyCode == KeyEvent.KEYCODE_MENU -> {
                        if (event.action == KeyEvent.ACTION_UP) {
                            if (moving >= 0) drop() else {
                                moving = p
                                notifyItemChanged(p)
                            }
                        }
                        true
                    }
                    moving >= 0 && (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) -> {
                        if (event.action == KeyEvent.ACTION_DOWN) move(if (keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1)
                        true
                    }
                    else -> false
                }
            }
            return h
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            val id = order[position]
            val shown = id !in hidden
            h.icon.setImageResource(if (position == moving) R.drawable.ic_move else if (shown) R.drawable.ic_check else R.drawable.ic_circle)
            h.name.text = names[id] ?: id
            h.sub.text = when {
                position == moving -> "Moving · ▲ ▼ then OK"
                shown -> ""
                else -> "Hidden"
            }
            h.itemView.contentDescription = "${names[id]}, ${if (shown) "shown" else "hidden"} on Home"
        }
    }
}
