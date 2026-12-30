package com.tchabra.couchtv.data

import android.content.Context
import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import com.tchabra.couchtv.util.decodeMaybeBase64
import com.tchabra.couchtv.util.nullIfBlank
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

class AuthException(message: String) : IOException(message)

/** Client for the Xtream Codes "player_api.php" interface most IPTV providers use. */
object Xtream {
    private const val CACHE_MS = 12L * 60 * 60 * 1000
    private const val KEEP_MS = 14L * 24 * 60 * 60 * 1000

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    /** For small answers: a provider that takes the call but never replies shouldn't hold a screen for minutes. */
    private val quick: OkHttpClient by lazy { http.newBuilder().callTimeout(30, TimeUnit.SECONDS).build() }

    /** Accepts "host:port", "http://host:port/", or a full get.php / player_api.php link. */
    fun normalizeServer(input: String): String {
        var s = input.trim().replace(" ", "")
        if (!s.startsWith("http://", ignoreCase = true) && !s.startsWith("https://", ignoreCase = true)) {
            s = "http://$s"
        }
        s = s.replace(Regex("/(player_api|get|xmltv)\\.php.*$", RegexOption.IGNORE_CASE), "")
        return s.trimEnd('/')
    }

    // ---- requests ----

    private fun apiUrl(acc: Account, action: String?, vararg params: Pair<String, String>): String {
        val builder = "${acc.server}/player_api.php".toHttpUrl().newBuilder()
            .addQueryParameter("username", acc.username)
            .addQueryParameter("password", acc.password)
        if (action != null) builder.addQueryParameter("action", action)
        for ((k, v) in params) builder.addQueryParameter(k, v)
        return builder.build().toString()
    }

    private fun request(url: String): Request =
        Request.Builder().url(url).header("User-Agent", Prefs.userAgent).build()

    private fun fetchText(url: String): String {
        quick.newCall(request(url)).execute().use { response ->
            if (response.code == 401 || response.code == 403) {
                throw AuthException("The server refused the login (error ${response.code}).")
            }
            if (!response.isSuccessful) throw IOException("The server returned an error (${response.code}).")
            return response.body?.string().orEmpty()
        }
    }

    private fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else optString(key).trim().nullIfBlank()

    // ---- account ----

