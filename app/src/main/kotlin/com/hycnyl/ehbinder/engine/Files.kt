// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
// CachedPageFiles.kt (Revived d47ea5ba), adapted to add SHA-256 and explicit bounds.
package com.hycnyl.ehbinder.engine

import com.hycnyl.ehbinder.data.Problem
import com.hycnyl.ehbinder.site.hex
import java.io.*
import java.security.MessageDigest
import java.util.zip.*

class Halt(val reason: Problem) : IOException(reason.name)
fun guard(ok: Boolean, reason: Problem) { if (!ok) throw Halt(reason) }
data class Fingerprint(val size: Long, val crc: Long, val sha: String)
const val MAX_FILE = 64L * 1024 * 1024 * 1024
const val MAX_ENTRY = 1024L * 1024 * 1024
const val MAX_COUNT = 100_000

fun InputStream.pump(
    output: OutputStream? = null, max: Long = MAX_FILE,
    checkpoint: () -> Unit = {},
): Fingerprint {
    val buffer = ByteArray(64 * 1024)
    val crc = CRC32()
    val hash = MessageDigest.getInstance("SHA-256")
    var count = 0L
    while (true) {
        checkpoint()
        val n = read(buffer)
        if (n < 0) break
        count += n
        guard(count <= max, Problem.LIMIT)
        crc.update(buffer,0,n)
        hash.update(buffer,0,n)
        output?.write(buffer,0,n)
    }
    return Fingerprint(count,crc.value,hash.digest().hex())
}

fun File.digest(checkpoint: () -> Unit = {}) = inputStream().buffered().use { it.pump(checkpoint = checkpoint).sha }
fun File.assertSpace(needed: Long) {
    val free = usableSpace
    guard(free <= 0 || free > needed.coerceAtLeast(0) + 4 * 1024 * 1024, Problem.NO_SPACE)
}
fun File.replaceWith(part: File) {
    guard(!exists() && part.renameTo(this), Problem.STORAGE)
}

fun ZipFile.checkedEntries(): List<ZipEntry> {
    guard(size() in 1..MAX_COUNT, if (size() == 0) Problem.EMPTY else Problem.LIMIT)
    val seen = hashSetOf<String>()
    var total = 0L
    return entries().asSequence().map { item ->
        guard(item.name.isNotBlank() && item.name.length <= 4096 && seen.add(item.name), Problem.DUPLICATE)
        guard(item.method == ZipEntry.STORED || item.method == ZipEntry.DEFLATED, Problem.UNSUPPORTED)
        guard(item.size in 0..MAX_ENTRY && item.compressedSize >= 0 && item.crc >= 0, Problem.LIMIT)
        total += item.size
        guard(total <= MAX_FILE && (item.size < 16 * 1024 * 1024 || item.size / item.compressedSize.coerceAtLeast(1) < 1000),Problem.LIMIT)
        item
    }.filterNot { it.isDirectory }.toList().also { guard(it.isNotEmpty(),Problem.EMPTY) }
}
fun ZipFile.copyChecked(entry: ZipEntry, out: OutputStream? = null, checkpoint: () -> Unit = {}): Fingerprint {
    val result = getInputStream(entry).use { it.pump(out,entry.size,checkpoint) }
    guard(result.size == entry.size && result.crc == entry.crc,Problem.INVALID_ZIP)
    return result
}

inline fun <T> withZip(file: File, block: (ZipFile) -> T): T = try {
    ZipFile(file).use(block)
} catch (e: ZipException) {
    throw Halt(if (e.message?.contains("encrypt",true) == true) Problem.ENCRYPTED else Problem.INVALID_ZIP)
} catch (_: IllegalArgumentException) {
    throw Halt(Problem.INVALID_ZIP)
}

fun validateZip(file: File, checkpoint: () -> Unit = {}) {
    guard(file.isFile && file.length() > 22, Problem.INVALID_ZIP)
    withZip(file) { zip ->
        zip.checkedEntries().forEach { zip.copyChecked(it,checkpoint = checkpoint) }
    }
}
