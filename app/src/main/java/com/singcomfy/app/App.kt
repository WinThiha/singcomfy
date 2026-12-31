package com.singcomfy.app

import android.app.Application
import com.singcomfy.app.dsp.FxState
import com.singcomfy.app.recorder.RecordingCache
import kotlin.concurrent.thread

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        thread(name = "RecordingCache") { RecordingCache(cacheDir).expireTemporaryFiles() }
        FxState.init(this)
        FlavorFeature.onAppCreate(this)
    }
}
