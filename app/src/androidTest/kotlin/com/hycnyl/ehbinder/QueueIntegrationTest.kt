package com.hycnyl.ehbinder

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hycnyl.ehbinder.archive.*
import com.hycnyl.ehbinder.data.*
import com.hycnyl.ehbinder.engine.*
import com.hycnyl.ehbinder.site.*
import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import java.io.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Disposable emulator, no live account, network, credentials or user library. */
@RunWith(AndroidJUnit4::class)
class QueueIntegrationTest {
    private val test = InstrumentationRegistry.getInstrumentation()
    private val app = test.targetContext.applicationContext as BinderApp
    private val resolver get() = app.contentResolver
    private fun asset(name: String) = test.context.assets.open(name).use { it.readBytes() }
    private val images get() = listOf("01.jpg","02.webp","03.png").map { asset("pages/$it") }
    private val settings = app.settings
    private val simulated = object : Session {
        override fun header(url: String) = "ipb_member_id=42; ipb_pass_hash=example"
        override suspend fun store(url: String, cookie: String) {}
        override suspend fun clear() {}
        override fun flush() {}
    }
    private suspend fun disposableTree(): String {
        val value = settings.flow.first().tree
        check(Uri.parse(value).lastPathSegment == "primary:AaBinderTest") {
            "Use tools/instrument.py to grant an empty disposable test tree"
        }
        return value
    }
    private fun pipe(bytes: ByteArray): InputStream {
        val (read,write) = ParcelFileDescriptor.createPipe()
        kotlin.concurrent.thread {
            ParcelFileDescriptor.AutoCloseOutputStream(write).use { it.write(bytes) }
        }
        return ParcelFileDescriptor.AutoCloseInputStream(read)
    }

