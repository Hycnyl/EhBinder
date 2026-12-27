// SPDX-License-Identifier: GPL-3.0-or-later
// Adapted from app/.../spider/ComicInfo.kt, Hycnyl/EhViewer-Revived d47ea5ba.
// Field order follows anansi-project/comicinfo drafts/v2.1/ComicInfo.xsd.
package com.hycnyl.ehbinder.archive

import com.hycnyl.ehbinder.site.*
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import nl.adaptivity.xmlutil.XmlDeclMode
import nl.adaptivity.xmlutil.core.XmlVersion
import nl.adaptivity.xmlutil.serialization.XML
import nl.adaptivity.xmlutil.serialization.XmlElement

const val XML_NAME = "ComicInfo.xml"
const val JSON_NAME = "gallery.json"
const val MAX_METADATA = 16L * 1024 * 1024

private val xml = XML {
    recommended { ignoreUnknownChildren() }
    xmlDeclMode = XmlDeclMode.Charset
    xmlVersion = XmlVersion.XML10
    indent = 2
}

@Serializable @SerialName("ComicInfo")
data class ComicInfo(
    @XmlElement @SerialName("Title") val title: String? = null,
    @XmlElement @SerialName("Series") val series: String? = null,
    @XmlElement @SerialName("Number") val number: String? = null,
    @XmlElement @SerialName("Count") val count: Int? = null,
    @XmlElement @SerialName("AlternateSeries") val alternate: String? = null,
    @XmlElement @SerialName("Writer") val writer: String? = null,
    @XmlElement @SerialName("Penciller") val penciller: String? = null,
    @XmlElement @SerialName("Genre") val genre: String? = null,
    @XmlElement @SerialName("Tags") val tags: String? = null,
    @XmlElement @SerialName("Web") val web: String? = null,
    @XmlElement @SerialName("PageCount") val pageCount: Int? = null,
    @XmlElement @SerialName("LanguageISO") val language: String? = null,
    @XmlElement @SerialName("Characters") val characters: String? = null,
    @XmlElement @SerialName("CommunityRating") val rating: String? = null,
)

private val languageMap = mapOf("chinese" to "zh","japanese" to "ja","english" to "en","korean" to "ko",
    "spanish" to "es","thai" to "th","vietnamese" to "vi","french" to "fr","german" to "de","italian" to "it",
    "portuguese" to "pt","russian" to "ru","polish" to "pl","indonesian" to "id","dutch" to "nl",
    "ukrainian" to "uk","turkish" to "tr","arabic" to "ar")
private fun String.cleanXml() = replace(Regex("""[\u0000-\u0008\u000B\u000C\u000E-\u001F\uFFFE\uFFFF]"""),"")
private fun String?.parts() = this?.split(',')?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()

fun readComic(text: String): ComicInfo {
    require(!text.contains("<!DOCTYPE", true) && !text.contains("<!ENTITY",true) && !text.contains('\u0000'))
    return xml.decodeFromString(ComicInfo.serializer(),text.removePrefix("\uFEFF"))
}

fun ComicInfo.galleryFields() = buildJsonObject {
    (series ?: title)?.let { put("title",it) }
    alternate?.let { put("title_jpn",it) }
    writer?.let { put("writer",it) }
    genre?.let { put("category",it) }
    pageCount?.let { put("filecount",it) }
    language?.let { put("languageISO",it) }
    rating?.let { put("rating",it) }
    val values = tags.parts() + penciller.parts().map { "artist:$it" } + characters.parts().map { "character:$it" }
    putJsonArray("tags") { values.distinct().forEach { add(it) } }
}

private val unsafeField = Regex("(?i)cookie|pass(word|_hash)?$|direct.?url|archive.?url|download.?url|authorization|api.?key|ipb_|igneous|session|access.?token")
private val privateValue = Regex("(?i)(?:[?&]start=1(?:&|$)|ipb_pass_hash=|(?:^|[; ])igneous=|^Bearer +)")
private fun scrub(element: JsonElement, depth: Int): JsonElement {
    require(depth < 32)
    return when (element) {
        is JsonArray -> JsonArray(element.map { scrub(it,depth+1) })
        is JsonObject -> JsonObject(element.filterKeys { !unsafeField.containsMatchIn(it) }.mapValues { scrub(it.value,depth+1) })
        is JsonPrimitive -> if (element.isString && privateValue.containsMatchIn(element.content)) JsonNull else element
    }
}
fun publicGallery(raw: JsonObject) = scrub(raw,0).jsonObject

fun comicBytes(plan: ArchivePlan): ByteArray {
    val raw = plan.gallery
    fun field(key: String) = raw.field(key) ?: plan.supplemental.field(key)
    val tags = (raw.tags() + plan.supplemental.tags()).filter { it.isNotBlank() }.map { it.cleanXml() }.distinct()
    fun from(ns: String) = tags.filter { it.startsWith("$ns:",true) }.map { it.substringAfter(':').trim() }.filter(String::isNotBlank)
    val lang = field("languageISO")?.takeIf { it.matches(Regex("[a-zA-Z]{2,3}")) }?.lowercase()
        ?: from("language").firstNotNullOfOrNull { languageMap[it.lowercase()] }
    val rating = field("rating")?.toDoubleOrNull()?.takeIf { it in 0.0..5.0 }
    val info = ComicInfo(
        title = plan.title.cleanXml(), series = plan.title.cleanXml(), number = "1",count = 1,
        alternate = field("title_jpn")?.cleanXml(),writer = field("writer")?.cleanXml(),
        penciller = from("artist").joinToString().ifEmpty { null },
        genre = field("category")?.cleanXml(),tags = tags.joinToString().ifEmpty { null },
        web = plan.ref?.url,pageCount = plan.automatic.size, language = lang,
        characters = from("character").joinToString().ifEmpty { null },
        rating = rating?.let { String.format(Locale.ROOT,"%.1f",it) },
    )
    return xml.encodeToString(ComicInfo.serializer(),info).toByteArray()
}

fun galleryBytes(plan: ArchivePlan): ByteArray = buildJsonObject {
    put("schemaVersion",1)
    putJsonObject("source") {
        plan.ref?.let { put("site",it.site.host); put("token",it.token); put("url",it.url) }
        plan.gid?.let { put("gid",it) }
        put("archiveVersion",plan.version)
    }
    put("gallery",publicGallery(plan.gallery))
    putJsonObject("archive") {
        put("profile",plan.profile)
        put("profileVersion",1)
        put("title",plan.title)
        put("actualPageCount",plan.order.size)
        put("archivedAt",plan.createdAt)
        put("sortBasis",plan.sortBasis)
        put("metadataComplete",plan.complete)
        put("confirmed",plan.confirmed)
        putJsonArray("issues") { plan.issues.forEach { add(it.name) } }
    }
    putJsonArray("pages") {
        plan.order.forEachIndexed { i,index ->
            val page = plan.automatic[index]
            addJsonObject {
                put("originalEntry",page.original)
                if (page.entry != page.original) put("inputEntry",page.entry)
                put("outputName",plan.outputName(i))
                put("readingOrder",i+1)
                plan.sourceNumber(i)?.let { put("sitePage",it) }
                put("size",page.size)
                put("crc32",page.crc)
                put("sha256",page.sha)
            }
        }
    }
}.toString().toByteArray()
