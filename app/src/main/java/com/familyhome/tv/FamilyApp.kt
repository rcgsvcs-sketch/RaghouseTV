package com.familyhome.tv

import android.app.Application

class FamilyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        PhotoStore.init(this)
        CalendarStore.init(this)
        MessageBoard.init(this)
        WeatherStore.start()
        WebServer(this).start()
    }
}