    @Test fun sharedLinkToVerifiedBookWithLostGrantAndProcessRestarts() = runBlocking(Dispatchers.IO) {
        val tree = disposableTree()
        val book = SafLibrary(resolver, tree)
        val posts = AtomicInteger()
        val gets = AtomicInteger()
        val input = Samples.create(File(app.cacheDir, "response.zip"), data=images).readBytes()
        val engine = MockEngine { r ->
            when (r.url.encodedPath) {
                "/api.php" -> respond("""{"gmetadata":[${Samples.raw()}]}""")
                "/archiver.php" -> if (r.method == HttpMethod.Post) {
                    assertEquals(1,posts.incrementAndGet())
                    respond("""<div id="continue"><a href="https://fixture.invalid/sample.zip">Download</a></div>""")
                } else respond(asset("archives.html").decodeToString())
                "/sample.zip" -> {
                    assertEquals(1,gets.incrementAndGet())
                    assertNull(r.headers[HttpHeaders.Cookie])
                    respond(input,headers=headersOf(HttpHeaders.ContentLength,input.size.toString()))
                }
                else -> error("Unexpected endpoint")
            }
        }
        HttpClient(engine).use { client ->
            val site = SiteClient(client,simulated,"Test")
            fun open(): Coordinator {
                val db = Room.databaseBuilder(app,BinderDatabase::class.java,"fixture.db").build()
                return Coordinator(app,TaskStore(db),site,settings,TransferEngine(client),AndroidVault()) { emptyMap() }
            }
            var q = open()
            q.recover()
            val shared = checkNotNull(GalleryRef.parse("Shared title\n" + Samples.ref.url))
            val p = site.preview(shared)
            assertEquals(0,posts.get())
            assertEquals("1200 GP",p.options.first().price)
            val additions = coroutineScope { (1..4).map { async { q.add(p,p.options.first(),true) } }.awaitAll() }
            assertEquals(1,additions.count { !it.existing })
            val id = additions.first().task.id
            suspend fun row() = checkNotNull(q.store.dao.find(id))
            suspend fun step(lane: Lane) {
                val next = checkNotNull(q.store.claim(lane)) { "No claimable task for $lane" }
                assertEquals(id,next.id)
                assertNull(q.store.claim(lane))
                q.execute(next)
            }
            step(Lane.DOWNLOAD)
            assertEquals(Order.GRANTED,row().order)
            assertFalse(checkNotNull(row().encryptedLink).contains("fixture.invalid"))
            q.store.db.close()
            q = open()
            q.recover()
            step(Lane.DOWNLOAD)
            assertEquals(Work.QUEUED,row().work)
            assertArrayEquals(input,q.source(id).readBytes())
            val export = book.create(book.root,"Export.zip",false)
            q.export(id,Uri.parse(export.uri))
            assertArrayEquals(input,book.read(export.uri).use { it.readBytes() })

            // The task still targets an unavailable tree. The valid grant remains
            // available for an explicit re-selection and processing-only retry.
            q.store.edit(id) { it.copy(target=tree+"-revoked") }
            step(Lane.PROCESS)
            assertEquals(Problem.PERMISSION,row().problem)
            assertTrue(q.source(id).isFile)
            q.processor.changeTarget(id,tree)
            step(Lane.PROCESS)
            assertEquals("Processing failed with ${row().problem}", Work.DONE,row().work)
            val verified = checkNotNull(q.store.dao.artifact(id))
            assertTrue(verified.cleaned)
            assertNotNull(verified.verifiedAt)
            assertFalse(q.source(id).exists())
            val uri = checkNotNull(verified.finalUri)
            assertEquals("1234567.cbz",verified.filename)
            ZipInputStream(book.read(uri)).use { zip ->
                images.forEach { expected ->
                    assertEquals(0,zip.nextEntry.method)
                    assertArrayEquals(expected,zip.readBytes())
                }
                assertEquals("ComicInfo.xml",zip.nextEntry.name)
                assertEquals("River", readComic(zip.readBytes().decodeToString()).penciller)
                assertEquals("gallery.json",zip.nextEntry.name)
                assertFalse(zip.readBytes().decodeToString().contains("fixture.invalid"))
                assertNull(zip.nextEntry)
            }
            // Restore exactly the journal left by a process death after provider
            // rename, before the verified URI and cleanup were recorded.
            q.source(id).writeBytes(input)
            q.store.dao.save(verified.copy(finalUri=null,verifiedAt=null,cleaned=false))
            q.store.edit(id) { it.copy(work=Work.WRITING,lane=Lane.PROCESS,output=null,transfer=Transfer.COMPLETE) }
            q.store.db.close()
            q = open()
            q.recover()
            step(Lane.PROCESS)
            assertEquals(uri,row().output)
            assertEquals(1,book.list(checkNotNull(verified.directoryUri)).size)
            assertFalse(q.source(id).exists())
            assertTrue(q.add(p,p.options.first(),true).existing)
            assertEquals(1,posts.get())
            assertEquals(1,gets.get())
            assertNull(q.store.claim(Lane.DOWNLOAD))
            q.store.db.close()

            // On reinstall the user's tree remains even if Room no longer
            // remembers the charge. Resolve that edition before any POST.
            val empty = TaskStore(Room.inMemoryDatabaseBuilder(app,BinderDatabase::class.java).build())
            q = Coordinator(app,empty,site,settings,TransferEngine(client),AndroidVault()) { emptyMap() }
            val fresh = q.add(p,p.options.first(),true).task
            q.execute(checkNotNull(empty.claim(Lane.DOWNLOAD)))
            val found = checkNotNull(empty.dao.find(fresh.id))
            assertEquals(Problem.ALREADY,found.problem)
            assertEquals(uri,found.output)
            assertNull(found.submittedAt)
            assertEquals(1,posts.get())
            assertEquals(1,gets.get())
            empty.db.close()
        }
    }

