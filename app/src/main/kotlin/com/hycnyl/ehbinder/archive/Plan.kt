// Copyright 2026 Hycnyl. SPDX-License-Identifier: GPL-3.0-or-later
package com.hycnyl.ehbinder.archive

import com.hycnyl.ehbinder.data.Problem
import com.hycnyl.ehbinder.engine.guard
import com.hycnyl.ehbinder.site.*
import java.time.Instant
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
enum class Issue { AMBIGUOUS, GAPS, COUNT, DUPLICATE_NUMBER, METADATA, CONFLICT, EXTRA, UNKNOWN_METADATA }
@Serializable
data class Page(
    val entry: String, val ext: String, val size: Long, val crc: Long, val sha: String,
    val number: Int? = null, val original: String = entry, val sitePage: Int? = null,
)

@Serializable
data class ArchivePlan(
    val sourceHash: String, val inputName: String, val title: String, val ref: GalleryRef?,
    val gid: Long?, val version: String, val gallery: JsonObject, val complete: Boolean,
    val automatic: List<Page>, val basis: String, val issues: Set<Issue>,
    val extras: List<String> = emptyList(), val order: List<Int> = automatic.indices.toList(),
    val confirmed: Boolean = false, val siteNumbers: List<Int> = emptyList(),
    val createdAt: String = Instant.now().toString(), val profile: String = "mihon-cbz-v1",
    val supplemental: JsonObject? = null, val conflicts: List<String> = emptyList(),
) {
    val declared get() = gallery.field("filecount")?.toIntOrNull()
    val pages get() = order.map { automatic[it] }
    val needsReview get() = !confirmed && issues.isNotEmpty()
    val retain get() = issues.any { it in setOf(Issue.EXTRA,Issue.UNKNOWN_METADATA,Issue.COUNT,Issue.CONFLICT) } ||
        (Issue.GAPS in issues && declared != automatic.size) || (siteNumbers.isNotEmpty() && siteNumbers.last() > order.size)
    val sortBasis get() = if (confirmed) "confirmed:$basis" else basis
    fun outputNumber(i: Int) = siteNumbers.getOrNull(i) ?: i+1
    fun sourceNumber(i: Int): Int? = siteNumbers.getOrNull(i) ?: automatic[order[i]].sitePage
    fun outputName(i: Int) = String.format(Locale.ROOT,"%08d.%s", outputNumber(i), automatic[order[i]].ext)
    fun approve(indices: List<Int>, numbers: List<Int> = emptyList(), newTitle: String = title): ArchivePlan {
        guard(indices.sorted() == automatic.indices.toList(), Problem.VALIDATION)
        guard(numbers.isEmpty() || numbers.size == indices.size && numbers.all { it in 1..99_999_999 } &&
            numbers.zipWithNext().all { (a,b) -> b > a } && (declared == null || numbers.last() <= declared!!), Problem.VALIDATION)
        return copy(order = indices, confirmed = true, siteNumbers = numbers, title = newTitle.trim().ifEmpty { title })
    }
}

data class SequenceResult(val pages: List<Page>, val basis: String, val issues: Set<Issue>)

object PageOrder {
    private val leading = Regex("""^([0-9]+)""")
    private val runs = Regex("""[0-9]+|[^0-9]+""")
    private fun stem(page: Page) = page.entry.replace('\\','/').substringAfterLast('/').substringBeforeLast('.').lowercase(Locale.ROOT)
    private fun natural(a: String, b: String): Int {
        val one = runs.findAll(a.lowercase(Locale.ROOT)).map { it.value }.iterator()
        val two = runs.findAll(b.lowercase(Locale.ROOT)).map { it.value }.iterator()
        while (one.hasNext() && two.hasNext()) {
            val x = one.next()
            val y = two.next()
            if (x == y) continue
            if (x.first() in '0'..'9' && y.first() in '0'..'9') {
                val nx = x.trimStart('0')
                val ny = y.trimStart('0')
                if (nx.length != ny.length) return nx.length.compareTo(ny.length)
                if (nx != ny) return nx.compareTo(ny)
            } else return x.compareTo(y)
        }
        return one.hasNext().compareTo(two.hasNext()).takeIf { it != 0 } ?: a.compareTo(b)
    }

