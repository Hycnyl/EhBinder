package com.hycnyl.ehbinder.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import androidx.core.net.toUri
import androidx.room.withTransaction
import com.hycnyl.ehbinder.data.*
import com.hycnyl.ehbinder.archive.*
import com.hycnyl.ehbinder.site.*
import java.io.*
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class Added(val task: ArchiveTask, val existing: Boolean)

class Coordinator(
    val context: Context, val store: TaskStore, val site: ArchiveSite, val settings: Settings,
    private val transfer: TransferEngine, private val vault: LinkVault,
    private val headers: (String) -> Map<String,String>,
) {
    private val dao = store.dao
    val processor = Processor(store,File(context.filesDir,"plans"),::folder,
        { uri -> context.contentResolver.openInputStream(uri.toUri()) ?: throw Halt(Problem.SOURCE) },
        { tree -> SafLibrary(context.contentResolver,tree) })
    private val orders = Orders(site, vault, store::edit)
    private val running = ConcurrentHashMap<String,Job>()
    private val initLock = Mutex()
    private var recovered = false
    fun folder(id: String): File {
        require(id.matches(Regex("[a-f0-9-]{36}")))
        return File(context.getExternalFilesDir(null) ?: throw Halt(Problem.STORAGE),"archives/$id")
    }
    fun source(id: String) = File(folder(id),"source.zip")
    // Disk can be ahead of the last throttled Room update when the worker
    // was stopped or the process died. Never use the UI counter as an offset.
    private fun ArchiveTask.reconcile(): ArchiveTask {
        val row = afterInterruption()
        if (imported || remote || transfer !in setOf(Transfer.QUEUED, Transfer.RUNNING, Transfer.FAILED)) return row
        val dir = runCatching { folder(id) }.getOrNull() ?: return row
        val part = File(dir, "source.zip.part")
        if (!dir.isDirectory || File(dir,"source.zip").isFile) return row
        val saved = part.length()
        return row.copy(bytes = saved, etag = if (saved == 0L) null else row.etag)
    }

    suspend fun recover() = initLock.withLock {
        if (recovered) return@withLock
        for (before in dao.all()) {
            if (before.hidden) continue
            var task = before.reconcile()
            val zip = runCatching { source(task.id) }.getOrNull()
            if (task.transfer !in setOf(Transfer.REMOVED, Transfer.COMPLETE) && !task.imported &&
                !task.remote && zip?.isFile == true) {
                task = attempt {
                    validateZip(zip)
                    task.withSource(zip.length(),zip.digest())
                }.getOrElse { task.copy(transfer = Transfer.FAILED,problem = Problem.INVALID_ZIP) }
            }
            if (task.ready && zip != null && !zip.exists() && !task.imported) {
                task = if (task.finished) task.copy(transfer = Transfer.REMOVED)
                    else task.copy(work = Work.FAILED,problem = Problem.SOURCE)
            }
            if (task != before) dao.save(task)
        }
        recovered = true
    }

    suspend fun resumeUnmetered() {
        if (settings.flow.first().unmetered && metered()) return
        for (row in dao.all().filter { it.problem==Problem.METERED }) {
            store.edit(row.id) {
                if (it.problem==Problem.METERED && it.paused && !it.cancelled && !it.hidden && it.lane==Lane.IDLE)
                    it.copy(paused=false,problem=Problem.NONE)
                else it
            }
        }
    }

    suspend fun add(p: Preview, option: ArchiveOption, auto: Boolean, reapprove: String? = null): Added {
        require(p.account != null && p.account == site.account() && option in p.options && option.price != null)
        val prefs = settings.flow.first()
        val ref = p.ref
        val key = "site:${ref.gid}:${option.id}"
        return store.db.withTransaction {
            val existing = dao.byKey(key)
            if (existing != null && (existing.id != reapprove || existing.order !in setOf(Order.REVIEW,Order.UNKNOWN) ||
                    existing.lane != Lane.IDLE || existing.ready)) {
                val shown = existing.copy(hidden = false)
                dao.save(shown)
                return@withTransaction Added(shown,true)
            }
            if (!option.isHath && prefs.tree.isNotEmpty()) {
                val book = dao.books(prefs.tree,ref.gid).find { it.version == option.res }
                if (book != null) dao.find(book.taskId)?.let { old ->
                    val shown = old.copy(hidden = false)
                    dao.save(shown)
                    return@withTransaction Added(shown,true)
                }
            }
            val row = (existing ?: ArchiveTask(key = key)).copy(
                site = ref.site.name, gid = ref.gid, token = ref.token, version = option.res,
                account = p.account, remote = option.isHath, quote = codec.encodeToString(option),
                confirmedAt = System.currentTimeMillis(), auto = auto && !option.isHath,
                order = Order.CONFIRMED, transfer = Transfer.NONE, problem = Problem.NONE,
                metadata = if (p.metadata != null) Metadata.READY else Metadata.FAILED, cancelled = false,
                paused = false, hidden = false, title = p.metadata.title(prefs.japanese) ?: "GID ${ref.gid}",
                originalName = "${ref.gid}.zip", encryptedLink = null, etag = null)
            dao.save(row)
            if (p.metadata != null) store.record(row.id,ref,p.metadata,"gdata",prefs.japanese)
            Added(row,false)
        }
    }

    private fun metered() = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
    suspend fun execute(task: ArchiveTask) {
        val id = task.id
        running[id] = currentCoroutineContext().job
        try {
            val current = checkNotNull(dao.find(id))
            if (current.paused || current.cancelled) return
            if (current.lane == Lane.PROCESS) {
                processor.run(current,settings.flow.first())
            } else if (current.metadata == Metadata.FETCH) {
                fetchMetadata(current)
            } else {
                val prefs = settings.flow.first()
                if (!current.remote && current.order == Order.CONFIRMED && prefs.tree.isNotBlank()) {
                    // Only a fresh order passes through this check. A lost reply must
                    // stay in the site-verification flow, even if another CBZ appeared.
                    val job = currentCoroutineContext().job
                    val existing = SafLibrary(context.contentResolver,prefs.tree)
                        .findEdition(checkNotNull(current.gid),current.version) { job.ensureActive() }
                    if (existing != null) {
                        store.edit(id) { it.copy(order=Order.NONE,transfer=Transfer.NONE,work=Work.DONE,
                            target=prefs.tree,output=existing.uri,problem=Problem.ALREADY,encryptedLink=null,etag=null) }
                        return
                    }
                }
                if (!current.remote && prefs.unmetered && metered()) {
                    store.edit(id) { it.copy(paused = true,problem = Problem.METERED) }
                    return
                }
                if (current.order in setOf(Order.CONFIRMED,Order.VERIFY,Order.PREPARING)) orders.step(current)
                else if (current.transfer == Transfer.QUEUED) download(current)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            val why = when {
                e is Halt -> e.reason
                e is SecurityException -> Problem.PERMISSION
                e.message?.contains("ENOSPC") == true -> Problem.NO_SPACE
                task.lane == Lane.PROCESS -> Problem.STORAGE
                else -> Problem.NETWORK
            }
            store.edit(id) {
                when {
                    it.work == Work.CLEANING -> it.copy(work = Work.CLEANUP,problem = Problem.CLEANUP)
                    it.finished -> it
                    it.lane == Lane.PROCESS -> it.copy(work = Work.FAILED,problem = why)
                    it.metadata == Metadata.FETCH -> it.copy(metadata = Metadata.FAILED,problem = Problem.METADATA)
                    it.order in setOf(Order.SUBMITTING,Order.PREPARING,Order.VERIFY) ->
                        it.copy(order = Order.UNKNOWN,problem = Problem.VERIFY)
                    it.order == Order.CONFIRMED -> it.copy(paused = true,problem = why)
                    why == Problem.METERED -> it.copy(paused = true, problem = why)
                    why == Problem.EXPIRED -> it.copy(transfer=Transfer.FAILED, order=Order.UNKNOWN, problem=why)
                    else -> it.copy(transfer = Transfer.FAILED,problem = why)
                }
            }
        } finally {
            withContext(NonCancellable) {
                running.remove(id)
                store.edit(id) { it.reconcile() }
            }
        }
    }

    private suspend fun download(task: ArchiveTask) {
        val id = task.id
        val link = task.encryptedLink?.let { runCatching { vault.open(id,it) }.getOrNull() } ?: run {
            store.edit(id) { it.copy(encryptedLink = null) }
            throw Halt(Problem.EXPIRED)
        }
        if (site.account() != task.account) {
            store.edit(id) { it.copy(paused = true,problem = Problem.AUTH) }
            return
        }
        store.edit(id) { it.copy(transfer = Transfer.RUNNING,problem = Problem.NONE) }
        val request = SourceRequest(link,task.etag,task.total) { url ->
            if (site.account() != task.account) throw Halt(Problem.AUTH)
            if (settings.flow.first().unmetered && metered()) throw Halt(Problem.METERED)
            headers(url)
        }
        val zip = transfer.download(request,folder(id)) { progress ->
            if (settings.flow.first().unmetered && metered()) throw Halt(Problem.METERED)
            store.edit(id) {
                it.copy(bytes=progress.bytes,total=progress.total,speed=progress.speed,
                    etag=progress.etag,problem=progress.phase)
            }
        }
        val job = currentCoroutineContext().job
        val hash = zip.digest { job.ensureActive() }
        store.edit(id) { it.withSource(zip.length(),hash) }
    }

    private suspend fun fetchMetadata(task: ArchiveTask) {
        val ref = checkNotNull(task.ref)
        val raw = site.metadata(listOf(ref))[ref] ?: throw Halt(Problem.METADATA)
        if (task.imported) processor.invalidate(task.id)
        store.record(task.id,ref,raw,"gdata",settings.flow.first().japanese)
        store.edit(task.id) {
            it.copy(problem = if (it.metadata == Metadata.READY) Problem.NONE else Problem.METADATA,
                work = if ((it.imported || it.ready && it.auto) && !it.finished && it.metadata == Metadata.READY) Work.QUEUED else it.work)
        }
    }
    suspend fun attach(id: String, ref: GalleryRef) = store.edit(id) {
        check(it.imported && !it.finished && it.lane==Lane.IDLE)
        it.copy(site = ref.site.name,gid=ref.gid,token=ref.token,metadata=Metadata.FETCH,paused=false,cancelled=false,problem=Problem.NONE)
    }
    suspend fun startWork(id: String) = store.edit(id) {
        check(!it.finished && it.lane==Lane.IDLE && (it.imported || it.ready))
        it.copy(work=Work.QUEUED,auto=true,paused=false,cancelled=false,problem=Problem.NONE)
    }

    suspend fun pause(id: String, cancel: Boolean = false) {
        store.edit(id) { it.copy(paused = true,cancelled = cancel,speed = 0,
            problem=if (it.problem==Problem.METERED) Problem.NONE else it.problem) }
        running[id]?.cancelAndJoin()
    }
    suspend fun resume(id: String) = store.edit(id) {
        it.copy(paused = false,cancelled = false,problem = if (it.needsAttention) it.problem else Problem.NONE)
    }
    suspend fun retry(id: String) = store.edit(id) { row ->
        val t = row.copy(paused = false,cancelled = false,problem = Problem.NONE)
        when {
            t.lane != Lane.IDLE -> row
            t.work == Work.CLEANUP -> t.copy(work = Work.CLEANING)
            t.work == Work.FAILED -> t.copy(work = Work.QUEUED)
            t.order == Order.UNKNOWN -> t.copy(order = Order.VERIFY)
            t.transfer == Transfer.FAILED -> t.copy(transfer = Transfer.QUEUED)
            t.metadata == Metadata.FAILED && t.ref != null -> t.copy(metadata = Metadata.FETCH)
            else -> t
        }
    }
    // A 403 after changing networks does not necessarily mean that the
    // encrypted URL has expired. Retrying it never authorizes a new order.
    suspend fun retryLink(id: String) = store.edit(id) {
        check(it.lane == Lane.IDLE && it.order == Order.UNKNOWN && it.transfer == Transfer.FAILED &&
            it.encryptedLink != null && !it.remote && !it.imported)
        it.copy(order=Order.GRANTED, transfer=Transfer.QUEUED, problem=Problem.NONE, paused=false, cancelled=false)
    }

    suspend fun restartDownload(id: String) = store.edit(id) {
        check(it.lane == Lane.IDLE && it.order == Order.GRANTED && it.transfer == Transfer.FAILED &&
            it.encryptedLink != null && it.account == site.account() && !it.remote && !it.imported)
        val part = File(folder(id), "source.zip.part")
        // The destructive action requires a separate confirmation in TaskCard.
        guard(!source(id).exists() && part.isFile && part.delete(), Problem.STORAGE)
        it.copy(transfer=Transfer.QUEUED, problem=Problem.NONE, paused=false, cancelled=false,
            bytes=0, speed=0, total=-1, etag=null)
    }

    suspend fun prioritize(id: String) = store.edit(id) { it.copy(priority = System.currentTimeMillis()) }
    suspend fun hide(id: String) = store.edit(id) {
        check(it.safeToRemove)
        it.copy(hidden=true,paused=true)
    }
    suspend fun deleteSource(id: String, backup: Uri? = null) {
        val task = checkNotNull(dao.find(id))
        require(task.safeToRemove && !task.active)
        val zip = source(id)
        if (task.imported) {
            // Imported copies may be the only readable copy when a provider
            // granted temporary access. Protect them on a manual clean-up too.
            val sourceUri = backup ?: checkNotNull(task.externalUri).toUri()
            val original = context.contentResolver.openInputStream(sourceUri)?.use { it.pump() }
            guard(original != null && original.sha == zip.digest() && original.sha == task.sourceHash,Problem.CHANGED)
        }
        store.db.withTransaction {
            val now = checkNotNull(dao.find(id))
            check(now.safeToRemove && !now.active && now.transfer == task.transfer)
            for (file in listOf(zip,File(folder(id),"source.zip.part"),File(folder(id),"book.cbz.part")))
                if (file.exists()) guard(file.delete(),Problem.STORAGE)
            dao.save(now.copy(transfer=Transfer.REMOVED,encryptedLink=null,etag=null,
                order=if (!now.imported && !now.finished) Order.REVIEW else now.order,
                work=if (now.finished) Work.DONE else Work.NONE,bytes=0,speed=0,
                problem=Problem.NONE))
        }
    }
    suspend fun export(id: String, uri: Uri) = withContext(Dispatchers.IO) {
        val task = checkNotNull(dao.find(id))
        require(task.ready && uri.toString() != task.externalUri && uri.toString() != task.output)
        val file = source(id)
        val fingerprint = file.inputStream().use { input ->
            checkNotNull(context.contentResolver.openOutputStream(uri,"wt")).use { input.pump(it) }
        }
        val copy = checkNotNull(context.contentResolver.openInputStream(uri)).use { it.pump() }
        guard(copy == fingerprint && fingerprint.sha == task.sourceHash,Problem.VALIDATION)
    }

}
