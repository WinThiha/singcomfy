package com.singcomfy.app.net

import com.singcomfy.app.BuildConfig
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object Http {
    const val APP_USER_AGENT = "SingComfy/${BuildConfig.VERSION_NAME} (https://singcomfy.winthiha.com)"
    const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followSslRedirects(false)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
