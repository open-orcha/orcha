package io.openorcha.mobile.ui

import io.openorcha.mobile.data.OrchaApiClient
import io.openorcha.mobile.data.StoredContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.DataInputStream
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Parity row 178: a pick of several files goes up one file at a time, like the iPhone. A file that
 * fails keeps its error (the last one shows), the others still go, and the toast counts new and
 * unchanged files. A real socket answers each upload by the file name in the form.
 */
class DeliverableUploadTest {
    private val uploads: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private fun onServer(block: suspend (url: String) -> Unit) {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            while (true) {
                val call = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        call.use {
                            val input = DataInputStream(it.getInputStream())
                            val head = StringBuilder()
                            while (!head.endsWith("\r\n\r\n")) head.append(input.readByte().toInt().toChar())
                            val headers = head.toString()
                            val method = headers.substringBefore(" ")
                            if (Regex("(?i)expect: *100-continue").containsMatchIn(headers)) {
                                it.getOutputStream().write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray())
                            }
                            val length = Regex("(?i)content-length: *(\\d+)").find(headers)?.groupValues?.get(1)?.toInt()
                            val body = when {
                                length != null -> ByteArray(length).also { b -> input.readFully(b) }
                                Regex("(?i)transfer-encoding: *chunked").containsMatchIn(headers) -> readChunked(input)
                                else -> ByteArray(0)
                            }.decodeToString()
                            val name = Regex("filename=\"([^\"]+)\"").find(body)?.groupValues?.get(1)
                            if (method == "POST" && name != null) {
                                uploads += name
                                if (slowUploads) Thread.sleep(400)
                            }
                            val path = headers.substringAfter(" ").substringBefore(" ")
                            val (status, json) = when {
                                method == "GET" && "/tasks/t2/" in path -> "200 OK" to listJson("t2", "only-on-t2.md")
                                method == "GET" && listsT1 -> "200 OK" to listJson("t1", "only-on-t1.md")
                                method == "GET" -> "200 OK" to """{"task_id":"t1","deliverables":[],"limits":{"allowed_extensions":["md"]}}"""
                                name == "b.md" -> "400 Bad Request" to """{"detail":"file is empty"}"""
                                name == "c.md" -> "200 OK" to """{"created":false,"deduplicated":true}"""
                                else -> "200 OK" to """{"created":true,"deduplicated":false}"""
                            }
                            val bytes = json.toByteArray()
                            it.getOutputStream().write(
                                "HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray() + bytes,
                            )
                        }
                    }
                }
            }
        }
        try {
            runBlocking { block("http://0.0.0.0:${server.localPort}") } // the app refuses a localhost address
        } finally {
            server.close()
        }
    }

    private fun readChunked(input: DataInputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val line = StringBuilder()
            while (!line.endsWith("\r\n")) line.append(input.readByte().toInt().toChar())
            val size = line.toString().trim().substringBefore(";").toInt(16)
            if (size == 0) { input.readByte(); input.readByte(); return out.toByteArray() }
            out.write(ByteArray(size).also { input.readFully(it) })
            input.readByte(); input.readByte()
        }
    }

    private fun file(name: String) = PendingUpload(name, "text/markdown") { "# $name".toByteArray() }

    @Volatile private var slowUploads = false
    @Volatile private var listsT1 = false

    private fun listJson(task: String, name: String) =
        """{"task_id":"$task","deliverables":[{"id":"d-$name","task_id":"$task","name":"$name"}],"limits":{"allowed_extensions":["md"]}}"""

    private fun project(url: String) = StoredContainer(id = "p", displayName = "P", baseUrl = url, humanAgentId = "me")

    @Test
    fun aBatchThatEndsAfterTheSecondTaskOpensLeavesTheSecondTaskAlone() {
        slowUploads = true
        listsT1 = true
        onServer { url ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val c = TaskDeliverablesController(scope, OrchaApiClient())
            c.load(project(url), "t1")
            withTimeout(10_000) { c.state.first { it.available && !it.loading } }
            c.upload(project(url), "t1", listOf(file("a.md"), file("d.md"), file("e.md")))
            withTimeout(10_000) { while (uploads.isEmpty()) delay(10) }

            c.load(project(url), "t2") // a goal crumb or task link opens task 2 on the same task page
            withTimeout(10_000) { c.state.first { it.taskId == "t2" && !it.loading && it.available } }
            withTimeout(10_000) { while (uploads.size < 3) delay(10) }
            delay(1_500) // the batch's end and any reload it would start

            val s = c.state.value
            assertEquals("t2", s.taskId)
            assertEquals(listOf("only-on-t2.md"), s.items.map { it.name })
            assertNull(s.notice) // task 1's toast does not show on task 2
            assertEquals(listOf("a.md", "d.md", "e.md"), uploads.toList()) // every file still went to task 1
            scope.cancel()
        }
    }

    @Test
    fun leavingThePageDoesNotStopTheFilesNotYetSent() {
        slowUploads = true
        onServer { url ->
            val page = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val app = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val c = TaskDeliverablesController(page, OrchaApiClient(), uploads = app)
            c.load(project(url), "t1")
            withTimeout(10_000) { c.state.first { it.available && !it.loading } }
            c.upload(project(url), "t1", listOf(file("a.md"), file("d.md"), file("e.md")))
            withTimeout(10_000) { while (uploads.isEmpty()) delay(10) }

            page.cancel() // back to the list, or the phone turns

            withTimeout(10_000) { while (uploads.size < 3) delay(10) }
            assertEquals(listOf("a.md", "d.md", "e.md"), uploads.toList())
            app.cancel()
        }
    }

    @Test
    fun severalFilesGoOneByOneAndTheLastErrorShows() = onServer { url ->
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val c = TaskDeliverablesController(scope, OrchaApiClient())
        val project = StoredContainer(id = "p", displayName = "P", baseUrl = url, humanAgentId = "me")
        c.load(project, "t1")
        withTimeout(10_000) { c.state.first { it.available && !it.loading } }

        c.upload(project, "t1", listOf(file("a.md"), file("tool.exe"), file("b.md"), file("c.md")))
        val done = withTimeout(10_000) { c.state.first { !it.uploading && it.uploadError != null } }

        assertEquals(listOf("a.md", "b.md", "c.md"), uploads.toList()) // the refused extension never leaves the phone
        assertEquals("Couldn't attach b.md — file is empty", done.uploadError)
        assertEquals("Attached 1 file · 1 unchanged", done.notice)
        scope.cancel()
    }

    @Test
    fun noToastWhenNothingWentIn() = onServer { url ->
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val c = TaskDeliverablesController(scope, OrchaApiClient())
        val project = StoredContainer(id = "p", displayName = "P", baseUrl = url, humanAgentId = "me")

        c.upload(project, "t1", listOf(file("b.md")))
        val done = withTimeout(10_000) { c.state.first { !it.uploading && it.uploadError != null } }

        assertEquals("Couldn't attach b.md — file is empty", done.uploadError)
        assertNull(done.notice)
        scope.cancel()
    }
}
