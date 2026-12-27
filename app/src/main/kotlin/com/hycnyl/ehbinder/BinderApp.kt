package com.hycnyl.ehbinder

import android.app.Application
import android.webkit.WebSettings
import com.hycnyl.ehbinder.data.Settings
import com.hycnyl.ehbinder.site.*
import kotlinx.coroutines.*

class BinderApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val settings by lazy { Settings(this) }
    val http by lazy { networkClient() }
    val userAgent by lazy {
        runCatching { WebSettings.getDefaultUserAgent(this) }.getOrDefault("EhBinder/1.0")
    }
    val site by lazy { SiteClient(http, WebSession(), userAgent) }
}
