package com.tchabra.couchtv

import android.app.Application
import com.tchabra.couchtv.data.Prefs

class CouchApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        com.tchabra.couchtv.data.Sync.init()
        com.tchabra.couchtv.data.Tmdb.init(this)
        com.tchabra.couchtv.data.Teams.init(cacheDir)
    }
}
