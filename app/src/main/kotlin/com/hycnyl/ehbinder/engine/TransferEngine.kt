// Single-file Ktor streaming and speed window adapted from Revived d47ea5ba,
// AppUpdater.downloadUpdate and SpeedTracker. No gallery session or order submission here.
package com.hycnyl.ehbinder.engine

import com.hycnyl.ehbinder.data.Problem
import io.ktor.client.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import io.ktor.utils.io.readFully
import java.io.*
import java.net.URI
import javax.net.ssl.SSLException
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

data class Progress(
    val bytes: Long, val total: Long, val etag: String?, val speed: Long,
    val phase: Problem = Problem.NONE,
)
data class SourceRequest(
    val url: String,
    val etag: String?,
    val total: Long,
    val headers: suspend (String) -> Map<String,String> = { emptyMap() },
)

private inline fun <T> storage(action: () -> T): T = try {
    action()
} catch (e: Halt) {
    throw e
} catch (e: IOException) {
    throw Halt(if (e.message?.contains("ENOSPC") == true) Problem.NO_SPACE else Problem.STORAGE)
}

private val zipHeader = byteArrayOf(0x50, 0x4b, 0x03, 0x04)
private const val SYNC_INTERVAL = 16L * 1024 * 1024

class TransferEngine(
    private val http: HttpClient,
    private val backoff: suspend (Long) -> Unit = { delay(it) },
) {
    suspend fun download(
        request: SourceRequest, folder: File, tick: suspend (Progress) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        guard(folder.isDirectory || folder.mkdirs(), Problem.STORAGE)
        val source = File(folder, "source.zip")
        val part = File(folder, "source.zip.part")
        val job = currentCoroutineContext().job
        val checkpoint = { job.ensureActive() }
        if (source.isFile) {
            validateZip(source, checkpoint)
            return@withContext source
        }
        var tag = request.etag.strongTag()
        var total = request.total
        var failures = 0
        var retryBase = part.length()
        var url = request.url
        var redirects = 0

        suspend fun report(phase: Problem = Problem.NONE, speed: Long = 0) {
            checkpoint()
            tick(Progress(part.length(), total, tag, speed, phase))
        }
        fun complete(): File {
            checkpoint()
            source.replaceWith(part)
            return source
        }
        // A crash during the final CRC pass can leave a complete file, even
        // when the server used chunked encoding and sent no Content-Length.
        guard(part.length() <= MAX_FILE, Problem.LIMIT)
        guard(total < 0 || part.length() <= total, Problem.RANGE)
        if (part.length() > 0 && (total < 0 || part.length() == total)) {
            report(Problem.CHECKING)
            try {
                validateZip(part, checkpoint)
                return@withContext complete()
            } catch (e: Halt) {
                if (e.reason != Problem.INVALID_ZIP || total >= 0) throw e
            }
        }
        var lastPrefix: Long
        while (true) {
            checkpoint()
            val range = DownloadRange(part.length(), total, tag)
            lastPrefix = range.saved
            val uri = try { URI(url) } catch (_: Exception) { throw Halt(Problem.EXPIRED) }
            guard(uri.scheme == "https" && !uri.host.isNullOrBlank() &&
                uri.userInfo == null && uri.fragment == null, Problem.EXPIRED)
            val extra = request.headers(url)
            val done = try {
                http.prepareGet(url) {
                    header(HttpHeaders.AcceptEncoding, "identity")
                    extra.forEach { (k,v) -> header(k,v) }
                    if (range.saved > 0) {
                        header(HttpHeaders.Range, "bytes=${range.start}-")
                        range.validator?.let { header(HttpHeaders.IfRange, it) }
                    }
                }.execute { response ->
                    val status = response.status.value
                    val headers = response.headers
                    when (status) {
                        301,302,303,307,308 -> {
                            guard(++redirects <= 8, Problem.EXPIRED)
                            val next = headers[HttpHeaders.Location] ?: throw Halt(Problem.EXPIRED)
                            url = try { uri.resolve(next).toString() }
                                catch (_: IllegalArgumentException) { throw Halt(Problem.EXPIRED) }
                            return@execute false
                        }
                        401,403,404,410 -> throw Halt(Problem.EXPIRED)
                        416 -> throw Halt(Problem.RANGE)
                        408,500,502,504 -> {
                            // Leave server-directed cooldowns to the user.
                            if (headers[HttpHeaders.RetryAfter] != null) throw Halt(Problem.COOLDOWN)
                            throw IOException()
                        }
                        // Archive 503s may indicate exhausted download attempts.
                        429,503 -> throw Halt(Problem.COOLDOWN)
                        200,206 -> Unit
                        else -> throw Halt(Problem.NETWORK)
                    }
                    val mime = headers[HttpHeaders.ContentType].orEmpty().lowercase()
                    guard(!mime.startsWith("text/") && "html" !in mime && "json" !in mime && "xml" !in mime,
                        Problem.EXPIRED)
                    if (status == 206 && range.validator != null && headers[HttpHeaders.ETag] == null) {
                        // The validator was not echoed. Verify an overlap instead.
                        tag = null
                        return@execute false
                    }
                    val segment = range.check(status, headers)
                    folder.assertSpace(segment.total - range.saved)
                    val input = response.bodyAsChannel()
                    val first = verifyPrefix(input, part, range)
                    total = segment.total
                    tag = segment.tag
                    // Commit the representation metadata before writing any of its bytes.
                    report()
                    stream(input, part, first, segment, checkpoint) { report(speed = it) }
                    report()
                    redirects = 0
                    total < 0 || part.length() == total
                }
            } catch (e: Exception) {
                checkpoint()
                // Retry only the idempotent GET. Never retry storage failures,
                // refusals, integrity errors, or a pause requested by the caller.
                if (e is Halt || e is SSLException) throw e
                if (e !is IOException && !(e is CancellationException && e.cause is IOException)) throw e
                // A broken socket may be reported after all promised bytes arrived.
                if (total > 0 && part.length() == total) break
                if (part.length() - retryBase >= 2 * SYNC_INTERVAL) {
                    retryBase = part.length()
                    failures = 0
                }
                if (failures >= 5) throw Halt(Problem.NETWORK)
                report(Problem.RECONNECTING)
                backoff(2_000L shl failures++)
                url = request.url
                redirects = 0
                continue
            }
            if (done) break
        }
        report(Problem.CHECKING)
        try {
            validateZip(part, checkpoint)
        } catch (e: Halt) {
            if (e.reason == Problem.INVALID_ZIP && lastPrefix > 0 && total > 0) {
                // Even a matching overlap can't guarantee identity. Do not
                // strand a good prefix behind a corrupt tail at 100%.
                storage {
                    RandomAccessFile(part,"rw").use {
                        it.setLength(lastPrefix)
                        it.fd.sync()
                    }
                }
                tag = null
                report()
            }
            throw e
        }
        complete()
    }

    private suspend fun verifyPrefix(
        input: ByteReadChannel, part: File, range: DownloadRange,
    ): ByteArray {
        if (range.saved == 0L) {
            val signature = ByteArray(zipHeader.size)
            input.readFully(signature)
            guard(signature.contentEquals(zipHeader), Problem.INVALID_ZIP)
            return signature
        }
        if (range.overlap > 0) {
            val expected = ByteArray(range.overlap)
            storage {
                RandomAccessFile(part, "r").use {
                    it.seek(range.start)
                    it.readFully(expected)
                }
            }
            val overlap = ByteArray(range.overlap)
            input.readFully(overlap)
            guard(overlap.contentEquals(expected), Problem.RANGE)
        }
        return byteArrayOf()
    }

    private suspend fun stream(
        input: ByteReadChannel, part: File, first: ByteArray, segment: Segment,
        checkpoint: () -> Unit, tick: suspend (Long) -> Unit,
    ) {
        val speed = SpeedTracker()
        var count = part.length()
        var synced = count
        speed.update(count)
        var last = System.nanoTime()
        val buffer = ByteArray(128 * 1024)
        val out = storage { FileOutputStream(part, true) }
        try {
            if (first.isNotEmpty()) {
                guard(segment.endExclusive < 0 || first.size <= segment.endExclusive, Problem.INVALID_ZIP)
                storage { out.write(first) }
                count += first.size
            }
            while (true) {
                checkpoint()
                val n = input.readAvailable(buffer)
                if (n < 0) break
                guard(count + n <= MAX_FILE, Problem.LIMIT)
                guard(segment.endExclusive < 0 || count + n <= segment.endExclusive, Problem.RANGE)
                storage { out.write(buffer, 0, n) }
                count += n
                if (count - synced >= SYNC_INTERVAL) {
                    storage { out.fd.sync() }
                    synced = count
                }
                val now = System.nanoTime()
                if (now - last >= 400_000_000) {
                    tick(speed.update(count))
                    last = now
                }
            }
        } finally {
            storage { out.use { it.fd.sync() } }
        }
        guard(count == part.length(), Problem.STORAGE)
        if (segment.endExclusive >= 0 && count != segment.endExclusive) throw EOFException()
    }
}
