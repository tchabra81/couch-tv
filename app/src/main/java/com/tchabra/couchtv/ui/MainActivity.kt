package com.tchabra.couchtv.ui

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.util.formatClock
import com.tchabra.couchtv.util.toast

class MainActivity : AppCompatActivity() {

    companion object {
        const val HOME = 0
        const val LIVE = 1
        const val SPORTS = 2
        const val MOVIES = 3
        const val SHOWS = 4
        const val MY_LIST = 5
        const val SEARCH = 6
        const val SETTINGS = 7
        /** The profile picture in the top bar: opens "Who's watching?" rather than a section. */
        const val PROFILE = 8
    }

    lateinit var contentFrame: FrameLayout
        private set

    private lateinit var topbar: View
    private lateinit var clock: TextView
    private lateinit var tabs: List<View>
    private val screens = HashMap<Int, Screen>()
    private var current = -1
    private var lastBackAt = 0L
    private var topbarShown = true
    private val handler = Handler(Looper.getMainLooper())
    private var pendingTab = -1

    private val switchToPending = Runnable {
        val target = pendingTab
        if (target >= 0 && target != current) show(target)
    }

    private val tickClock = object : Runnable {
        override fun run() {
            clock.text = formatClock(System.currentTimeMillis() / 1000)
            handler.postDelayed(this, 20_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        // Testing on a virtual TV only: a stand-in for the Couch TV service, on the computer running it.
        intent.getStringExtra("service")?.let { com.tchabra.couchtv.data.Tmdb.useTestService(it) }
        if (Prefs.account == null) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        if (Prefs.profiles().size > 1 && !Session.profileChosen) {
            startActivity(Intent(this, ProfileActivity::class.java))
            finish()
            return
        }
        Session.profileChosen = true
        setContentView(R.layout.activity_main)
        contentFrame = findViewById(R.id.content)
        topbar = findViewById(R.id.topbar)
        clock = findViewById(R.id.top_clock)
        tabs = listOf(
            R.id.tab_home, R.id.tab_live, R.id.tab_sports, R.id.tab_movies, R.id.tab_shows, R.id.tab_mylist,
            R.id.top_search, R.id.top_settings, R.id.top_profile
        ).map { findViewById<View>(it) }
        renderProfile()

        tabs.forEachIndexed { index, view ->
            view.setOnClickListener {
                handler.removeCallbacks(switchToPending)
                if (index == PROFILE) {
                    ProfileActivity.open(this)
                    return@setOnClickListener
                }
                if (index != current) show(index)
                if (!screen(index).focusContent()) view.requestFocus()
            }
            view.setOnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) return@setOnFocusChangeListener
                screens[current]?.onMenuFocused()
                showTopbar(true)
                if (index == current) handler.removeCallbacks(switchToPending)
                // The five sections switch as the remote moves across them; Search and Settings open on OK.
                if (index <= MY_LIST && index != current) {
                    pendingTab = index
                    handler.removeCallbacks(switchToPending)
                    handler.postDelayed(switchToPending, 280)
                }
            }
            view.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && event.action == KeyEvent.ACTION_DOWN) {
                    handler.removeCallbacks(switchToPending)
                    if (index != current && index <= MY_LIST) show(index)
                    screens[current]?.focusContent() ?: false
                } else {
                    false
                }
            }
        }

        // Coming up out of a section always lands on that section's tab, not whichever tab is nearest.
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            if (old == null || new == null || current < 0) return@addOnGlobalFocusChangeListener
            val to = tabs.indexOf(new)
            if (to >= 0 && to != current && tabs.indexOf(old) < 0 && isInContent(old)) {
                handler.removeCallbacks(switchToPending)
                tabs[current].requestFocus()
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = onBackKey()
        })

        show(HOME)
        tabs[HOME].post { if (!screen(HOME).focusContent()) tabs[HOME].requestFocus() }
    }

    private fun onBackKey() {
        val s = screens[current]
        if (!tabsHaveFocus()) {
            if (s?.onBack() == true) return
            focusTabs()
            return
        }
        if (current != HOME) {
            show(HOME)
            tabs[HOME].requestFocus()
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastBackAt < 2000) {
            finish()
        } else {
            lastBackAt = now
            toast("Press Back again to exit")
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::tabs.isInitialized) return
        handler.removeCallbacks(tickClock)
        handler.post(tickClock)
        renderProfile()
        screens[current]?.onResume()
        com.tchabra.couchtv.data.Sync.onApplied = { renderProfile() }
        com.tchabra.couchtv.data.Sync.resume()
    }

    override fun onPause() {
        super.onPause()
        com.tchabra.couchtv.data.Sync.pause()
        handler.removeCallbacks(tickClock)
        screens[current]?.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    fun show(index: Int) {
        if (index == current) return
        val contentHadFocus = contentFrame.hasFocus()
        screens[current]?.onHidden()
        current = index
        tabs.forEachIndexed { i, v -> v.isSelected = i == index }
        showTopbar(true)
        // Removing the old screen would drop focus on the first tab, which then switches sections by itself.
        if (contentHadFocus) tabs[index].requestFocus()
        val s = screen(index)
        contentFrame.removeAllViews()
        (s.root.parent as? ViewGroup)?.removeView(s.root)
        contentFrame.addView(s.root)
        handler.removeCallbacks(switchToPending)
        s.onShown()
    }

    private fun screen(index: Int): Screen = screens.getOrPut(index) {
        when (index) {
            HOME -> HomeScreen(this)
            LIVE -> LiveScreen(this)
            SPORTS -> SportsScreen(this)
            MOVIES -> BrowseScreen(this, Kind.MOVIE)
            SHOWS -> BrowseScreen(this, Kind.SERIES)
            MY_LIST -> MyListScreen(this)
            SEARCH -> SearchScreen(this)
            else -> SettingsScreen(this)
        }
    }

    fun isCurrent(s: Screen): Boolean = screens[current] === s

    private fun renderProfile() {
        val v = findViewById<TextView>(R.id.top_profile) ?: return
        val p = Prefs.currentProfile()
        Avatars.bind(v, p)
        v.contentDescription = "Profile: ${p.name}"
    }

    /** Opens Search with this text already typed. */
    fun openSearch(query: String) {
        show(SEARCH)
        (screens[SEARCH] as? SearchScreen)?.searchFor(query)
    }

    private fun isInContent(v: View): Boolean {
        var p: View? = v
        while (p != null) {
            if (p === contentFrame) return true
            p = p.parent as? View
        }
        return false
    }

    fun tabsHaveFocus(): Boolean = tabs.any { it.hasFocus() }

    fun focusTabs(): Boolean {
        screens[current]?.onMenuFocused()
        showTopbar(true)
        return tabs[current.coerceAtLeast(0)].requestFocus()
    }

    /** Opens a section and puts the remote in it. */
    fun open(index: Int) {
        show(index)
        if (!screen(index).focusContent()) tabs[index].requestFocus()
    }

    /** Fades the tab bar out while Home is scrolled down, so it doesn't sit on top of rows. */
    fun showTopbar(visible: Boolean) {
        if (!::topbar.isInitialized || topbarShown == visible) return
        topbarShown = visible
        topbar.animate().cancel()
        if (visible) {
            topbar.visibility = View.VISIBLE
            topbar.animate().alpha(1f).setDuration(160).start()
        } else {
            topbar.animate().alpha(0f).setDuration(160).withEndAction {
                if (!topbarShown) topbar.visibility = View.INVISIBLE
            }.start()
        }
    }

    /** Drops every section so lists reload (after a refresh or account change). */
    fun reloadAll() {
        val keep = current
        screens.values.forEach { it.onHidden() }
        screens.clear()
        current = -1
        show(keep)
        focusTabs()
    }

    fun signedOut() {
        startActivity(Intent(this, LoginActivity::class.java))
        finish()
    }
}
