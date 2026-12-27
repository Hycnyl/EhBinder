package com.hycnyl.ehbinder

import androidx.compose.runtime.*
import androidx.lifecycle.*
import com.hycnyl.ehbinder.data.*
import com.hycnyl.ehbinder.site.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

enum class Notice { INVALID, QUERY, AUTH, SAVED, SIGNED_OUT, BUSY }
class BinderModel(application: android.app.Application) : AndroidViewModel(application) {
    val app = application as BinderApp
    val prefs = app.settings.flow.stateIn(viewModelScope, SharingStarted.Eagerly, PreferencesState())
    val notices = MutableSharedFlow<Notice>(extraBufferCapacity = 8)
    var account by mutableStateOf(Account(app.site.account()))
        private set
    var login by mutableStateOf(false)
    var web by mutableStateOf<String?>(null)
    var edit by mutableStateOf<String?>(null)
    var preview by mutableStateOf<Preview?>(null)
    var querying by mutableStateOf(false)
    var queryError by mutableStateOf(false)
    var signingIn by mutableStateOf(false)
    var accountError by mutableStateOf(false)
    var refreshing by mutableStateOf(false)
    var tab by mutableIntStateOf(0)
    private var queryJob: Job? = null
    private var profileJob: Job? = null

    init { if (account.id != null) refresh() }
    fun save(block: PreferencesState.() -> PreferencesState) {
        viewModelScope.launch { app.settings.change(block) }
    }
    fun refresh() {
        profileJob?.cancel()
        account = Account(app.site.account())
        profileJob = viewModelScope.launch {
            refreshing = true
            try {
                val details = app.site.details()
                account = details
                accountError = details.id != null && details.profile == null && details.funds?.gp == null && details.limits == null
            } finally { refreshing = false }
        }
    }
    fun authenticate(action: suspend SiteClient.() -> Unit) {
        if (signingIn) return
        viewModelScope.launch {
            signingIn = true
            accountError = false
            val result = attempt { app.site.action() }
            signingIn = false
            if (result.isSuccess) {
                login = false
                web = null
                refresh()
                preview?.ref?.let(::query)
            } else {
                account = Account(app.site.account())
                accountError = true
                notices.tryEmit(Notice.AUTH)
            }
        }
    }
    fun signOut() {
        profileJob?.cancel()
        viewModelScope.launch {
            app.site.logout()
            account = Account()
            login = false
            closeQuery()
            notices.tryEmit(Notice.SIGNED_OUT)
        }
    }
    fun share(text: String) {
        tab = 0
        closeQuery()
        val ref = GalleryRef.parse(text)
        edit = ref?.url ?: text.take(1024)
        if (ref != null) query(ref) else notices.tryEmit(Notice.INVALID)
    }
    fun closeQuery() {
        queryJob?.cancel()
        edit = null
        preview = null
        queryError = false
        querying = false
    }
    fun query(ref: GalleryRef) {
        queryJob?.cancel()
        edit = ref.url
        preview = null
        queryError = false
        querying = true
        queryJob = viewModelScope.launch {
            val result = attempt { withContext(Dispatchers.IO) { app.site.preview(ref) } }
            preview = result.getOrNull()
            queryError = result.isFailure
            querying = false
        }
    }
}
