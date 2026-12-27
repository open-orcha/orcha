package io.openorcha.mobile.data

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.openorcha.mobile.Call
import io.openorcha.mobile.Certificate
import io.openorcha.mobile.PairingDesk
import io.openorcha.mobile.Reply
import io.openorcha.mobile.TestBox
import io.openorcha.mobile.TestComputer
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.security.cert.X509Certificate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pairing and every kind of call after it, over real TLS connections. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PairedConnectionTest {
    private val right = Certificate()
    private val wrong = Certificate()
    private val computer = TestComputer(right)
    private val desk = PairingDesk(right)
    private val box = TestBox()
    private val store get() = ContainerStore(RuntimeEnvironment.getApplication(), box)
    private var now = 1_000L
    private val pairing = PhonePairing { now }

    @Before fun setUp() {
        PairedLinks.open(store)
        computer.answer = desk::answer
    }

    @After fun tearDown() = computer.close()

    private fun scan() = PairingOffer.read(desk.qr(computer.address), null)!!
    private fun typed(code: String = desk.code) = PairingOffer.read(computer.address, code)!!

    private suspend fun pairAndSave(desk: PairingDesk = this.desk, second: String? = null): StoredContainer {
        computer.answer = desk::answer
        val new = pairing.pair(PairingOffer.read(desk.qr(computer.address), null)!!, "Phone", "")
        val stored = StoredContainer(
            new.projectId, new.projectName, PairedAddress.of(new.projectId, new.address), remoteBaseUrl = second?.let { PairedAddress.of(new.projectId, it) },
            pairing = PairedWith(new.fingerprint, new.deviceId),
        )
        assertNotNull(store.savePairing(stored, new.key))
        PairedLinks.refresh()
        return stored
    }

    // ---- pairing

    @Test fun aScannedAndATypedCodePairThePhone() = runBlocking<Unit> {
        for (offer in listOf(scan(), typed("abcd-2345"))) {
            val new = pairing.pair(offer, "Büro 📱", "old-id")
            assertEquals(right.fingerprint, new.fingerprint)
            assertEquals(desk.keys.last(), new.key)
            assertEquals(desk.projectId, new.projectId)
            assertFalse(new.key in new.toString())
        }
        assertEquals(listOf("old-id", "old-id"), desk.replaced)
        assertEquals("Büro 📱", desk.labels.last())
        assertTrue(computer.calls.none { "ABCD" in String(it.body) }, "the code never travels")
    }

    @Test fun aScannedCodeStopsAtAnotherComputerBeforeAnyRequest() = runBlocking<Unit> {
        computer.certificate = wrong
        val error = assertFailsWith<PairingException> { pairing.pair(scan(), "Phone", "") }
        assertTrue("not the computer that showed the code" in error.message!!, error.message)
        assertEquals(0, computer.requestBytes.get())
    }

    /** A device in the middle has its own certificate, so its proof does not fit, whatever it knows. */
    @Test fun aTypedCodeFindsADeviceInTheMiddle() = runBlocking<Unit> {
        computer.certificate = wrong
        assertFailsWith<PairingException> { pairing.pair(typed(), "Phone", "") } // the real computer refuses the phone's proof
        desk.honest = false
        val error = assertFailsWith<PairingException> { pairing.pair(typed(), "Phone", "") }
        assertTrue("could not prove" in error.message!!, error.message)
        assertTrue(store.load().isEmpty())
    }

    @Test fun everyRefusalHasItsOwnText() = runBlocking<Unit> {
        fun reply(status: Int, reason: String, more: String = "") = Reply(status, """{"detail":{"reason":"$reason","message":"m"$more}}""")
        val texts = listOf(
            reply(409, "not_open") to "shows no code now",
            reply(403, "wrong_code", ""","tries_left":3""") to "You have 3 tries left",
            reply(403, "wrong_code", ""","tries_left":1""") to "You have 1 try left",
            reply(410, "ended") to "This code has ended",
            reply(410, "session_ended") to "The code still works",
            reply(429, "busy") to "Wait a minute",
            reply(400, "bad_request") to "do not fit together",
            Reply(422, """{"detail":[{"msg":"x"}]}""") to "do not fit together",
            Reply(404, """{"detail":"Not Found"}""") to "too old for a code",
            Reply(302, ByteArray(0), mapOf("Location" to "http://[0:0:0:0:0:0:0:1]:1/")) to "can't use",
            Reply(200, """{"v":2}""") to "app is too old",
            Reply(200, "<html>") to "can't use",
        )
        for ((reply, text) in texts) {
            computer.answer = { reply }
            val before = computer.calls.size
            val error = assertFailsWith<PairingException>(text) { pairing.pair(typed(), "Phone", "") }
            assertTrue(text in error.message!!, "${reply.status}: ${error.message}")
            assertEquals(before + 1, computer.calls.size, "one call, no other try")
        }
        val gone = "https://[0:0:0:0:0:0:0:1]:${java.net.ServerSocket(0).use { it.localPort }}"
        val silent = assertFailsWith<PairingException> { pairing.pair(PairingOffer.read(gone, "ABCD2345")!!, "Phone", "") }
        assertTrue("refused the connection" in silent.connection!!.what && silent.sameCode, silent.message)
    }

    @Test fun aWeakCalculationIsRefused() = runBlocking<Unit> {
        for (count in listOf(599_999, 5_000_001)) {
            desk.iterations = count
            assertFailsWith<PairingException> { pairing.pair(typed(), "Phone", "") }
        }
        assertTrue(computer.calls.none { it.path.endsWith("finish") }, "no proof leaves the phone")
    }

    @Test fun aLateAnswerOrAnotherProjectSavesNothing() = runBlocking<Unit> {
        computer.answer = { call -> desk.answer(call).also { if (call.path.endsWith("finish")) now += PhonePairing.LIMIT_MS + 1 } }
        assertTrue("longer than a minute" in assertFailsWith<PairingException> { pairing.pair(scan(), "Phone", "") }.message!!)
        computer.answer = desk::answer
        desk.answerProject = "22222222-2222-4222-8222-222222222220"
        assertTrue("different project" in assertFailsWith<PairingException> { pairing.pair(scan(), "Phone", "") }.message!!)
        val last = computer.calls.last() // the phone gave the key back, so the computer does not list it
        assertEquals(listOf("DELETE", "/api/pair/device", desk.keys.last()), listOf(last.method, last.path, last.bearer))
    }

    @Test fun aCodeIsUsedForFiveMinutesOnly() = runBlocking<Unit> {
        val old = PairingDesk(right, code = "ZZZZ7777")
        computer.answer = old::answer
        val offer = PairingOffer.read(computer.address, "zzzz-7777")!!
        pairing.pair(offer, "Phone", "")
        now += 5 * 60_000 + 1
        val calls = computer.calls.size
        assertTrue("This code has ended" in assertFailsWith<PairingException> { pairing.pair(offer, "Phone", "") }.message!!)
        assertEquals(calls, computer.calls.size)
    }

    // ---- the certificate on every later connection

    private val api = createOrchaHttpClient()
    private val sockets = HttpClient(ProjectEngine()) { install(WebSockets) }

    /** Every kind of connection that the app makes, and a WebSocket. */
    private fun kinds(base: String): Map<String, suspend () -> Any?> {
        val id = PairedAddress.projectOf(base)!!
        return mapOf(
            "read" to { api.get("$base/api/me").body<String>() },
            "write" to { api.post("$base/api/tasks/t/messages") { setBody("private text") } },
            "upload" to { api.post("$base/api/tasks/t/deliverables") { setBody(ByteArray(200_000)) } },
            "image" to { api.get("$base/api/qa/frames/f").body<ByteArray>() },
            "delete" to { api.delete("$base/api/routines/r") },
            "stream" to { streamRun(api, base, "a", "r").toList() },
            "remove" to { check(PairedLinks.of(id)!!.forget()) },
            "websocket" to {
                sockets.webSocketSession(PairedAddress.shown(base).replace("https", "wss") + "/ws") { attributes.put(PAIRED_PROJECT, id) }
            },
            "plain okhttp websocket" to { openSocket(PairedLinks.of(id)!!.client, PairedAddress.shown(base)) },
        )
    }

    private fun openSocket(client: OkHttpClient, address: String) {
        val done = CompletableFuture<Unit>()
        client.newWebSocket(
            Request.Builder().url("$address/ws").header("Authorization", "Bearer secret").build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { done.complete(Unit) }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { done.completeExceptionally(t) }
            },
        )
        done.get(20, TimeUnit.SECONDS)
    }

    private fun work(call: Call): Reply = when {
        call.path.endsWith("/stream") -> Reply(200, headers = mapOf("Content-Type" to "text/event-stream"), stream = { out ->
            repeat(3) { out.write("data: {\"seq\":$it,\"line\":\"l$it\"}\n\n".toByteArray()); out.flush() }
        })
        call.path == "/ws" -> Reply(
            101,
            headers = mapOf(
                "Upgrade" to "websocket", "Connection" to "Upgrade",
                "Sec-WebSocket-Accept" to java.util.Base64.getEncoder().encodeToString(
                    java.security.MessageDigest.getInstance("SHA-1").digest((call.headers["sec-websocket-key"] + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()),
                ),
            ),
        )
        else -> Reply(200, "\"fine\"")
    }

    @Test fun theRightComputerGetsEveryKindOfCallWithTheKey() = runBlocking<Unit> {
        for (tls in listOf("TLSv1.2", "TLSv1.3")) {
            computer.tls = tls
            val base = pairAndSave().baseUrl
            val key = desk.keys.last()
            computer.answer = ::work
            computer.calls.clear()
            for ((name, call) in kinds(base)) call().also { assertNull(PairedLinks.problems.value[desk.projectId], "$name, $tls") }
            assertEquals(kinds(base).size, computer.calls.size)
            for (call in computer.calls.dropLast(1)) assertEquals(key, call.bearer, call.path)
            assertTrue(computer.calls.none { desk.projectId in it.path + it.headers }, "the project id in the address stays on the phone")
        }
    }

    /** Protocol 3.2. The wrong computer takes the same address, and its TLS sessions from the failed pairing are still alive. */
    @Test fun anotherComputerGetsNoByteAlsoWhenItResumesAnEarlierConnection() = runBlocking<Unit> {
        for (tls in listOf("TLSv1.2", "TLSv1.3")) {
            computer.tls = tls
            computer.certificate = wrong
            computer.answer = desk::answer
            desk.honest = false
            assertFailsWith<PairingException> { pairing.pair(typed(), "Phone", "") }
            computer.certificate = right
            desk.honest = true
            val base = pairAndSave().baseUrl
            computer.answer = ::work
            api.get("$base/api/me").body<String>()

            computer.certificate = wrong
            PairedLinks.of(desk.projectId)!!.client.connectionPool.evictAll()
            for ((name, call) in kinds(base)) {
                PairedLinks.tryAgain(desk.projectId)
                computer.requestBytes.set(0)
                val connections = computer.connections.get()
                val error = assertFailsWith<Throwable>("$name, $tls") { call() }
                assertTrue(computer.connections.get() > connections, "$name, $tls: no connection was tried")
                assertEquals(0, computer.requestBytes.get(), "$name, $tls: $error")
                if (name !in listOf("remove", "plain okhttp websocket")) {
                    assertEquals(PairProblem.OtherCertificate, (error as PairAgainException).problem, name)
                    assertEquals(PairProblem.OtherCertificate, PairedLinks.problems.value[desk.projectId], name)
                }
            }
            assertNotNull(store.pairedProject(desk.projectId)!!.key, "the key stays")
            computer.certificate = right
        }
    }

    /**
     * The test above is only worth something if this server really resumes. A client that asks its trust
     * manager alone sends the request to the wrong computer; the check after the handshake stops it.
     */
    @Test fun theCheckAfterTheHandshakeCoversAResumedConnection() {
        computer.tls = "TLSv1.2"
        computer.certificate = wrong
        computer.answer = ::work
        val rule = ComputerCertificate(right.fingerprint)
        var strict = false
        val once = object : X509TrustManager {
            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) { if (strict) rule.checkServerTrusted(chain, authType) }
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = Unit
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(once), null) }
        val naive = OkHttpClient.Builder().sslSocketFactory(tls.socketFactory, once).hostnameVerifier { _, _ -> true }.build()
        fun get(client: OkHttpClient) = client.newCall(Request.Builder().url(computer.address + "/x").build()).execute().use { it.code }
        assertEquals(200, get(naive))
        naive.connectionPool.evictAll()
        strict = true
        assertEquals(200, get(naive), "resumed: the trust manager was not asked")
        assertEquals(1, computer.resumed.get())
        naive.connectionPool.evictAll()

        computer.requestBytes.set(0)
        assertTrue(assertFailsWith<Exception> { get(naive.newBuilder().hostnameVerifier(rule).build()) }.isOtherCertificate())
        assertEquals(2, computer.resumed.get(), "resumed, and still stopped")
        assertEquals(0, computer.requestBytes.get())
    }

    // ---- no way back

    @Test fun aPairedProjectHasNoOtherWay() = runBlocking<Unit> {
        val saved = pairAndSave()
        computer.answer = ::work
        val id = saved.id
        val plain = java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("::1"))
        val http = "http://[0:0:0:0:0:0:0:1]:${plain.localPort}"

        // A second address
        assertFailsWith<IllegalArgumentException> { store.setRemoteUrl(id, http) }
        assertEquals(PairedAddress.of(id, "https://my-mac.ts.net:9004"), store.setRemoteUrl(id, "https://my-mac.ts.net:9004").single().remoteBaseUrl)
        // Any save with another address: the project keeps its own
        store.upsert(saved.copy(baseUrl = http, remoteBaseUrl = http, pairing = null, accessToken = "t")).single().let {
            assertEquals(listOf<Any?>(saved.baseUrl, null, saved.pairing, null), listOf(it.baseUrl, it.remoteBaseUrl, it.pairing, it.accessToken))
        }
        assertEquals(saved.baseUrl, store.load().single().baseUrl)

        // A call that names the project and another address, or no encryption
        for (address in listOf(http, "https://[0:0:0:0:0:0:0:1]:${plain.localPort}", http.replace("http", "ws"))) {
            assertFailsWith<java.io.IOException>(address) { sockets.get("$address/x") { attributes.put(PAIRED_PROJECT, id) } }
        }
        // Its own client can't speak without encryption at all
        assertFailsWith<java.net.UnknownServiceException> { PairedLinks.of(id)!!.client.newCall(Request.Builder().url("$http/x").build()).execute() }

        // A redirect
        computer.answer = { Reply(307, ByteArray(0), mapOf("Location" to "$http/x")) }
        assertTrue("did not go there" in assertFailsWith<java.io.IOException> { api.get("${saved.baseUrl}/api/me") }.message!!)

        plain.soTimeout = 300
        assertFailsWith<java.net.SocketTimeoutException>("nobody connected without encryption") { plain.accept() }
        plain.close()
    }

    /** A server that is not paired can name the address of a paired project. That gives it nothing. */
    @Test fun anAnswerCantUseTheKeyOfAProject() = runBlocking<Unit> {
        val saved = pairAndSave()
        computer.answer = ::work
        computer.calls.clear()
        val other = io.openorcha.mobile.SmallServer()
        other.refusal = "302 Found\r\nLocation: ${saved.baseUrl}/api/me"
        assertFailsWith<Exception> { api.get("${other.base}/x").body<String>() }
        assertTrue(computer.calls.isEmpty())
        other.close()
    }

    // ---- keys

    @Test fun twoProjectsOfOneComputerKeepTwoKeys() = runBlocking<Unit> {
        val first = pairAndSave()
        val kitchen = PairingDesk(right)
        val second = pairAndSave(kitchen)
        assertEquals(PairedAddress.shown(first.baseUrl), PairedAddress.shown(second.baseUrl))
        computer.answer = ::work
        computer.calls.clear()
        repeat(2) {
            api.get("${first.baseUrl}/api/me").body<String>()
            api.get("${second.baseUrl}/api/me").body<String>()
        }
        assertEquals(listOf(desk.keys.last(), kitchen.keys.last(), desk.keys.last(), kitchen.keys.last()), computer.calls.map { it.bearer!! })
        store.removeConnection(first.id)
        PairedLinks.refresh()
        assertNull(store.pairedProject(first.id))
        assertEquals(kitchen.keys.last(), store.pairedProject(second.id)!!.key)
    }

    @Test fun theKeyIsOnlyInItsEncryptedEntry() = runBlocking<Unit> {
        ShadowLog.clear()
        val saved = pairAndSave()
        val key = desk.keys.last()
        computer.answer = ::work
        api.get("${saved.baseUrl}/api/me").body<String>()
        computer.answer = { Reply(500, "{}") }
        val error = assertFailsWith<Exception> { api.get("${saved.baseUrl}/api/me") }

        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("orcha_containers", 0).all
        assertEquals(setOf("containers", "secret.${saved.id}"), prefs.keys)
        val places = prefs.values.map { it.toString() } + ShadowLog.getLogs().map { "${it.msg} ${it.throwable}" } +
            listOf(store.load().toString(), PairedLinks.of(saved.id)!!.project.toString(), error.toString())
        assertTrue(places.none { key in it || desk.code in it })
        assertEquals(key, box.open(saved.id, prefs.getValue("secret.${saved.id}").toString()))
        assertNull(box.open("another", prefs.getValue("secret.${saved.id}").toString()))
    }

    @Test fun nothingIsSavedWhenThePhoneCantEncrypt() = runBlocking<Unit> {
        val new = pairing.pair(scan(), "Phone", "")
        box.broken = true
        val stored = StoredContainer(new.projectId, "G", PairedAddress.of(new.projectId, new.address), pairing = PairedWith(new.fingerprint, new.deviceId))
        assertNull(store.savePairing(stored, new.key))
        assertTrue(store.load().isEmpty())
    }

    // ---- 401

    @Test fun a401KeepsTheKeyAndStopsTheCalls() = runBlocking<Unit> {
        val saved = pairAndSave()
        val key = desk.keys.last()
        computer.answer = { Reply(401, """{"detail":{"reason":"not_paired","message":"x"}}""") }
        computer.calls.clear()
        repeat(5) { assertEquals(PairProblem.NotAccepted, assertFailsWith<PairAgainException> { api.get("${saved.baseUrl}/api/me") }.problem) }
        assertEquals(1, computer.calls.size)
        assertEquals(key, store.pairedProject(saved.id)!!.key)

        PairedLinks.open(store) // the app starts again
        assertEquals(mapOf(saved.id to PairProblem.NotAccepted), PairedLinks.problems.value)
        assertFailsWith<PairAgainException> { api.get("${saved.baseUrl}/api/me") }
        assertEquals(1, computer.calls.size)

        computer.answer = ::work
        PairedLinks.tryAgain(saved.id)
        assertEquals("\"fine\"", api.get("${saved.baseUrl}/api/me").body<String>())
        assertEquals(key, computer.calls.last().bearer)

        // An answer to the earlier key comes after a new pairing: the new one stays good.
        val before = store.pairedProject(saved.id)!!
        pairAndSave()
        PairedLinks.report(before, PairProblem.NotAccepted)
        assertTrue(PairedLinks.problems.value.isEmpty())
        assertNotEquals(before.key, store.pairedProject(saved.id)!!.key)
    }

    @Test fun otherRefusalsKeepThePairing() = runBlocking<Unit> {
        val saved = pairAndSave()
        computer.answer = { Reply(403, """{"detail":{"reason":"not_for_phones","message":"x"}}""") }
        val error = assertFailsWith<Exception> { api.get("${saved.baseUrl}/api/me") }
        assertEquals("This is only possible on the computer.", io.openorcha.mobile.domain.ConnectionErrorCopy.friendly(error))
        computer.close()
        PairedLinks.of(saved.id)!!.client.connectionPool.evictAll()
        assertTrue("phone access is off" in assertFailsWith<NoAnswerException> { api.get("${saved.baseUrl}/api/me") }.message!!)
        assertTrue(PairedLinks.problems.value.isEmpty())
    }

    @Test fun aPhoneWithoutItsKeySendsNothing() = runBlocking<Unit> {
        val saved = pairAndSave()
        RuntimeEnvironment.getApplication().getSharedPreferences("orcha_containers", 0).edit().remove("secret.${saved.id}").commit()
        val connections = computer.connections.get()
        assertEquals(PairProblem.NoKey, assertFailsWith<PairAgainException> { api.get("${saved.baseUrl}/api/me") }.problem)
        assertEquals(connections, computer.connections.get())
        assertEquals(right.fingerprint, store.load().single().pairing!!.fingerprint)
    }
}
