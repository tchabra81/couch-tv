package com.tchabra.couchtv.ui

import android.view.View
import android.widget.TextView
import androidx.core.view.isVisible
import com.tchabra.couchtv.R

/** The centered "loading / error / empty" message every screen shares. */
class StateView(root: View) {
    private val box: View = root.findViewById(R.id.state)
    private val progress: View = root.findViewById(R.id.state_progress)
    private val text: TextView = root.findViewById(R.id.state_text)
    val retry: TextView = root.findViewById(R.id.state_retry)

    val isShowingRetry: Boolean get() = box.isVisible && retry.isVisible

    fun loading(message: String) {
        box.isVisible = true
        progress.isVisible = true
        text.text = message
        retry.isVisible = false
    }

    fun error(message: String, onRetry: (() -> Unit)?) {
        box.isVisible = true
        progress.isVisible = false
        text.text = message
        retry.isVisible = onRetry != null
        retry.setOnClickListener { onRetry?.invoke() }
        if (onRetry != null) retry.post { retry.requestFocus() }
    }

    fun message(message: String) {
        box.isVisible = true
        progress.isVisible = false
        text.text = message
        retry.isVisible = false
    }

    fun hide() {
        box.isVisible = false
    }
}
