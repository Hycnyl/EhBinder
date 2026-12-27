// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hycnyl.ehbinder.engine

import androidx.room.withTransaction
import com.hycnyl.ehbinder.archive.*
import com.hycnyl.ehbinder.data.*
import com.hycnyl.ehbinder.site.*
import java.io.*
import java.util.UUID
import kotlinx.coroutines.*

/** Does not hold a network client, login session or order credentials. */
class Processor(
    private val store: TaskStore,
    private val plans: File,
    private val directory: (String) -> File,
    private val openExternal: (String) -> InputStream,
    private val library: (String) -> Library,
) {
    private val dao = store.dao

    suspend fun addLocal(uri: String, name: String, size: Long, target: String): Added {
        val key = "file:" + "$uri|$target".sha256()
        val previous = dao.byKey(key)
        // A DocumentsProvider can keep the same URI after an in-place repair.
        // Do I/O outside the transaction. A replacement receives its own staging
        // folder. The old copy remains exportable, even if the provider changed.
        val replace = if (previous == null || previous.active) false else when {
            previous.work == Work.DONE && previous.output != null -> {
                val destinationMissing = try {
                    library(previous.target).read(previous.output).use { it.read() == -1 }
                } catch (_: FileNotFoundException) { true }
                catch (_: IOException) { false }
                catch (_: SecurityException) { false }
                destinationMissing || size > 0 && previous.total > 0 && size != previous.total
            }
            previous.work == Work.FAILED && previous.problem in setOf(
                Problem.INVALID_ZIP,Problem.DAMAGED_IMAGE,Problem.SOURCE,Problem.EMPTY,Problem.LIMIT,
                Problem.ENCRYPTED,Problem.DUPLICATE,Problem.UNSUPPORTED,Problem.CHANGED,
            ) -> {
                val job=currentCoroutineContext().job
                previous.sourceHash == null || previous.problem == Problem.CHANGED ||
                    openExternal(uri).use { it.pump(checkpoint={job.ensureActive()}).sha } != previous.sourceHash
            }
            else -> false
        }
        return store.db.withTransaction {
            val found = dao.byKey(key)
            val changed = replace && found != null && found == previous
            if (changed) {
                dao.save(found.copy(key="previous:${found.id}",hidden=true,paused=true))
            }
            val known = found.takeUnless { changed }
            val task = known?.copy(hidden=false,paused=if (known.hidden) false else known.paused)
                ?: ArchiveTask(key=key,externalUri=uri,originalName=name,title=name.substringBeforeLast('.'),
                    total=size,auto=false)
            dao.save(task)
            Added(task,known != null)
        }
    }

    suspend fun stageTransient(task: ArchiveTask) {
        val job=currentCoroutineContext().job
        val file=ensureSource(task) { job.ensureActive() }
        val hash=file.digest { job.ensureActive() }
        store.edit(task.id) { it.copy(sourceHash=hash,bytes=file.length(),total=file.length(),transfer=Transfer.COMPLETE) }
    }

    private fun load(value: ArchiveArtifact): ArchivePlan {
        val file = File(plans,value.planFile)
        guard(file.parentFile==plans && file.isFile && file.digest()==value.planHash,Problem.VALIDATION)
        return codec.decodeFromString<ArchivePlan>(file.readText())
    }
    suspend fun plan(id: String): ArchivePlan? = withContext(Dispatchers.IO) { dao.artifact(id)?.let(::load) }

    private suspend fun savePlan(
        id: String, target: String, p: ArchivePlan, previous: ArchiveArtifact?, nameOverride: String,
    ): ArchiveArtifact {
        guard(plans.isDirectory || plans.mkdirs(),Problem.STORAGE)
        val file = File(plans, "$id-" + UUID.randomUUID() + ".json")
        val data = codec.encodeToString(p).toByteArray()
        guard(data.size<=MAX_METADATA*3,Problem.LIMIT)
        FileOutputStream(file).use { it.write(data); it.fd.sync() }
        val dest = profiles.getValue(p.profile).destination(p,name=nameOverride)
        val entry = ArchiveArtifact(id,target,p.gid,p.version,p.profile,dest.directory,dest.filename,
            file.name,file.digest(),p.sourceHash)
        dao.save(entry)
        previous?.let { old ->
            val oldFile = File(plans,old.planFile)
            if (oldFile.parentFile==plans && oldFile.name.startsWith("$id-")) oldFile.delete()
        }
        return entry
    }

    suspend fun approve(id: String, order: List<Int>, numbers: List<Int>, title: String) {
        val t = checkNotNull(dao.find(id))
        check(t.work == Work.REVIEW && t.lane == Lane.IDLE)
        val old = checkNotNull(dao.artifact(id))
        val p = load(old).approve(order,numbers,title)
        savePlan(id,t.target,p,old,t.nameOverride)
        store.edit(id) { it.copy(work=Work.QUEUED, title=p.title, allowPartial=true, paused=false, cancelled=false,problem=Problem.NONE) }
    }
    suspend fun invalidate(id: String) {
        val old = dao.artifact(id) ?: return
        check(old.verifiedAt == null && old.finalUri == null && old.tempUri == null)
        dao.forgetPlan(id)
        if (old.planFile.startsWith("$id-")) File(plans,old.planFile).delete()
    }
    suspend fun changeTarget(id: String, newTree: String, name: String? = null) {
        val t = checkNotNull(dao.find(id))
        require(t.lane==Lane.IDLE && !t.finished && newTree.isNotBlank())
        val old = dao.artifact(id)
        if (old != null && (old.tree != newTree || name!=null)) {
            val dest = profiles.getValue(old.profile).destination(load(old),name=name ?: t.nameOverride)
            dao.save(old.copy(tree=newTree,directory=dest.directory,filename=dest.filename,
                directoryUri=null,tempUri=null,finalUri=null,expectedHash=null))
        }
        store.edit(id) { it.copy(target=newTree,nameOverride=name ?: it.nameOverride,work=Work.QUEUED,
            paused=false,cancelled=false,problem=Problem.NONE) }
    }

    private fun ensureSource(t: ArchiveTask, checkpoint: () -> Unit): File {
        val folder = directory(t.id)
        guard(folder.isDirectory || folder.mkdirs(),Problem.STORAGE)
        val file=File(folder,"source.zip")
        if (file.isFile) return file
        val link=t.externalUri ?: throw Halt(Problem.SOURCE)
        folder.assertSpace(t.total)
        val part=File(folder,"import.part")
        try {
            val input = try { openExternal(link) } catch (_: Exception) { throw Halt(Problem.SOURCE) }
            val size = input.use { stream ->
                FileOutputStream(part).use { out ->
                    stream.pump(out,checkpoint=checkpoint).also { out.fd.sync() }.size
                }
            }
            guard(t.total<=0 || size==t.total,Problem.SOURCE)
            file.replaceWith(part)
        } finally { part.delete() }
        return file
    }

    suspend fun run(t: ArchiveTask, prefs: PreferencesState) {
        val id=t.id
        val job=currentCoroutineContext().job
        val checkpoint = { job.ensureActive() }
        var a = dao.artifact(id)
        if (t.work==Work.CLEANING) {
            cleanup(t,checkNotNull(a),checkpoint)
            return
        }
        val tree = t.target.ifBlank { prefs.tree }
        val profile = profiles[t.profile] ?: throw Halt(Problem.UNSUPPORTED)
        store.edit(id) { it.copy(target=tree,work=Work.SCANNING,problem=Problem.NONE,page=0) }
        // If a provider completed publication before process death, verify it first.
        if (a?.expectedHash!=null && a.directoryUri!=null) {
            val saved=a
            val disk=library(saved.tree)
            val doc=disk.list(checkNotNull(saved.directoryUri)).firstOrNull { it.name==saved.filename }
            if (doc!=null) {
                val p=load(saved)
                val result=attempt { disk.read(doc.uri).use { profile.verify(it,p,checkNotNull(saved.expectedHash),checkpoint) } }
                if (result.isSuccess) {
                    finish(saved.copy(finalUri=doc.uri,tempUri=null),p,checkpoint)
                    return
                }
            }
        }
        val source=ensureSource(t,checkpoint)
        val digest=source.digest(checkpoint)
        guard(t.sourceHash==null || t.sourceHash==digest,Problem.CHANGED)
        if (t.imported && !t.ready) {
            // Record the local copy before parsing. Malformed inputs must remain
            // visible to storage management even if no plan can be generated.
            store.edit(id) { it.copy(transfer=Transfer.COMPLETE,sourceHash=digest,bytes=source.length(),total=source.length()) }
        }
        val p = if (a != null) {
            load(a).also { guard(it.sourceHash == digest,Problem.CHANGED) }
        } else {
            val snapshot=dao.snapshot(id)
            val analysis=Scanner.analyze(source,SourceInfo(t.originalName,t.ref,snapshot?.data(),t.version,prefs.japanese,t.allowPartial,t.profile),checkpoint,digest)
            a=savePlan(id,tree,analysis,null,t.nameOverride)
            analysis
        }
        if (t.imported && dao.snapshot(id)==null && p.gallery.isNotEmpty())
            dao.save(GallerySnapshot(id,p.gallery.toString(),System.currentTimeMillis(),"embedded",p.complete))
        val scanned = store.edit(id) {
            it.copy(title=p.title,version=p.version,site=p.ref?.site?.name,gid=p.gid,token=p.ref?.token,
                pages=p.order.size,bytes=source.length(),total=source.length(),sourceHash=p.sourceHash,
                metadata=if(p.complete) Metadata.READY else Metadata.LOCAL, transfer=Transfer.COMPLETE,
                work=if(p.needsReview) Work.REVIEW else Work.WRITING, keepSource=p.retain)
        }
        if (scanned.work==Work.REVIEW) return
        guard(tree.isNotBlank(),Problem.PERMISSION)
        val disk=library(tree)
        var entry=checkNotNull(a)
        if (entry.directoryUri==null) {
            // Reuse a previously verified, byte-identical local import only after
            // checking the recorded URI. A stale record must not hide a missing book.
            // Different galleries can have identical image archives. Never use
            // their ZIP hash alone as a substitute for an edition's identity.
            val prior=dao.byHash(tree,p.sourceHash,p.gid,p.version)
            if (prior!=null && prior.taskId!=id && prior.finalUri!=null && prior.expectedHash!=null) {
                val valid=attempt {
                    val oldPlan=load(prior)
                    disk.read(prior.finalUri).use { profile.verify(it,oldPlan,prior.expectedHash,checkpoint) }
                }.isSuccess
                if (valid) {
                    duplicate(id,entry,prior.finalUri,prior.directory)
                    return
                }
            }
            val place = disk.findDestination(p,profile,scanned.nameOverride,checkpoint)
            if (place.existing != null) {
                duplicate(id,entry,place.existing.uri,place.path.directory)
                return
            }
            entry=entry.copy(tree=tree,directory=place.path.directory,filename=place.path.filename)
            dao.save(entry)
        }
        val staged=File(directory(id),"book.cbz.part")
        val existingHash=entry.expectedHash
        if (existingHash==null || !staged.isFile || staged.digest(checkpoint)!=existingHash) {
            if (staged.exists()) guard(staged.delete(),Problem.STORAGE)
            var last=0L
            val hash=profile.write(source,staged,p,checkpoint) { page ->
                val now=System.nanoTime()
                if (now-last>500_000_000L || page == p.order.size) {
                    last=now
                    runBlocking { store.edit(id) { it.copy(page=page) } }
                }
            }
            entry=entry.copy(expectedHash=hash)
            dao.save(entry)
        }
        checkpoint()
        val published=Publisher(disk,profile).publish(staged,p,entry,checkpoint) { dao.save(it) }
        finish(published,p,checkpoint)
    }

    private suspend fun duplicate(id: String, entry: ArchiveArtifact, uri: String, name: String) {
        store.db.withTransaction {
            dao.save(entry.copy(finalUri=uri,directory=name))
            store.edit(id) { it.copy(work=Work.DONE,output=uri,keepSource=true,problem=Problem.ALREADY) }
        }
        // A matching identity doesn't prove that our input and every page of
        // the existing CBZ are identical. Keep even a staged import until the
        // user explicitly cleans it up.
    }

    private suspend fun finish(a: ArchiveArtifact, plan: ArchivePlan, checkpoint: () -> Unit) {
        val id=a.taskId
        check(a.finalUri!=null && a.expectedHash!=null)
        val verified=a.copy(verifiedAt=System.currentTimeMillis())
        val item=store.db.withTransaction {
            dao.save(verified)
            store.edit(id) {
                it.copy(work=if(!plan.retain) Work.CLEANING else Work.DONE,
                    page=plan.order.size,output=a.finalUri,keepSource=plan.retain,
                    problem=if(plan.retain) Problem.ATTACHMENTS else Problem.NONE)
            }
        }
        File(directory(id),"book.cbz.part").delete()
        if (item.work==Work.CLEANING) cleanup(item,verified,checkpoint)
    }

    private suspend fun cleanup(t: ArchiveTask,a: ArchiveArtifact,checkpoint: () -> Unit) {
        check(a.verifiedAt!=null && a.finalUri!=null && a.expectedHash!=null && t.output==a.finalUri)
        val file=File(directory(t.id),"source.zip")
        if (file.isFile) {
            val plan=load(a)
            guard(!plan.retain && !t.keepSource,Problem.CLEANUP)
            // A cleanup retry may be hours later. Never assume that the URI still
            // refers to the originally verified bytes.
            library(a.tree).read(a.finalUri).use {
                profiles.getValue(a.profile).verify(it,plan,a.expectedHash,checkpoint)
            }
            val hash=file.digest(checkpoint)
            guard(hash==t.sourceHash && hash==a.sourceHash && hash==plan.sourceHash,Problem.CHANGED)
            checkpoint()
            // Only the deterministic app-owned staging path is deleted. No
            // deleteDocument operation ever targets externalUri.
            guard(file.delete(),Problem.CLEANUP)
        }
        store.db.withTransaction {
            dao.save(a.copy(cleaned=true))
            store.edit(t.id) { it.copy(work=Work.DONE,transfer=Transfer.REMOVED,
                problem=if(it.keepSource) Problem.ATTACHMENTS else Problem.NONE) }
        }
    }
}
