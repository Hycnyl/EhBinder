package com.hycnyl.ehbinder.site

import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class SiteTest {
    private val ref = GalleryRef(Site.E, 1234, "012345abcd")
    private val html get() = javaClass.getResource("/archives.html")!!.readText()
    private val session = object : Session {
        override fun header(url: String) = "ipb_member_id=42; ipb_pass_hash=sample"
        override suspend fun store(url: String, cookie: String) {}
        override suspend fun clear() {}
        override fun flush() {}
    }
    @Test fun strictLinks() {
        assertEquals(ref, GalleryRef.parse("Title\nhttps://e-hentai.org/g/1234/012345abcd/?p=1"))
        assertEquals(ref, GalleryRef.parse("http://e-hentai.org/lofi/g/1234/012345ABCD"))
        assertEquals(ref.copy(site = Site.EX), GalleryRef.parse("https://exhentai.org/mpv/1234/012345abcd/"))
        listOf("https://fakee-hentai.org/g/1234/012345abcd", "https://e-hentai.org@g.co/g/1234/012345abcd",
            ref.url+"more", ref.url.dropLast(1)+"0", "1234/012345abcd", "https://e-hentai.org/g/0/012345abcd",
            "http://e-hentai.org:1234/g/1234/012345abcd", "https://exhentai.org/lofi/g/1234/012345abcd"
        ).forEach { assertNull(it, GalleryRef.parse(it)) }
        assertFalse(allowedSite("https://e-hentai.org.example.org/"))
        assertFalse(allowedSite("https://evil@e-hentai.org/"))
    }
    @Test fun cborAndUnits() {
        val list = NativeParser.archives(html)
        assertEquals(listOf("org", "res", "hath-1280"), list.map { it.id })
        assertEquals("1200 GP", list[0].price)
        assertEquals("FREE", list[1].price)
        assertNull(priceKey("Unknown"))
        assertNull(priceKey("1,23 Credits"))
        assertEquals(Funds(10500, 89), Funds.parse(html))
        assertEquals(Funds(1234500, 900), Funds.parse("Available: 900 Credits<br>Available: 1,234.5 kGP"))
        assertEquals("UNKNOWN",NativeParser.reply("").state)
        assertEquals("FUNDS",NativeParser.reply("You do not have enough funds to download this archive.").state)
        assertEquals(42, NativeParser.limits("""<div class="homebox"><strong>42</strong><strong>1,200</strong><strong>5</strong></div>""").current)
    }
    @Test fun previewNeverOrdersAndMatchesOriginalByGid() = runBlocking {
        val calls = CopyOnWriteArrayList<String>()
        val engine = MockEngine { r ->
            calls += r.method.value + " " + r.url.encodedPath
            if (r.url.encodedPath == "/api.php") {
                val body = codec.parseToJsonElement(r.body.toByteArray().decodeToString()).jsonObject
                assertEquals("1",body.field("namespace"))
                respond("""{"gmetadata":[{"gid":678,"title":"Other"},{"gid":1234,"token":"012345abcd","title":"Three","parent_gid":17,"tags":["artist:Example"]}]}""")
            } else respond(html)
        }
        HttpClient(engine).use { http ->
            val p = SiteClient(http,session,"Test").preview(ref)
            assertEquals(3,p.options.size)
            assertEquals("17",p.metadata.field("parent_gid"))
            assertEquals(listOf("GET /archiver.php","POST /api.php"),calls.sorted())
        }
    }
    @Test fun metadataBatchesBySiteAndNeverUsesResponsePosition() = runBlocking {
        val requested = (1L..26L).map { ref.copy(gid=it) } + ref.copy(site=Site.EX,gid=27)
        val batches = mutableListOf<Pair<String, Int>>()
        val engine = MockEngine { r ->
            val body = codec.parseToJsonElement(r.body.toByteArray().decodeToString()).jsonObject
            assertEquals("gdata",body.field("method"))
            assertEquals("1",body.field("namespace"))
            val ids = body["gidlist"]!!.jsonArray.map { it.jsonArray[0].jsonPrimitive.long }
            batches += r.url.host to ids.size
            val rows = ids.reversed().map {
                if (it==2L) """{"gid":2,"title":"Wrong token","token":"1234567890"}"""
                else """{"gid":$it,"filecount":"1","title":"Item $it","tags":["group:S"],"parent_gid":1000}"""
            }
            respond("""{"gmetadata":[${rows.joinToString(",")}]}""")
        }
        HttpClient(engine).use {
            val result=SiteClient(it,session,"Test").metadata(requested)
            assertEquals(listOf("api.e-hentai.org" to 25,"api.e-hentai.org" to 1,"s.exhentai.org" to 1),batches)
            assertEquals(26,result.size)
            assertFalse(requested[1] in result)
            assertEquals("Item 1",result[requested.first()].field("title"))
            assertEquals("1000",result[requested.last()].field("parent_gid"))
        }
    }

    @Test fun ambiguousEditionPricesAreNotOffered() {
        assertEquals("1200 GP",priceKey("1,200&nbsp;GP"))
        val conflicting = html.replace("""value="res"""","""value="org"""")
        assertTrue(NativeParser.archives(conflicting).none { !it.isHath && it.res=="org" })
    }

    @Test fun remoteAndLocalFormsStaySeparate() = runBlocking {
        val requests = mutableListOf<Parameters>()
        val engine = MockEngine { r ->
            assertEquals(HttpMethod.Post,r.method)
            assertEquals(ref.url,r.headers[HttpHeaders.Referrer])
            assertEquals(ref.site.origin,r.headers[HttpHeaders.Origin])
            requests += parseQueryString(r.body.toByteArray().decodeToString().replace("+","%20"))
            respond("<p>Your H@H download has been queued.</p>")
        }
        HttpClient(engine).use { http ->
            val api=SiteClient(http,session,"Test")
            val opts=NativeParser.archives(html)
            for (opt in opts) api.submit(ref,opt,api.account()!!)
            assertEquals("Download Original Archive",requests[0]["dlcheck"])
            assertEquals("res",requests[1]["dltype"])
            assertEquals("Download Resample Archive",requests[1]["dlcheck"])
            assertEquals(setOf("hathdl_xres"),requests[2].names())
            assertEquals("1280",requests[2]["hathdl_xres"])
        }
    }

    @Test fun acknowledgementLossDoesNotReplay() = runBlocking {
        var count = 0
        val engine = MockEngine { r ->
            if (r.method == HttpMethod.Post) { count++; throw java.io.IOException("simulated disconnect") }
            respond("""<div id="continue"><a href="https://example.org/pkg?x=2&amp;y=1">Download</a></div>""")
        }
        HttpClient(engine).use { http ->
            val api = SiteClient(http,session,"Test")
            assertTrue(attempt { api.submit(ref,NativeParser.archives(html).first(),api.account()!!) }.isFailure)
            assertEquals("https://example.org/pkg?x=2&y=1&start=1",api.check(ref).href)
            assertEquals(1,count)
        }
    }
}
