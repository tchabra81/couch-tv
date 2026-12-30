package com.tchabra.couchtv.data

/**
 * Applies the current profile's choices to the provider's lists: hidden and reordered
 * categories, hidden channels, and the sort order for Movies and Shows.
 */
object Arrange {

    /** Every category that has something in it, in the profile's order (hidden ones included). */
    fun <T> ordered(kind: Kind, s: Section<T>): List<Category> {
        val cats = s.categories.filter { it.id != Section.ALL && s.itemsFor(it.id).isNotEmpty() }
        val order = Prefs.categoryOrder(kind)
        if (order.isEmpty()) return cats
        val pos = HashMap<String, Int>()
        order.forEachIndexed { i, id -> pos[id] = i }
        // Categories the profile has placed come first, in that order; new ones keep the provider's order after them.
        return cats.withIndex()
            .sortedBy { (i, c) -> pos[c.id] ?: (order.size + i) }
            .map { it.value }
    }

    /** The categories to show, in order. */
    fun <T> categories(kind: Kind, s: Section<T>): List<Category> {
        val hidden = Prefs.hiddenCategories(kind)
        return ordered(kind, s).filter { it.id !in hidden }
    }

    /** Channels in one category (or all), without hidden channels or channels from hidden categories. */
    fun channels(s: Section<LiveChannel>, categoryId: String): List<LiveChannel> {
        val hiddenIds = Prefs.hiddenChannelIds()
        val list = if (categoryId == Section.ALL) {
            val hiddenCats = Prefs.hiddenCategories(Kind.LIVE)
            if (hiddenCats.isEmpty()) s.items else s.items.filter { it.categoryId !in hiddenCats }
        } else {
            s.itemsFor(categoryId)
        }
        return if (hiddenIds.isEmpty()) list else list.filter { it.id.toString() !in hiddenIds }
    }

    private var shownAt = -1
    private var hiddenCatsNow: Set<String> = emptySet()

    fun isChannelShown(c: LiveChannel): Boolean {
        if (shownAt != Prefs.arrangeVersion) {
            hiddenCatsNow = Prefs.hiddenCategories(Kind.LIVE)
            shownAt = Prefs.arrangeVersion
        }
        return c.id.toString() !in Prefs.hiddenChannelIds() && c.categoryId !in hiddenCatsNow
    }

    /** Everything in a section except what sits in hidden categories. */
    fun <T> visible(kind: Kind, s: Section<T>, categoryOf: (T) -> String): List<T> {
        val hidden = Prefs.hiddenCategories(kind)
        return if (hidden.isEmpty()) s.items else s.items.filter { categoryOf(it) !in hidden }
    }

    private fun ratingOf(raw: String?): Float = raw?.trim()?.toFloatOrNull() ?: -1f

    /** Movies in the profile's chosen order, without watched ones if they're hidden. */
    fun sortMovies(list: List<Movie>): List<Movie> {
        val filtered = if (Prefs.hideWatched(Kind.MOVIE)) Prefs.watchedMovieIds().let { seen -> list.filter { it.id !in seen } } else list
        return when (Prefs.sortMode(Kind.MOVIE)) {
            "az" -> filtered.sortedBy { it.name.lowercase() }
            "rating" -> filtered.sortedByDescending { ratingOf(it.rating) }
            "year" -> filtered.sortedWith(compareByDescending<Movie> { it.year }.thenByDescending { it.added })
            "added" -> filtered.sortedByDescending { it.added }
            else -> filtered
        }
    }

    fun sortShows(list: List<Show>): List<Show> = when (Prefs.sortMode(Kind.SERIES)) {
        "az" -> list.sortedBy { it.name.lowercase() }
        "rating" -> list.sortedByDescending { ratingOf(it.rating) }
        "year" -> list.sortedWith(compareByDescending<Show> { it.year?.toIntOrNull() ?: 0 }.thenByDescending { it.added })
        "added" -> list.sortedByDescending { it.added }
        else -> list
    }

    val SORT_NAMES = listOf(
        "added" to "Recently added",
        "az" to "A to Z",
        "rating" to "Top rated",
        "year" to "Newest first"
    )

    fun sortName(mode: String): String = SORT_NAMES.firstOrNull { it.first == mode }?.second ?: "Recently added"
}
