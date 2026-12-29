package com.tchabra.couchtv.ui

import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.tchabra.couchtv.data.Titles
import com.tchabra.couchtv.data.Tmdb
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.launch

/** "Wrong match?": pick the right TMDB entry for a title, or use the provider's own info. */
object TmdbMatch {
    fun choose(activity: AppCompatActivity, l: Tmdb.Lookup, onDone: () -> Unit) {
        activity.lifecycleScope.launch {
            val name = Titles.title(l.name)
            val opts = Tmdb.options(l.kind, name).take(7)
            if (opts.isEmpty() && activity.isFinishing) return@launch
            if (opts.isEmpty()) activity.toast("Couldn't reach TMDB")
            val labels = opts.map { "${it.title}${if (it.year > 0) " (${it.year})" else ""}" } + "None of these: use the provider's info"
            AlertDialog.Builder(activity)
                .setTitle("Pictures and details for “$name”")
                .setItems(labels.toTypedArray()) { _, which ->
                    Tmdb.pickMatch(l, if (which < opts.size) opts[which].id else 0)
                    onDone()
                }
                .show()
        }
    }
}
