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
        val options = arrayOf(
            if (fav) "Remove from Favorites" else "Add to Favorites",
            "Watch in Multiview"
        )
        AlertDialog.Builder(ctx)
            .setTitle(channel.title)
            .setItems(options) { _, which ->
                if (which == 0) {
                    val added = Prefs.toggleFavorite(channel)
                    ctx.toast(if (added) "Added ${channel.title} to Favorites" else "Removed ${channel.title} from Favorites")
                    onChanged()
                } else {
                    MultiViewActivity.open(ctx, listOf(channel), pickNext = true)
                }
            }
            .show()
    }
}
