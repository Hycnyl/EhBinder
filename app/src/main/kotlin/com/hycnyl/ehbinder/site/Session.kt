// Account cookies and WebView bridge adapted from EhCookieStore.kt and PostLogin.kt
// in Hycnyl/EhViewer-Revived d47ea5ba. The system cookie jar is app-private.
package com.hycnyl.ehbinder.site

import android.webkit.CookieManager
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

const val FORUMS = "https://forums.e-hentai.org"
const val LOGIN = "$FORUMS/index.php?act=Login"
private val trusted = setOf("e-hentai.org", "exhentai.org", "api.e-hentai.org", "s.exhentai.org", "forums.e-hentai.org")
fun allowedSite(url: String): Boolean = runCatching {
    val uri = URI(url)
    uri.scheme == "https" && uri.port in listOf(-1,443) && uri.rawUserInfo == null && uri.host.lowercase() in trusted
}.getOrDefault(false)

fun cookieMap(value: String) = value.split(';').map { it.trim() }.filter { '=' in it }
    .associate { it.substringBefore('=') to it.substringAfter('=') }
interface Session {
    fun header(url: String): String?
    suspend fun store(url: String, cookie: String)
    suspend fun clear()
    fun flush()
    fun account(): String? {
        val cookies = cookieMap(header(Site.E.origin).orEmpty())
        val member = cookies["ipb_member_id"]?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        return if (cookies["ipb_pass_hash"].isNullOrEmpty()) null else "member:$member".sha256()
    }
}

class WebSession : Session {
    private val manager = CookieManager.getInstance().apply { setAcceptCookie(true) }
    override fun header(url: String): String? {
        if (!allowedSite(url)) return null
        val base = manager.getCookie(url)?.split(';')?.map { it.trim() }?.filterNot {
            it.startsWith("__utmp=") || it.startsWith("nw=")
        }.orEmpty()
        return (base + if (URI(url).host == Site.E.host) listOf("nw=1") else emptyList())
            .joinToString("; ").ifEmpty { null }
    }
    override suspend fun store(url: String, cookie: String) {
        if (!allowedSite(url) || cookie.startsWith("__utmp=")) return
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { cont ->
                manager.setCookie(url, cookie) { cont.resume(Unit) }
            }
        }
    }
    override suspend fun clear() = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine { cont ->
            manager.removeAllCookies { cont.resume(Unit) }
        }
        flush()
    }
    override fun flush() = manager.flush()
}

suspend fun Session.installIdentity(member: String, hash: String, igneous: String? = null) {
    require(member.toLongOrNull()?.let { it > 0 } == true)
    val safe = Regex("""[A-Za-z0-9._~%+/-]{1,512}={0,2}""")
    require(hash.matches(safe) && (igneous.isNullOrBlank() || igneous.matches(safe)))
    for (site in Site.entries) {
        val attrs = "; Domain=.${site.host}; Path=/; Secure; HttpOnly; Max-Age=31536000"
        store(site.origin, "ipb_member_id=$member$attrs")
        store(site.origin, "ipb_pass_hash=$hash$attrs")
        if (site == Site.EX && !igneous.isNullOrBlank()) store(site.origin,"igneous=$igneous$attrs")
    }
    flush()
}
