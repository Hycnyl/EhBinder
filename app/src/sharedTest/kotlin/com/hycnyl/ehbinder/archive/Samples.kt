package com.hycnyl.ehbinder.archive

import com.hycnyl.ehbinder.engine.*
import com.hycnyl.ehbinder.site.*
import java.io.*
import java.util.*
import java.util.zip.*
import kotlinx.serialization.json.*

object Samples {
    val names = listOf("dir/001_cover.jpg","dir/002_10.webp","dir/003_02.png")
    val pages get() = listOf("01.jpg","02.webp","03.png").map { javaClass.getResource("/pages/$it")!!.readBytes() }
    val ref = GalleryRef(Site.E,1234567,"012345abcd")
    fun raw(n: Int=3) = codec.parseToJsonElement("""{"gid":1234567,"token":"012345abcd","title":"Binder Sample","title_jpn":"見本","filecount":"$n","category":"Manga","uploader":"Fixture","posted":1000,"rating":"4.6","parent_gid":123,"tags":["artist:River","group:Studio","language:english","character:Sam","other:sample"]}""").jsonObject
    fun create(file: File, names: List<String> = this.names, data: List<ByteArray> = pages,
               extras: Map<String,ByteArray> = emptyMap()): File {
        ZipOutputStream(file.outputStream()).use { z ->
            for (index in names.indices.reversed()) {
                z.putNextEntry(ZipEntry(names[index])); z.write(data[index]); z.closeEntry()
            }
            for ((name,bytes) in extras) {
                z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry()
            }
        }
        return file
    }

    // A historical STORED local header with bit 3, zero sizes and a signed
    // descriptor. The central directory carries the actual size and CRC.
    fun descriptor(page: ByteArray = pages[0]): ByteArray {
        val out=ByteArrayOutputStream()
        fun short(v: Int) { out.write(v); out.write(v ushr 8) }
        fun word(v: Int) { short(v);short(v ushr 16) }
        val name="01.jpg".toByteArray()
        val crc=CRC32().apply { update(page) }.value.toInt()
        fun fields() { short(20);short(8);short(0);word(0) }
        fun sizes() { word(crc);word(page.size);word(page.size) }
        word(0x04034b50); fields(); word(0);word(0);word(0);short(name.size);short(0)
        out.write(name);out.write(page);word(0x08074b50);sizes()
        val offset=out.size()
        word(0x02014b50);short(20);fields();sizes();short(name.size);repeat(4){short(0)}
        word(0);word(0);out.write(name)
        val length=out.size()-offset
        word(0x06054b50);word(0);short(1);short(1);word(length);word(offset);short(0)
        return out.toByteArray()
    }
}
