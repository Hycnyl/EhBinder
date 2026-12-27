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
            TransferEngine(http) {}.download(r,temp.root) {}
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
    private fun rejected(mock: MockEngine, why: Problem = Problem.RANGE, r: SourceRequest = request) {
        val saved = part.readBytes()
        val error = Assert.assertThrows(Halt::class.java) { receive(mock,r) }
        Assert.assertEquals(why,error.reason)
        Assert.assertArrayEquals(saved,part.readBytes())
        Assert.assertFalse(File(temp.root,"source.zip").exists())
    }
    @Test fun ignoredRangeCannotDiscardOrAppendToSavedBytes() {
        part.writeBytes(archive.copyOfRange(0,40))
        rejected(MockEngine { respond(archive) })
    }
    @Test fun wrongRangeStopsWithoutAnUnrequestedFullDownload() {
        part.writeBytes(archive.copyOfRange(0,40))
        var count=0
        rejected(MockEngine {
            ++count
            respond(archive,HttpStatusCode.PartialContent,headersOf(
                "ETag" to listOf(tag),"Content-Range" to listOf("bytes 0-${total-1}/$total")))
        })
        Assert.assertEquals(1,count)
    }
    @Test fun changedEntityIsRetainedAndCrossOriginDoesNotInheritCookies() {
        part.writeBytes(archive.copyOf(5))
        var count = 0
        rejected(MockEngine { r ->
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
                else -> error("Must not fall back to a full GET")
            }
        }, r = request.copy(headers = { if (it == address) mapOf("Cookie" to "site") else emptyMap() }))
        Assert.assertEquals(2,count)
    }
    @Test fun rejectsLoginPageAndTruncation() {
        listOf(MockEngine { respond("<html>Sign in</html>",headers = headersOf("Content-Type","text/html")) },
            MockEngine { respond(archive.copyOfRange(0,100)) }, MockEngine { respond("error disguised as zip") }
        ).forEach { mock ->
            part.delete()
            Assert.assertTrue(runCatching { receive(mock) }.isFailure)
            Assert.assertFalse(File(temp.root,"source.zip").exists())
        }
    }
    @Test fun untaggedPrefixNeedsMatchingPartialContent() {
        part.writeBytes(archive.copyOfRange(0,40))
        val fresh = request.copy(etag = null)
        rejected(MockEngine { respond(archive) },r=fresh)
        rejected(MockEngine {
            respond(archive.copyOfRange(20,archive.size).also { it[10]++ },HttpStatusCode.PartialContent,
                headersOf("Content-Range","bytes 20-${total-1}/$total"))
        },r=fresh)
        val file = receive(MockEngine { r ->
            Assert.assertNull(r.headers["If-Range"])
            Assert.assertEquals("bytes=20-",r.headers["Range"])
            respond(archive.copyOfRange(20,archive.size),HttpStatusCode.PartialContent,
                headersOf("Content-Range","bytes 20-${total-1}/$total"))
        },fresh)
        Assert.assertArrayEquals(archive,file.readBytes())
    }

    @Test fun missingEchoOfValidatorRequiresOverlap() {
        part.writeBytes(archive.copyOf(50))
        var calls = 0
        val file = receive(MockEngine { r ->
            val start = if (++calls == 1) 50 else 25
            Assert.assertEquals("bytes=$start-",r.headers["Range"])
            respond(archive.copyOfRange(start,archive.size),HttpStatusCode.PartialContent,
                headersOf("Content-Range","bytes $start-${total - 1}/$total"))
        })
        Assert.assertEquals(2,calls)
        Assert.assertArrayEquals(archive,file.readBytes())
    }

    @Test fun acceptsContiguousResponsesEvenWhenServerCapsRangeLength() {
        part.writeBytes(archive.copyOf(40))
        var position = 40
        val file = receive(MockEngine { r ->
            Assert.assertEquals("bytes=$position-",r.headers["Range"])
            val first = position
            position = minOf(position + 70,archive.size)
            respond(archive.copyOfRange(first,position),HttpStatusCode.PartialContent,headersOf(
                "ETag" to listOf(tag),"Content-Range" to listOf("bytes $first-${position-1}/$total"),
                "Content-Length" to listOf((position-first).toString())))
        })
        Assert.assertArrayEquals(archive,file.readBytes())
    }

    @Test fun onlyNetworkFailuresAreRetried() {
        part.writeBytes(archive.copyOf(40))
        listOf(401,403,404,410,416,429,503).forEach { code ->
            var calls = 0
            val why = when (code) {
                416 -> Problem.RANGE
                429,503 -> Problem.COOLDOWN
                else -> Problem.EXPIRED
            }
            rejected(MockEngine {
                ++calls
                respond("",HttpStatusCode.fromValue(code),headersOf("Retry-After","60"))
            },why)
            Assert.assertEquals(1,calls)
        }
        var busy = 0
        rejected(MockEngine { ++busy; respond("",HttpStatusCode.ServiceUnavailable) },Problem.COOLDOWN)
        Assert.assertEquals(1,busy)
        var attempts = 0
        rejected(MockEngine { ++attempts; respond("",HttpStatusCode.BadGateway) },Problem.NETWORK)
        Assert.assertEquals(6,attempts)
    }

    @Test fun impossibleRangeLengthsAndEncodingsCannotChangeDisk() {
        part.writeBytes(archive.copyOf(40))
        for ((to,size,length,encoding) in listOf(
            listOf(total - 1, total, total, "identity"),
            listOf(total, total, total - 39, "identity"),
            listOf(total, total + 1, total - 39, "identity"),
            listOf(total - 1, total, total - 40, "gzip"),
            listOf(total - 1, total, -1L, "identity"),
        )) rejected(MockEngine {
            respond(archive.copyOfRange(40,archive.size),HttpStatusCode.PartialContent,headersOf(
                "ETag" to listOf(tag),"Content-Range" to listOf("bytes 40-$to/$size"),
                "Content-Length" to listOf(length.toString()), "Content-Encoding" to listOf(encoding.toString())))
        })
    }

    @Test fun corruptedZipAfterValidOverlapRestoresTheSavedPrefix() {
        part.writeBytes(archive.copyOf(40))
        val corrupt = archive.clone().also { it[80] = (it[80].toInt() xor 0x40).toByte() }
        rejected(MockEngine {
            respond(corrupt.copyOfRange(20,corrupt.size),HttpStatusCode.PartialContent,
                headersOf("Content-Range","bytes 20-${total-1}/$total"))
        },Problem.INVALID_ZIP,request.copy(etag=null))
    }

    @Test fun unknownLengthDoesNotLoseProgressOnTheNextLaunch() {
        part.writeBytes(archive.copyOfRange(0,70))
        val source = receive(MockEngine { r ->
            Assert.assertEquals("bytes=35-",r.headers["Range"])
            respond(archive.copyOfRange(35,archive.size),HttpStatusCode.PartialContent,
                headersOf("Content-Range","bytes 35-${total-1}/$total"))
        },request.copy(etag = "W/\"weak\"", total = -1))
        Assert.assertArrayEquals(archive,source.readBytes())
    }

    @Test fun unknownLengthCompleteZipRecoversWithoutRequest() {
        part.writeBytes(archive)
        val file = receive(MockEngine { error("Unexpected GET") },request.copy(total = -1, etag = null))
        Assert.assertArrayEquals(archive,file.readBytes())
    }

    @Test fun retryBudgetUsesBackoffAndKeepsUncommittedTail() = runBlocking {
        val waits = mutableListOf<Long>()
        val retries = mutableListOf<Progress>()
        var calls = 0
        HttpClient(MockEngine { r ->
            if (calls++ == 0) {
                respond(archive.copyOfRange(0,90),headers = headersOf(
                    "Content-Length" to listOf(total.toString()),"ETag" to listOf(tag)))
            } else {
                Assert.assertEquals("bytes=90-",r.headers["Range"])
                respond("",HttpStatusCode.BadGateway)
            }
        }).use { http ->
            val error = runCatching {
                TransferEngine(http) { waits += it }.download(SourceRequest(address,null,-1),temp.root) {
                    if (it.phase == Problem.RECONNECTING) retries += it
                }
            }.exceptionOrNull()
            Assert.assertEquals(Problem.NETWORK,(error as? Halt)?.reason)
        }
        Assert.assertEquals(listOf(2000L,4000L,8000L,16000L,32000L),waits)
        Assert.assertEquals(5,retries.size)
        Assert.assertTrue(retries.all { it.bytes == 90L && it.speed == 0L && it.total == total })
        Assert.assertArrayEquals(archive.copyOf(90),part.readBytes())
    }

    @Test fun ordinaryFailuresNeverOfferToClearProgress() {
        val row = ArchiveTask(key="test",order=Order.GRANTED,transfer=Transfer.FAILED,
            bytes=2000000L,encryptedLink="sealed")
        for (why in listOf(Problem.NETWORK,Problem.COOLDOWN,Problem.NO_SPACE,Problem.AUTH,Problem.EXPIRED)) {
            Assert.assertFalse(row.copy(problem=why).canRestartDownload)
        }
        Assert.assertTrue(row.copy(problem=Problem.RANGE).canRestartDownload)
        Assert.assertTrue(row.copy(problem=Problem.INVALID_ZIP).canRestartDownload)
        Assert.assertFalse(row.copy(problem=Problem.RANGE,lane=Lane.DOWNLOAD).canRestartDownload)
    }

    @Test fun completeZipRecoveredWithoutGet() {
        part.writeBytes(archive)
        val result = receive(MockEngine { error("GET must not be repeated") })
        Assert.assertArrayEquals(archive,result.readBytes())
    }
}
