package io.openorcha.mobile

import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A small local server for tests: [answers] holds the JSON answer per path end; any other path gets a 403. */
class SmallServer : AutoCloseable {
    val answers = ConcurrentHashMap<String, String>()

    /** Every call so far: the path, and the sign-in that came with it. */
    val calls = CopyOnWriteArrayList<Pair<String, String?>>()

    /** While this is set, the server reads a call and keeps its answer back. */
    @Volatile var hold: CountDownLatch? = null

    /** The answer to a path that is not in [answers]. */
    @Volatile var refusal = "403 Forbidden"
    private val socket = ServerSocket(0, 50, InetAddress.getByName("::1"))

    /** The app refuses "localhost" and "127.0.0.1" (on a phone they are the phone), so this is the long form. */
    val base = "http://[0:0:0:0:0:0:0:1]:${socket.localPort}"

    init {
        thread(isDaemon = true) {
            while (true) {
                val call = runCatching { socket.accept() }.getOrNull() ?: break
                runCatching { call.use(::answer) }
            }
        }
    }

    private fun answer(call: java.net.Socket) {
        val reader = call.getInputStream().bufferedReader()
        val path = reader.readLine()?.split(" ")?.getOrNull(1)?.substringBefore("?").orEmpty()
        val headers = generateSequence { reader.readLine()?.takeIf { it.isNotEmpty() } }.toList()
        calls += path to headers.firstOrNull { it.startsWith("Authorization:", ignoreCase = true) }?.substringAfter(":")?.trim()
        hold?.await(20, TimeUnit.SECONDS)
        val body = answers.entries.firstOrNull { path.endsWith(it.key) }?.value
        val bytes = (body ?: "{}").toByteArray()
        val head = "HTTP/1.1 ${if (body == null) refusal else "200 OK"}\r\nContent-Type: application/json\r\n" +
            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        call.getOutputStream().apply { write(head.toByteArray()); write(bytes); flush() }
    }

    override fun close() = socket.close()
}
