package io.openorcha.mobile.data

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What the person scanned or typed: where the computer is, and its one-time code. In memory only. */
internal class PairingOffer(
    /** `https://host:port` */
    val address: String,
    val code: String,
    /** From a scanned code; null when the person typed the address and the code. */
    val fingerprint: String? = null,
    val projectId: String? = null,
) {
    override fun toString() = "PairingOffer($address)" // never the code

    companion object {
        private const val UNREADABLE = "That pairing code could not be read. Show a new code on the computer and scan it again."

        /**
         * [draft] is a scanned code or a typed address, [typedCode] the typed code. Null: this is no
         * pairing with a code, so the older ways in apply. Throws with a text for the person.
         */
        fun read(draft: String, typedCode: String?): PairingOffer? {
            val text = draft.trim()
            if (text.startsWith("{")) return scanned(text)
            val typed = typedCode?.trim().orEmpty()
            if (typed.isEmpty()) return null
            val address = PairedAddress.parse(text)
            val code = PairingCrypto.code(typed)
                ?: throw IllegalArgumentException("A code has 8 letters and numbers, for example ABCD-2345. It has no 0, 1, I or O.")
            return PairingOffer(address, code)
        }

        private fun scanned(text: String): PairingOffer? {
            val fields = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
            fun field(name: String) = runCatching { fields[name]?.jsonPrimitive?.contentOrNull }.getOrNull()
            if (field("kind").let { it != null && it != "orcha-pair" }) return null
            val version = runCatching { fields["v"]?.jsonPrimitive?.intOrNull }.getOrNull() ?: 1
            if (version < 2) return null
            require(version == 2) { "This app is too old for that code. Update the app, then scan it again." }
            return PairingOffer(
                address = PairedAddress.parse(field("baseUrl") ?: throw IllegalArgumentException(UNREADABLE)),
                code = field("code")?.let(PairingCrypto::code) ?: throw IllegalArgumentException(UNREADABLE),
                fingerprint = field("fp")?.takeIf { PairingCrypto.bytes32(it) != null } ?: throw IllegalArgumentException(UNREADABLE),
                projectId = field("containerId")?.takeIf(::isId) ?: throw IllegalArgumentException(UNREADABLE),
            )
        }
    }
}

internal fun isId(text: String): Boolean = text.length == 36 && runCatching { UUID.fromString(text) }.isSuccess

/** A finished pairing that is not saved yet. */
internal class NewPairing(
    val address: String,
    val fingerprint: String,
    val key: String,
    val deviceId: String,
    val projectId: String,
    val projectName: String,
    val humanId: String,
    val humanAlias: String,
    /** The device id that the computer ended with this pairing, or "". */
    val replaced: String,
) {
    override fun toString() = "NewPairing($projectId)" // never the key

    /** Removes the key that the computer just gave, when the person does not want this pairing. */
    suspend fun undo(): Boolean = PairedLink(PairedProject(projectId, setOf(address), fingerprint, key)).forget()
}

/** A pairing that did not work. The message is for the person. [sameCode]: the code can still work. [connection]: why nothing answered. */
internal class PairingException(message: String, val sameCode: Boolean = false, val connection: NoConnection? = null) : Exception(message)