    @Test fun legacyStoredPipeWithoutAccountWaitsForReviewAndPreservesExternalFile() = runBlocking(Dispatchers.IO) {
        val tree = disposableTree()
        val library = SafLibrary(resolver,tree)
        val bytes = Samples.descriptor(images.first())
        val external = library.create(library.root,"Historical.zip",false)
        library.write(external.uri).use { it.write(bytes) }
        val store = TaskStore(Room.inMemoryDatabaseBuilder(app,BinderDatabase::class.java).build())
        val process = Processor(store,File(app.filesDir,"plans"),app.coordinator::folder,
            { link -> pipe(library.read(link).use { it.readBytes() }) },{ SafLibrary(resolver,it) })
        val local = process.addLocal(external.uri,"Historical.zip",-1,tree).task
        val id = local.id
        assertTrue(process.addLocal(external.uri,"Historical.zip",-1,tree).existing)
        process.stageTransient(local)
        suspend fun run() {
            val t=checkNotNull(store.claim(Lane.PROCESS))
            process.run(t,settings.flow.first())
            store.release(id)
        }
        store.edit(id) { it.copy(work = Work.QUEUED) }
        run()
        assertEquals(Work.REVIEW,store.dao.find(id)?.work)
        process.approve(id,listOf(0),emptyList(),"Historical")
        assertTrue(checkNotNull(process.plan(id)).confirmed)
        run()
        val result = checkNotNull(store.dao.find(id))
        assertEquals(Work.DONE,result.work)
        assertArrayEquals(bytes,library.read(external.uri).use { it.readBytes() })
        ZipInputStream(library.read(checkNotNull(result.output))).use { zip ->
            assertEquals("00000001.jpg",zip.nextEntry.name)
            assertArrayEquals(images.first(),zip.readBytes())
        }
        store.db.close()
    }

    @Test fun reselectingRepairedZipRetainsOldCopyAndVerifiesRebuiltBook() = runBlocking(Dispatchers.IO) {
        val tree = disposableTree()
        val library = SafLibrary(resolver,tree)
        val doc = library.create(library.root,"Repair.zip",false)
        val broken = byteArrayOf(1,2,3,4)
        library.write(doc.uri).use { it.write(broken) }
        val store = TaskStore(Room.inMemoryDatabaseBuilder(app,BinderDatabase::class.java).build())
        HttpClient(MockEngine { error("Local import attempted network access") }).use { client ->
            val q = Coordinator(app,store,SiteClient(client,simulated,"Test"),settings,TransferEngine(client),AndroidVault()) { emptyMap() }
            suspend fun add() = q.processor.addLocal(doc.uri,doc.name,-1,tree)
            suspend fun process(id: String): ArchiveTask {
                val claim=checkNotNull(store.claim(Lane.PROCESS))
                assertEquals(id,claim.id)
                q.execute(claim)
                return checkNotNull(store.dao.find(id))
            }
            val first=add().task
            q.startWork(first.id)
            val rejected=process(first.id)
            assertEquals(Work.FAILED,rejected.work)
            assertTrue(rejected.ready)
            assertTrue(add().existing)
            val repaired=Samples.create(File(app.cacheDir,"repaired.zip"),data=images).readBytes()
            library.write(doc.uri).use { it.write(repaired) }
            val next=add()
            assertFalse(next.existing)
            assertNotEquals(first.id,next.task.id)
            assertTrue(checkNotNull(store.dao.find(first.id)).hidden)
            assertArrayEquals(broken,q.source(first.id).readBytes())
            val id=next.task.id
            q.startWork(id)
            assertEquals(Work.REVIEW,process(id).work)
            q.processor.approve(id,listOf(0,1,2),emptyList(),"Repaired")
            val result=process(id)
            assertEquals(Work.DONE,result.work)
            assertTrue(add().existing)
            assertArrayEquals(repaired,library.read(doc.uri).use { it.readBytes() })
            assertTrue(library.read(checkNotNull(result.output)).use { it.read()==0x50 })
            store.db.close()
        }
    }

