package com.kazumaproject.markdownhelperkeyboard.setting_activity

import android.app.Application
import com.kazumaproject.markdownhelperkeyboard.BuildConfig
import dagger.hilt.android.HiltAndroidApp
import timber.log.Timber

@HiltAndroidApp
class Application : Application() {
    // The export-only process sets this from its provider before Application.onCreate.
    var isDiagnosticExportProcess = false

    override fun onCreate() {
        super.onCreate()
        if (isDiagnosticExportProcess) return
        // Opening preferences (including directory lookup) happens on AppPreferenceInit.
        AppPreference.startInitialization(this)
        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }
    }

}
