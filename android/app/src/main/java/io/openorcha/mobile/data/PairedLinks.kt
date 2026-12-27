package io.openorcha.mobile.data

import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.engine.okhttp.OkHttpConfig
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HeadersBuilder
import io.ktor.http.HttpHeaders
import io.ktor.util.AttributeKey
import io.ktor.utils.io.InternalAPI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.Request
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLPeerUnverifiedException

/** What the network client needs to know about a project that was paired with a code. */
internal data class PairedProject(val id: String, val addresses: Set<String>, val fingerprint: String, val key: String?) {
    override fun toString() = "PairedProject($id)" // never the key
}

/** Why the app stopped calling a project: only a new pairing, or the person's "Try again", ends it. */
enum class PairProblem(val text: String) {
    NotAccepted("The computer does not accept this phone any more. Pair this phone again."),
    OtherCertificate("This is not the computer that you paired. Pair this phone again."),
    NoKey("This phone has no key for the project any more. Pair this phone again."),
}

internal class PairAgainException(val problem: PairProblem) : IOException(problem.text)

/** Nothing answered at the address of a paired project. */
internal class NoAnswerException(cause: Throwable) : ConnectException(TEXT) {
    init { initCause(cause) }

    companion object {
        const val TEXT = "The computer did not answer. It is off, or phone access is off there."
    }
}

/** One paired project and its own network client: own TLS sessions, checked against its own certificate. */
internal class PairedLink(val project: PairedProject) {
    val client = ComputerCertificate(project.fingerprint).client()
    val engine = OkHttp.create { preconfigured = client }

    /** The phone removes its own key on the computer. False when the computer did not do it. */
    suspend fun forget(): Boolean {
        val key = project.key ?: return true
        return project.addresses.any { address ->
            val call = Request.Builder().url("$address/api/pair/device").delete().header(HttpHeaders.Authorization, "Bearer $key").build()
            // 401: the computer removed the key before.
            runCatching { client.answer(call, FORGET_MS).status }.getOrNull().let { it == 200 || it == 401 }
        }
    }

    private companion object { const val FORGET_MS = 5_000L }
}

/**
 * The projects that were paired with a code, for the network client. The saved project is read for
 * every call, so a new pairing or a removed project counts from the next call on.
 */
internal object PairedLinks {
    @Volatile private var store: ContainerStore? = null
    private val links = ConcurrentHashMap<String, PairedLink>()
    private val _problems = MutableStateFlow<Map<String, PairProblem>>(emptyMap())

    /** The projects that the app does not call now, by project id. It outlives the app process. */
    val problems: StateFlow<Map<String, PairProblem>> = _problems

    /** At the start of the process, before any call: also a background check comes through here. */
    fun open(store: ContainerStore) {
        this.store = store
        links.clear()
        refresh()
    }

    /** After a project was paired or removed. */
    fun refresh() { _problems.value = store?.problems().orEmpty() }

    fun of(id: String): PairedLink? {
        val project = store?.pairedProject(id) ?: return null.also { links.remove(id) }
        return links.compute(id) { _, old ->
            old?.takeIf { it.project == project } ?: PairedLink(project).also { old?.client?.connectionPool?.evictAll() }
        }
    }

    /** A late answer to the key of an earlier pairing says nothing about the present one. */
    fun report(project: PairedProject, problem: PairProblem) {
        val now = store?.pairedProject(project.id) ?: return
        if (now.key != project.key || now.fingerprint != project.fingerprint) return
        store?.saveProblem(project.id, problem)
        refresh()
    }

    /** The person asks for one more try. The key and the known certificate stay as they are. */
    fun tryAgain(id: String) {
        store?.saveProblem(id, null)
        refresh()
    }
}

/** The paired project that a request belongs to: set by the client itself, never by an answer of a server. */
internal val PAIRED_PROJECT = AttributeKey<String>("EmbodentPairedProject")

/**
 * The transport under every call of the app. A call of a paired project goes through that project's
 * own client; its key is added here and nowhere else, after these checks:
 * the project has no open problem, the call is encrypted, and it goes to a saved address.
 * Every other call takes the ordinary way.
 */
@OptIn(InternalAPI::class)
internal class ProjectEngine : HttpClientEngineBase("embodent") {
    private val ordinary = OkHttp.create()
    override val config = OkHttpConfig()
    override val supportedCapabilities get() = ordinary.supportedCapabilities

    override suspend fun execute(data: HttpRequestData): HttpResponseData {
        val id = data.attributes.getOrNull(PAIRED_PROJECT) ?: return ordinary.execute(data)
        val link = PairedLinks.of(id) ?: throw IOException("This project is not paired with this phone.")
        val project = link.project
        PairedLinks.problems.value[id]?.let { throw PairAgainException(it) }
        val secure = data.url.protocol.name == "https" || data.url.protocol.name == "wss"
        if (!secure || "https://${data.url.host.lowercase()}:${data.url.port}" !in project.addresses) {
            throw IOException("The app does not send data of this project to that address.")
        }
        val key = project.key ?: throw stopped(project, PairProblem.NoKey)
        val headers = HeadersBuilder().apply {
            appendAll(data.headers)
            set(HttpHeaders.Authorization, "Bearer $key")
        }.build()
        val answer = try {
            link.engine.execute(HttpRequestData(data.url, data.method, headers, data.body, data.executionContext, data.attributes))
        } catch (e: Throwable) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            throw explained(project, e)
        }
        val refusal = when (answer.statusCode.value) {
            401 -> stopped(project, PairProblem.NotAccepted)
            in 300..399 -> if (answer.statusCode.value == 304) null else IOException("The computer sent the app to another address. The app did not go there.")
            else -> null
        } ?: return answer
        answer.callContext.cancel()
        throw refusal
    }

    private fun stopped(project: PairedProject, problem: PairProblem): PairAgainException {
        PairedLinks.report(project, problem)
        return PairAgainException(problem)
    }

    private fun explained(project: PairedProject, error: Throwable): Throwable = when {
        error.isOtherCertificate() -> stopped(project, PairProblem.OtherCertificate)
        error.isNoAnswer() -> NoAnswerException(error)
        else -> error
    }

    override fun close() {
        super.close()
        ordinary.close()
    }
}

private fun Throwable.causes(): Sequence<Throwable> = generateSequence(this) { it.cause }.take(12)

internal fun Throwable.isOtherCertificate(): Boolean = causes().any { it is OtherCertificateException || it is SSLPeerUnverifiedException }

internal fun Throwable.isNoAnswer(): Boolean =
    causes().any { it is ConnectException || it is NoRouteToHostException || it is UnknownHostException }
