package io.openorcha.mobile

import io.openorcha.mobile.data.SecretBox
import io.openorcha.mobile.data.fingerprintOf
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/** A self-signed certificate with its own TLS session cache, as one computer has it. */
class Certificate {
    private val file = File.createTempFile("computer", ".p12").apply { delete(); deleteOnExit() }
    val context: SSLContext
    val fingerprint: String

    init {
        val tool = File(System.getProperty("java.home"), "bin/keytool").path
        val made = ProcessBuilder(
            tool, "-genkeypair", "-alias", "c", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=computer", "-validity", "30",
            "-storetype", "PKCS12", "-keystore", file.path, "-storepass", PASS, "-keypass", PASS,
        ).redirectErrorStream(true).start()
        val said = made.inputStream.bufferedReader().readText()
        check(made.waitFor() == 0) { said }
        val store = KeyStore.getInstance("PKCS12", "SunJSSE").apply { file.inputStream().use { load(it, PASS.toCharArray()) } }
        val keys = KeyManagerFactory.getInstance("SunX509", "SunJSSE").apply { init(store, PASS.toCharArray()) }
        context = SSLContext.getInstance("TLS", "SunJSSE").apply { init(keys.keyManagers, null, null) }
        fingerprint = fingerprintOf(store.getCertificate("c") as X509Certificate)
    }

    private companion object { const val PASS = "changeit" }
}

class Call(val method: String, val path: String, val headers: Map<String, String>, val body: ByteArray) {
    val bearer get() = headers["authorization"]?.removePrefix("Bearer ")
}

class Reply(val status: Int, val body: ByteArray = ByteArray(0), val headers: Map<String, String> = emptyMap(), val stream: ((OutputStream) -> Unit)? = null) {
    constructor(status: Int, json: String) : this(status, json.toByteArray(), mapOf("Content-Type" to "application/json"))
}

/** A small TLS server on one address. [certificate] and [tls] can change between two connections, as when another computer takes the address. */
class TestComputer(@Volatile var certificate: Certificate, @Volatile var tls: String = "TLSv1.3") : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("::1"))
    val address = "https://[0:0:0:0:0:0:0:1]:${socket.localPort}"

    @Volatile var answer: (Call) -> Reply = { Reply(404, "{}") }
    val calls = CopyOnWriteArrayList<Call>()

    /** Handshakes that began with a TLS connection of an earlier one. */
    val resumed = AtomicInteger()
    val connections = AtomicInteger()

    /** Bytes of requests that came in, readable or not. */
    val requestBytes = AtomicInteger()

    init {
        thread(isDaemon = true) {
            while (true) {
                val raw = runCatching { socket.accept() }.getOrNull() ?: break
                val now = certificate
                val version = tls
                connections.incrementAndGet()
                thread(isDaemon = true) { runCatching { raw.use { serve(it, now, version) } } }
            }
        }
    }

    private fun serve(raw: java.net.Socket, now: Certificate, version: String) {
        raw.soTimeout = 20_000
        val start = System.currentTimeMillis()
        val secure = now.context.socketFactory.createSocket(raw, null, raw.port, true) as SSLSocket
        secure.useClientMode = false
        secure.enabledProtocols = arrayOf(version)
        secure.startHandshake()
        // A session from an earlier handshake keeps the time of that one.
        if (secure.session.getValue("seen") != null) resumed.incrementAndGet() else secure.session.putValue("seen", start)
        val input = secure.inputStream
        while (true) {
            val call = read(input) ?: return
            calls += call
            write(secure.outputStream, answer(call))
        }
    }

    private fun line(input: InputStream): String? {
        val text = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return null
            requestBytes.incrementAndGet()
            if (b == '\n'.code) return text.toString().trimEnd('\r')
            text.append(b.toChar())
        }
    }

    private fun read(input: InputStream): Call? {
        val first = line(input)?.split(" ") ?: return null
        val headers = generateSequence { line(input)?.takeIf { it.isNotEmpty() } }.associate { it.substringBefore(":").lowercase() to it.substringAfter(":").trim() }
        val body = input.readNBytes(headers["content-length"]?.toInt() ?: 0)
        requestBytes.addAndGet(body.size)
        return Call(first[0], first[1], headers, body)
    }

    private fun write(out: OutputStream, reply: Reply) {
        val head = StringBuilder("HTTP/1.1 ${reply.status} X\r\n")
        reply.headers.forEach { (k, v) -> head.append("$k: $v\r\n") }
        if (reply.stream == null && reply.status != 101) head.append("Content-Length: ${reply.body.size}\r\n")
        if (reply.stream != null) head.append("Connection: close\r\n")
        out.write(head.append("\r\n").toString().toByteArray())
        out.write(reply.body)
        out.flush()
        reply.stream?.let { it(out); throw java.io.EOFException() }
    }

    override fun close() = socket.close()
}

