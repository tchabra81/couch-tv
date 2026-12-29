package com.tchabra.couchtv.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.Tmdb
import com.tchabra.couchtv.data.Titles
import com.tchabra.couchtv.util.toast
import kotlinx.coroutines.launch

/**
 * Plays a YouTube trailer full screen inside Couch TV. OK pauses, ◀ ▶ skip 10 seconds, Back closes.
 * If YouTube won't play it here, it's handed to the YouTube app when there is one.
 */
class TrailerActivity : AppCompatActivity() {

    companion object {
        private val YOUTUBE_APPS = listOf("com.amazon.firetv.youtube", "com.google.android.youtube.tv", "com.google.android.youtube")

        fun open(ctx: Context, youtubeId: String, title: String) {
            ctx.startActivity(Intent(ctx, TrailerActivity::class.java).putExtra("v", youtubeId).putExtra("t", title))
        }

        /** The YouTube app, if one is installed. */
        fun openInYoutube(ctx: Context, youtubeId: String): Boolean {
            for (p in YOUTUBE_APPS) {
                val i = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$youtubeId")).setPackage(p)
                if (i.resolveActivity(ctx.packageManager) != null) {
                    try {
                        ctx.startActivity(i)
                        return true
                    } catch (e: Exception) {
                        // Try the next one.
                    }
                }
            }
            return false
        }
    }

    private lateinit var web: WebView
    private var videoId = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        videoId = intent.getStringExtra("v").orEmpty()
        if (Tmdb.youtubeId(videoId) == null) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        web = WebView(this).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            isFocusable = false
            addJavascriptInterface(Bridge(), "CouchTV")
        }
        setContentView(web)
        web.loadUrl(Tmdb.trailerPage(videoId))
        intent.getStringExtra("t")?.let { toast("Trailer: ${Titles.title(it)}  ·  OK pause  ·  ◀ ▶ skip") }
    }

    private inner class Bridge {
        @JavascriptInterface
        fun ended() = runOnUiThread { finish() }

        @JavascriptInterface
        fun failed() = runOnUiThread {
            if (isFinishing) return@runOnUiThread
            if (openInYoutube(this@TrailerActivity, videoId)) {
                finish()
            } else {
                AlertDialog.Builder(this@TrailerActivity)
                    .setTitle("This trailer can't play here")
                    .setMessage("YouTube doesn't allow it to play inside other apps, and the YouTube app isn't installed.")
                    .setPositiveButton("OK") { _, _ -> finish() }
                    .setOnCancelListener { finish() }
                    .show()
            }
        }
    }

    private fun js(code: String) = web.evaluateJavascript(code, null)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!::web.isInitialized) return super.dispatchKeyEvent(event)
        val down = event.action == KeyEvent.ACTION_DOWN
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (down && event.repeatCount == 0) js("toggle()")
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                if (down) js("skip(-10)")
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (down) js("skip(10)")
                return true
            }
            KeyEvent.KEYCODE_MENU -> {
                if (event.action == KeyEvent.ACTION_UP && openInYoutube(this, videoId)) finish()
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onPause() {
        super.onPause()
        if (::web.isInitialized) {
            js("if(window.player&&player.pauseVideo)player.pauseVideo()")
            web.onPause()
        }
    }

    override fun onResume() {
        super.onResume()
        if (::web.isInitialized) web.onResume()
    }

    override fun onDestroy() {
        if (::web.isInitialized) {
            web.loadUrl("about:blank")
            web.destroy()
        }
        super.onDestroy()
    }
}
