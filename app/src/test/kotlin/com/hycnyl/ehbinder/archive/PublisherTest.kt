package com.hycnyl.ehbinder.archive

import com.hycnyl.ehbinder.engine.*
import com.hycnyl.ehbinder.data.*
import java.io.*
import kotlinx.coroutines.*
import org.junit.*
import org.junit.rules.TemporaryFolder

class PublisherTest {
    @get:Rule val root=TemporaryFolder()
    private lateinit var plan: ArchivePlan
    private lateinit var out: File
    private lateinit var original: File
    private lateinit var disk: Local
    private lateinit var record: ArchiveArtifact
    private lateinit var hash: String

    private class Local(val dir: File): Library {
        var supports=true
        var permission=true
        var space = Long.MAX_VALUE
        var cut: String? = null
        var writes=0
        override val root=dir.path
        private fun File.doc() = Document(path,name,isDirectory,supports,length())
        override fun list(parent: String): List<Document> {
            if (!permission) throw SecurityException()
            return File(parent).listFiles().orEmpty().map { it.doc() }
        }
        override fun create(parent: String, name: String, directory: Boolean): Document {
            val f=File(parent,name)
            check(if(directory) f.mkdir() else f.createNewFile())
            return f.doc()
        }
        override fun rename(doc: Document, name: String): Document {
            if (cut=="before") throw CancellationException()
            val old=File(doc.uri)
            val renamed=File(old.parentFile,name)
            check(!renamed.exists() && old.renameTo(renamed))
            if (cut=="after") throw CancellationException()
            return renamed.doc()
        }
        override fun delete(doc: Document) = File(doc.uri).delete()
        override fun available() = space
        override fun read(uri: String) = File(uri).inputStream()
        override fun write(uri: String): OutputStream {
            writes++
            val out=File(uri).outputStream()
            if (cut!="copy") return out
            return object : FilterOutputStream(out) {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    this.out.write(b,off,minOf(len,41))
                    throw CancellationException()
                }
            }
        }
    }
    @Before fun setup() {
        disk=Local(root.newFolder("local"))
        original=Samples.create(File(root.root,"origin.zip"))
        plan=Scanner.analyze(original,SourceInfo("origin.zip",Samples.ref,Samples.raw(),"org"))
        out=File(root.root,"out.cbz")
        hash=MihonCbz.write(original,out,plan,{},{})
        val path=disk.findDestination(plan,MihonCbz,""){}.path
        record=ArchiveArtifact("task",disk.root,plan.gid,plan.version,plan.profile,path.directory,path.filename,"plan","planhash",plan.sourceHash,hash)
    }
    private suspend fun publish() {
        record=Publisher(disk,MihonCbz).publish(out,plan,record,{}) { record=it }
    }
    private suspend fun recovery(cut: String) {
        disk.cut=cut
        Assert.assertTrue(runCatching { publish() }.exceptionOrNull() is CancellationException)
        Assert.assertEquals(plan.sourceHash,original.digest())
        val writes=disk.writes
        disk.cut=null
        publish()
        val target=File(checkNotNull(record.finalUri))
        Assert.assertEquals(hash,target.digest())
        Assert.assertEquals(1,disk.dir.walk().count { it.extension=="cbz" })
        Assert.assertEquals(0,disk.dir.walk().count { it.extension=="part" })
        if (cut!="copy") Assert.assertEquals(writes,disk.writes)
        val before = disk.writes
        publish()
        Assert.assertEquals(before,disk.writes)
        Assert.assertEquals(plan.sourceHash,original.digest())
    }
    @Test fun restartBeforePublish() = runBlocking { recovery("before") }
    @Test fun restartAfterRenameBeforeJournal() = runBlocking { recovery("after") }
    @Test fun noRenameProviderRecoversPrefix() = runBlocking { disk.supports=false; recovery("copy") }
    @Test fun neverReplacesUnrelatedFile() = runBlocking {
        disk.supports=false
        disk.cut="copy"
        runCatching { publish() }
        val file=File(checkNotNull(record.finalUri))
        file.writeText("different user file")
        disk.cut=null
        Assert.assertTrue(runCatching { publish() }.isFailure)
        Assert.assertEquals("different user file",file.readText())
        Assert.assertEquals(plan.sourceHash,original.digest())
    }
    @Test fun lossOfPermissionAndSpace() = runBlocking {
        disk.permission=false
        Assert.assertTrue(runCatching { publish() }.exceptionOrNull() is SecurityException)
        disk.permission=true
        disk.space=1
        Assert.assertEquals(Problem.NO_SPACE,(runCatching { publish() }.exceptionOrNull() as Halt).reason)
        Assert.assertEquals(0,disk.writes)
        Assert.assertEquals(plan.sourceHash,original.digest())
        disk.space=Long.MAX_VALUE
        publish()
        Assert.assertEquals(hash,File(checkNotNull(record.finalUri)).digest())
    }
    @Test fun variantsAndTitleStability() = runBlocking {
        publish()
        Assert.assertEquals(record.finalUri,disk.findEdition(1234567,"org"){}?.uri)
        Assert.assertNull(disk.findEdition(1234567,"res"){})
        Assert.assertNull(disk.findEdition(7654321,"org"){})
        val known=disk.findDestination(plan.copy(title="New title"),MihonCbz,""){}
        Assert.assertEquals(record.finalUri,known.existing?.uri)
        val variant=disk.findDestination(plan.copy(version="res"),MihonCbz,""){}
        Assert.assertNotEquals(record.directory,variant.path.directory)
        Assert.assertEquals(record.filename,variant.path.filename)
        val new=disk.findDestination(plan.copy(gid=555),MihonCbz,""){}
        Assert.assertEquals("555-Binder Sample",new.path.directory)
    }
}