/** Pairs this phone with a project: docs/phone-pairing-protocol.md. */
internal class PhonePairing(
    /** Asked only when nothing answered. */
    private val network: () -> PhoneNetwork = { PhoneNetwork.Unknown },
    /** Milliseconds that also count while the phone sleeps, and that no clock change moves. */
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    /** [replaces] = the device id that this phone has for the project now, or "". Throws a [PairingException]. */
    suspend fun pair(offer: PairingOffer, label: String, replaces: String): NewPairing {
        val end = clock() + LIMIT_MS
        CodeAge.check(offer.code, clock())
        // Its own client for this one pairing: no TLS session of it can ever serve a normal call.
        val certificate = ComputerCertificate(offer.fingerprint)
        val client = certificate.client()
        try {
            val pairing = withTimeout(LIMIT_MS) { steps(client, certificate, offer, label, replaces) }
            if (clock() > end) throw late()
            return pairing
        } catch (e: TimeoutCancellationException) {
            throw late()
        } catch (e: CancellationException) {
            throw e
        } catch (e: PairingException) {
            throw e
        } catch (e: Exception) {
            val at = PairedAddress.shown(offer.address).removePrefix("https://")
            Log.w("OrchaApp", "pairing with $at failed: ${e.forLog(offer.code)}")
            throw explained(e, at)
        } finally {
            client.dispatcher.cancelAll()
            client.closeConnections()
            client.dispatcher.executorService.shutdown() // after the work that waits in it
        }
    }

    private suspend fun steps(
        client: OkHttpClient, certificate: ComputerCertificate, offer: PairingOffer, label: String, replaces: String,
    ): NewPairing {
        val nonce = ByteArray(PairingCrypto.NONCE_BYTES).also(SecureRandom()::nextBytes)
        val start: StartAnswer = client.ask(offer.address, "start", json.encodeToString(StartBody(PairingCrypto.VERSION, PairingCrypto.b64u(nonce))))
        if (start.v != PairingCrypto.VERSION) throw PairingException("This app is too old for the computer. Update the app, then try again.")
        val serverNonce = PairingCrypto.bytes32(start.serverNonce)
        if (serverNonce == null || start.iterations !in PairingCrypto.ITERATIONS || start.session.isEmpty()) throw strange()

        // OkHttp checked the certificate of every connection of this client, so all calls saw this one.
        val fingerprint = certificate.fingerprint ?: throw strange()
        val key = withContext(Dispatchers.Default) {
            PairingCrypto.key(offer.code, serverNonce, nonce, PairingCrypto.bytes32(fingerprint)!!, start.iterations)
        }
        val proof = PairingCrypto.phoneProof(key, start.session, label, PLATFORM, replaces)
        val body = FinishBody(PairingCrypto.VERSION, start.session, proof, label, PLATFORM, replaces)
        val done: FinishAnswer = client.ask(offer.address, "finish", json.encodeToString(body))
        if (!PairingCrypto.macProofFits(done.proof, key, start.session, done.key, done.deviceId, done.containerId, done.humanAgentId)) {
            throw PairingException("The computer could not prove that it knows the code. The app saved nothing. Show a new code and try again.")
        }
        if (!isId(done.containerId) || done.key.isBlank() || done.key.any { it <= ' ' || it > '~' }) throw strange()
        val new = NewPairing(
            offer.address, fingerprint, done.key, done.deviceId, done.containerId, done.containerName, done.humanAgentId, done.humanAgentAlias, replaces,
        )
        if (offer.projectId != null && !offer.projectId.equals(done.containerId, ignoreCase = true)) {
            new.undo() // else the computer lists a phone that has no key
            throw PairingException("The computer answered for a different project than the scanned code. The app saved nothing. Show a new code and scan it.")
        }
        return new
    }

    private suspend inline fun <reified T> OkHttpClient.ask(address: String, step: String, body: String): T {
        val request = Request.Builder().url("$address/api/pair/$step").post(body.toRequestBody(JSON_TYPE)).build()
        val answer = answer(request, CALL_MS)
        if (answer.status != 200) throw refused(answer)
        return runCatching { json.decodeFromString<T>(answer.text) }.getOrNull() ?: throw strange()
    }

    /** Section 4.4 of the protocol. */
    private fun refused(answer: Answer): PairingException {
        val detail = runCatching { Json.parseToJsonElement(answer.text).jsonObject["detail"] as? JsonObject }.getOrNull()
        val reason = runCatching { detail?.get("reason")?.jsonPrimitive?.contentOrNull }.getOrNull()
        val left = runCatching { detail?.get("tries_left")?.jsonPrimitive?.intOrNull }.getOrNull()
        return when {
            answer.status == 409 -> PairingException("The computer shows no code now. On the computer, choose Pair a phone.")
            answer.status == 403 && reason == "wrong_code" -> PairingException(
                "The code is not right." + when (left) { null -> ""; 1 -> " You have 1 try left."; else -> " You have $left tries left." } +
                    " Check the code on the computer.",
                sameCode = true,
            )
            answer.status == 410 && reason == "session_ended" -> PairingException("That took too long. The code still works: try again.", sameCode = true)
            answer.status == 410 -> PairingException("This code has ended. Show a new code on the computer.")
            answer.status == 429 -> PairingException("Too many pairings at the same time. Wait a minute, then try again.", sameCode = true)
            answer.status == 400 || answer.status == 413 || answer.status == 422 ->
                PairingException("This app and Embodent on the computer do not fit together. Update both, then try again.")
            answer.status == 404 -> PairingException("Embodent on the computer is too old for a code. Update it on the computer, then try again.")
            else -> strange()
        }
    }

    /** [at] is `host:port`. */
    private fun explained(error: Exception, at: String): PairingException = when {
        error.isOtherCertificate() -> PairingException(
            "This is not the computer that showed the code. The app sent nothing. Check that the phone is on the right network, then scan a new code.",
        )
        error is SSLException -> PairingException(
            "There is no secure connection at $at. Check the address and the port on the pairing screen of the computer.",
        )
        else -> NoConnection.of(error, at, network()).let { PairingException(it.toString(), sameCode = true, connection = it) }
    }

    private fun late() = PairingException("The pairing took longer than a minute, so the app stopped it. Try again.", sameCode = true)
    private fun strange() = PairingException("The computer sent an answer that this app can't use. Update the app and Embodent on the computer, then try again.")

    /** The phone uses a code for at most 5 minutes after its first use. In memory only. */
    private object CodeAge {
        private val firstUse = LinkedHashMap<String, Long>()

        @Synchronized fun check(code: String, now: Long) {
            val first = firstUse.getOrPut(code) { now }
            if (now - first <= CODE_MS) return
            throw PairingException("This code has ended. Show a new code on the computer.")
        }
    }

    @Serializable private data class StartBody(val v: Int, @SerialName("client_nonce") val clientNonce: String)
    @Serializable private class StartAnswer(val v: Int, val session: String = "", @SerialName("server_nonce") val serverNonce: String = "", val iterations: Int = 0)
    @Serializable private class FinishBody(
        val v: Int, val session: String, val proof: String, val label: String, val platform: String, val replaces: String,
    )
    @Serializable private class FinishAnswer(
        val key: String,
        @SerialName("device_id") val deviceId: String,
        @SerialName("container_id") val containerId: String,
        @SerialName("container_name") val containerName: String,
        @SerialName("human_agent_id") val humanAgentId: String,
        @SerialName("human_agent_alias") val humanAgentAlias: String,
        val proof: String,
    )

    companion object {
        const val LIMIT_MS = 60_000L
        private const val CALL_MS = 30_000L
        private const val CODE_MS = 5 * 60_000L
        private const val PLATFORM = "android"
        private val JSON_TYPE = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        /** A name for this phone in the computer's list: 1 to 80 characters, no control characters, valid Unicode. */
        fun label(name: String?, model: String?): String =
            listOf(name, model, "Android phone").firstNotNullOf { raw ->
                val points = raw.orEmpty().codePoints().toArray()
                    .filter { Character.getType(it).toByte() != Character.CONTROL && Character.getType(it).toByte() != Character.SURROGATE }
                String(points.toIntArray(), 0, points.size).trim().let { text ->
                    if (text.codePointCount(0, text.length) <= 80) text else text.substring(0, text.offsetByCodePoints(0, 80)).trim()
                }.takeIf { it.isNotEmpty() }
            }
    }
}

/** Not on the caller's thread: closing a TLS connection writes to it, and Android stops an app that does that on its screen thread. */
internal fun OkHttpClient.closeConnections() = dispatcher.executorService.execute { connectionPool.evictAll() }

internal class Answer(val status: Int, val text: String)

private const val MAX_ANSWER_BYTES = 64 * 1024L

/** One small call. Stops it when the caller is cancelled. */
internal suspend fun OkHttpClient.answer(request: Request, limitMs: Long): Answer {
    val client = newBuilder().callTimeout(limitMs, TimeUnit.MILLISECONDS).build()
    return suspendCancellableCoroutine { waiting ->
        val call = client.newCall(request)
        waiting.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = waiting.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) {
                val answer = runCatching {
                    response.use { Answer(it.code, it.peekBody(MAX_ANSWER_BYTES).string()) }
                }
                answer.fold(waiting::resume, waiting::resumeWithException)
            }
        })
    }
}
