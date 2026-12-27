package com.tchabra.couchtv.ui

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Kind
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.util.toast

class MainActivity : AppCompatActivity() {

    lateinit var contentFrame: FrameLayout
        private set

    private lateinit var navItems: List<TextView>
    private val screens = HashMap<Int, Screen>()
    private var current = 0
    private var lastBackAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        if (Prefs.account == null) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        setContentView(R.layout.activity_main)
        contentFrame = findViewById(R.id.content)
        navItems = listOf(
            R.id.nav_live, R.id.nav_movies, R.id.nav_series, R.id.nav_favorites,
            R.id.nav_recent, R.id.nav_search, R.id.nav_settings
        ).map { findViewById<TextView>(it) }

        navItems.forEachIndexed { index, view ->
            view.setOnClickListener {
                show(index)
                screen(index).focusContent()
            }
            view.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && event.action == KeyEvent.ACTION_DOWN) {
                    if (index != current) show(index)
                    screen(current).focusContent()
                    true
                } else {
                    false
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!navHasFocus()) {
                    focusNav()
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
        })

        show(0)
        navItems[0].requestFocus()
    }

    override fun onResume() {
        super.onResume()
        if (::navItems.isInitialized) screens[current]?.onResume()
    }

    fun show(index: Int) {
        current = index
        navItems.forEachIndexed { i, v -> v.isSelected = i == index }
        val s = screen(index)
        contentFrame.removeAllViews()
        (s.root.parent as? ViewGroup)?.removeView(s.root)
        contentFrame.addView(s.root)
        s.onShown()
    }

    private fun screen(index: Int): Screen = screens.getOrPut(index) {
        when (index) {
            0 -> LiveScreen(this)
            1 -> BrowseScreen(this, Kind.MOVIE)
            2 -> BrowseScreen(this, Kind.SERIES)
            3 -> FavoritesScreen(this)
            4 -> RecentScreen(this)
            5 -> SearchScreen(this)
            else -> SettingsScreen(this)
        }
    }

    fun isCurrent(s: Screen): Boolean = screens[current] === s

    fun navHasFocus(): Boolean = navItems.any { it.hasFocus() }

    fun focusNav(): Boolean = navItems[current].requestFocus()

    /** Drops every section so lists reload (after a refresh or account change). */
    fun reloadAll() {
        screens.clear()
        show(current)
        focusNav()
    }

    fun signedOut() {
        startActivity(Intent(this, LoginActivity::class.java))
        finish()
    }
}
