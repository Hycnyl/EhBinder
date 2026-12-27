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
// Adapted from EhEngine, GalleryApiParser and PostLogin in EhViewer-Revived d47ea5ba.
package com.hycnyl.ehbinder.site

import io.ktor.client.*
import io.ktor.client.engine.okhttp.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.jvm.javaio.*
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okhttp3.RequestBody
import okio.BufferedSink

fun networkClient() = HttpClient(OkHttp) {
    expectSuccess = false
    followRedirects = false
    engine {
        config {
            followRedirects(false)
            followSslRedirects(false)
            retryOnConnectionFailure(false)
            connectTimeout(20, TimeUnit.SECONDS)
            readTimeout(45, TimeUnit.SECONDS)
            addInterceptor { chain ->
                val request = chain.request()
                val body = request.body
                if (body == null || request.method != "POST") chain.proceed(request) else {
                    // Disallow transparent replay even on HTTP 408/503 follow-ups.
                    val oneShot = object : RequestBody() {
                        override fun isOneShot() = true
                        override fun contentLength() = body.contentLength()
                        override fun contentType() = body.contentType()
                        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
                    }
                    chain.proceed(request.newBuilder().post(oneShot).build())
                }
            }
        }
    }
}

interface ArchiveSite {
    fun account(): String?
    suspend fun quotes(ref: GalleryRef): Pair<List<ArchiveOption>, Funds?>
    suspend fun metadata(refs: List<GalleryRef>): Map<GalleryRef, JsonObject>
    suspend fun submit(ref: GalleryRef, option: ArchiveOption, account: String): Reply
    suspend fun check(ref: GalleryRef): Reply
}

suspend fun ArchiveSite.preview(ref: GalleryRef) = coroutineScope {
    val id = account()
    val info = async { attempt { metadata(listOf(ref))[ref] }.getOrNull() }
    val (options, funds) = quotes(ref)
    val metadata = info.await()
    require(options.isNotEmpty() && id == account())
    Preview(ref,id,options,metadata,funds)
}