    fun analyze(entries: List<Page>, declared: Int?): SequenceResult {
        guard(entries.isNotEmpty(), Problem.EMPTY)
        val flags = mutableSetOf<Issue>()
        if (declared != null && declared != entries.size) flags += Issue.COUNT
        val known = entries.mapNotNull { it.sitePage }
        val stems = entries.map(::stem)
        val front = stems.map { leading.find(it)?.value?.toIntOrNull() }
        if (known.isNotEmpty()) {
            val duplicates = known.distinct().size != known.size
            val complete = known.size == entries.size
            val valid = !duplicates && known.all { it in 1..(declared ?: 99_999_999) }
            val numbered = entries.indices.sortedBy { front[it] }
            val inNameOrder = numbered.mapNotNull { entries[it].sitePage }
            val disagreement = front.all { it != null } &&
                (front.distinct().size != front.size || inNameOrder != inNameOrder.sorted())
            if (!valid || disagreement) {
                // Two incompatible sources of page numbers must never silently
                // reassign the user's images. Offer the filename order for review.
                val fallback = analyze(entries.map { it.copy(sitePage=null) },declared)
                flags += fallback.issues
                flags += Issue.CONFLICT
                if (duplicates) flags += Issue.DUPLICATE_NUMBER
                return fallback.copy(issues=flags,pages=fallback.pages.map { it.copy(sitePage=null) })
            }
            if (complete) {
                val ordered = entries.sortedBy { it.sitePage }.map { it.copy(number = it.sitePage) }
                if (ordered.withIndex().any { (index,p) -> p.number != index+1 }) flags += Issue.GAPS
                return SequenceResult(ordered,"gallery.json",flags)
            }
            flags += Issue.AMBIGUOUS
        }
        val numbers: List<Int?>
        val basis: String
        if (front.all { it != null }) {
            numbers = front
            basis = if (stems.all { s -> s.all { it in '0'..'9' } }) "numeric" else "leading-prefix"
        } else {
            val tokens = stems.map { runs.findAll(it).map { r -> r.value }.toList() }
            val shared = (0 until tokens.minOf { it.size }).firstOrNull { pos ->
                tokens.all { it[pos].toIntOrNull() != null } &&
                    tokens.map { it.take(pos) }.distinct().size == 1 &&
                    tokens.map { it[pos] }.distinct().size > 1
            }
            if (shared != null && front.all { it == null }) {
                numbers = tokens.map { it[shared].toIntOrNull() }
                basis = "shared-position"
                val others = tokens.map { it.drop(shared+1).mapNotNull(String::toIntOrNull) }.distinct()
                if (others.size > 1) flags += Issue.AMBIGUOUS
            } else {
                if (entries.size > 1) flags += Issue.AMBIGUOUS
                return SequenceResult(entries.sortedWith { a,b -> natural(a.entry,b.entry) },"natural",flags)
            }
        }
        val ordered = entries.mapIndexed { i,p -> p.copy(number=numbers[i]) }
            .sortedWith(compareBy<Page>{ it.number }.thenComparator { a,b -> natural(a.entry,b.entry) })
        val values = ordered.mapNotNull { it.number }
        if (values.distinct().size != values.size) flags += Issue.DUPLICATE_NUMBER
        if (values.first() !in 0..1 || values.zipWithNext().any { (x,y) -> y-x != 1 }) flags += Issue.GAPS
        val certain = declared == entries.size && flags.isEmpty() && values.first() == 1
        return SequenceResult(if (certain) ordered.map { it.copy(sitePage=it.number) } else ordered,basis,flags)
    }
}

fun safeName(name: String, limit: Int = 170): String {
    val cleaned = name.replace(Regex("""[\\/:*?"<>|\p{Cc}\u202A-\u202E\u2066-\u2069]"""),"_")
        .replace(Regex("""\s+""")," ").trim(' ','.')
    val out = StringBuilder()
    var bytes = 0
    var i = 0
    while (i < cleaned.length) {
        val cp = cleaned.codePointAt(i)
        bytes += when { cp < 0x80 -> 1; cp < 0x800 -> 2; cp < 0x10000 -> 3; else -> 4 }
        if (bytes > limit) break
        out.appendCodePoint(cp)
        i += Character.charCount(cp)
    }
    return out.toString().trimEnd(' ','.').ifBlank { "Archive" }
}
