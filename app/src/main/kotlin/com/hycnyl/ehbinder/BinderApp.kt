package com.hycnyl.ehbinder

import android.app.Application
import android.webkit.WebSettings
import com.hycnyl.ehbinder.data.*
import com.hycnyl.ehbinder.engine.*
import androidx.room.Room
import com.hycnyl.ehbinder.site.*

open class BinderApp : Application() {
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
    open val http by lazy { networkClient() }
    val userAgent by lazy {
        runCatching { WebSettings.getDefaultUserAgent(this) }.getOrDefault("EhBinder/${BuildConfig.VERSION_NAME}")
    }
    open val site by lazy { SiteClient(http, WebSession(), userAgent) }
}
