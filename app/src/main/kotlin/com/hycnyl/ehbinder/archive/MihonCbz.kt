// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
// Staged archive and file validation adapted from SpiderDen, LocalPageCopy and
// CachedPageFiles at Hycnyl/EhViewer-Revived d47ea5ba.
package com.hycnyl.ehbinder.archive

import com.hycnyl.ehbinder.data.Problem
import com.hycnyl.ehbinder.engine.*
import com.hycnyl.ehbinder.site.*
import java.io.*
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.*
import kotlinx.serialization.json.*

data class Destination(val directory: String, val filename: String)
interface ArchiveProfile {
    val id: String
    fun destination(plan: ArchivePlan, alternate: Boolean = false, name: String = ""): Destination
    fun write(source: File, target: File, plan: ArchivePlan, checkpoint: () -> Unit,
              progress: (Int) -> Unit): String
    fun verify(stream: InputStream, plan: ArchivePlan, expectedHash: String, checkpoint: () -> Unit)
}
val profiles: Map<String,ArchiveProfile> = listOf(MihonCbz).associateBy { it.id }

object MihonCbz : ArchiveProfile {
    override val id = "mihon-cbz-v1"
    override fun destination(plan: ArchivePlan, alternate: Boolean, name: String): Destination {
        val gid = plan.gid
        if (gid == null) {
            val safe = safeName(name.ifBlank { plan.inputName.substringBeforeLast('.') })
            return Destination(safe,"$safe.cbz")
        }
        val suffix = if (!alternate) "" else when (plan.version) {
            "org" -> " (original)"
            "local" -> " (local)"
            else -> " (resampled)"
        }
        return Destination("$gid-" + safeName(name.ifBlank { plan.title }) + suffix, "$gid.cbz")
    }
    private fun entry(name: String, length: Long, checksum: Long) = ZipEntry(name).apply {
        method = ZipEntry.STORED
        size = length
        compressedSize = length
        crc = checksum
        // Use an ordinary DOS timestamp. This avoids optional timestamp extensions.
        time = 946684800000L
    }

    private fun ZipOutputStream.addBytes(name: String, data: ByteArray) {
        guard(data.size in 1..MAX_METADATA, Problem.LIMIT)
        putNextEntry(entry(name,data.size.toLong(),CRC32().apply { update(data) }.value))
        write(data)
        closeEntry()
    }

    override fun write(source: File, target: File, plan: ArchivePlan, checkpoint: () -> Unit, progress: (Int) -> Unit): String {
        guard(!plan.needsReview && plan.profile == id && plan.order.sorted()==plan.automatic.indices.toList(),Problem.VALIDATION)
        guard(plan.order.isNotEmpty() && plan.order.size<=MAX_COUNT-2,Problem.LIMIT)
        val xml = comicBytes(plan)
        val json = galleryBytes(plan)
        val length = plan.automatic.sumOf { it.size + 180L } + xml.size + json.size
        target.parentFile?.assertSpace(length)
        guard(!target.exists() && target.canonicalPath != source.canonicalPath, Problem.CONFLICT)
        withZip(source) { input ->
            val index = input.checkedEntries().associateBy { it.name }
            FileOutputStream(target).use { out ->
                val zip = ZipOutputStream(out.buffered(128*1024))
                zip.use {
                    plan.order.forEachIndexed { i, which ->
                        checkpoint()
                        val page = plan.automatic[which]
                        val original = index[page.entry] ?: throw Halt(Problem.CHANGED)
                        guard(original.size == page.size && original.crc == page.crc,Problem.CHANGED)
                        zip.putNextEntry(entry(plan.outputName(i),page.size,page.crc))
                        val actual = input.copyChecked(original,zip,checkpoint)
                        guard(actual.sha == page.sha,Problem.CHANGED)
                        zip.closeEntry()
                        progress(i+1)
                    }
                    zip.addBytes(XML_NAME,xml)
                    zip.addBytes(JSON_NAME,json)
                    zip.finish()
                    zip.flush()
                    out.fd.sync()
                }
            }
        }
        val hash = target.digest(checkpoint)
        // Central directory and physical local headers must describe exactly the same order.
        withZip(target) { zip ->
            val central = zip.checkedEntries()
            guard(central.size == plan.order.size+2 && zip.size()==central.size,Problem.VALIDATION)
            RandomAccessFile(target,"r").use { file ->
                fun shortLE() = file.readUnsignedByte() or (file.readUnsignedByte() shl 8)
                for ((i,e) in central.withIndex()) {
                    checkHeader(e,i,plan)
                    guard(file.readInt()==0x504b0304,Problem.VALIDATION)
                    file.skipBytes(2)
                    guard(shortLE() and 8 == 0 && shortLE() == 0,Problem.VALIDATION)
                    file.skipBytes(16)
                    val name = ByteArray(shortLE())
                    val extra = shortLE()
                    file.readFully(name)
                    guard(name.decodeToString() == e.name,Problem.VALIDATION)
                    file.seek(file.filePointer + extra + e.size)
                }
                guard(file.readInt()==0x504b0102,Problem.VALIDATION)
            }
        }
        target.inputStream().use { verify(it,plan,hash,checkpoint) }
        return hash
    }

