package com.tchabra.couchtv.ui

import android.view.View

/** One section of the main screen (Home, Live TV, Movies, ...). */
abstract class Screen(protected val host: MainActivity) {
    abstract val root: View

    /** Called each time the section is opened from the tabs. */
    open fun onShown() {}

    /** Called when returning to the app, e.g. after the player closes. */
    open fun onResume() {}

    /** Called when another screen (the player, Multiview) covers the app. */
    open fun onPause() {}

    /** Called when the section is swapped out. */
    open fun onHidden() {}

    /** Moves focus into the section. Returns false if there's nothing to focus yet. */
    abstract fun focusContent(): Boolean

    /** Lets a section handle Back before the tabs do (e.g. close its search box). */
    open fun onBack(): Boolean = false

    /** The remote moved up to the menu, which is about to show. */
    open fun onMenuFocused() {}
}
