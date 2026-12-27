package com.tchabra.couchtv.ui

import android.view.View

/** One section of the main screen (Live TV, Movies, ...). */
abstract class Screen(protected val host: MainActivity) {
    abstract val root: View

    /** Called each time the section is opened from the menu. */
    open fun onShown() {}

    /** Called when returning to the app, e.g. after the player closes. */
    open fun onResume() {}

    /** Moves focus into the section. Returns false if there's nothing to focus yet. */
    abstract fun focusContent(): Boolean
}
