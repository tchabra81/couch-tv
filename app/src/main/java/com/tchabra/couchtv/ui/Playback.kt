package com.tchabra.couchtv.ui

import android.content.Context
import android.content.Intent
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.data.Xtream

data class PlayItem(
    val saved: SavedItem,
    val url: String,
    val altUrl: String?,
    val isLive: Boolean,
    val streamId: Int
)

/** Hands a playlist to PlayerActivity without squeezing it through an Intent. */
object PlayQueue {
    var items: List<PlayItem> = emptyList()
    var startIndex: Int = 0
    var startPositionMs: Long = 0L
}

object Playback {
    private const val MAX_LIVE_QUEUE = 1500

    /** Live channels; up/down in the player moves through this list. */
    fun liveItems(channels: List<SavedItem>): List<PlayItem> {
        val acc = Prefs.account ?: return emptyList()
        val primary = Prefs.streamFormat
        val fallback = if (primary == "m3u8") "ts" else "m3u8"
        return channels.mapNotNull { s ->
            val id = s.id.toIntOrNull() ?: return@mapNotNull null
            PlayItem(s, Xtream.liveUrl(acc, id, primary), Xtream.liveUrl(acc, id, fallback), true, id)
        }
    }

    fun vodItem(s: SavedItem): PlayItem? {
        val acc = Prefs.account ?: return null
        val ext = s.ext ?: "mp4"
        val url = if (s.kind == Kind.EPISODE) Xtream.episodeUrl(acc, s.id, ext) else Xtream.movieUrl(acc, s.id, ext)
        return PlayItem(s, url, null, false, s.id.toIntOrNull() ?: 0)
    }

    fun playChannels(ctx: Context, channels: List<SavedItem>, index: Int) {
        if (channels.isEmpty()) return
        // Keep very large categories manageable: a window around the chosen channel.
        var list = channels
        var first = index.coerceIn(0, channels.size - 1)
        if (channels.size > MAX_LIVE_QUEUE) {
            val from = (first - MAX_LIVE_QUEUE / 2).coerceAtLeast(0)
            val to = (from + MAX_LIVE_QUEUE).coerceAtMost(channels.size)
            list = channels.subList(from, to)
            first -= from
        }
        start(ctx, liveItems(list), first, 0L)
    }

    fun start(ctx: Context, items: List<PlayItem>, index: Int, positionMs: Long) {
        if (items.isEmpty()) return
        PlayQueue.items = items
        PlayQueue.startIndex = index.coerceIn(0, items.size - 1)
        PlayQueue.startPositionMs = positionMs
        ctx.startActivity(Intent(ctx, PlayerActivity::class.java))
    }
}