    @Test fun delayedMetadataOnlyResumesProcessingAndDownloadOnlyKeepsItsZip() = runBlocking(Dispatchers.IO) {
        val tree = disposableTree()
        val source = Samples.create(File(app.cacheDir,"delayed.zip"),data=images).readBytes()
        val posts=AtomicInteger()
        val downloads=AtomicInteger()
        val records=AtomicInteger()
        val mock=MockEngine { request ->
            when (request.url.encodedPath) {
                "/archiver.php" -> if (request.method==HttpMethod.Post) {
                    posts.incrementAndGet()
                    respond("""<div id="continue"><a href="https://fixture.invalid/delayed.zip">Ready</a></div>""")
                } else respond(asset("archives.html").decodeToString())
                "/delayed.zip" -> {
                    downloads.incrementAndGet()
                    respond(source,headers=headersOf(HttpHeaders.ContentLength,source.size.toString()))
                }
                "/api.php" -> {
                    records.incrementAndGet()
                    respond("""{"gmetadata":[{"gid":60101,"title":"Delayed Metadata","filecount":3},{"gid":60102,"title":"Keep Local","filecount":3}]}""")
                }
                else -> error("Unexpected endpoint")
            }
        }
        HttpClient(mock).use { http ->
            val site=SiteClient(http,simulated,"Test")
            val store=TaskStore(Room.inMemoryDatabaseBuilder(app,BinderDatabase::class.java).build())
            val q=Coordinator(app,store,site,settings,TransferEngine(http),AndroidVault()) { emptyMap() }
            suspend fun step(lane: Lane) = q.execute(checkNotNull(store.claim(lane)))
            val ref=Samples.ref.copy(gid=60101)
            val p=site.preview(ref).copy(metadata=null)
            val id=q.add(p,p.options.first(),true).task.id
            step(Lane.DOWNLOAD)
            step(Lane.DOWNLOAD)
            assertEquals(Metadata.FAILED,store.dao.find(id)?.metadata)
            assertNull(store.claim(Lane.PROCESS))
            assertArrayEquals(source,q.source(id).readBytes())
            q.retry(id)
            step(Lane.DOWNLOAD)
            assertEquals(Metadata.READY,store.dao.find(id)?.metadata)
            assertNull(store.claim(Lane.DOWNLOAD))
            step(Lane.PROCESS)
            assertEquals(Work.DONE,store.dao.find(id)?.work)
            assertEquals(tree,store.dao.find(id)?.target)
            assertEquals(1,posts.get())
            assertEquals(1,downloads.get())
            val second=site.preview(ref.copy(gid=60102))
            val other=q.add(second,second.options.first(),false).task.id
            step(Lane.DOWNLOAD)
            step(Lane.DOWNLOAD)
            assertNull(store.claim(Lane.PROCESS))
            assertEquals(Work.NONE,store.dao.find(other)?.work)
            assertArrayEquals(source,q.source(other).readBytes())
            q.startWork(other)
            step(Lane.PROCESS)
            assertEquals(Work.DONE,store.dao.find(other)?.work)
            assertEquals(2,posts.get())
            assertEquals(2,downloads.get())
            assertEquals(3,records.get())
            store.db.close()
        }
    }

    @Test fun interruptedSubmissionCanOnlyBeChecked() = runBlocking(Dispatchers.IO) {
        val store = TaskStore(Room.inMemoryDatabaseBuilder(app,BinderDatabase::class.java).build())
        val task = ArchiveTask(key="test",order=Order.SUBMITTING,lane=Lane.DOWNLOAD,submittedAt=1)
        store.dao.save(task)
        HttpClient(MockEngine { error("Recovery must not access the network") }).use { client ->
            val q = Coordinator(app,store,SiteClient(client,simulated,"Test"),settings,TransferEngine(client),AndroidVault()) { emptyMap() }
            q.recover()
            assertEquals(Order.UNKNOWN,store.dao.find(task.id)?.order)
            assertNull(store.claim(Lane.DOWNLOAD))
            q.retry(task.id)
            assertEquals(Order.VERIFY,store.claim(Lane.DOWNLOAD)?.order)
            store.db.close()
        }
    }
}
