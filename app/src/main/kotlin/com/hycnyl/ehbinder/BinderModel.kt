package com.hycnyl.ehbinder

import androidx.compose.runtime.*
import androidx.lifecycle.*
import com.hycnyl.ehbinder.data.*
import com.hycnyl.ehbinder.engine.*
import android.net.Uri
import com.hycnyl.ehbinder.site.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

enum class Action { PAUSE, CANCEL, RESUME, RETRY, RETRY_LINK, RESTART, FIRST, HIDE, DELETE, META, PROCESS, PARTIAL, REPRICE }
enum class Notice { INVALID, AUTH, SIGNED_OUT, EXISTS, FAILED, QUEUED, EXPORTED, STOPPED }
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
    val tasks = app.store.dao.observe().stateIn(viewModelScope,SharingStarted.Eagerly,emptyList())
    var reapprove: String? = null
        private set
    fun locate(row: ArchiveTask) {
        closeQuery()
        tab = if (row.imported) 1 else 0
        focused = row.id
    }
    private var adding = false
    var focused by mutableStateOf<String?>(null)
    val queue get() = app.coordinator
    var tab by mutableIntStateOf(0)
    private var queryJob: Job? = null
    private var profileJob: Job? = null

    init {
        if (account.id != null) refresh()
    }
    fun onForeground() = runAction(wake=true) { queue.resumeUnmetered() }
    fun runAction(wake: Boolean = false, message: Notice? = null, block: suspend () -> Unit) {
        viewModelScope.launch {
            val result = attempt { withContext(Dispatchers.IO) {
                queue.recover()
                block()
                wake && app.store.dao.all().any { !it.hidden && it.active }
            } }
            if (result.isFailure) notices.tryEmit(Notice.FAILED)
            else {
                if (message != null) notices.tryEmit(message)
                if (result.getOrDefault(false)) startQueue()
            }
        }
    }
    fun startQueue() {
        if (runCatching { QueueService.start(app) }.isFailure) notices.tryEmit(Notice.STOPPED)
    }
    fun approve(p: Preview, option: ArchiveOption, auto: Boolean) {
        if (adding || preview != p) return
        adding = true
        val approved = reapprove
        closeQuery()
        viewModelScope.launch {
            try {
                val added = withContext(Dispatchers.IO) { queue.recover(); queue.add(p,option,auto,approved) }
                tab = if (added.task.imported) 1 else 0
                focused = added.task.id
                if (added.existing) notices.tryEmit(Notice.EXISTS)
                else { notices.tryEmit(Notice.QUEUED); startQueue() }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notices.tryEmit(Notice.FAILED) }
            finally { adding = false }
        }
    }
    fun reprice(task: ArchiveTask) {
        reapprove = task.id
        task.ref?.let(::query)
    }
    fun export(id: String, uri: Uri, cleanImport: Boolean = false) = runAction(message = Notice.EXPORTED) {
        if (cleanImport) check(app.store.dao.find(id)?.imported==true)
        queue.export(id,uri)
        if (cleanImport) queue.deleteSource(id,uri)
    }
    fun action(t: ArchiveTask, op: Action) {
        if (op == Action.REPRICE) { reprice(t); return }
        runAction(wake = op !in setOf(Action.CANCEL, Action.PAUSE, Action.HIDE, Action.DELETE)) {
            when (op) {
                Action.PAUSE -> queue.pause(t.id)
                Action.CANCEL -> queue.pause(t.id,true)
                Action.RESUME -> queue.resume(t.id)
                Action.RETRY -> queue.retry(t.id)
                Action.RETRY_LINK -> queue.retryLink(t.id)
                Action.RESTART -> queue.restartDownload(t.id)
                Action.FIRST -> queue.prioritize(t.id)
                Action.HIDE -> queue.hide(t.id)
                Action.DELETE -> queue.deleteSource(t.id)
                Action.META -> app.store.edit(t.id) { it.copy(metadata = Metadata.FETCH) }
                Action.PROCESS, Action.PARTIAL -> {
                    app.store.edit(t.id) { it.copy(work = Work.QUEUED,auto = true,paused = false,cancelled = false,
                        allowPartial = it.allowPartial || op == Action.PARTIAL,problem = Problem.NONE) }
                    withContext(Dispatchers.Main) { tab = 1 }
                }
            }
        }
    }
    fun save(block: PreferencesState.() -> PreferencesState) {
        viewModelScope.launch {
            val restricted = prefs.value.unmetered
            app.settings.change(block)
            if (restricted && !app.settings.flow.first().unmetered) onForeground()
        }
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
                (preview?.ref ?: edit?.let(GalleryRef::parse))?.let(::query)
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
        reapprove = null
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
