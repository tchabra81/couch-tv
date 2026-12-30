package com.tchabra.couchtv.util

import android.view.View
import android.graphics.Rect
import android.content.Context
import android.util.Base64
import android.util.TypedValue
import android.widget.Toast
import androidx.core.view.doOnLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tchabra.couchtv.data.AuthException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.net.ssl.SSLException

fun Context.dp(value: Int): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

fun Context.toast(message: String) {
    Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}

/**
 * Rows scrolling up stop at this list's top edge instead of showing through whatever is above it. The sides
 * stay open, so the highlighted row can still grow.
 */
fun View.clipTop() {
    addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
        val side = v.context.dp(40)
        val clip = Rect(-side, 0, r - l + side, b - t + side)
        if (v.clipBounds != clip) v.clipBounds = clip
    }
}

fun String?.nullIfBlank(): String? = if (this.isNullOrBlank()) null else this

private val BASE64_RE = Regex("^[A-Za-z0-9+/\\r\\n]+={0,2}$")

/** Xtream servers send EPG titles and descriptions base64-encoded; some send plain text. */
fun decodeMaybeBase64(value: String?): String {
    if (value.isNullOrBlank()) return ""
    val text = value.trim()
    if (text.length < 4 || !BASE64_RE.matches(text)) return text
    return try {
        val decoded = String(Base64.decode(text, Base64.DEFAULT), Charsets.UTF_8)
        if (decoded.contains('\uFFFD') || decoded.any { it.code < 9 }) text else decoded.trim()
    } catch (e: IllegalArgumentException) {
        text
    }
}

fun formatClock(epochSeconds: Long): String =
    SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(epochSeconds * 1000))

fun formatDate(epochSeconds: Long): String =
    SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(epochSeconds * 1000))

fun formatDuration(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}

fun minutesLeft(posMs: Long, durMs: Long): String {
    val left = ((durMs - posMs) / 60_000).coerceAtLeast(1)
    return "$left min left"
}

fun friendlyError(e: Throwable): String = when (e) {
    is org.json.JSONException, is android.util.MalformedJsonException -> "Your provider sent something unexpected. Try again in a minute."
    is AuthException -> e.message ?: "The server refused the login."
    is UnknownHostException -> "Can't find the server. Check the address and your internet connection."
    is SocketTimeoutException -> "The server took too long to answer. Try again."
    is ConnectException -> "Couldn't connect to the server. It may be down, or this network may block it."
    is SSLException -> "Secure connection failed. Try the address with http:// instead of https://."
    is IOException -> e.message ?: "Network error."
    is IllegalArgumentException -> "That server address doesn't look right."
    else -> e.message ?: e.javaClass.simpleName
}

/** Sets a grid's column count from its measured width once it's laid out. */
fun RecyclerView.autoSpan(tileWidthDp: Int) {
    doOnLayout {
        val lm = layoutManager as? GridLayoutManager ?: return@doOnLayout
        if (width <= 0) return@doOnLayout
        val span = (width / context.dp(tileWidthDp)).coerceAtLeast(2)
        if (lm.spanCount != span) lm.spanCount = span
    }
}
