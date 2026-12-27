/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
// URLs, Archive and Limits adapted from EhViewer-Revived d47ea5ba.
package com.hycnyl.ehbinder.site

import java.math.BigDecimal
import java.net.URI
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
fun String.sha256() = MessageDigest.getInstance("SHA-256").digest(toByteArray()).hex()

suspend inline fun <T> attempt(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

@Serializable
enum class Site(val host: String, val api: String) {
    E("e-hentai.org", "https://api.e-hentai.org/api.php"),
    EX("exhentai.org", "https://s.exhentai.org/api.php");
    val origin get() = "https://$host"
}

@Serializable
data class GalleryRef(val site: Site, val gid: Long, val token: String) {
    init { require(gid > 0 && token.matches(Regex("[0-9a-f]{10}"))) }
    val url get() = "${site.origin}/g/$gid/$token/"
    val archiveUrl get() = "${site.origin}/archiver.php?gid=$gid&token=$token"

    companion object {
        private val urlPattern = Regex("""(?i)(?<![a-z0-9_:/?=&])https?://[^\s<>"'【】（）]+""")
        private val path = Regex("""/(lofi/)?(?:g|mpv)/([0-9]+)/([a-fA-F0-9]{10})/?""")
        fun of(site: Site, gid: String, token: String): GalleryRef? {
            val number = gid.trim().takeIf { it.matches(Regex("[0-9]+")) }?.toLongOrNull() ?: return null
            return runCatching { GalleryRef(site, number, token.trim().lowercase()) }.getOrNull()
        }
        fun parse(text: String): GalleryRef? = urlPattern.findAll(text.take(32768)).firstNotNullOfOrNull { match ->
            val uri = runCatching { URI(match.value.trimEnd(*".,;!)]}。，；！】".toCharArray())) }.getOrNull()
                ?: return@firstNotNullOfOrNull null
            val site = Site.entries.firstOrNull { it.host.equals(uri.host, true) } ?: return@firstNotNullOfOrNull null
            if (uri.rawUserInfo != null || uri.port != -1) return@firstNotNullOfOrNull null
            val m = path.matchEntire(uri.rawPath) ?: return@firstNotNullOfOrNull null
            if (site == Site.EX && m.groupValues[1].isNotEmpty()) return@firstNotNullOfOrNull null
            of(site, m.groupValues[2], m.groupValues[3])
        }
    }
}

@Serializable
data class ArchiveOption(val res: String, val name: String, val size: String, val cost: String, val isHath: Boolean) {
    val price: String? get() = priceKey(cost)
    val id get() = (if (isHath) "hath-" else "") + res
}

private val amount = Regex("""^([0-9]+(?:\.[0-9]+)?)\s*(kGP|GP|Credits?|C)$""", RegexOption.IGNORE_CASE)
fun priceKey(cost: String): String? {
    val text = cost.replace("&nbsp;"," ",ignoreCase=true).replace("&#160;"," ").replace('\u00a0',' ').trim()
    if (text.equals("Free!", true) || text.equals("Free", true)) return "FREE"
    if (',' in text && !Regex("""\d{1,3}(?:,\d{3})+(?:\.\d+)?\s*[a-zA-Z]+""").matches(text)) return null
    val m = amount.matchEntire(text.replace(",", "")) ?: return null
    return m.groupValues[1].toBigDecimal().stripTrailingZeros().toPlainString() + " " + m.groupValues[2].uppercase()
}

data class Funds(val gp: Long?, val credit: Long?) {
    companion object {
        fun parse(body: String): Funds {
            val plain = body.replace(Regex("<[^>]+>")," ").replace("&nbsp;", " ").replace('\u00a0',' ')
            val balances = Regex("""(?i)([0-9][0-9,.]*)\s+(k?GP)\s*\[.*?([0-9][0-9,]*)\s+Credits?\s*\[""",RegexOption.DOT_MATCHES_ALL).find(plain)
            if (balances != null) {
                val (_, gp, unit, credits) = balances.groupValues
                return Funds(runCatching { BigDecimal(gp.replace(",","")).movePointRight(if (unit.equals("kGP",true)) 3 else 0).longValueExact() }.getOrNull(),
                    credits.replace(",","").toLongOrNull())
            }
            fun find(unit: String, scale: Int): Long? {
                val n = Regex("""(?i)Available:\s*(\d[\d,]*(?:\.\d+)?)\s+$unit\b""").find(plain)?.groupValues?.get(1)
                    ?: return null
                return runCatching { BigDecimal(n.replace(",","")).movePointRight(scale).longValueExact() }.getOrNull()
            }
            return Funds(find("kGP", 3) ?: find("GP", 0), find("Credits?", 0))
        }
    }
}

@Serializable data class Limits(val current: Int, val maximum: Int, val resetCost: Int)
@Serializable data class Profile(val displayName: String, val avatar: String? = null)
@Serializable data class Reply(val state: String, val href: String? = null)
data class Account(val id: String? = null, val profile: Profile? = null, val limits: Limits? = null, val funds: Funds? = null)
data class Preview(val ref: GalleryRef, val account: String?, val options: List<ArchiveOption>,
    val metadata: JsonObject?, val funds: Funds?, val fetched: Long = System.currentTimeMillis())

fun JsonObject?.field(name: String): String? =
    (this?.get(name) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
fun JsonObject?.title(japanese: Boolean) =
    field(if (japanese) "title_jpn" else "title") ?: field("title") ?: field("title_jpn")
fun JsonObject?.tags(): List<String> = (this?.get("tags") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
