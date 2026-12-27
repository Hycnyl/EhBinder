// Single-file Ktor streaming and speed window adapted from Revived d47ea5ba,
// AppUpdater.downloadUpdate and SpeedTracker. No gallery session or order submission here.
package com.hycnyl.ehbinder.engine

import com.hycnyl.ehbinder.data.Problem
import io.ktor.client.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.jvm.javaio.*
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import kotlinx.coroutines.*

class SpeedTracker {
    private val samples = ArrayDeque<Pair<Long,Long>>()
    fun update(bytes: Long, ms: Long = System.nanoTime() / 1_000_000): Long {
        samples.add(ms to bytes)
        while (samples.size > 2 && samples[1].first <= ms-2000) samples.removeFirst()
        val (start,old) = samples.first()
        return (bytes-old) * 1000 / (ms-start).coerceAtLeast(10)
    }
}
data class Progress(val bytes: Long, val total: Long, val etag: String?, val speed: Long)
data class SourceRequest(
    val url: String,
    val etag: String?,
    val total: Long,
    val headers: (String) -> Map<String,String> = { emptyMap() },
)

private val rangePattern = Regex("""bytes (\d+)-(\d+)/(\d+)""")
private fun String?.strongTag() = this?.takeIf { it.matches(Regex("\"[^\"\\r\\n]{1,512}\"")) }

class TransferEngine(private val http: HttpClient) {
    suspend fun download(
        request: SourceRequest, folder: File, tick: suspend (Progress) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        guard(folder.isDirectory || folder.mkdirs(),Problem.STORAGE)
        val source = File(folder, "source.zip")
        val part = File(folder, "source.zip.part")
        val job = currentCoroutineContext().job
        val checkpoint = { job.ensureActive() }
        if (source.exists()) {
            validateZip(source, checkpoint)
            return@withContext source
        }
        var previous = request.etag.strongTag()
        if (part.isFile && part.length() > 0 && part.length() == request.total) {
            val complete = attemptZip(part, checkpoint)
            if (complete) { source.replaceWith(part); return@withContext source }
            previous = null
        }
        var url = request.url
        var attempts = 0
        var reset = false
        while (true) {
            checkpoint()
            guard(++attempts <= 8,Problem.EXPIRED)
            val uri = URI(url)
            guard(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.fragment == null,Problem.EXPIRED)
            val start = if (previous != null && !reset) part.length() else 0L
            val done = http.prepareGet(url) {
                header(HttpHeaders.AcceptEncoding,"identity")
                request.headers(url).forEach { (k,v) -> header(k,v) }
                if (start > 0) {
                    header(HttpHeaders.Range,"bytes=$start-")
                    header(HttpHeaders.IfRange, previous!!)
                }
            }.execute { response ->
                val status = response.status.value
                val headers = response.headers
                if (status in listOf(301,302,303,307,308)) {
                    url = uri.resolve(headers[HttpHeaders.Location] ?: throw Halt(Problem.EXPIRED)).toString()
                    return@execute false
                }
                if (status in listOf(401,403,404,410)) throw Halt(Problem.EXPIRED)
                if (status == 416 && start > 0) { reset = true; return@execute false }
                guard(status == 200 || status == 206,Problem.NETWORK)
                val mime = headers[HttpHeaders.ContentType].orEmpty().lowercase()
                guard(!mime.startsWith("text/") && "html" !in mime && "json" !in mime,Problem.EXPIRED)
                guard(headers[HttpHeaders.ContentEncoding].let { it == null || it.equals("identity", true) },Problem.NETWORK)
                val length = headers[HttpHeaders.ContentLength]?.toLongOrNull()
                val tag = headers[HttpHeaders.ETag].strongTag()
                val partial = status == 206
                val total = if (partial) {
                    val match = rangePattern.matchEntire(headers[HttpHeaders.ContentRange].orEmpty())
                    val (from, to, all) = match?.groupValues?.drop(1)?.map { it.toLongOrNull() } ?: listOf(null,null,null)
                    if (start == 0L || tag == null || tag != previous || from != start || all == null ||
                        to == null || to != all - 1 || (length != null && length != all - start) ||
                        start >= all || (request.total >= 0 && request.total != all)) {
                        if (start == 0L || reset) throw Halt(Problem.NETWORK)
                        reset = true
                        return@execute false
                    }
                    all
                } else length ?: -1L
                guard(total in -1..MAX_FILE, Problem.LIMIT)
                var received = if (partial) start else 0L
                folder.assertSpace(total - received)
                val speed = SpeedTracker()
                speed.update(received)
                var last = System.nanoTime()
                FileOutputStream(part, partial).use { out ->
                    tick(Progress(received,total,tag,0))
                    response.bodyAsChannel().toInputStream().use { input ->
                        val buffer = ByteArray(128*1024)
                        while (true) {
                            checkpoint()
                            val n = input.read(buffer)
                            if (n < 0) break
                            guard(received+n <= MAX_FILE && (total < 0 || received+n <= total),Problem.INVALID_ZIP)
                            out.write(buffer,0,n)
                            received += n
                            val now = System.nanoTime()
                            if (now-last >= 400_000_000) {
                                tick(Progress(received,total,tag,speed.update(received)))
                                last = now
                            }
                        }
                    }
                    out.fd.sync()
                }
                tick(Progress(received,total,tag,0))
                guard(received > 0 && (total < 0 || total == received) && received == part.length(),Problem.NETWORK)
                true
            }
            if (done) break
        }
        validateZip(part,checkpoint)
        source.replaceWith(part)
        source
    }
    private fun attemptZip(part: File, checkpoint: () -> Unit) = try {
        validateZip(part,checkpoint)
        true
    } catch (_: java.io.IOException) { false }
}
