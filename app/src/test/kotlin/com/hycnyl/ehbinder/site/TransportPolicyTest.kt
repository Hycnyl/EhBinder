package com.hycnyl.ehbinder.site

import com.sun.net.httpserver.HttpServer
import io.ktor.client.request.*
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Exercise the production OkHttp interceptor, which a MockEngine cannot run.
 * Only loopback, a synthetic form and a random port are involved. */
class TransportPolicyTest {
    @Test fun chargeableFormIsOneShotEvenWithRedirectRetryAfterOrNoResponse() = runBlocking {
        val received = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        val endpoint = "http://127.0.0.1:${server.address.port}"
        val body = "dltype=org&dlcheck=example"
        server.createContext("/") { exchange ->
            exchange.use {
                val bytes = it.requestBody.readBytes().decodeToString()
                val path = it.requestURI.path
                received += "${it.requestMethod} $path $bytes"
                val code = path.substringAfter('/').toIntOrNull() ?: 200
                if (code != 0) {
                    if (code in 300..399) it.responseHeaders.add("Location", "$endpoint/redirected")
                    if (code in listOf(408,503)) it.responseHeaders.add("Retry-After", "0")
                    it.sendResponseHeaders(code,-1)
                }
                // Code 0 closes the socket only after the entire form arrived.
            }
        }
        server.start()
        try {
            withTimeout(20_000) {
                networkClient().use { client ->
                    for (code in listOf(307,303,408,503,0)) {
                        received.clear()
                        val result = attempt {
                            client.post("$endpoint/$code") { setBody(body.toByteArray()) }.status.value
                        }
                        if (code == 0) assertTrue(result.isFailure) else assertEquals(code,result.getOrThrow())
                        assertEquals(listOf("POST /$code $body"),received.toList())
                    }
                }
            }
        } finally {
            server.stop(0)
        }
    }
}
