package com.hycnyl.ehbinder.archive

import com.hycnyl.ehbinder.engine.*
import com.hycnyl.ehbinder.site.*
import java.io.*
import java.util.*
import java.util.zip.*
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.rules.TemporaryFolder

class ArchiveTest {
    @get:Rule val temp=TemporaryFolder()
    private fun file(name: String) = File(temp.root,name)
    private fun normal(n: Int=3): Pair<File,ArchivePlan> {
        val input=Samples.create(file("input.zip"))
        return input to Scanner.analyze(input, SourceInfo("input.zip",Samples.ref,Samples.raw(n),"org"))
    }
    private fun output(input: File, plan: ArchivePlan, target: File = file("result.cbz")): File {
        val hash=MihonCbz.write(input,target,plan,{},{})
        val pipe = object : FilterInputStream(target.inputStream()) {
            override fun markSupported() = false
            override fun available() = 0
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b,off,minOf(31,len))
        }
        pipe.use { MihonCbz.verify(it,plan,hash) {} }
        return target
    }

    @Test fun exportsReaderSample() {
        val (source,plan)=normal()
        Assert.assertFalse(plan.needsReview)
        Assert.assertEquals(Samples.names,plan.pages.map { it.entry })
        val destination=MihonCbz.destination(plan)
        Assert.assertEquals("1234567-Binder Sample",destination.directory)
        Assert.assertEquals("1234567.cbz",destination.filename)
        val dir = File("build/reader-sample/local",destination.directory).apply { mkdirs() }
        val created=output(source,plan)
        created.copyTo(File(dir,destination.filename),overwrite = true)
        ZipFile(created).use { zip ->
            val entries=zip.entries().asSequence().toList()
            Assert.assertEquals(listOf("00000001.jpg","00000002.webp","00000003.png",XML_NAME,JSON_NAME),entries.map { it.name })
            for ((i,entry) in entries.withIndex()) {
                Assert.assertEquals(0,entry.method)
                Assert.assertEquals(entry.size,entry.compressedSize)
                if (i<3) Assert.assertArrayEquals(Samples.pages[i],zip.getInputStream(entry).readBytes())
            }
            val text=zip.readTextChecked(entries[3])
            val info=readComic(text)
            Assert.assertEquals("Binder Sample",info.series)
            Assert.assertEquals("見本",info.alternate)
            Assert.assertEquals("River",info.penciller)
            Assert.assertNull(info.writer)
            Assert.assertEquals("Manga",info.genre)
            Assert.assertEquals("Sam",info.characters)
            Assert.assertTrue("group:Studio" in info.tags!!)
            Assert.assertFalse(text.contains("v2.0"))
            Assert.assertEquals(Samples.ref.url,info.web)
            Assert.assertEquals("en",info.language)
            val raw=codec.parseToJsonElement(zip.readTextChecked(entries[4])).jsonObject
            Assert.assertEquals(Samples.raw(),raw["gallery"])
            Assert.assertEquals(3,raw["pages"]!!.jsonArray.size)
        }
        val imported=Scanner.analyze(created,SourceInfo("book.cbz"))
        Assert.assertEquals(plan.ref,imported.ref)
        Assert.assertTrue(imported.complete)
        Assert.assertEquals(Samples.names,imported.pages.map { it.original })
    }

    @Test fun sparsePagesRequireConfirmationAndPreserveDeclaredCount() {
        val f=Samples.create(file("a.zip"),listOf("1.jpg","2.jpg","5.jpg"))
        val p=Scanner.analyze(f,SourceInfo("a.zip",Samples.ref,Samples.raw(5),"res"))
        Assert.assertTrue(p.needsReview && p.retain)
        Assert.assertTrue(runCatching { output(f,p) }.isFailure)
        Assert.assertEquals("00000003.png",p.approve(p.order).outputName(2))
        val reviewed=p.approve(p.order,listOf(1,2,5))
        Assert.assertEquals("00000005.png",reviewed.outputName(2))
        val saved=codec.decodeFromString<ArchivePlan>(codec.encodeToString(reviewed))
        ZipFile(output(f,saved)).use { zip ->
            Assert.assertEquals(3,readComic(zip.readTextChecked(zip.getEntry(XML_NAME))).pageCount)
            val record=codec.parseToJsonElement(zip.readTextChecked(zip.getEntry(JSON_NAME))).jsonObject
            Assert.assertEquals("5",record["gallery"]!!.jsonObject.field("filecount"))
            Assert.assertEquals("3",record["archive"]!!.jsonObject.field("actualPageCount"))
            Assert.assertEquals("5",record["pages"]!!.jsonArray.last().jsonObject.field("sitePage"))
        }
    }

    @Test fun descriptorAndOfflineTitle() {
        val old=Samples.descriptor()
        val f=file("legacy.cbz").apply { writeBytes(old) }
        Assert.assertEquals(8,old[6].toInt() and 8)
        val p=Scanner.analyze(f,SourceInfo("A:/Book?.cbz"))
        Assert.assertTrue(p.needsReview)
        val confirmed=p.approve(p.order)
        Assert.assertEquals(Destination("A__Book_","A__Book_.cbz"),MihonCbz.destination(confirmed))
        val out=output(f,confirmed)
        Assert.assertEquals(0,out.readBytes()[6].toInt() and 8)
        Assert.assertArrayEquals(old,f.readBytes())
    }

    @Test fun attachmentsDuplicatesAndHiddenForks() {
        val f=Samples.create(file("dup.zip"),listOf("001_x.jpg","001_y.png","003_z.png"),
            extras=mapOf("notes.pdf" to "extra".toByteArray(), "__MACOSX/._001_x.jpg" to byteArrayOf(1)))
        val p=Scanner.analyze(f,SourceInfo("dup.zip"))
        Assert.assertTrue(p.needsReview && p.retain && Issue.DUPLICATE_NUMBER in p.issues)
        Assert.assertEquals(listOf("notes.pdf"),p.extras)
        Assert.assertTrue(runCatching { p.approve(listOf(0,0,2)) }.isFailure)
        Assert.assertEquals("00000001.png",p.approve(listOf(2,0,1)).outputName(0))
    }
    @Test fun detectsTruncatedOrDisguisedImages() {
        val f=Samples.create(file("broken.zip"),listOf("x.png"),listOf(byteArrayOf(1,2,3)))
        Assert.assertThrows(Halt::class.java) { Scanner.analyze(f,SourceInfo("broken.zip")) }
    }
    @Test fun naturalOrderStablePrefixAndAsciiNaming() {
        fun result(vararg names:String) = PageOrder.analyze(names.map { Page(it,"jpg",1,1,"hash") },names.size)
        Assert.assertEquals("shared-position",result("page_2_a.png","page_1_a.png").basis)
        Assert.assertTrue(Issue.AMBIGUOUS in result("cover.png","2.png","3.png").issues)
        Assert.assertEquals("n2.jpg",result("n10.jpg","n2.jpg","front.jpg").pages[1].entry)
        val old=Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar"))
            Assert.assertEquals("00000001.jpg",normal().second.outputName(0))
        } finally { Locale.setDefault(old) }
    }
    @Test fun incompatiblePageMapsRequireReviewAndCannotInventSiteNumbers() {
        fun sequence(vararg known: Int?) = PageOrder.analyze(known.mapIndexed { i,n ->
            Page("00${i+1}_page.jpg","jpg",1,1,"image",sitePage=n)
        },known.size)
        val reversed=sequence(3,2,1)
        Assert.assertTrue(Issue.CONFLICT in reversed.issues)
        Assert.assertEquals("001_page.jpg",reversed.pages.first().entry)
        Assert.assertTrue(reversed.pages.all { it.sitePage==null })
        Assert.assertTrue(Issue.DUPLICATE_NUMBER in sequence(1,1,3).issues)
        Assert.assertTrue(Issue.AMBIGUOUS in sequence(1,null,3).issues)
        Assert.assertTrue(Issue.CONFLICT in sequence(1,2,50).issues)
        val known=sequence(1,2,3)
        Assert.assertEquals("gallery.json",known.basis)
        Assert.assertTrue(known.issues.isEmpty())
    }

    @Test fun rejectsTruncatedCentralDirectoryAndChangedSource() {
        val (f,p)=normal()
        val out=output(f,p)
        val altered=out.readBytes().dropLast(10).toByteArray()
        Assert.assertThrows(Halt::class.java) { MihonCbz.verify(altered.inputStream(),p,out.digest()){} }
        Samples.create(f,data=Samples.pages.reversed())
        Assert.assertThrows(Halt::class.java) { output(f,p,file("other.cbz")) }
    }
    @Test fun rejectsXmlEntitiesAndDoesNotEmbedCredentials() {
        Assert.assertTrue(runCatching { readComic("""<!DOCTYPE a><ComicInfo/>""") }.isFailure)
        val (_,plan)=normal()
        val malicious=JsonObject(plan.gallery + mapOf("cookie" to JsonPrimitive("sensitive"),
            "downloadUrl" to JsonPrimitive("https://example.org/?start=1")))
        val data=galleryBytes(plan.copy(gallery=malicious)).decodeToString()
        Assert.assertFalse("sensitive" in data || "start=1" in data)
    }

    @Test fun mergeEmbeddedDetailsWithoutChangingRawGdata() {
        val raw = Samples.raw()
        val old = """{"schemaVersion":1,"source":{"gid":1234567,"archiveVersion":"org"},"gallery":$raw}"""
        val xml = """<ComicInfo><Series>Binder Sample</Series><Writer>Pen</Writer><Tags>other:extra</Tags></ComicInfo>"""
        val zip = Samples.create(file("input.zip"),extras=mapOf(XML_NAME to xml.toByteArray(),JSON_NAME to old.toByteArray()))
        val plan = Scanner.analyze(zip,SourceInfo("input.zip"))
        Assert.assertFalse(plan.needsReview)
        Assert.assertEquals(raw,plan.gallery)
        val info=readComic(comicBytes(plan).decodeToString())
        Assert.assertEquals("Pen",info.writer)
        Assert.assertEquals("River",info.penciller)
        Assert.assertTrue("other:extra" in info.tags!!)
        Assert.assertEquals(raw,codec.parseToJsonElement(galleryBytes(plan).decodeToString()).jsonObject["gallery"])
        val result=output(zip,plan)
        ZipFile(result).use { z -> Assert.assertEquals(5,z.size()) }
    }

    @Test fun conflictingLocalIdentitiesAreHeldAndNeverMixed() {
        val xml="""<ComicInfo><Writer>Other</Writer><Web>https://e-hentai.org/g/22222/abcdef1234/</Web></ComicInfo>"""
        val zip = Samples.create(file("source.zip"), extras=mapOf(XML_NAME to xml.toByteArray()))
        val plan = Scanner.analyze(zip,SourceInfo("source.zip",Samples.ref,Samples.raw()))
        Assert.assertTrue(plan.needsReview && plan.retain)
        Assert.assertTrue("GID 22222" in plan.conflicts)
        Assert.assertEquals(Samples.ref,plan.ref)
        Assert.assertNull(readComic(comicBytes(plan.approve(plan.order)).decodeToString()).writer)
    }
}
