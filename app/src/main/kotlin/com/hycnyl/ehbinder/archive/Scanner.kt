// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
// Signature and tail validation derived from Revived CachedPageFiles.kt.
package com.hycnyl.ehbinder.archive

import com.hycnyl.ehbinder.data.Problem
import com.hycnyl.ehbinder.engine.*
import com.hycnyl.ehbinder.site.*
import java.io.*
import java.util.zip.*
import kotlinx.serialization.json.*

data class SourceInfo(
    val name: String, val ref: GalleryRef? = null, val raw: JsonObject? = null,
    val version: String = "local", val japanese: Boolean = false, val acceptPartial: Boolean = false,
    val profile: String = "mihon-cbz-v1",
)

private val imageExt = setOf("jpg","jpeg","png","gif","webp","bmp","avif","heic","heif",
    "jxl","tiff","tif","apng","ico","wbmp","jfif","jpe","jp2","svg","psd","jxr","qoi")
private class Probe : OutputStream() {
    private val head = ByteArray(64)
    private val tail = ByteArray(12)
    private var size = 0L
    override fun write(b: Int) = write(byteArrayOf(b.toByte()),0,1)
    override fun write(b: ByteArray, off: Int, len: Int) {
        if (size < head.size) b.copyInto(head,size.toInt(),off,off+minOf(len,head.size-size.toInt()))
        if (len >= tail.size) b.copyInto(tail,0,off+len-tail.size,off+len)
        else {
            tail.copyInto(tail,0,len)
            b.copyInto(tail,tail.size-len,off,off+len)
        }
        size += len
    }
    fun ext(): String? {
        fun byte(i: Int) = head[i].toInt() and 255
        fun little(pos: Int) = (0..3).fold(0L) { acc,i -> acc or (byte(pos+i).toLong() shl (8*i)) }
        fun ascii(pos: Int, n: Int) = String(head,pos,n,Charsets.US_ASCII)
        fun checkImage(ext: String, valid: Boolean): String {
            guard(valid && size >= 12,Problem.DAMAGED_IMAGE)
            return ext
        }
        return when {
            byte(0)==255 && byte(1)==216 && byte(2)==255 -> checkImage("jpg",tail[10]==(-1).toByte() && tail[11]==(-39).toByte())
            head.copyOfRange(0,8).contentEquals(byteArrayOf(-119,80,78,71,13,10,26,10)) ->
                checkImage("png",ascii(12,4)=="IHDR" && String(tail,4,4,Charsets.US_ASCII)=="IEND")
            ascii(0,6) in setOf("GIF87a","GIF89a") -> checkImage("gif",tail[11]==59.toByte())
            ascii(0,4)=="RIFF" && ascii(8,4)=="WEBP" -> checkImage("webp",little(4)+8==size)
            ascii(0,2)=="BM" -> checkImage("bmp",little(2)==size)
            ascii(4,4)=="ftyp" && listOf("avif","avis").any { it in ascii(8,48) } -> checkImage("avif",size>32)
            ascii(4,4)=="ftyp" && listOf("heic","heix","hevc","hevx").any { it in ascii(8,48) } -> checkImage("heic",size>32)
            else -> null
        }
    }
}

fun JsonObject.embeddedRef(): GalleryRef? {
    field("url")?.let { GalleryRef.parse(it)?.let { r -> return r } }
    val host = field("site")?.lowercase() ?: return null
    val site = Site.entries.firstOrNull { it.host == host || it.name.lowercase() == host } ?: return null
    return GalleryRef.of(site,field("gid").orEmpty(),field("token").orEmpty())
}
fun ZipFile.readTextChecked(e: ZipEntry): String {
    guard(e.size in 1..MAX_METADATA,Problem.LIMIT)
    val out = ByteArrayOutputStream()
    copyChecked(e,out)
    return out.toByteArray().decodeToString(throwOnInvalidSequence=true).removePrefix("\uFEFF")
}