    private fun checkHeader(e: ZipEntry, i: Int, plan: ArchivePlan) {
        val expected = when (i) {
            plan.order.size -> XML_NAME
            plan.order.size+1 -> JSON_NAME
            else -> plan.outputName(i)
        }
        guard(e.name==expected && !e.isDirectory && e.method==ZipEntry.STORED &&
            e.compressedSize==e.size && e.size>0 && e.crc>=0,Problem.VALIDATION)
        if (i < plan.order.size) {
            val page = plan.automatic[plan.order[i]]
            guard(e.size == page.size && e.crc == page.crc,Problem.VALIDATION)
        } else guard(e.size<=MAX_METADATA,Problem.LIMIT)
    }

    override fun verify(stream: InputStream, plan: ArchivePlan, expectedHash: String, checkpoint: () -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        val input = DigestInputStream(stream.buffered(128*1024),digest)
        try {
            // ZipInputStream is used only on our verified STORED output, never to
            // parse legacy inputs. The digest below includes the central directory.
            ZipInputStream(input).use { zip ->
                for (i in 0..plan.order.size+1) {
                    checkpoint()
                    val e = zip.nextEntry ?: throw Halt(Problem.VALIDATION)
                    checkHeader(e,i,plan)
                    val bytes = if (i >= plan.order.size) ByteArrayOutputStream() else null
                    val actual = zip.pump(bytes,e.size,checkpoint)
                    guard(actual.size==e.size && actual.crc==e.crc,Problem.VALIDATION)
                    when (i) {
                        plan.order.size -> {
                            val info = readComic(checkNotNull(bytes).toString("UTF-8"))
                            guard(info.pageCount==plan.order.size && info.series==info.title && info.number=="1" && info.count==1,Problem.VALIDATION)
                        }
                        plan.order.size+1 -> {
                            val details = codec.parseToJsonElement(checkNotNull(bytes).toString("UTF-8")).jsonObject
                            guard(details.field("schemaVersion")=="1" && details["pages"]?.jsonArray?.size==plan.order.size,Problem.VALIDATION)
                        }
                        else -> guard(actual.sha==plan.automatic[plan.order[i]].sha,Problem.VALIDATION)
                    }
                    zip.closeEntry()
                }
                guard(zip.nextEntry==null,Problem.VALIDATION)
                val tail = ByteArray(64*1024)
                var count=0L
                while (true) {
                    checkpoint()
                    val n=input.read(tail)
                    if(n<0) break
                    count+=n
                    guard(count<=MAX_METADATA*2,Problem.VALIDATION)
                }
            }
            guard(digest.digest().hex()==expectedHash,Problem.VALIDATION)
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (_: Exception) {
            throw Halt(Problem.VALIDATION)
        }
    }
}
