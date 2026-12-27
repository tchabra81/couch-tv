package com.tchabra.couchtv.ui

import android.content.Intent
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.tchabra.couchtv.R
import com.tchabra.couchtv.data.Account
import com.tchabra.couchtv.data.Library
import com.tchabra.couchtv.data.Prefs
import com.tchabra.couchtv.data.Xtream
import com.tchabra.couchtv.util.friendlyError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class LoginActivity : AppCompatActivity() {
    private lateinit var server: EditText
    private lateinit var username: EditText
    private lateinit var password: EditText
    private lateinit var button: TextView
    private lateinit var status: TextView
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        setContentView(R.layout.activity_login)
        server = findViewById(R.id.login_server)
        username = findViewById(R.id.login_username)
        password = findViewById(R.id.login_password)
        button = findViewById(R.id.login_button)
        status = findViewById(R.id.login_status)

        val previous = Prefs.account
        server.setText(previous?.server ?: "http://")
        username.setText(previous?.username.orEmpty())

        button.setOnClickListener { attempt() }
        password.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                attempt()
                true
            } else {
                false
            }
        }
        server.requestFocus()
    }

    private fun attempt() {
        if (busy) return
        val address = Xtream.normalizeServer(server.text.toString())
        val user = username.text.toString().trim()
        val pass = password.text.toString().trim()
        if (address.length < 10 || user.isEmpty() || pass.isEmpty()) {
            showStatus("Fill in the server address, username and password.")
            return
        }
        server.setText(address)
        val account = Account(address, user, pass)
        busy = true
        findViewById<android.view.View>(R.id.login_progress).isVisible = true
        showStatus("Signing in…")
        lifecycleScope.launch {
            try {
                val info = Xtream.login(account)
                if (!info.status.equals("Active", ignoreCase = true)) {
                    showStatus("The provider says this account is \"${info.status}\". Contact them to renew it.")
                    return@launch
                }
                Prefs.account = account
                Prefs.rememberLimits(info)
                Library.clear()
                Xtream.clearCache(this@LoginActivity)
                startActivity(Intent(this@LoginActivity, MainActivity::class.java))
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showStatus(friendlyError(e))
            } finally {
                busy = false
                findViewById<android.view.View>(R.id.login_progress).isVisible = false
            }
        }
    }

    private fun showStatus(message: String) {
        status.text = message
        status.isVisible = true
    }
}