    suspend fun login(acc: Account): AccountInfo = withContext(Dispatchers.IO) {
        val text = fetchText(apiUrl(acc, null))
        val root = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw IOException("That address answered, but not like an IPTV server. Check the server address.")
        }
        val user = root.optJSONObject("user_info")
            ?: throw IOException("That address answered, but not like an IPTV server. Check the server address.")
        if (user.optInt("auth", 0) != 1) throw AuthException("Wrong username or password.")
        val formats = user.optJSONArray("allowed_output_formats")?.let { arr ->
            (0 until arr.length()).map { arr.optString(it) }
        }.orEmpty()
        AccountInfo(
            status = user.str("status") ?: "Active",
            expiresAt = user.str("exp_date")?.toLongOrNull(),
            maxConnections = user.str("max_connections"),
            activeConnections = user.str("active_cons"),
            formats = formats
        )
    }

    // ---- big lists (downloaded to disk, then stream-parsed to keep memory low) ----

    private fun cacheFile(ctx: Context, acc: Account, name: String): File {
        val dir = File(ctx.cacheDir, "xtream").apply { mkdirs() }
        val tag = Integer.toHexString((acc.server + "|" + acc.username).hashCode())
        return File(dir, "${tag}_$name.json")
    }

    private fun download(ctx: Context, acc: Account, name: String, action: String, force: Boolean): File {
        val file = cacheFile(ctx, acc, name)
        val saved = file.length() > 2
        // The saved list opens at once, even when it's from yesterday; [refreshOld] brings in the new one meanwhile.
        if (!force && saved && System.currentTimeMillis() - file.lastModified() < KEEP_MS) return file
        try {
            fetchList(acc, file, action, saved)
        } catch (e: AuthException) {
            throw e
        } catch (e: IOException) {
            // The provider is down or busy: what's saved beats nothing.
            if (!saved) throw e
            file.setLastModified(System.currentTimeMillis() - CACHE_MS)
        }
        return file
    }

    /** Downloads the lists that are over 12 hours old. Returns the ones that are new: "live", "vod", "series". */
    fun refreshOld(ctx: Context, acc: Account): Set<String> {
        sweep(ctx)
        val out = HashSet<String>()
        for ((group, lists) in listOf(
            "live" to listOf("live_categories" to "get_live_categories", "live_streams" to "get_live_streams"),
            "vod" to listOf("vod_categories" to "get_vod_categories", "vod_streams" to "get_vod_streams"),
            "series" to listOf("series_categories" to "get_series_categories", "series" to "get_series")
        )) try {
            for ((name, action) in lists) {
                val file = cacheFile(ctx, acc, name)
                if (file.length() <= 2 || System.currentTimeMillis() - file.lastModified() < CACHE_MS) continue
                fetchList(acc, file, action, true)
                out += group
            }
        } catch (e: Exception) {
            // Tried again later.
        }
        return out
    }

    /** Downloads cut short by the app closing. */
    private fun sweep(ctx: Context) {
        File(ctx.cacheDir, "xtream").listFiles()?.forEach { if (it.name.endsWith(".part") && System.currentTimeMillis() - it.lastModified() > 3600_000L) it.delete() }
    }

    /** Settings' "Refresh": the next load downloads again, and falls back to what's saved if it can't. */
    fun expire(ctx: Context) {
        sweep(ctx)
        File(ctx.cacheDir, "xtream").listFiles()?.forEach { if (it.name.startsWith("home_")) it.delete() else if (!it.name.endsWith(".part")) it.setLastModified(1000L) }
    }

    private fun fetchList(acc: Account, file: File, action: String, keepOld: Boolean) {
        val part = File.createTempFile("list", ".part", file.parentFile)
        try {
            fetchInto(acc, part, action)
            // An empty answer, an error page or half a list never replaces a good one: it's read through first.
            if (keepOld) {
                var n = 0
                forEachObject(part, setOf("stream_id", "series_id", "category_id")) { if (it.isNotEmpty()) n++ }
                if (n == 0) throw IOException("The server sent an empty reply.")
            }
            if (!part.renameTo(file)) throw IOException("Couldn't save the list on this device.")
        } finally {
            part.delete()
        }
    }

    private fun fetchInto(acc: Account, part: File, action: String) {
        http.newCall(request(apiUrl(acc, action))).execute().use { response ->
            if (response.code == 401 || response.code == 403) {
                throw AuthException("The server refused the login (error ${response.code}).")
            }
            if (!response.isSuccessful) throw IOException("The server returned an error (${response.code}).")
            val body = response.body ?: throw IOException("The server sent an empty reply.")
            part.outputStream().use { out -> body.byteStream().use { it.copyTo(out) } }
        }
    }

    fun clearCache(ctx: Context) {
        File(ctx.cacheDir, "xtream").deleteRecursively()
    }

    private fun forEachObject(file: File, wanted: Set<String>, block: (Map<String, String>) -> Unit) {
        if (file.length() == 0L) return
        try {
            readObjects(file, wanted, block)
        } catch (e: IOException) {
            // Cut off or garbled: gone, so the next try downloads it again.
            file.delete()
            throw e
        }
    }

    private fun readObjects(file: File, wanted: Set<String>, block: (Map<String, String>) -> Unit) {
        JsonReader(InputStreamReader(file.inputStream().buffered(), Charsets.UTF_8)).use { reader ->
            reader.isLenient = true
            when (reader.peek()) {
                JsonToken.BEGIN_ARRAY -> {
                    reader.beginArray()
                    while (reader.hasNext()) {
                        if (reader.peek() == JsonToken.BEGIN_OBJECT) block(readObject(reader, wanted))
                        else reader.skipValue()
                    }
                    reader.endArray()
                }
                JsonToken.BEGIN_OBJECT -> {
                    // A few panels return {"0": {...}, "1": {...}} instead of an array.
                    reader.beginObject()
                    while (reader.hasNext()) {
                        reader.nextName()
                        if (reader.peek() == JsonToken.BEGIN_OBJECT) block(readObject(reader, wanted))
                        else reader.skipValue()
                    }
                    reader.endObject()
                }
                else -> reader.skipValue()
            }
        }
    }

    private fun readObject(reader: JsonReader, wanted: Set<String>): Map<String, String> {
        val map = HashMap<String, String>(wanted.size * 2)
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            if (name in wanted) {
                val value = readScalar(reader)
                if (value != null) map[name] = value
            } else {
                reader.skipValue()
            }
        }
        reader.endObject()
        return map
    }

    private fun readScalar(reader: JsonReader): String? = when (reader.peek()) {
        JsonToken.STRING, JsonToken.NUMBER -> reader.nextString()
        JsonToken.BOOLEAN -> reader.nextBoolean().toString()
        JsonToken.NULL -> {
            reader.nextNull()
            null
        }
        JsonToken.BEGIN_ARRAY -> {
            // e.g. "category_ids": [5, 9] — keep the first one
            var first: String? = null
            reader.beginArray()
            while (reader.hasNext()) {
                val v = readScalar(reader)
                if (first == null) first = v
            }
            reader.endArray()
            first
        }
        else -> {
            reader.skipValue()
            null
        }
    }

    private fun parseCategories(file: File): List<Category> {
        val out = ArrayList<Category>()
        forEachObject(file, setOf("category_id", "category_name")) { m ->
            val id = m["category_id"] ?: return@forEachObject
            val name = m["category_name"]?.trim().orEmpty()
            out.add(Category(id, name.ifEmpty { "Untitled" }))
        }
        return out
    }

    private fun <T> buildSection(categories: List<Category>, items: List<T>, categoryOf: (T) -> String): Section<T> {
        val grouped = items.groupBy(categoryOf)
        val used = categories.filter { grouped.containsKey(it.id) }
        return Section(listOf(Category(Section.ALL, "All")) + used, items, grouped)
    }

    fun loadLive(ctx: Context, acc: Account, force: Boolean): Section<LiveChannel> {
        val catFile = download(ctx, acc, "live_categories", "get_live_categories", force)
        val categories = parseCategories(catFile)
        if (categories.isEmpty()) catFile.delete()
        val items = ArrayList<LiveChannel>()
        val streams = download(ctx, acc, "live_streams", "get_live_streams", force)
        forEachObject(streams, setOf("num", "name", "stream_id", "stream_icon", "epg_channel_id", "category_id")) { m ->
            val id = m["stream_id"]?.toIntOrNull() ?: return@forEachObject
            items.add(
                LiveChannel(
                    id = id,
                    num = m["num"]?.toIntOrNull() ?: 0,
                    name = m["name"]?.trim().orEmpty().ifEmpty { "Channel $id" },
                    icon = m["stream_icon"].nullIfBlank()?.takeIf { it.startsWith("http") },
                    categoryId = m["category_id"].orEmpty(),
                    epgId = m["epg_channel_id"].nullIfBlank()
                )
            )
        }
        // An empty answer (provider busy, or an error page) is tried again next time instead of kept for 12 hours.
        if (items.isEmpty()) streams.delete()
        return buildSection(categories, items) { it.categoryId }
    }

    fun loadMovies(ctx: Context, acc: Account, force: Boolean): Section<Movie> {
        val catFile = download(ctx, acc, "vod_categories", "get_vod_categories", force)
        val categories = parseCategories(catFile)
        if (categories.isEmpty()) catFile.delete()
        val items = ArrayList<Movie>()
        val streams = download(ctx, acc, "vod_streams", "get_vod_streams", force)
        val wanted = setOf("name", "stream_id", "stream_icon", "category_id", "container_extension", "rating", "added", "year", "releaseDate", "release_date", "tmdb", "tmdb_id")
        forEachObject(streams, wanted) { m ->
            val id = m["stream_id"]?.toIntOrNull() ?: return@forEachObject
            items.add(
                Movie(
                    id = id,
                    name = m["name"]?.trim().orEmpty().ifEmpty { "Movie $id" },
                    icon = m["stream_icon"].nullIfBlank()?.takeIf { it.startsWith("http") },
                    categoryId = m["category_id"].orEmpty(),
                    ext = m["container_extension"].nullIfBlank() ?: "mp4",
                    rating = m["rating"].nullIfBlank()?.takeUnless { it == "0" || it == "0.0" },
                    added = m["added"]?.toLongOrNull() ?: 0L,
                    year = yearOf(m["year"], m["releaseDate"] ?: m["release_date"], m["name"]),
                    tmdb = tmdbId(m["tmdb"] ?: m["tmdb_id"])
                )
            )
        }
        // An empty answer (provider busy, or an error page) is tried again next time instead of kept for 12 hours.
        if (items.isEmpty()) streams.delete()
        return buildSection(categories, items) { it.categoryId }
    }

    private fun tmdbId(v: String?): String? = v?.trim()?.takeIf { it.length in 1..9 && it.all { c -> c.isDigit() } && it != "0" }

    private val YEAR_IN_NAME = Regex("[(\\[ -](19[3-9]\\d|20[0-4]\\d)[)\\]]?\\s*$")

    /** A movie's year from the provider's fields, or from a name like "Heat (1995)". */
    private fun yearOf(year: String?, date: String?, name: String?): Int {
        year?.trim()?.take(4)?.toIntOrNull()?.takeIf { it in 1900..2100 }?.let { return it }
        date?.trim()?.take(4)?.toIntOrNull()?.takeIf { it in 1900..2100 }?.let { return it }
        val n = name?.trim() ?: return 0
        return YEAR_IN_NAME.find(n)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
    }

    fun loadSeries(ctx: Context, acc: Account, force: Boolean): Section<Show> {
        val catFile = download(ctx, acc, "series_categories", "get_series_categories", force)
        val categories = parseCategories(catFile)
        if (categories.isEmpty()) catFile.delete()
        val items = ArrayList<Show>()
        val streams = download(ctx, acc, "series", "get_series", force)
        val wanted = setOf("name", "series_id", "cover", "category_id", "rating", "last_modified", "plot", "genre", "releaseDate", "backdrop_path", "tmdb", "tmdb_id")
        forEachObject(streams, wanted) { m ->
            val id = m["series_id"]?.toIntOrNull() ?: return@forEachObject
            items.add(
                Show(
                    id = id,
                    name = m["name"]?.trim().orEmpty().ifEmpty { "Show $id" },
                    cover = m["cover"].nullIfBlank()?.takeIf { it.startsWith("http") },
                    categoryId = m["category_id"].orEmpty(),
                    rating = m["rating"].nullIfBlank()?.takeUnless { it == "0" || it == "0.0" },
                    added = m["last_modified"]?.toLongOrNull() ?: 0L,
                    plot = m["plot"].nullIfBlank(),
                    genre = m["genre"].nullIfBlank(),
                    year = m["releaseDate"]?.take(4)?.takeIf { it.length == 4 },
                    backdrop = m["backdrop_path"].nullIfBlank()?.takeIf { it.startsWith("http") },
                    tmdb = tmdbId(m["tmdb"] ?: m["tmdb_id"])
                )
            )
        }
        // An empty answer (provider busy, or an error page) is tried again next time instead of kept for 12 hours.
        if (items.isEmpty()) streams.delete()
        return buildSection(categories, items) { it.categoryId }
    }

    // ---- guide ----

    suspend fun shortEpg(acc: Account, streamId: Int, limit: Int = 5): List<EpgEntry> = withContext(Dispatchers.IO) {
        val text = fetchText(apiUrl(acc, "get_short_epg", "stream_id" to streamId.toString(), "limit" to limit.toString()))
        val root = try {
            JSONObject(text)
        } catch (e: Exception) {
            return@withContext emptyList<EpgEntry>()
        }
        val arr = root.optJSONArray("epg_listings") ?: return@withContext emptyList<EpgEntry>()
        val now = System.currentTimeMillis() / 1000
        val out = ArrayList<EpgEntry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val start = o.str("start_timestamp")?.toLongOrNull() ?: parseTime(o.str("start")) ?: continue
            val end = o.str("stop_timestamp")?.toLongOrNull()
                ?: parseTime(o.str("end")) ?: parseTime(o.str("stop")) ?: continue
            if (end <= now) continue
            out.add(
                EpgEntry(
                    title = decodeMaybeBase64(o.str("title")).ifBlank { "Untitled program" },
                    description = decodeMaybeBase64(o.str("description")),
                    start = start,
                    end = end
                )
            )
        }
        out.sortedBy { it.start }
    }

    private fun parseTime(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        return try {
            val f = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            f.timeZone = TimeZone.getDefault()
            f.parse(value)?.time?.div(1000)
        } catch (e: Exception) {
            null
        }
    }

    // ---- details ----

    class MovieDetails(
        val name: String,
        val ext: String,
        val image: String?,
        val backdrop: String?,
        val plot: String?,
        val genre: String?,
        val year: String?,
        val rating: String?,
        val duration: String?,
        val cast: String?,
        val director: String?,
        val tmdb: String? = null,
        val trailer: String? = null
    )

    suspend fun movieDetails(acc: Account, id: String): MovieDetails = withContext(Dispatchers.IO) {
        val root = JSONObject(fetchText(apiUrl(acc, "get_vod_info", "vod_id" to id)))
        val info = root.optJSONObject("info") ?: JSONObject()
        val data = root.optJSONObject("movie_data") ?: JSONObject()
        val backdrop = info.optJSONArray("backdrop_path")?.optString(0).nullIfBlank()
            ?: info.str("backdrop_path")
        MovieDetails(
            name = data.str("name") ?: info.str("name") ?: "",
            ext = data.str("container_extension") ?: "mp4",
            image = (info.str("movie_image") ?: info.str("cover_big"))?.takeIf { it.startsWith("http") },
            backdrop = backdrop?.takeIf { it.startsWith("http") },
            plot = info.str("plot") ?: info.str("description"),
            genre = info.str("genre"),
            year = (info.str("releasedate") ?: info.str("release_date"))?.take(4),
            rating = info.str("rating")?.takeUnless { it == "0" || it == "0.0" },
            duration = info.str("duration"),
            cast = info.str("cast") ?: info.str("actors"),
            director = info.str("director"),
            tmdb = tmdbId(info.str("tmdb_id") ?: info.str("tmdb")),
            trailer = info.str("youtube_trailer") ?: info.str("trailer")
        )
    }

    class SeriesDetails(
        val name: String,
        val cover: String?,
        val backdrop: String?,
        val plot: String?,
        val genre: String?,
        val rating: String?,
        val year: String?,
        val seasons: List<Int>,
        val episodes: Map<Int, List<Episode>>,
        val tmdb: String? = null,
        val trailer: String? = null
    )

    suspend fun seriesDetails(acc: Account, id: String): SeriesDetails = withContext(Dispatchers.IO) {
        val root = JSONObject(fetchText(apiUrl(acc, "get_series_info", "series_id" to id)))
        val info = root.optJSONObject("info") ?: JSONObject()
        val bySeason = HashMap<Int, MutableList<Episode>>()

        fun add(o: JSONObject, seasonHint: Int) {
            val epId = o.str("id") ?: return
            val season = o.str("season")?.toIntOrNull() ?: seasonHint
            val epInfo = o.optJSONObject("info") ?: JSONObject()
            val number = o.str("episode_num")?.toIntOrNull() ?: 0
            bySeason.getOrPut(season) { mutableListOf() }.add(
                Episode(
                    id = epId,
                    season = season,
                    number = number,
                    title = o.str("title") ?: "Episode $number",
                    ext = o.str("container_extension") ?: "mp4",
                    plot = epInfo.str("plot"),
                    image = epInfo.str("movie_image")?.takeIf { it.startsWith("http") },
                    durationSecs = epInfo.str("duration_secs")?.toIntOrNull() ?: 0
                )
            )
        }

        val asObject = root.optJSONObject("episodes")
        if (asObject != null) {
            for (key in asObject.keys()) {
                val arr = asObject.optJSONArray(key) ?: continue
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { add(it, key.toIntOrNull() ?: 0) }
            }
        } else {
            val asArray = root.optJSONArray("episodes")
            if (asArray != null) {
                for (i in 0 until asArray.length()) {
                    val inner = asArray.optJSONArray(i)
                    if (inner != null) {
                        for (j in 0 until inner.length()) inner.optJSONObject(j)?.let { add(it, i + 1) }
                    } else {
                        asArray.optJSONObject(i)?.let { add(it, 0) }
                    }
                }
            }
        }
        bySeason.values.forEach { list -> list.sortBy { it.number } }
        val backdrop = info.optJSONArray("backdrop_path")?.optString(0).nullIfBlank()
        SeriesDetails(
            name = info.str("name") ?: "",
            cover = info.str("cover")?.takeIf { it.startsWith("http") },
            backdrop = backdrop?.takeIf { it.startsWith("http") },
            plot = info.str("plot"),
            genre = info.str("genre"),
            rating = info.str("rating")?.takeUnless { it == "0" || it == "0.0" },
            year = (info.str("releaseDate") ?: info.str("release_date") ?: info.str("year"))?.take(4),
            // Specials (season 0) come last, so Play starts with season 1.
            seasons = bySeason.keys.sortedWith(compareBy({ it == 0 }, { it })),
            episodes = bySeason,
            tmdb = tmdbId(info.str("tmdb") ?: info.str("tmdb_id")),
            trailer = info.str("youtube_trailer") ?: info.str("trailer")
        )
    }

    // ---- stream addresses ----

    private fun seg(s: String) = Uri.encode(s)

    fun liveUrl(acc: Account, id: Int, ext: String) =
        "${acc.server}/live/${seg(acc.username)}/${seg(acc.password)}/$id.$ext"

    fun movieUrl(acc: Account, id: String, ext: String) =
        "${acc.server}/movie/${seg(acc.username)}/${seg(acc.password)}/$id.$ext"

    fun episodeUrl(acc: Account, id: String, ext: String) =
        "${acc.server}/series/${seg(acc.username)}/${seg(acc.password)}/$id.$ext"
}
