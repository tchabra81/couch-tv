package com.tchabra.couchtv.data

import org.json.JSONObject

enum class Kind { LIVE, MOVIE, SERIES, EPISODE }

data class Account(val server: String, val username: String, val password: String)

data class AccountInfo(
    val status: String,
    val expiresAt: Long?,
    val maxConnections: String?,
    val activeConnections: String?,
    val formats: List<String>
)

data class Category(val id: String, val name: String)

data class LiveChannel(
    val id: Int,
    val num: Int,
    val name: String,
    val icon: String?,
    val categoryId: String,
    val epgId: String?
)

data class Movie(
    val id: Int,
    val name: String,
    val icon: String?,
    val categoryId: String,
    val ext: String,
    val rating: String?,
    val added: Long = 0L,
    val year: Int = 0,
    val tmdb: String? = null
) {
    /** [Titles.movieKey], kept once worked out. */
    @Volatile var key: String? = null
}

data class Show(
    val id: Int,
    val name: String,
    val cover: String?,
    val categoryId: String,
    val rating: String?,
    val added: Long = 0L,
    val plot: String? = null,
    val genre: String? = null,
    val year: String? = null,
    val backdrop: String? = null,
    val tmdb: String? = null
)

data class Episode(
    val id: String,
    val season: Int,
    val number: Int,
    val title: String,
    val ext: String,
    val plot: String?,
    val image: String?,
    val durationSecs: Int
)

data class EpgEntry(val title: String, val description: String, val start: Long, val end: Long)

class Section<T>(
    val categories: List<Category>,
    val items: List<T>,
    private val byCategory: Map<String, List<T>>
) {
    fun itemsFor(categoryId: String): List<T> =
        if (categoryId == ALL) items else byCategory[categoryId].orEmpty()

    companion object {
        const val ALL = "*"
    }
}

/** A small, storable reference to something the user can favorite, resume or play. */
data class SavedItem(
    val kind: Kind,
    val id: String,
    val title: String,
    val image: String?,
    val ext: String? = null,
    val parentId: String? = null,
    val subtitle: String? = null,
    /** Short tag such as "S2 E4" for an episode. */
    val label: String? = null,
    /** Movies and shows: the year and TMDB id when known, for pictures and details. */
    val year: Int = 0,
    val tmdb: String? = null
) {
    val key: String get() = "${kind.name}:$id"

    // Missing fields are left out rather than saved as "", which the iPhone and computer app reads as a real value.
    fun toJson(): JSONObject = JSONObject().apply {
        put("kind", kind.name)
        put("id", id)
        put("title", title)
        image?.takeIf { it.isNotBlank() }?.let { put("image", it) }
        ext?.takeIf { it.isNotBlank() }?.let { put("ext", it) }
        parentId?.takeIf { it.isNotBlank() }?.let { put("parent", it) }
        subtitle?.takeIf { it.isNotBlank() }?.let { put("sub", it) }
        label?.takeIf { it.isNotBlank() }?.let { put("label", it) }
        if (year > 0) put("year", year)
        tmdb?.takeIf { it.isNotBlank() }?.let { put("tmdb", it) }
    }

    companion object {
        fun fromJson(o: JSONObject): SavedItem? = try {
            SavedItem(
                kind = Kind.valueOf(o.getString("kind")),
                id = o.getString("id"),
                title = o.optString("title"),
                image = o.optString("image").ifBlank { null },
                ext = o.optString("ext").ifBlank { null },
                parentId = o.optString("parent").ifBlank { null },
                subtitle = o.optString("sub").ifBlank { null },
                label = o.optString("label").ifBlank { null },
                year = o.optInt("year", 0),
                tmdb = o.optString("tmdb").ifBlank { null }
            )
        } catch (e: Exception) {
            null
        }

        fun of(c: LiveChannel) = SavedItem(
            Kind.LIVE, c.id.toString(), c.name, c.icon,
            subtitle = if (c.num > 0) "Ch ${c.num}" else null
        )

        /** parentId carries the category, for "More like this". */
        fun of(m: Movie) = SavedItem(Kind.MOVIE, m.id.toString(), m.name, m.icon, ext = m.ext, parentId = m.categoryId, year = m.year, tmdb = m.tmdb)

        fun of(s: Show) = SavedItem(Kind.SERIES, s.id.toString(), s.name, s.cover, parentId = s.categoryId, year = s.year?.toIntOrNull() ?: 0, tmdb = s.tmdb)
    }
}