class SiteClient(
    private val http: HttpClient,
    val session: Session,
    private val userAgent: String,
) : ArchiveSite {
    private val throttle = Mutex()
    private val identity = Mutex()
    private var previous = 0L
    private var burst = 0
    override fun account() = session.account()

    private suspend fun page(
        url: String, referer: String? = null, origin: String? = null,
        form: List<Pair<String,String>>? = null, json: String? = null,
        charged: Boolean = false, matchAccount: String? = null,
    ): String = withContext(Dispatchers.IO) {
        require(allowedSite(url))
        val cookies = session.header(url)
        if (matchAccount != null) {
            val id = cookieMap(cookies.orEmpty())["ipb_member_id"] ?: error("Sign in")
            require("member:$id".sha256() == matchAccount && account() == matchAccount)
        }
        http.prepareRequest(url) {
            header(HttpHeaders.UserAgent, userAgent)
            header(HttpHeaders.AcceptEncoding, "identity")
            if (cookies != null) header(HttpHeaders.Cookie, cookies)
            if (referer != null) header(HttpHeaders.Referrer, referer)
            if (origin != null) header(HttpHeaders.Origin, origin)
            if (form != null || json != null) {
                method = HttpMethod.Post
                contentType(if (json != null) ContentType.Application.Json else ContentType.Application.FormUrlEncoded)
                setBody((json ?: form!!.formUrlEncode()).toByteArray())
            }
        }.execute { response ->
            response.headers.getAll(HttpHeaders.SetCookie)?.forEach { session.store(url, it) }
            if (!response.status.isSuccess()) {
                if (!charged && url.startsWith(LOGIN) && response.status.value in 300..399) return@execute ""
                error("Site response")
            }
            val output = ByteArrayOutputStream()
            response.bodyAsChannel().toInputStream().use { input ->
                val buffer = ByteArray(16384)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(output.size() + n <= 4 * 1024 * 1024)
                    output.write(buffer,0,n)
                }
            }
            output.toString("UTF-8")
        }
    }

    suspend fun signIn(name: String, password: String) = identity.withLock {
        require(name.isNotBlank() && password.isNotEmpty())
        val referer = "$LOGIN&CODE=00"
        session.clear()
        page("$LOGIN&CODE=01", referer, FORUMS, listOf("referer" to referer, "b" to "", "bt" to "",
            "UserName" to name, "PassWord" to password, "CookieDate" to "1"))
        finishLogin()
    }

    suspend fun cookieLogin(member: String, hash: String, igneous: String) = identity.withLock {
        session.clear()
        session.installIdentity(member.trim(), hash.trim(), igneous.trim())
        finishLogin()
    }

    suspend fun finishLogin() {
        val values = cookieMap(session.header(Site.E.origin).orEmpty())
        val ex = cookieMap(session.header(Site.EX.origin).orEmpty())
        val member = values["ipb_member_id"] ?: error("Sign in")
        val hash = values["ipb_pass_hash"] ?: error("Sign in")
        if (ex["ipb_member_id"] != member || ex["ipb_pass_hash"] != hash) session.installIdentity(member,hash)
        require(account() != null)
        attempt { page("https://e-hentai.org/news.php") }
        coroutineScope {
            Site.entries.forEach { s -> launch {
                val settings = "${s.origin}/uconfig.php"
                // Like Revived, repeat the read-only EX initialization once when
                // the first response establishes the session via a redirect.
                if (attempt { page(settings) }.isFailure && s==Site.EX) attempt { page(settings) }
            } }
        }
        session.flush()
    }

    suspend fun logout() = identity.withLock { session.clear() }

    suspend fun details(): Account = coroutineScope {
        val id = account() ?: return@coroutineScope Account()
        val p = async { attempt {
            val link = NativeParser.profileUrl(page("$FORUMS/"))
            val url = URI("$FORUMS/").resolve(link.replace("&amp;","&")).toString()
            NativeParser.profile(page(url, "$FORUMS/"))
        }.getOrNull() }
        val l = async { attempt { NativeParser.limits(page("https://e-hentai.org/home.php")) }.getOrNull() }
        val f = async { attempt { funds() }.getOrNull() }
        Account(id, p.await(), l.await(), f.await()).takeIf { id == account() } ?: Account(account())
    }
    private suspend fun funds() = Funds.parse(page("https://e-hentai.org/exchange.php?t=gp"))

    override suspend fun quotes(ref: GalleryRef) = coroutineScope {
        val ex = if (ref.site == Site.EX) async { attempt { funds() }.getOrNull() } else null
        val body = page(ref.archiveUrl, ref.url)
        NativeParser.archives(body) to (ex?.await() ?: Funds.parse(body))
    }

    override suspend fun metadata(refs: List<GalleryRef>): Map<GalleryRef, JsonObject> = buildMap {
        for ((site, group) in refs.groupBy { it.site }) {
            for (batch in group.distinctBy { it.gid }.chunked(25)) {
                val body = buildJsonObject {
                    put("method", "gdata")
                    putJsonArray("gidlist") {
                        for (ref in batch) addJsonArray { add(ref.gid); add(ref.token) }
                    }
                    put("namespace", 1)
                }
                val rows = throttle.withLock {
                    val elapsed = (System.nanoTime() - previous) / 1_000_000
                    if (elapsed >= 5000) burst = 0
                    if (burst >= 5) { delay((5000 - elapsed).coerceAtLeast(0)); burst = 0 }
                    burst++
                    previous = System.nanoTime()
                    val text = page(site.api, batch.first().url, site.origin, json = body.toString())
                    codec.parseToJsonElement(text).jsonObject["gmetadata"]?.jsonArray ?: error("No metadata")
                }
                for (value in rows) {
                    val row = value as? JsonObject ?: continue
                    val ref = batch.find { it.gid == row.field("gid")?.toLongOrNull() } ?: continue
                    if (row.field("error") != null || row.field("token")?.lowercase()?.let { it != ref.token } == true) continue
                    if (row.title(false) != null) put(ref,row)
                }
            }
        }
    }

    override suspend fun submit(ref: GalleryRef, option: ArchiveOption, account: String): Reply = identity.withLock {
        require(option.price != null && this.account() == account)
        val params = if (option.isHath) listOf("hathdl_xres" to option.res)
            else listOf("dltype" to option.res, "dlcheck" to
                if (option.res == "org") "Download Original Archive" else "Download Resample Archive")
        // This is the only paid POST call. Even an empty response is never replayed.
        val body = page(ref.archiveUrl,ref.url,ref.site.origin,params,charged = true,matchAccount = account)
        reply(ref, body)
    }
    override suspend fun check(ref: GalleryRef) = reply(ref, page(ref.archiveUrl,ref.url))
    private fun reply(ref: GalleryRef, body: String): Reply {
        val result = NativeParser.reply(body)
        val href = result.href ?: return result
        val uri = URI(ref.archiveUrl).resolve(href)
        require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.fragment == null)
        val suffix = when {
            uri.query.isNullOrBlank() -> if (uri.rawQuery == null) "?start=1" else "start=1"
            uri.query.split("&").any { it.startsWith("start=") } -> ""
            else -> "&start=1"
        }
        return result.copy(href = uri.toString() + suffix)
    }
}
