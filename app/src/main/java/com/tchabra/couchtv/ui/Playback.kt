package com.tchabra.couchtv.ui

import android.content.Context
import android.content.Intent
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.tchabra.couchtv.data.Details
import com.tchabra.couchtv.data.Episode
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.SavedItem
import com.tchabra.couchtv.data.Xtream
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.launch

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

    fun episodeLabel(e: Episode): String = if (e.season > 0) "S${e.season} E${e.number}" else "E${e.number}"

    /** The storable form of an episode: its own title, with the show's name as the subtitle. */
    fun episodeItem(e: Episode, showId: String, showName: String, cover: String?) = SavedItem(
        kind = Kind.EPISODE,
        id = e.id,
        title = e.title,
        image = e.image ?: cover,
        ext = e.ext,
        parentId = showId,
        subtitle = showName,
        label = episodeLabel(e)
    )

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

    /** Plays a season from one episode on, so the next episode follows automatically. */
    fun playEpisodes(ctx: Context, episodes: List<SavedItem>, index: Int, fromStart: Boolean = false) {
        val items = episodes.mapNotNull { vodItem(it) }
        if (items.isEmpty()) return
        val first = index.coerceIn(0, items.size - 1)
        val position = if (fromStart) 0L else Prefs.progressOf(items[first].saved.key)?.first ?: 0L
        start(ctx, items, first, position)
    }

    /** Picks up a movie or episode where it was left (or starts a channel). */
    fun resume(activity: AppCompatActivity, item: SavedItem) {
        when (item.kind) {
            Kind.LIVE -> playChannels(activity, listOf(item), 0)
            Kind.MOVIE -> vodItem(item)?.let { start(activity, listOf(it), 0, Prefs.progressOf(item.key)?.first ?: 0L) }
            Kind.SERIES -> SeriesActivity.open(activity, item)
            Kind.EPISODE -> {
                val showId = item.parentId
                if (showId == null) {
                    playEpisodes(activity, listOf(item), 0)
                    return
                }
                activity.lifecycleScope.launch {
                    val d = Details.seriesOrNull(showId)
                    val season = d?.episodes?.values?.firstOrNull { list -> list.any { it.id == item.id } }
                    if (d == null || season == null) {
                        if (d == null) activity.toast("Couldn't load the next episodes")
                        playEpisodes(activity, listOf(item), 0)
                        return@launch
                    }
                    val showName = item.subtitle ?: d.name
                    // This season from here on, then the later ones, so the next episode always follows.
                    val seasonNo = season.firstOrNull()?.season ?: 0
                    val later = d.seasons.filter { it > seasonNo }.flatMap { d.episodes[it].orEmpty() }
                    val list = (season + later).map { episodeItem(it, showId, showName, d.cover ?: item.image) }
                    playEpisodes(activity, list, season.indexOfFirst { it.id == item.id })
                }
            }
        }
    }

    private var lastStart = 0L

    fun start(ctx: Context, items: List<PlayItem>, index: Int, positionMs: Long) {
        if (items.isEmpty()) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastStart < 1500) return
        lastStart = now
        PlayQueue.items = items
        PlayQueue.startIndex = index.coerceIn(0, items.size - 1)
        PlayQueue.startPositionMs = positionMs
        ctx.startActivity(Intent(ctx, PlayerActivity::class.java))
    }
}
