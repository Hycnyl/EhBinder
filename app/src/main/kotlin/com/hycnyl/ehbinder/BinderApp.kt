package com.hycnyl.ehbinder

import android.app.Application
import android.webkit.WebSettings
import com.hycnyl.ehbinder.data.*
import com.hycnyl.ehbinder.engine.*
import androidx.room.Room
import com.hycnyl.ehbinder.site.*
import kotlinx.coroutines.*

class BinderApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val store by lazy { TaskStore(Room.databaseBuilder(this,BinderDatabase::class.java,"ehbinder.db").build()) }
    val coordinator by lazy {
        Coordinator(this,store,site,settings,TransferEngine(http),AndroidVault()) { url ->
            buildMap {
                put("User-Agent",userAgent)
                if (allowedSite(url)) site.session.header(url)?.let { put("Cookie",it) }
            }
        }
    }
    val settings by lazy { Settings(this) }
    val http by lazy { networkClient() }
    val userAgent by lazy {
        runCatching { WebSettings.getDefaultUserAgent(this) }.getOrDefault("EhBinder/1.0")
    }
    val site by lazy { SiteClient(http, WebSession(), userAgent) }
}
