package fr.pricedex.app

import android.app.Application

class PriceDexApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Installed here rather than in the activity so that crashes in the price-alert worker
        // and the widget are recorded too.
        CrashLog.install(this)
    }
}
