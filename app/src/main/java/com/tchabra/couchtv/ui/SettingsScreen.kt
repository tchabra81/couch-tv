package com.tchabra.couchtv.ui

import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.tchabra.couchtv.BuildConfig
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Details
import com.tchabra.couchtv.data.Guide
import com.tchabra.couchtv.data.Library
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.Xtream
import com.tchabra.couchtv.util.formatDate
import com.tchabra.couchtv.util.friendlyError
import com.tchabra.couchtv.util.toast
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
        previewButton.text = when (Prefs.previewMode) {
            "muted" -> "Live TV preview: on, muted"
            "off" -> "Live TV preview: off"
            else -> "Live TV preview: on, with sound"
        }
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
}
