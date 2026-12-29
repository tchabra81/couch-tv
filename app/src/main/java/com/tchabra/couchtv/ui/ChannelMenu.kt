package com.tchabra.couchtv.ui

import android.content.Context
import androidx.appcompat.app.AlertDialog
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.util.toast

/** The Menu (☰) button on a channel: favorite it, or start Multiview with it. */
object ChannelMenu {
    fun show(ctx: Context, channel: SavedItem, onChanged: () -> Unit) {
        val fav = Prefs.isFavorite(channel.key)
        val options = ArrayList<Pair<String, () -> Unit>>()
        options += (if (fav) "Remove from Favorites" else "Add to Favorites") to {
            val added = Prefs.toggleFavorite(channel)
            ctx.toast(if (added) "Added ${channel.title} to Favorites" else "Removed ${channel.title} from Favorites")
            onChanged()
        }
        if (fav) options += "Reorder Favorites" to { ArrangeActivity.favorites(ctx) }
        if (!Prefs.oneStream) options += "Watch in Multiview" to { MultiViewActivity.open(ctx, listOf(channel), pickNext = true) }
        options += "Hide this channel" to {
            Prefs.hideChannel(channel)
            ctx.toast("Hid ${channel.title}. Bring it back in Settings → Hidden channels.")
            onChanged()
        }
        AlertDialog.Builder(ctx)
            .setTitle(channel.title)
            .setItems(options.map { it.first }.toTypedArray()) { _, which -> options[which].second() }
            .show()
    }
}
