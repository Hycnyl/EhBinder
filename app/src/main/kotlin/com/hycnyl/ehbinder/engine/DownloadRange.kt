// SPDX-License-Identifier: GPL-3.0-or-later
package com.hycnyl.ehbinder.engine

import com.hycnyl.ehbinder.data.Problem
import io.ktor.http.*

private const val OVERLAP = 64L * 1024
private val rangePattern = Regex("""bytes (\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)
private val entityTag = Regex(""""[!#-~]{0,512}"""")
internal fun String?.strongTag() = this?.takeIf(entityTag::matches)

internal data class Segment(val endExclusive: Long, val total: Long, val tag: String?)

/**
 * Use a strong validator when possible. Otherwise ask for a small part of the
 * saved tail too, and compare every byte of it before opening the file for append.
 * Weak ETags, dates and sizes alone don't establish byte identity.
 */
internal class DownloadRange(val saved: Long, private val expected: Long, tag: String?) {
    val validator = if (saved > 0) tag.strongTag() else null
    val start = if (validator != null) saved else (saved - OVERLAP).coerceAtLeast(0)
    val overlap = (saved - start).toInt()

    fun check(status: Int, headers: Headers): Segment {
        val problem = if (saved > 0) Problem.RANGE else Problem.NETWORK
        val length = headers[HttpHeaders.ContentLength]?.let {
            guard(headers.getAll(HttpHeaders.ContentLength)?.size == 1, problem)
            it.toLongOrNull()?.takeIf { n -> n >= 0 } ?: throw Halt(problem)
        }
        val tag = headers[HttpHeaders.ETag].strongTag()
        guard(headers[HttpHeaders.ContentEncoding].let { it == null || it.equals("identity", true) }, problem)
        guard(headers[HttpHeaders.ContentType]?.startsWith("multipart/", true) != true, problem)
        if (status == 200) {
            // A server ignoring Range must never silently re-download a large prefix.
            // A small prefix requested from zero can be checked in its entirety.
            guard(start == 0L && headers[HttpHeaders.ContentRange] == null, problem)
            guard(length == null || length <= MAX_FILE, Problem.LIMIT)
            if (saved > 0 && length != null) {
                guard(length > saved && (expected < 0 || length == expected), problem)
            }
            val total = length ?: if (saved > 0) expected else -1L
            return Segment(total, total, tag)
        }
        guard(status == 206 && saved > 0, problem)
        guard(headers.getAll(HttpHeaders.ContentRange)?.size == 1, problem)
        val values = rangePattern.matchEntire(headers[HttpHeaders.ContentRange].orEmpty())?.groupValues
            ?: throw Halt(problem)
        val (first, last, size) = values.drop(1).map { it.toLongOrNull() ?: throw Halt(problem) }
        guard(size <= MAX_FILE, Problem.LIMIT)
        guard(first == start && last >= saved && last < size, problem)
        guard(expected < 0 || size == expected, problem)
        guard(length == null || length == last + 1 - start, problem)
        guard(validator == null || validator == tag, problem)
        return Segment(last + 1, size, tag)
    }
}
