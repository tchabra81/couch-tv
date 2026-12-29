package com.tchabra.couchtv.ui

import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.tchabra.couchtv.BuildConfig
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Details
import com.tchabra.couchtv.data.Guide
import com.tchabra.couchtv.data.Library
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.Sports
import com.tchabra.couchtv.data.Sync
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Xtream
import com.tchabra.couchtv.util.formatDate
import com.tchabra.couchtv.util.friendlyError
import com.tchabra.couchtv.util.toast
import com.tchabra.couchtv.util.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class SettingsScreen(host: MainActivity) : Screen(host) {
    override val root: View = host.layoutInflater.inflate(R.layout.screen_settings, host.contentFrame, false)

    private val account: TextView = root.findViewById(R.id.set_account)
    private val format: TextView = root.findViewById(R.id.set_format)
    private val userAgent: TextView = root.findViewById(R.id.set_ua)
    private val previewButton: TextView = root.findViewById(R.id.set_preview)
    private val refreshButton: TextView = root.findViewById(R.id.set_refresh)
    private val historyButton: TextView = root.findViewById(R.id.set_history)
    private val signOutButton: TextView = root.findViewById(R.id.set_signout)
    private val hiddenButton: TextView = root.findViewById(R.id.set_hidden)
    private val cityButton: TextView = root.findViewById(R.id.set_city)
    private val teamsButton: TextView = root.findViewById(R.id.set_teams)
    private val syncButton: TextView = root.findViewById(R.id.set_sync)

    init {
        root.findViewById<TextView>(R.id.set_version).text = "Couch TV ${BuildConfig.VERSION_NAME}"

        format.setOnClickListener {
            Prefs.streamFormat = if (Prefs.streamFormat == "m3u8") "ts" else "m3u8"
            renderButtons()
        }
        userAgent.setOnClickListener {
            val agents = Prefs.USER_AGENTS
            val index = agents.indexOfFirst { it.second == Prefs.userAgent }
            Prefs.userAgent = agents[(index + 1) % agents.size].second
            renderButtons()
        }
        previewButton.setOnClickListener {
            Prefs.previewMode = when (Prefs.previewMode) {
                "sound" -> "muted"
                "muted" -> "off"
                else -> "sound"
            }
            renderButtons()
        }
        root.findViewById<View>(R.id.set_profiles).setOnClickListener { ProfileActivity.open(host) }
        root.findViewById<View>(R.id.set_edit_live).setOnClickListener { ArrangeActivity.categories(host, Kind.LIVE) }
        root.findViewById<View>(R.id.set_edit_movies).setOnClickListener { ArrangeActivity.categories(host, Kind.MOVIE) }
        root.findViewById<View>(R.id.set_edit_shows).setOnClickListener { ArrangeActivity.categories(host, Kind.SERIES) }
        hiddenButton.setOnClickListener { manageHidden() }
        cityButton.setOnClickListener { askCity() }
        root.findViewById<View>(R.id.set_leagues).setOnClickListener { chooseLeagues() }
        teamsButton.setOnClickListener { host.startActivity(android.content.Intent(host, TeamsActivity::class.java)) }
        root.findViewById<View>(R.id.set_edit_home).setOnClickListener { host.startActivity(android.content.Intent(host, EditHomeActivity::class.java)) }
        root.findViewById<View>(R.id.set_tidy).setOnClickListener { host.startActivity(android.content.Intent(host, TidyActivity::class.java)) }
        root.findViewById<View>(R.id.set_untidy).setOnClickListener {
            AlertDialog.Builder(host)
                .setTitle("Put back everything Tidy hid?")
                .setMessage("Categories and channels you hid yourself stay hidden.")
                .setPositiveButton("Put them back") { _, _ ->
                    host.toast("Put back ${com.tchabra.couchtv.data.Tidy.undo()}")
                    renderButtons()
                    host.reloadAll()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        root.findViewById<TextView>(R.id.set_tmdb).setOnClickListener {
            host.lifecycleScope.launch {
                val ok = com.tchabra.couchtv.data.Tmdb.check(true)
                renderButtons()
                AlertDialog.Builder(host)
                    .setTitle(if (ok) "Better posters and details are on" else "Not set up yet")
                    .setMessage(
                        if (ok) "Pictures, descriptions, cast, ratings, trailers and the Popular and Top rated rows come from TMDB.\n\nThis product uses the TMDB API but is not endorsed or certified by TMDB."
                        else "Add a free TMDB key to your Cloudflare sync service as a secret named TMDB_KEY, then check again."
                    )
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
        syncButton.setOnClickListener { manageSync() }
        refreshButton.setOnClickListener {
            Xtream.clearCache(host)
            Library.clear()
            Details.clear()
            Guide.clear()
            host.toast("Lists will download again")
            host.reloadAll()
        }
        historyButton.setOnClickListener {
            Prefs.clearHistory()
            host.toast("Watch history cleared")
        }
        signOutButton.setOnClickListener {
            AlertDialog.Builder(host)
                .setTitle("Sign out?")
                .setMessage("You'll need to enter your server, username and password again.")
                .setPositiveButton("Sign out") { _, _ ->
                    Prefs.signOut()
                    Library.clear()
                    Xtream.clearCache(host)
                    host.signedOut()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    override fun onShown() {
        renderButtons()
        loadAccount()
    }

    override fun focusContent(): Boolean = format.requestFocus()

    private fun renderButtons() {
        format.text = if (Prefs.streamFormat == "m3u8") {
            "Live stream format: HLS (.m3u8)"
        } else {
            "Live stream format: MPEG-TS (.ts)"
        }
        val name = Prefs.USER_AGENTS.firstOrNull { it.second == Prefs.userAgent }?.first ?: "Custom"
        userAgent.text = "Player identity: $name"
        val hiddenCount = Prefs.hiddenChannels().size
        hiddenButton.text = if (hiddenCount == 0) "Hidden channels: none" else "Hidden channels: $hiddenCount"
        cityButton.text = "Local channels for games: ${Prefs.localCity.ifBlank { "any city" }}"
        val teams = Prefs.myTeams().size
        teamsButton.text = if (teams == 0) "Follow teams" else "My teams: $teams"
        root.findViewById<View>(R.id.set_untidy).isVisible = com.tchabra.couchtv.data.Tidy.hasUndo()
        root.findViewById<TextView>(R.id.set_tmdb).text = if (com.tchabra.couchtv.data.Tmdb.enabled) "Posters and details (TMDB): on" else "Posters and details (TMDB): not set up"
        syncButton.text = Sync.code?.let { "Sync: on · code ${Sync.format(it)}" } ?: "Sync with iPhone and computer: off"
        previewButton.text = when (Prefs.previewMode) {
            "muted" -> "Live TV preview: on, muted"
            "off" -> "Live TV preview: off"
            else -> "Live TV preview: on, with sound"
        }
    }

    private fun manageSync() {
        val code = Sync.code
        if (code == null) {
            AlertDialog.Builder(host)
                .setTitle("Sync with iPhone and computer")
                .setMessage("Keeps profiles, favorites, My List and Continue watching the same on every device. Your provider login stays on each device.")
                .setPositiveButton("Turn on (new code)") { _, _ ->
                    Sync.setCode(Sync.newCode())
                    renderButtons()
                    manageSync()
                }
                .setNeutralButton("I have a code") { _, _ -> askSyncCode() }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }
        val last = Sync.lastSyncedAt
        val status = Sync.lastError?.let { "Last try failed: $it" }
            ?: if (last == 0L) "Syncing…" else "Last synced ${android.text.format.DateUtils.getRelativeTimeSpanString(last)}"
        AlertDialog.Builder(host)
            .setTitle("Sync code: ${Sync.format(code)}")
            .setMessage("Enter this code on your iPhone and computer, in Settings → Sync → I have a code.\n\n$status")
            .setPositiveButton("Sync now") { _, _ ->
                host.lifecycleScope.launch {
                    val ok = Sync.syncNow()
                    host.toast(if (ok) "Synced" else "Couldn't sync: ${Sync.lastError}")
                    renderButtons()
                }
            }
            .setNeutralButton("Turn off on this TV") { _, _ ->
                Sync.setCode(null)
                renderButtons()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun askSyncCode() {
        val input = android.widget.EditText(host).apply {
            hint = "XXXX-XXXX-XX"
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            setPadding(host.dp(20), host.dp(12), host.dp(20), host.dp(12))
        }
        AlertDialog.Builder(host)
            .setTitle("Enter the sync code from your other device")
            .setView(input)
            .setPositiveButton("Connect") { _, _ ->
                val c = Sync.clean(input.text.toString())
                if (!Sync.isValid(c)) {
                    host.toast("That code doesn't look right. It's 10 letters and numbers.")
                } else {
                    Sync.setCode(c)
                    host.toast("Connected. Syncing now…")
                    renderButtons()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun loadAccount() {
        val acc = Prefs.account ?: return
        val base = "Server: ${acc.server}\nUsername: ${acc.username}"
        account.text = "$base\nChecking account…"
        host.lifecycleScope.launch {
            account.text = try {
                val info = Xtream.login(acc)
                Prefs.rememberLimits(info)
                val expires = info.expiresAt?.let { "expires ${formatDate(it)}" } ?: "no expiry date"
                val connections = info.maxConnections?.let { max ->
                    "Connections in use: ${info.activeConnections ?: "?"} of $max"
                } ?: ""
                "$base\nStatus: ${info.status} · $expires\n$connections".trimEnd()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "$base\nCouldn't check the account: ${friendlyError(e)}"
            }
        }
    }

    override fun onResume() {
        renderButtons()
    }

    private fun manageHidden() {
        val hidden = Prefs.hiddenChannels()
        if (hidden.isEmpty()) {
            host.toast("No hidden channels. Press ☰ on a channel to hide it.")
            return
        }
        val keep = BooleanArray(hidden.size) { true }
        AlertDialog.Builder(host)
            .setTitle("Hidden channels")
            .setMultiChoiceItems(hidden.map { it.title }.toTypedArray(), keep) { _, which, checked -> keep[which] = checked }
            .setPositiveButton("Save") { _, _ ->
                val show = hidden.filterIndexed { i, _ -> !keep[i] }.map { it.key }
                if (show.isNotEmpty()) Prefs.unhideChannels(show)
                renderButtons()
            }
            .setNeutralButton("Show all") { _, _ ->
                Prefs.unhideChannels(hidden.map { it.key })
                renderButtons()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askCity() {
        val input = android.widget.EditText(host).apply {
            setText(Prefs.localCity)
            setSelection(text.length)
            isSingleLine = true
        }
        val box = android.widget.FrameLayout(host).apply {
            setPadding(host.dp(24), host.dp(8), host.dp(24), 0)
            addView(input)
        }
        AlertDialog.Builder(host)
            .setTitle("Your city")
            .setMessage("Used to pick your local CBS, NBC, ABC and FOX channels for games.")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                Prefs.localCity = input.text.toString()
                renderButtons()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun chooseLeagues() {
        val leagues = Sports.LEAGUES
        val chosen = Prefs.leagues()
        val checked = BooleanArray(leagues.size) { leagues[it].id in chosen }
        AlertDialog.Builder(host)
            .setTitle("Leagues on Home")
            .setMultiChoiceItems(leagues.map { it.name }.toTypedArray(), checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton("Save") { _, _ ->
                Prefs.setLeagues(leagues.filterIndexed { i, _ -> checked[i] }.map { it.id }.toSet())
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun manageTeams() {
        val teams = Prefs.myTeams()
        if (teams.isEmpty()) {
            host.toast("Follow a team from Sports: press ☰ on one of their games.")
            return
        }
        val keep = BooleanArray(teams.size) { true }
        AlertDialog.Builder(host)
            .setTitle("My teams")
            .setMultiChoiceItems(teams.map { it.second }.toTypedArray(), keep) { _, which, checked -> keep[which] = checked }
            .setPositiveButton("Save") { _, _ ->
                teams.filterIndexed { i, _ -> !keep[i] }.forEach { Prefs.toggleTeam(it.first, it.second) }
                renderButtons()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
