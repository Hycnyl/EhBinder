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
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.close
import java.io.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.jsonObject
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

    @Test fun pauseRecoverChangeNetworkAndRenewLinkWithoutSecondOrder() = runBlocking(Dispatchers.IO) {
        disposableTree()
        val ref = GalleryRef(Site.E, 812311, "012345abcd")
        val bytes = Samples.create(File(app.cacheDir,"large.zip"),listOf("1.jpg"),
            listOf(kotlin.random.Random(123).nextBytes(512 * 1024))).readBytes()
        val saved = 220_000
        val posts = AtomicInteger()
        val oldGets = AtomicInteger()
        val checks = AtomicInteger()
        val data = ByteChannel(autoFlush = true)
        val engine = MockEngine { r ->
            when (r.url.encodedPath) {
                "/archiver.php" -> when {
                    r.method == HttpMethod.Post -> {
                        assertEquals(1, posts.incrementAndGet())
                        respond("""<div id="continue"><a href="https://fixture.invalid/old.zip">Download</a></div>""")
                    }
                    posts.get() == 0 -> respond(asset("archives.html").decodeToString())
                    else -> {
                        checks.incrementAndGet()
                        respond("""<div id="continue"><a href="https://fixture.invalid/renewed.zip">Download</a></div>""")
                    }
                }
                "/old.zip" -> if (oldGets.incrementAndGet() == 1) {
                    respond(data, headers=headersOf("Content-Length",bytes.size.toString()))
                } else {
                    assertEquals("bytes=${saved-65536}-",r.headers["Range"])
                    respond("",HttpStatusCode.Forbidden)
                }
                "/renewed.zip" -> {
                    val start = saved - 65536
                    assertEquals("bytes=$start-",r.headers["Range"])
                    assertNull(r.headers["If-Range"])
                    respond(bytes.copyOfRange(start,bytes.size),HttpStatusCode.PartialContent,
                        headersOf("Content-Range","bytes $start-${bytes.lastIndex}/${bytes.size}"))
                }
                else -> error("Unexpected endpoint")
            }
        }
        HttpClient(engine).use { client ->
            val site = SiteClient(client,simulated,"Test")
            fun open(): Coordinator {
                val db = Room.databaseBuilder(app,BinderDatabase::class.java,"partial.db").build()
                return Coordinator(app,TaskStore(db),site,settings,TransferEngine(client),AndroidVault()) { emptyMap() }
            }
            var q = open()
            val options = site.quotes(ref).first
            val id = q.add(Preview(ref,site.account(),options,null,null),options.first(),false).task.id
            suspend fun row() = checkNotNull(q.store.dao.find(id))
            suspend fun step() = q.execute(checkNotNull(q.store.claim(Lane.DOWNLOAD)))
            step()
            val part = File(q.folder(id),"source.zip.part")
            val worker = launch { step() }
            withTimeout(15_000) {
                data.writeFully(bytes,0,saved)
                data.flush()
                while (part.length() != saved.toLong()) delay(20)
                // The connection is stalled. Pause must release the worker without
                // waiting for the HTTP timeout or the producer to close.
                q.pause(id)
                worker.join()
            }
            data.close()
            assertTrue(row().paused)
            assertEquals(saved.toLong(),row().bytes)
            assertEquals(Lane.IDLE,row().lane)
            assertNull(q.store.claim(Lane.DOWNLOAD))

            // Journal from before the last disk write, as after process death.
            q.store.edit(id) { it.copy(lane=Lane.DOWNLOAD,transfer=Transfer.RUNNING,paused=false,bytes=12,speed=200) }
            q.store.db.close()
            q = open()
            q.recover()
            assertEquals(saved.toLong(),row().bytes)
            assertEquals(0L,row().speed)
            step()
            assertEquals(Problem.EXPIRED,row().problem)
            assertNotNull(row().encryptedLink)
            assertArrayEquals(bytes.copyOf(saved),part.readBytes())
            q.retryLink(id)
            step()
            assertEquals(Order.UNKNOWN,row().order)
            q.retry(id)
            step()
            assertEquals(Order.GRANTED,row().order)
            step()
            assertEquals(Transfer.COMPLETE,row().transfer)
            assertEquals(bytes.size.toLong(),row().bytes)
            assertArrayEquals(bytes,q.source(id).readBytes())
            assertFalse(part.exists())
            assertNull(row().encryptedLink)
            assertEquals(3,oldGets.get())
            assertEquals(1,posts.get())
            assertEquals(1,checks.get())
            q.deleteSource(id)
            q.store.db.close()
        }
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
            assertTrue(attempt { q.deleteSource(first.id) }.isFailure)
            assertTrue(q.source(first.id).exists())
            val backup=library.create(library.root,"Backup.zip",false)
            q.export(first.id,Uri.parse(backup.uri))
            q.deleteSource(first.id,Uri.parse(backup.uri))
            assertFalse(q.source(first.id).exists())
            assertArrayEquals(broken,library.read(backup.uri).use { it.readBytes() })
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
                    respond("""{"gmetadata":[{"gid":60101,"title":"Delayed Metadata","filecount":3},{"gid":60102,"title":"Delayed Metadata","filecount":3}]}""")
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
            // Same title, source bytes and edition. Both GIDs must keep their
            // own path and their own metadata, even in the same library.
            assertNotEquals(store.dao.find(id)?.output,store.dao.find(other)?.output)
            val book=SafLibrary(resolver,tree)
            for ((taskId,gid) in listOf(id to 60101L,other to 60102L)) {
                val artifact=checkNotNull(store.dao.artifact(taskId))
                assertEquals("$gid-Delayed Metadata",artifact.directory)
                assertEquals("$gid.cbz",artifact.filename)
                assertNotNull(artifact.verifiedAt)
                ZipInputStream(book.read(checkNotNull(artifact.finalUri))).use { zip ->
                    repeat(4) { assertNotNull(zip.nextEntry) }
                    assertEquals(JSON_NAME,zip.nextEntry.name)
                    val json=codec.parseToJsonElement(zip.readBytes().decodeToString()).jsonObject
                    assertEquals(gid.toString(),json.getValue("source").jsonObject.field("gid"))
                    assertEquals(gid.toString(),json.getValue("gallery").jsonObject.field("gid"))
                }
            }
            assertEquals(2,posts.get())
            assertEquals(2,downloads.get())
            assertEquals(3,records.get())
            store.db.close()
        }
    }

    @Test fun isolatedAndroidCookieJarBridgesBothSignInPathsAndSignsOut() = runBlocking(Dispatchers.IO) {
        disposableTree()
        val session=withContext(Dispatchers.Main) { WebSession() }
        // This runner uses a fresh app sandbox. No external requests can leave
        // the MockEngine and no real account or pre-existing session is used.
        check(session.account()==null)
        val logins=AtomicInteger()
        val mock=MockEngine { request ->
            if (request.method==HttpMethod.Post) {
                assertEquals(LOGIN+"&CODE=01",request.url.toString())
                logins.incrementAndGet()
                respond("",HttpStatusCode.Found,headersOf(HttpHeaders.SetCookie,listOf(
                    "ipb_member_id=42; Domain=.e-hentai.org; Path=/; Secure; HttpOnly",
                    "ipb_pass_hash=fixture; Domain=.e-hentai.org; Path=/; Secure; HttpOnly",
                )))
            } else when (request.url.encodedPath) {
                "/" -> respond("""<div id="userlinks"><a href="/user">Profile</a></div>""")
                "/user" -> respond("""<table><tr class="row1"><td><div>Binder Test</div><div><img src="/avatar.png"></div></td></tr></table>""")
                "/exchange.php" -> respond("Available: 10.5 kGP Available: 89 Credits")
                "/home.php" -> respond("""<div class="homebox"><strong>42</strong><strong>1,200</strong><strong>5</strong></div>""")
                "/news.php","/uconfig.php" -> respond("settings")
                else -> error("Unexpected login request")
            }
        }
        HttpClient(mock) { followRedirects=false }.use { http ->
            val client=SiteClient(http,session,"Test")
            try {
                client.signIn("Binder Test","fixture")
                assertEquals("member:42".sha256(),client.account())
                val details=client.details()
                assertEquals("Binder Test",details.profile?.displayName)
                assertEquals("$FORUMS/avatar.png",details.profile?.avatar)
                assertEquals(Funds(10500,89),details.funds)
                assertEquals(Limits(42,1200,5),details.limits)
                val jar=android.webkit.CookieManager.getInstance()
                for (site in Site.entries) {
                    val browser=jar.getCookie(site.origin+"/uconfig.php").orEmpty()
                    assertEquals("42",cookieMap(browser)["ipb_member_id"])
                }
                assertNull(session.header("https://fixture.invalid"))
                client.cookieLogin("43","changed","sample")
                assertEquals("member:43".sha256(),client.account())
                assertEquals("sample",cookieMap(session.header(Site.EX.origin).orEmpty())["igneous"])
                assertFalse(cookieMap(session.header(Site.E.origin).orEmpty()).containsKey("igneous"))
                assertEquals(1,logins.get())
            } finally { client.logout() }
            assertNull(session.account())
            assertTrue(Site.entries.none { "ipb_member_id" in session.header(it.origin).orEmpty() })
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
