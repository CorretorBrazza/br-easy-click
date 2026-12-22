package com.breasyclick

import android.app.Application
import com.google.android.gms.ads.MobileAds
import timber.log.Timber

class App : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }
        container = AppContainer.get(this)
        container.bootstrap()
        MobileAds.initialize(this)
    }
}
