package com.singcomfy.app

import android.app.Application
import com.singcomfy.app.dsp.FxState

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        FxState.init(this)
        FlavorFeature.onAppCreate(this)
    }
}
