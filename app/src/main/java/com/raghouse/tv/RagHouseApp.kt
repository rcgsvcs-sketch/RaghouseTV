package com.raghouse.tv

import android.app.Application

class RagHouseApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        PhotoStore.init(this)
        CalendarStore.init(this)
        MessageBoard.init(this)
        WeatherStore.start()
        NetworkAudit.init(this)
        WebServer(this).start()
    }
}
