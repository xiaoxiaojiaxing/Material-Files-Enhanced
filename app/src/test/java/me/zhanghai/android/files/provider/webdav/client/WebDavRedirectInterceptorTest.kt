package me.zhanghai.android.files.provider.webdav.client

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class WebDavRedirectInterceptorTest {
    @Test
    fun closingReadOnlyChannelDoesNotInvalidateParentDirectory() {
        val directory = testPath("directory", null)
        val path = testPath("file", directory)
        val client = OkHttpClient.Builder().followRedirects(false).build()
        val resource = at.bitfire.dav4jvm.DavResource(client, okhttp3.HttpUrl.Builder()
            .scheme("http").host("localhost").build())
        me.zhanghai.android.files.provider.common.LocalWatchService().use { watcher ->
            watcher.register(directory, arrayOf(java8.nio.file.StandardWatchEventKinds.ENTRY_MODIFY))
            fun open(writable: Boolean) =
                me.zhanghai.android.files.provider.common.NotifyEntryModifiedSeekableByteChannel(
                    FileByteChannel(resource, PatchSupport.NONE, false), path, writable
                )
            open(false).close()
            assertNull(watcher.poll())
            open(true).close()
            val event = checkNotNull(watcher.poll()).pollEvents().single()
            assertEquals(java8.nio.file.StandardWatchEventKinds.ENTRY_MODIFY, event.kind())
            assertEquals(path, event.context())
        }
    }

    private fun testPath(name: String, parent: java8.nio.file.Path?): java8.nio.file.Path =
        java.lang.reflect.Proxy.newProxyInstance(
            java8.nio.file.Path::class.java.classLoader, arrayOf(java8.nio.file.Path::class.java)
        ) { proxy, method, args ->
            when (method.name) {
                "getParent" -> parent
                "hashCode" -> name.hashCode()
                "equals" -> proxy === args?.get(0)
                "toString" -> name
                else -> error("Unexpected Path call: ${method.name}")
            }
        } as java8.nio.file.Path

    @Test
    fun playbackChannelStartsWithShortRangeAndGrowsWithinExistingCap() {
        MockWebServer().use { server ->
            server.start()
            val client = OkHttpClient.Builder().followRedirects(false).build()
            val resource = at.bitfire.dav4jvm.DavResource(client, server.url("/test"))
            val lengths = listOf(131072, 262144, 524288, 1048576, 1048576)
            var position = 0
            for (length in lengths) {
                val end = position + length - 1
                server.enqueue(MockResponse.Builder().code(206)
                    .addHeader("Content-Range", "bytes $position-$end/*")
                    .body(okio.Buffer().write(ByteArray(length) { 4 })).build())
                position += length
            }
            FileByteChannel(resource, PatchSupport.NONE, false, initialReadSize = lengths[0]).use { channel ->
                var offset = 0
                for (length in lengths.dropLast(1)) {
                    val buffer = ByteBuffer.allocate(length)
                    assertEquals(length, channel.read(buffer))
                    assertEquals(4, buffer[0].toInt())
                    assertEquals("bytes=$offset-${offset + length - 1}",
                        server.takeRequest(3, TimeUnit.SECONDS)?.headers?.get("Range"))
                    offset += length
                }
                assertEquals("bytes=$offset-${offset + lengths.last() - 1}",
                    server.takeRequest(3, TimeUnit.SECONDS)?.headers?.get("Range"))
            }
        }
    }

    @Test
    fun onlyConfirmedUnsatisfiedRangesCountAsEof() {
        MockWebServer().use { server ->
            server.start()
            val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build()
            val resource = at.bitfire.dav4jvm.DavResource(client, server.url("/test"))
            server.enqueue(MockResponse.Builder().code(416).addHeader("Content-Range", "bytes */4").build())
            assertNull(resource.getRangeCompat("*/*", 4, 4, null))
            server.enqueue(MockResponse.Builder().code(416).body("upstream open failed").build())
            org.junit.Assert.assertThrows(at.bitfire.dav4jvm.exception.HttpException::class.java) {
                resource.getRangeCompat("*/*", 0, 4, null)
            }
            server.enqueue(MockResponse.Builder().code(416).addHeader("Content-Range", "bytes */4").build())
            org.junit.Assert.assertThrows(at.bitfire.dav4jvm.exception.HttpException::class.java) {
                resource.getRangeCompat("*/*", 0, 4, null)
            }
        }
    }

    @Test
    fun rejectsMismatchedRangeBeforePassingBytesToReaders() {
        MockWebServer().use { server ->
            server.start()
            val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build()
            val resource = at.bitfire.dav4jvm.DavResource(client, server.url("/test"))
            server.enqueue(MockResponse.Builder().code(206).addHeader("Content-Range", "bytes 1-3/4").body("est").build())
            org.junit.Assert.assertThrows(IOException::class.java) {
                resource.getRangeCompat("*/*", 0, 4, null)
            }
            server.enqueue(MockResponse.Builder().code(206).addHeader("Content-Range", "bytes 0-3/4").body("es").build())
            org.junit.Assert.assertThrows(IOException::class.java) {
                resource.getRangeCompat("*/*", 0, 4, null)
            }
            server.enqueue(MockResponse.Builder().code(206).addHeader("Content-Range", "bytes 2-3/4").body("st").build())
            assertEquals("st", resource.getRangeCompat("*/*", 2, 4, null)?.bufferedReader()?.use { it.readText() })
        }
    }

    @Test
    fun interruptedRangeReadCancelsTheHttpCall() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(206).body("test")
                .addHeader("Content-Range", "bytes 0-3/4").bodyDelay(5, TimeUnit.SECONDS).build())
            val cancelled = CountDownLatch(1)
            val client = OkHttpClient.Builder().followRedirects(false).eventListener(
                object : okhttp3.EventListener() {
                    override fun canceled(call: okhttp3.Call) {
                        cancelled.countDown()
                    }
                }
            ).build()
            val resource = at.bitfire.dav4jvm.DavResource(client, server.url("/test"))
            Executors.newSingleThreadExecutor().use { executor ->
                FileByteChannel(resource, PatchSupport.NONE, false).use { channel ->
                    val read = executor.submit<Int> { channel.read(ByteBuffer.allocate(4)) }
                    assertEquals("bytes=0-1048575", server.takeRequest(3, TimeUnit.SECONDS)?.headers?.get("Range"))
                    assertTrue(read.cancel(true))
                    assertTrue("Interrupted read must cancel the HTTP request", cancelled.await(2, TimeUnit.SECONDS))
                }
            }
        }
    }

    @Test
    fun onlyEmbeddedCapacityResponsesRetryTheSameRange() {
        MockWebServer().use { server ->
            server.start()
            val client = OkHttpClient.Builder().followRedirects(false).build()
            val resource = at.bitfire.dav4jvm.DavResource(client, server.url("/test"))
            val overloaded = MockResponse.Builder().code(503).addHeader("Retry-After", "1").build()
            server.enqueue(overloaded)
            org.junit.Assert.assertThrows(at.bitfire.dav4jvm.exception.ServiceUnavailableException::class.java) {
                resource.getRangeCompat("*/*", 2, 2, null, RangeCallCancellation(5_000))
            }
            assertEquals(1, server.requestCount)
            server.enqueue(overloaded)
            server.enqueue(overloaded)
            server.enqueue(MockResponse.Builder().code(206).body("st")
                .addHeader("Content-Range", "bytes 2-3/4").build())
            assertEquals("st", resource.getRangeCompat(
                "*/*", 2, 2, null, RangeCallCancellation(5_000), retryEmbeddedCapacity = true
            )?.bufferedReader()?.use { it.readText() })
            assertEquals(4, server.requestCount)
            repeat(4) {
                assertEquals("bytes=2-3", server.takeRequest(1, TimeUnit.SECONDS)?.headers?.get("Range"))
            }
            repeat(3) { server.enqueue(overloaded) }
            org.junit.Assert.assertThrows(at.bitfire.dav4jvm.exception.ServiceUnavailableException::class.java) {
                resource.getRangeCompat("*/*", 2, 2, null, RangeCallCancellation(5_000), retryEmbeddedCapacity = true)
            }
            assertEquals(7, server.requestCount)
        }
    }

    @Test
    fun embeddedOpenListKeepsMetadataLocalAndFollowsOnlyDownloadRedirects() {
        MockWebServer().use { local ->
            MockWebServer().use { download ->
                local.start()
                download.start()
                val file = local.url("/dav/ali/test.txt")
                val signed = download.url("/blob?signature=test")
                local.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse = when (request.method) {
                        "PROPFIND" -> MockResponse.Builder().code(207).body(
                            """<D:multistatus xmlns:D="DAV:"><D:response><D:href>/dav/ali/test.txt</D:href>
                                <D:propstat><D:prop><D:getcontentlength>4</D:getcontentlength></D:prop>
                                <D:status>HTTP/1.1 200 OK</D:status></D:propstat>
                                </D:response></D:multistatus>""".trimIndent()
                        ).build()
                        else -> MockResponse.Builder().code(302).addHeader("Location", signed).build()
                    }
                }
                download.enqueue(MockResponse.Builder().code(206).body("es")
                    .addHeader("Content-Range", "bytes 1-2/4").build())

                val authority = Authority.fromHttpUrl(file, "admin")
                val authenticator = object : Authenticator {
                    override fun getAuthentication(authority: Authority): Authentication =
                        AccessTokenAuthentication("loopback-only")
                }
                val client = Client.createEmbeddedClient(authority, authenticator, OkHttpClient())
                val propfind = Request.Builder().url(file).header("Depth", "0")
                    .method("PROPFIND", "<D:propfind xmlns:D=\"DAV:\"/>".toRequestBody()).build()
                val get = Request.Builder().url(file).header("Range", "bytes=1-2").build()
                client.newCall(propfind).execute().use { assertEquals(207, it.code) }
                client.newCall(get).execute().use {
                    assertEquals(206, it.code)
                    assertEquals("es", it.body.string())
                }
                // A download redirect must not affect a later metadata lookup for the same path.
                client.newCall(propfind).execute().use { assertEquals(207, it.code) }
                val localRequests = drain(local)
                assertEquals(listOf("PROPFIND", "GET", "PROPFIND"), localRequests.map { it.method })
                assertTrue(localRequests.all { it.headers["Authorization"] == "Bearer loopback-only" })
                val request = download.takeRequest(1, TimeUnit.SECONDS)!!
                assertEquals("signature=test", request.url.encodedQuery)
                assertEquals("bytes=1-2", request.headers["Range"])
                assertNull(request.headers["Authorization"])
                assertEquals(1, download.requestCount)
            }
        }
    }

    @Test
    fun embeddedOpenListDoesNotReplayDavWritesAtDownloadUrl() {
        MockWebServer().use { local ->
            MockWebServer().use { download ->
                local.start()
                download.start()
                val file = local.url("/dav/ali/test.txt")
                local.enqueue(MockResponse.Builder().code(307)
                    .addHeader("Location", download.url("/not-dav")).build())
                val authority = Authority.fromHttpUrl(file, "admin")
                val authenticator = object : Authenticator {
                    override fun getAuthentication(authority: Authority): Authentication = NoneAuthentication
                }
                val client = Client.createEmbeddedClient(authority, authenticator, OkHttpClient())
                val request = Request.Builder().url(file).delete().build()
                val failure = org.junit.Assert.assertThrows(IOException::class.java) {
                    client.newCall(request).execute().close()
                }
                assertTrue(failure.message!!.contains("DELETE"))
                assertEquals(1, local.requestCount)
                assertEquals(0, download.requestCount)
            }
        }
    }

    private fun drain(server: MockWebServer): List<RecordedRequest> {
        val requests = mutableListOf<RecordedRequest>()
        while (true) {
            requests += server.takeRequest(1, TimeUnit.SECONDS) ?: break
        }
        return requests
    }

    @Test
    fun resolvesFrontEndRedirectAndAuthenticatesTarget() {
        val heldCertificate = HeldCertificate.Builder()
            .commonName("localhost")
            .addSubjectAlternativeName("127.0.0.1")
            .build()
        val certificates = HandshakeCertificates.Builder()
            .heldCertificate(heldCertificate)
            .addTrustedCertificate(heldCertificate.certificate)
            .build()

        val loopback = InetAddress.getByName("127.0.0.1")
        fun MockWebServer.loopbackUrl(path: String) =
            url(path).newBuilder().host("127.0.0.1").build()

        val httpsServer = MockWebServer()
        httpsServer.useHttps(certificates.sslSocketFactory())
        httpsServer.start(loopback, 0)
        val httpServer = MockWebServer()
        httpServer.start(loopback, 0)
        try {
            val target = httpServer.loopbackUrl("/moved/?token=abc").toString()

            // Front end rejects WebDAV methods and HEAD, but redirects a normal GET.
            httpsServer.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse.Builder()
                        .code(if (request.method == "HEAD") 405 else 302)
                        .addHeader("Location", target)
                        .build()
            }
            var propfindCount = 0
            httpServer.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when {
                    request.method == "GET" -> MockResponse.Builder().code(200).body("ok").build()
                    request.method == "PROPFIND" && propfindCount++ == 0 ->
                        MockResponse.Builder()
                            .code(401)
                            .addHeader("WWW-Authenticate", "Basic realm=\"dav\"")
                            .body("unauthorized")
                            .build()
                    else -> MockResponse.Builder()
                        .code(207)
                        .body("""<?xml version="1.0"?><D:multistatus xmlns:D="DAV:"/>""")
                        .build()
                }
            }

            val authority = Authority(Protocol.DAVS, "a.xyz", 443, "user")
            val authenticator = object : Authenticator {
                override fun getAuthentication(authority: Authority): Authentication =
                    PasswordAuthentication("pass")
            }
            val authInterceptor = Client.OkHttpAuthenticatorInterceptor(
                authenticator, authority, useRequestHost = true
            )
            val sslFactory = certificates.sslSocketFactory()
            val trustManager = certificates.trustManager
            val probeUrlInterceptor = LastRequestUrlInterceptor()
            val probeClient = OkHttpClient.Builder()
                .followRedirects(true)
                .followSslRedirects(true)
                .sslSocketFactory(sslFactory, trustManager)
                .addNetworkInterceptor(probeUrlInterceptor)
                .addNetworkInterceptor(authInterceptor)
                .authenticator(authInterceptor)
                .build()
            val followUpClient = OkHttpClient.Builder()
                .followRedirects(false)
                .sslSocketFactory(sslFactory, trustManager)
                .addNetworkInterceptor(authInterceptor)
                .authenticator(authInterceptor)
                .build()
            val redirectInterceptor = WebDavRedirectInterceptor().apply {
                this.probeClient = probeClient
                this.probeUrlInterceptor = probeUrlInterceptor
                this.followUpClient = followUpClient
            }
            val client = OkHttpClient.Builder()
                .followRedirects(false)
                .sslSocketFactory(sslFactory, trustManager)
                .addInterceptor(redirectInterceptor)
                .addNetworkInterceptor(authInterceptor)
                .authenticator(authInterceptor)
                .build()

            val request = Request.Builder()
                .url(httpsServer.loopbackUrl("/dav/"))
                .method("PROPFIND", "<D:propfind/>".toRequestBody("application/xml".toMediaType()))
                .header("Destination", httpsServer.loopbackUrl("/dav/source").toString())
                .build()
            client.newCall(request).execute().use { response ->
                assertEquals(207, response.code)
            }

            val onFrontEnd = drain(httpsServer)
            val onTarget = drain(httpServer)
            println("FRONTEND: " + onFrontEnd.joinToString { "${it.method} ${it.url}" })
            println("TARGET: " + onTarget.joinToString { "${it.method} ${it.url.encodedPath}" })
            assertTrue(onFrontEnd.any { it.method == "HEAD" })
            assertTrue(onFrontEnd.any { it.method == "GET" })

            val propfinds = onTarget.filter { it.method == "PROPFIND" }
            assertEquals(2, propfinds.size)
            assertNull(propfinds[0].headers["Authorization"])
            val authenticatedPropfind = propfinds[1]
            assertEquals("/moved/", authenticatedPropfind.url.encodedPath)
            assertEquals("token=abc", authenticatedPropfind.url.encodedQuery)
            assertEquals("<D:propfind/>", authenticatedPropfind.body!!.utf8())
            assertTrue(authenticatedPropfind.headers["Authorization"]!!.startsWith("Basic "))
            assertEquals(
                httpServer.loopbackUrl("/dav/source").toString(),
                authenticatedPropfind.headers["Destination"]
            )
        } finally {
            httpsServer.close()
            httpServer.close()
        }
    }

    @Test
    fun mapsFrontEndPrefixToTargetWebDavPath() {
        val heldCertificate = HeldCertificate.Builder()
            .commonName("localhost")
            .addSubjectAlternativeName("127.0.0.1")
            .build()
        val certificates = HandshakeCertificates.Builder()
            .heldCertificate(heldCertificate)
            .addTrustedCertificate(heldCertificate.certificate)
            .build()
        val loopback = InetAddress.getByName("127.0.0.1")
        fun MockWebServer.loopbackUrl(path: String) =
            url(path).newBuilder().host("127.0.0.1").build()

        val httpsServer = MockWebServer()
        httpsServer.useHttps(certificates.sslSocketFactory())
        httpsServer.start(loopback, 0)
        val httpServer = MockWebServer()
        httpServer.start(loopback, 0)
        try {
            httpsServer.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse.Builder()
                        .code(302)
                        .addHeader("Location", httpServer.loopbackUrl("/").toString())
                        .build()
            }
            httpServer.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when {
                    request.method == "GET" -> MockResponse.Builder().code(200).body("ok").build()
                    request.method == "OPTIONS" && request.url.encodedPath == "/dav" ->
                        MockResponse.Builder()
                            .code(200)
                            .addHeader("Dav", "1, 2")
                            .addHeader("Allow", "OPTIONS, PROPFIND")
                            .build()
                    request.method == "PROPFIND" && request.url.encodedPath == "/dav" ->
                        MockResponse.Builder()
                            .code(207)
                            .body("""<?xml version="1.0"?><D:multistatus xmlns:D="DAV:"/>""")
                            .build()
                    else -> MockResponse.Builder().code(405).build()
                }
            }

            val sslFactory = certificates.sslSocketFactory()
            val trustManager = certificates.trustManager
            val probeUrlInterceptor = LastRequestUrlInterceptor()
            val probeClient = OkHttpClient.Builder()
                .followRedirects(true)
                .followSslRedirects(true)
                .sslSocketFactory(sslFactory, trustManager)
                .addNetworkInterceptor(probeUrlInterceptor)
                .build()
            val followUpClient = OkHttpClient.Builder()
                .followRedirects(false)
                .sslSocketFactory(sslFactory, trustManager)
                .build()
            val redirectInterceptor = WebDavRedirectInterceptor().apply {
                this.probeClient = probeClient
                this.probeUrlInterceptor = probeUrlInterceptor
                this.followUpClient = followUpClient
            }
            val client = OkHttpClient.Builder()
                .followRedirects(false)
                .sslSocketFactory(sslFactory, trustManager)
                .addInterceptor(redirectInterceptor)
                .build()

            val request = Request.Builder()
                .url(httpsServer.loopbackUrl("/openlist/dav"))
                .method("PROPFIND", "<D:propfind/>".toRequestBody("application/xml".toMediaType()))
                .build()
            client.newCall(request).execute().use { response ->
                assertEquals(207, response.code)
            }

            val onTarget = drain(httpServer)
            println("PREFIX TARGET: " + onTarget.joinToString { "${it.method} ${it.url.encodedPath}" })
            assertTrue(onTarget.any { it.method == "HEAD" })
            assertTrue(onTarget.any { it.method == "GET" })
            assertTrue(onTarget.any { it.method == "OPTIONS" && it.url.encodedPath == "/dav" })
            val propfinds = onTarget.filter { it.method == "PROPFIND" }
            assertEquals(1, propfinds.size)
            assertEquals("/dav", propfinds[0].url.encodedPath)
        } finally {
            httpsServer.close()
            httpServer.close()
        }
    }
}
