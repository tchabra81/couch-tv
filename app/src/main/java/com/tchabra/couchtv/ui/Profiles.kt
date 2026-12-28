package com.tchabra.couchtv.ui

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.util.dp
import com.tchabra.couchtv.util.toast

/** Things that last for one run of the app. */
object Session {
    /** Set once someone has picked who's watching, so the picker shows only on a fresh start. */
    var profileChosen = false
}

object Avatars {
    val COLORS = intArrayOf(
        0xFFC9303D.toInt(), 0xFF2F6FED.toInt(), 0xFF2E8B57.toInt(), 0xFFC26A1E.toInt(),
        0xFF7A4FD0.toInt(), 0xFF1F8A8A.toInt(), 0xFFB8336A.toInt(), 0xFF5B7F2B.toInt()
    )
    val NAMES = listOf("Red", "Blue", "Green", "Orange", "Purple", "Teal", "Pink", "Olive")

    fun color(index: Int): Int = COLORS[((index % COLORS.size) + COLORS.size) % COLORS.size]

    fun circle(index: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color(index))
    }

    fun initial(name: String): String = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"

    /** Shows the profile's initial on its color. */
    fun bind(view: TextView, p: Prefs.Profile) {
        view.background = circle(p.color)
        view.text = initial(p.name)
    }
}

/** "Who's watching?": pick, add, rename, recolor or delete profiles. */
class ProfileActivity : AppCompatActivity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, ProfileActivity::class.java))
        }
    }

    private lateinit var list: RecyclerView
    private var profiles: List<Prefs.Profile> = emptyList()
    private val adapter = Adapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        setContentView(R.layout.activity_profiles)
        list = findViewById(R.id.profiles_list)
        list.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        list.adapter = adapter
        list.itemAnimator = null
        reload()
        val current = profiles.indexOfFirst { it.id == Prefs.currentProfileId }.coerceAtLeast(0)
        list.post { list.focusRow(current) }
    }

    private fun reload() {
        profiles = Prefs.profiles()
        adapter.notifyDataSetChanged()
    }

    private fun choose(p: Prefs.Profile) {
        Prefs.switchProfile(p.id)
        Session.profileChosen = true
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        finish()
    }

    private fun askName(title: String, start: String, done: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(start)
            setSelection(text.length)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            isSingleLine = true
        }
        val box = FrameLayout(this).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) done(name)
            }
            .setNegativeButton("Cancel", null)
            .show()
        input.requestFocus()
    }

    private fun addProfile() {
        if (profiles.size >= 6) {
            toast("Up to 6 profiles")
            return
        }
        askName("New profile", "") { name ->
            val p = Prefs.addProfile(name)
            reload()
            list.post { list.focusRow(profiles.indexOfFirst { it.id == p.id }) }
        }
    }

    private fun manage(p: Prefs.Profile) {
        val options = arrayListOf("Rename", "Change color")
        if (profiles.size > 1) options += "Delete profile"
        AlertDialog.Builder(this)
            .setTitle(p.name)
            .setItems(options.toTypedArray()) { _, which ->
                when (options[which]) {
                    "Rename" -> askName("Rename", p.name) { name ->
                        Prefs.renameProfile(p.id, name)
                        reload()
                    }
                    "Change color" -> AlertDialog.Builder(this)
                        .setTitle("Color for ${p.name}")
                        .setSingleChoiceItems(Avatars.NAMES.toTypedArray(), p.color % Avatars.COLORS.size) { d, c ->
                            Prefs.setProfileColor(p.id, c)
                            reload()
                            d.dismiss()
                        }
                        .show()
                    else -> AlertDialog.Builder(this)
                        .setTitle("Delete ${p.name}?")
                        .setMessage("Their favorites, My List and watch history will be removed from this TV.")
                        .setPositiveButton("Delete") { _, _ ->
                            Prefs.deleteProfile(p.id)
                            reload()
                            list.post { list.focusRow(0) }
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
            .show()
    }

    private inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {
        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val avatar: TextView = view.findViewById(R.id.profile_avatar)
            val name: TextView = view.findViewById(R.id.profile_name)
        }

        // The last tile adds a profile.
        override fun getItemCount(): Int = profiles.size + if (profiles.size < 6) 1 else 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_profile, parent, false)
            val h = Holder(view)
            view.setOnClickListener {
                val pos = h.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                val p = profiles.getOrNull(pos)
                if (p != null) choose(p) else addProfile()
            }
            view.setOnLongClickListener {
                profiles.getOrNull(h.bindingAdapterPosition)?.let { manage(it) }
                true
            }
            view.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_MENU) {
                    if (event.action == KeyEvent.ACTION_UP) profiles.getOrNull(h.bindingAdapterPosition)?.let { manage(it) }
                    true
                } else {
                    false
                }
            }
            return h
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            val p = profiles.getOrNull(position)
            if (p != null) {
                Avatars.bind(h.avatar, p)
                h.avatar.textSize = 44f
                h.name.text = p.name
                h.itemView.contentDescription = p.name
            } else {
                h.avatar.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0x24FFFFFF)
                }
                h.avatar.text = "+"
                h.avatar.textSize = 48f
                h.name.text = "Add profile"
                h.itemView.contentDescription = "Add profile"
            }
        }
    }
}
