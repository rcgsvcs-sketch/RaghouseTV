package com.familyhome.tv

import android.app.Application

class FamilyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        PhotoStore.init(this)
        WebServer(this).start()
    }
}
