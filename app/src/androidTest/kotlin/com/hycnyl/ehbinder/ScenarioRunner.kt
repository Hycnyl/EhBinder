package com.hycnyl.ehbinder

import android.app.Application
import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnitRunner
import com.hycnyl.ehbinder.archive.Samples
import com.hycnyl.ehbinder.site.*
import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** This application and its simulated transport only exist in the test APK. */
class ScenarioRunner : AndroidJUnitRunner() {
    override fun newApplication(cl: ClassLoader, className: String, context: Context): Application =
        super.newApplication(cl, ScenarioApp::class.java.name, context)
}

class ScenarioApp : BinderApp() {
    val submissions = AtomicInteger()
    val downloads = AtomicInteger()
    private fun asset(path: String) = InstrumentationRegistry.getInstrumentation().context.assets.open(path).use { it.readBytes() }
    override val http by lazy {
        HttpClient(MockEngine { request ->
            when (request.url.encodedPath) {
                "/api.php" -> respond("""{"gmetadata":[{"gid":23001,"token":"9876543210",
                    "title":"Shared fixture","category":"Manga","filecount":"3","tags":["artist:Sky"]}]}""")
                "/archiver.php" -> if (request.method == HttpMethod.Post) {
                    check(submissions.incrementAndGet() == 1)
                    respond("""<div id="continue"><a href="https://fixture.invalid/book.zip">Ready</a></div>""")
                } else respond(asset("archives.html").decodeToString().replace("</body>",
                    """<p><a href="#" onclick="return do_hathdl('org')">Original</a></p><p>15.2 MB</p><p>1,200 GP</p></body>"""))
                "/book.zip" -> {
                    check(downloads.incrementAndGet() == 1)
                    check(request.headers[HttpHeaders.Cookie] == null)
                    val images = listOf("01.jpg","02.webp","03.png").map { asset("pages/$it") }
                    val data = Samples.create(File(cacheDir,"ui.zip"),data=images).readBytes()
                    respond(data, headers=headersOf(HttpHeaders.ContentLength,data.size.toString()))
                }
                "/exchange.php" -> respond("Available: 10,500 GP Available: 89 Credits")
                "/home.php" -> respond("""<div class="homebox"><strong>746</strong><strong>1200</strong><strong>5</strong></div>""")
                else -> respond("",HttpStatusCode.NotFound)
            }
        })
    }
    override val site by lazy {
        SiteClient(http,object : Session {
            override fun header(url: String) = "ipb_member_id=42; ipb_pass_hash=example"
            override suspend fun store(url: String, cookie: String) {}
            override suspend fun clear() {}
            override fun flush() {}
        },"Test")
    }
}
