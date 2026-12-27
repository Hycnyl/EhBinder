package com.hycnyl.ehbinder.engine

import com.hycnyl.ehbinder.data.*
import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import java.io.*
import java.util.zip.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.rules.TemporaryFolder

class TransferTest {
    @get:Rule val temp = TemporaryFolder()
    private val archive = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { zip ->
            zip.putNextEntry(ZipEntry("test.png"))
            zip.write(ByteArray(1500) { it.toByte() })
            zip.closeEntry()
        }
    }.toByteArray()
    private val address = "https://e-hentai.org/test"
    private val tag = "\"archive_1\""
    private val total = archive.size.toLong()
    private val part get() = File(temp.root,"source.zip.part")
    private val request = SourceRequest(address,tag,total)
    private fun receive(engine: MockEngine, r: SourceRequest = request): File = runBlocking {
        HttpClient(engine) { followRedirects = false }.use { http ->
            TransferEngine(http).download(r,temp.root) {}
        }
    }

    @Test fun resumesOnlyProvenRange() {
        part.writeBytes(archive.copyOfRange(0,40))
        val result = receive(MockEngine { r ->
            Assert.assertEquals("bytes=40-",r.headers["Range"])
            Assert.assertEquals(tag,r.headers["If-Range"])
            respond(archive.copyOfRange(40,archive.size),HttpStatusCode.PartialContent,headersOf(
                "ETag" to listOf(tag),"Content-Range" to listOf("bytes 40-${total-1}/$total")))
        })
        Assert.assertArrayEquals(archive,result.readBytes())
        Assert.assertFalse(part.exists())
    }
    @Test fun restartsInsteadOfAppendingWhenServerReturnsFullBody() {
        part.writeText("old data")
        val result = receive(MockEngine { respond(archive) })
        Assert.assertArrayEquals(archive,result.readBytes())
    }
    @Test fun wrongRangeTriggersCleanGet() {
        part.writeBytes(archive.copyOfRange(0,40))
        var count=0
        val result = receive(MockEngine { r ->
            if (++count == 1) respond(archive,HttpStatusCode.PartialContent,headersOf(
                "ETag" to listOf(tag),"Content-Range" to listOf("bytes 0-${total-1}/$total")))
            else { Assert.assertNull(r.headers["Range"]); respond(archive) }
        })
        Assert.assertEquals(2,count)
        Assert.assertArrayEquals(archive,result.readBytes())
    }
    @Test fun changedEntityResetsAndCrossOriginDoesNotInheritCookies() {
        part.writeText("other")
        var count = 0
        val result = receive(MockEngine { r ->
            when (++count) {
                1 -> {
                    Assert.assertEquals("site",r.headers["Cookie"])
                    respond("",HttpStatusCode.Found,headersOf("Location","https://cdn.example.org/archive"))
                }
                2 -> {
                    Assert.assertNull(r.headers["Cookie"])
                    respond(archive,HttpStatusCode.PartialContent,headersOf("ETag" to listOf("\"changed\""),
                        "Content-Range" to listOf("bytes 5-${total-1}/$total")))
                }
                else -> { Assert.assertNull(r.headers["Range"]); respond(archive) }
            }
        }, request.copy(headers = { if (it == address) mapOf("Cookie" to "site") else emptyMap() }))
        Assert.assertEquals(3,count)
        Assert.assertArrayEquals(archive,result.readBytes())
    }
    @Test fun rejectsLoginPageAndTruncation() {
        listOf(MockEngine { respond("<html>Sign in</html>",headers = headersOf("Content-Type","text/html")) },
            MockEngine { respond(archive.copyOfRange(0,100)) }, MockEngine { respond("error disguised as zip") }
        ).forEach { mock ->
            Assert.assertTrue(runCatching { receive(mock) }.isFailure)
            Assert.assertFalse(File(temp.root,"source.zip").exists())
        }
    }
    @Test fun completeZipRecoveredWithoutGet() {
        part.writeBytes(archive)
        val result = receive(MockEngine { error("GET must not be repeated") })
        Assert.assertArrayEquals(archive,result.readBytes())
    }
}
