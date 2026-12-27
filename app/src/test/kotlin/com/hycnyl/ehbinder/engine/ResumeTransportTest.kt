// SPDX-License-Identifier: GPL-3.0-or-later
package com.hycnyl.ehbinder.engine

import com.hycnyl.ehbinder.data.Problem
import com.hycnyl.ehbinder.site.networkClient
import com.sun.net.httpserver.HttpServer
import io.ktor.client.plugins.*
import io.ktor.http.*
import java.io.*
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.*
import kotlin.random.Random
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ResumeTransportTest {
    @get:Rule val temp = TemporaryFolder()

    // Stored pages allow a multi-GiB trial with a constant memory footprint.
    private fun createZip(mib: Int): File {
        val file = temp.newFile("fixture.zip")
        val page = Random(1234).nextBytes(1024*1024)
        val checksum = CRC32().apply { update(page) }.value
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            repeat(mib) {
                zip.putNextEntry(ZipEntry("page-$it.jpg").apply {
                    method = ZipEntry.STORED
                    size = page.size.toLong()
                    crc = checksum
                })
                zip.write(page)
                zip.closeEntry()
            }
        }
        return file
    }

    @Test fun cancellingWhileTheSocketIsStalledFlushesWithoutWaitingForReadTimeout() = runBlocking {
        val file = createZip(1)
        val folder = temp.newFolder()
        val part = File(folder,"source.zip.part")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        val release = CountDownLatch(1)
        val initial = file.inputStream().use { it.readNBytes(96*1024) }
        server.createContext("/") { exchange ->
            exchange.use {
                it.responseHeaders.add("Content-Type","application/zip")
                it.sendResponseHeaders(200,file.length())
                it.responseBody.write(initial)
                it.responseBody.flush()
                release.await(15,TimeUnit.SECONDS)
            }
        }
        server.start()
        try {
            networkClient().use { http ->
                http.plugin(HttpSend).intercept { request ->
                    check(request.url.host == "fixture.invalid")
                    request.url.takeFrom("http://127.0.0.1:${server.address.port}/stalled")
                    execute(request)
                }
                val worker = launch {
                    TransferEngine(http) { error("Pause must not retry") }
                        .download(SourceRequest("https://fixture.invalid/test.zip",null,-1),folder) {}
                }
                try {
                    withTimeout(8_000) {
                        while (part.length() != initial.size.toLong()) delay(10)
                        worker.cancelAndJoin()
                    }
                    assertTrue(worker.isCancelled)
                    assertArrayEquals(initial,part.readBytes())
                    assertFalse(File(folder,"source.zip").exists())
                } finally {
                    release.countDown()
                }
            }
        } finally {
            release.countDown()
            server.stop(0)
        }
    }

    @Test fun realSocketFailureWithoutStrongValidatorResumesWithBoundedOverlap() = runBlocking {
        val size = System.getenv("EHBINDER_STRESS_MIB")?.toIntOrNull()?.coerceIn(16,8192) ?: 16
        val file = createZip(size)
        val folder = temp.newFolder()
        val offsets = CopyOnWriteArrayList<String>()
        val checkpoints = mutableListOf<Long>()
        val waits = mutableListOf<Long>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        val local = "http://127.0.0.1:${server.address.port}/test.zip"
        server.createContext("/") { exchange ->
            exchange.use {
                val range = it.requestHeaders.getFirst("Range")
                val start = range?.removePrefix("bytes=")?.removeSuffix("-")?.toLong() ?: 0L
                offsets += "${it.requestMethod} ${range ?: "full"} ${it.requestHeaders.getFirst("If-Range")}"
                it.responseHeaders.add("Connection","close")
                it.responseHeaders.add("Content-Type","application/zip")
                it.responseHeaders.add("ETag","W/\"weak\"")
                val end = file.length()
                if (range != null) it.responseHeaders.add("Content-Range","bytes $start-${end-1}/$end")
                it.sendResponseHeaders(if (range != null) 206 else 200,end-start)
                // Close two responses early, the second after 2 GiB in a 3 GiB trial.
                var remaining = when (offsets.size) {
                    1 -> end / 3
                    2 -> end * 3 / 4
                    else -> end
                } - start
                file.inputStream().use { input ->
                    input.channel.position(start)
                    val buffer = ByteArray(128*1024)
                    while (remaining > 0) {
                        val n = input.read(buffer,0,minOf(remaining,buffer.size.toLong()).toInt())
                        it.responseBody.write(buffer,0,n)
                        remaining -= n
                    }
                    it.responseBody.flush()
                }
            }
        }
        server.start()
        try {
            networkClient().use { http ->
                // Route only this synthetic HTTPS URL to a disposable JVM loopback server.
                http.plugin(HttpSend).intercept { request ->
                    check(request.url.host == "fixture.invalid")
                    request.url.takeFrom(local)
                    execute(request)
                }
                val engine = TransferEngine(http) { waits += it }
                val result = withTimeout(300_000) {
                    engine.download(SourceRequest("https://fixture.invalid/test.zip", null, -1),folder) {
                        if (it.phase == Problem.RECONNECTING) checkpoints += it.bytes
                    }
                }
                assertEquals(file.length(),result.length())
                if (size >= 4096) assertTrue(result.length() > 0xffff_ffffL)
                assertEquals(file.digest(),result.digest())
                assertEquals(2,waits.size)
                assertEquals(2,checkpoints.size)
                assertTrue(checkpoints[0] > file.length()/4)
                assertTrue(checkpoints[1] > file.length()*2/3)
                if (size >= 6144) assertTrue(checkpoints[1] - 65536 > 0xffff_ffffL)
                assertEquals(listOf("GET full null") + checkpoints.map { "GET bytes=${it-65536}- null" }, offsets)
                assertFalse(File(folder,"source.zip.part").exists())
                println("Loopback ZIP ${result.length()} bytes, checkpoints $checkpoints, requests $offsets")
            }
        } finally {
            server.stop(0)
        }
    }
}