/** The computer's side of docs/phone-pairing-protocol.md, written from the text and not from the app's code. */
class PairingDesk(private val certificate: Certificate, val code: String = "ABCD2345", val projectId: String = UUID.randomUUID().toString()) {
    var projectName = "Garden"
    var iterations = 600_000
    var honest = true
    var answerProject = projectId
    val replaced = CopyOnWriteArrayList<String>()
    val labels = CopyOnWriteArrayList<String>()
    val keys = CopyOnWriteArrayList<String>()
    private lateinit var clientNonce: ByteArray
    private val serverNonce = ByteArray(32) { (it * 3).toByte() }

    fun answer(call: Call): Reply = when (call.path) {
        "/api/pair/start" -> {
            clientNonce = Base64.getUrlDecoder().decode(text(call, "client_nonce"))
            Reply(200, """{"v":1,"session":"s1","server_nonce":"${b64(serverNonce)}","iterations":$iterations}""")
        }
        "/api/pair/finish" -> finish(call)
        else -> Reply(404, "{}")
    }

    private fun finish(call: Call): Reply {
        val f = Base64.getUrlDecoder().decode(certificate.fingerprint)
        val salt = lp("orcha-pair-v1".toByteArray()) + lp(serverNonce) + lp(clientNonce) + lp(f)
        val k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256", "SunJCE").generateSecret(PBEKeySpec(code.toCharArray(), salt, iterations, 256)).encoded
        labels += text(call, "label")
        replaced += text(call, "replaces")
        if (honest && text(call, "proof") != mac(k, "phone", "s1", text(call, "label"), "android", text(call, "replaces"))) {
            return Reply(403, """{"detail":{"reason":"wrong_code","message":"no","tries_left":4}}""")
        }
        val key = "key-${UUID.randomUUID()}".also(keys::add)
        val device = UUID.randomUUID().toString()
        val human = "33333333-3333-4333-8333-333333333330"
        val proof = mac(k, "mac", "s1", key, device, answerProject, human)
        return Reply(
            200,
            """{"v":1,"key":"$key","device_id":"$device","container_id":"$answerProject","container_name":"$projectName",
                "human_agent_id":"$human","human_agent_alias":"Kedar","proof":"$proof"}""",
        )
    }

    private fun text(call: Call, field: String) =
        kotlinx.serialization.json.Json.parseToJsonElement(String(call.body)).let { it as kotlinx.serialization.json.JsonObject }[field]
            .let { it as kotlinx.serialization.json.JsonPrimitive }.content

    companion object {
        fun lp(b: ByteArray): ByteArray = ByteBuffer.allocate(4 + b.size).putInt(b.size).put(b).array()
        fun b64(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
        fun mac(key: ByteArray, vararg fields: String): String = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            fields.forEach { update(lp(it.toByteArray())) }
            b64(doFinal())
        }
    }

    fun qr(address: String, fingerprint: String = certificate.fingerprint) =
        """{"v":2,"kind":"orcha-pair","baseUrl":"$address","fp":"$fingerprint","code":"$code","containerId":"$projectId","containerName":"$projectName",
            "humanAgentId":"x","humanAgentAlias":"y","expiresAt":"2030-01-01T00:00:00Z"}"""
}

/** Stands in for the Android Keystore, which a JVM does not have. */
class TestBox : SecretBox {
    var broken = false
    override fun close(owner: String, secret: String) = if (broken) null else Base64.getEncoder().encodeToString("$owner|$secret".reversed().toByteArray())
    override fun open(owner: String, closed: String) =
        if (broken) null else String(Base64.getDecoder().decode(closed)).reversed().takeIf { it.startsWith("$owner|") }?.removePrefix("$owner|")
}