object Scanner {
    fun analyze(
        file: File, source: SourceInfo, checkpoint: () -> Unit = {},
        digest: String = file.digest(checkpoint),
    ): ArchivePlan {
        val flags = linkedSetOf<Issue>()
        val extras = mutableListOf<String>()
        val images = mutableListOf<Page>()
        var previous: JsonObject? = null
        var comic: ComicInfo? = null
        withZip(file) { zip ->
            for (entry in zip.checkedEntries()) {
                checkpoint()
                val parts = entry.name.replace('\\','/').split('/')
                val base = parts.last()
                if (parts.any { it == "__MACOSX" } || base.startsWith("._") || base in setOf(".DS_Store","Thumbs.db","desktop.ini")) continue
                if (base.equals(JSON_NAME,true) || base.equals(XML_NAME,true)) {
                    val raw = zip.readTextChecked(entry)
                    val parsed = runCatching {
                        if (base.equals(JSON_NAME,true)) {
                            val data = codec.parseToJsonElement(raw).jsonObject
                            require(data.field("schemaVersion")=="1" && data["gallery"] is JsonObject && data["source"] is JsonObject)
                            if (previous != null && previous != data) flags += Issue.CONFLICT
                            if (previous == null || parts.size == 1) previous = data
                        } else {
                            val data = readComic(raw)
                            if (comic != null && comic != data) flags += Issue.CONFLICT
                            if (comic == null || parts.size == 1) comic = data
                        }
                    }
                    if (parsed.isFailure) flags += Issue.UNKNOWN_METADATA
                    continue
                }
                val probe = Probe()
                val fp = zip.copyChecked(entry,probe,checkpoint)
                val ext = probe.ext()
                if (ext == null) {
                    guard(base.substringAfterLast('.',"").lowercase() !in imageExt, Problem.DAMAGED_IMAGE)
                    extras += entry.name
                    flags += Issue.EXTRA
                } else {
                    if (parts.any { it.startsWith('.') }) flags += Issue.AMBIGUOUS
                    images += Page(entry.name,ext,fp.size,fp.crc,fp.sha)
                }
            }
        }
        val previousSource = previous?.get("source") as? JsonObject
        val previousGallery = previous?.get("gallery") as? JsonObject
        val previousArchive = previous?.get("archive") as? JsonObject
        val fromXml = comic?.web?.let(GalleryRef::parse)
        val refs = listOfNotNull(source.ref,previousSource?.embeddedRef(), fromXml)
        val ref = refs.firstOrNull()
        val identities = (refs.map { it.gid } + listOfNotNull(previousSource.field("gid")?.toLongOrNull(),
            previousGallery.field("gid")?.toLongOrNull(), source.raw.field("gid")?.toLongOrNull())).filter { it>0 }.distinct()
        val identityConflict = identities.size > 1 || refs.map { it.token }.distinct().size > 1
        if (identityConflict) flags += Issue.CONFLICT
        val root = source.raw ?: previousGallery ?: comic?.galleryFields() ?: JsonObject(emptyMap())
        val xmlTitle = comic?.series ?: comic?.title
        if (xmlTitle != null && root.field("title") != null && xmlTitle !in listOf(root.field("title"),root.field("title_jpn"),
                previousArchive.field("title"))) flags += Issue.CONFLICT
        if (source.raw != null && previousGallery != null &&
            previousGallery.title(false)?.let { it !in listOf(source.raw.title(false),source.raw.title(true)) } == true)
            flags += Issue.CONFLICT
        val raw = publicGallery(root)
        // Fill gaps in ComicInfo from the input XML without modifying the
        // exact gdata record kept under gallery.json/gallery. Never mix identities.
        val supplemental = if (identityConflict || source.raw == null && previousGallery == null) null
            else comic?.galleryFields()?.let(::publicGallery)
        val conflicts = if (Issue.CONFLICT !in flags) emptyList() else buildList {
            identities.forEach { add("GID $it") }
            refs.distinct().forEach { add(it.url) }
            listOfNotNull(source.raw.title(false),previousGallery.title(false),xmlTitle).distinct().forEach { add(it.take(500)) }
        }
        val complete = (source.raw != null || previousGallery != null && previousArchive.field("metadataComplete") != "false") &&
            raw.title(false) != null && raw.field("filecount")?.toIntOrNull()?.let { it>0 } == true
        if (!complete && !source.acceptPartial) flags += Issue.METADATA
        val title = (if (source.raw == null && !source.japanese) previousArchive.field("title") else null)
            ?: raw.title(source.japanese) ?: xmlTitle ?: source.name.substringBeforeLast('.')
        val declared = raw.field("filecount")?.toIntOrNull()?.takeIf { it>0 } ?: comic?.pageCount?.takeIf { it>0 }
        val savedPages = previous?.get("pages") as? JsonArray
        val indexed = savedPages?.mapNotNull { it as? JsonObject }
            ?.associateBy { it.field("outputName") }.orEmpty()
        val priorMap = if (savedPages != null && (indexed.size != savedPages.size || null in indexed ||
                indexed.keys != images.map { it.entry }.toSet())) {
            flags += Issue.CONFLICT
            emptyMap()
        } else indexed
        val sequence = PageOrder.analyze(images.map { page ->
            val old = priorMap[page.entry] ?: return@map page
            if (old.field("sha256")?.let { it != page.sha } == true) { flags += Issue.CONFLICT; return@map page }
            val known = old.field("sitePage")?.toIntOrNull()?.takeIf { it in 1..99_999_999 }
            if (old.field("sitePage") != null && known == null) flags += Issue.CONFLICT
            page.copy(original = old.field("originalEntry") ?: page.entry,sitePage = known)
        },declared)
        flags += sequence.issues
        val version = if (source.version == "local") previousSource.field("archiveVersion")
            ?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,32}")) } ?: "local" else source.version
        val numbers = if (sequence.basis=="gallery.json") sequence.pages.mapNotNull { it.sitePage } else emptyList()
        return ArchivePlan(digest,source.name,title,ref,ref?.gid ?: identities.firstOrNull(),version,raw,complete,
            sequence.pages,sequence.basis,flags,extras,siteNumbers=numbers,profile=source.profile,supplemental=supplemental,conflicts=conflicts)
    }
}
