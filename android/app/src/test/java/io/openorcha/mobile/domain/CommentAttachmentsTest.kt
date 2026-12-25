package io.openorcha.mobile.domain

import io.openorcha.mobile.data.TaskMessagesResponse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** GH #423: comment attachments as the server sends them (`attachment_ref_for`). */
class CommentAttachmentsTest {

    private val json = Json { ignoreUnknownKeys = true }

    /** A thread page shaped like `GET /api/tasks/{tid}/messages` (TaskThreadResponse in /openapi.json). */
    private val page = """
        {"task_id":"t1","task":{"id":"t1","title":"T","status":"in_progress"},"messages":[
          {"message_id":"m1","author_id":null,"author_alias":"Kedar","is_human":true,"body":"see screenshot",
           "created_at":"2026-12-01T19:00:00Z","attachments":[
             {"id":"0a1b_screen.png","name":"screen.png","size":20480,"content_type":"image/png","kind":"image",
              "url":"/api/tasks/t1/attachments/0a1b_screen.png","extracted_text":"OCR text"},
             {"id":"0c2d_report.pdf","name":"report.pdf","size":512,"content_type":"application/pdf","kind":"file",
              "url":"/api/tasks/t1/attachments/0c2d_report.pdf"}]},
          {"message_id":"m2","author_id":null,"author_alias":"Andrew","is_human":false,"body":"no files",
           "created_at":"2026-12-01T19:01:00Z","attachments":[]}
        ]}
    """.trimIndent()

    @Test
    fun parsesTheServerShapeInOrder() {
        val msgs = json.decodeFromString(TaskMessagesResponse.serializer(), page).messages
        val atts = CommentAttachments.parse(msgs[0].attachments)
        assertEquals(listOf("screen.png", "report.pdf"), atts.map { it.name })
        assertEquals(CommentAttachments.Kind.Image, atts[0].kind)
        assertEquals(CommentAttachments.Kind.File, atts[1].kind)
        assertEquals("/api/tasks/t1/attachments/0a1b_screen.png", atts[0].url)
        assertEquals(20480L, atts[0].size)
        assertEquals("image/png", atts[0].contentType)
        assertEquals(emptyList(), CommentAttachments.parse(msgs[1].attachments))
    }

    @Test
    fun malformedItemsAreSkippedNotFatal() {
        val raw = listOf(
            JsonPrimitive("not an object"),
            buildJsonObject { put("name", "no-id.png"); put("url", "/api/tasks/t/attachments/x") },
            buildJsonObject { put("id", "x_no-url.png") },
            buildJsonObject { put("id", "x_ok.txt"); put("url", "/api/tasks/t/attachments/x_ok.txt"); put("size", "big") },
            JsonArray(emptyList()),
        )
        val atts = CommentAttachments.parse(raw)
        assertEquals(1, atts.size)
        assertEquals("ok.txt", atts[0].name) // name falls back to the stored name minus its uuid prefix
        assertNull(atts[0].size)
        assertNull(CommentAttachments.sizeLabel(atts[0]))
    }

    @Test
    fun onlyServerPathsAreFetched() {
        assertTrue(CommentAttachments.isServerPath("/api/tasks/t/attachments/a_b.png"))
        assertFalse(CommentAttachments.isServerPath("https://evil.example/a.png"))
        assertFalse(CommentAttachments.isServerPath("//evil.example/api/a.png"))
        assertFalse(CommentAttachments.isServerPath("/static/a.png"))
        assertFalse(CommentAttachments.isServerPath("/api/x?next=http://evil"))
        val offServer = buildJsonObject { put("id", "a_b.png"); put("url", "https://evil.example/a_b.png"); put("kind", "image") }
        assertEquals(emptyList(), CommentAttachments.parse(listOf(offServer)))
    }

    @Test
    fun kindFallsBackToTheExtensionLikeTheServer() {
        fun kindOf(name: String, kind: String?) = CommentAttachments.parse(
            listOf(buildJsonObject {
                put("id", "u_$name"); put("name", name); put("url", "/api/tasks/t/attachments/u_$name")
                if (kind != null) put("kind", kind)
            }),
        ).single().kind
        assertEquals(CommentAttachments.Kind.Image, kindOf("a.JPG", null))
        assertEquals(CommentAttachments.Kind.Image, kindOf("a.webp", "unknown"))
        assertEquals(CommentAttachments.Kind.File, kindOf("a.pdf", null))
        assertEquals(CommentAttachments.Kind.File, kindOf("a.png", "file")) // the server's word wins
    }

    @Test
    fun previewModesMatchTheDeliverablesViewers() {
        fun mode(name: String) = CommentAttachments.preview(
            CommentAttachments.parse(listOf(buildJsonObject { put("id", "u_$name"); put("name", name); put("url", "/api/x/u_$name") })).single(),
        )
        assertEquals(DeliverablesUx.Preview.Image, mode("a.gif"))
        assertEquals(DeliverablesUx.Preview.Pdf, mode("a.pdf"))
        assertEquals(DeliverablesUx.Preview.Markdown, mode("a.md"))
        assertEquals(DeliverablesUx.Preview.Csv, mode("a.csv"))
        assertEquals(DeliverablesUx.Preview.Json, mode("a.json"))
        assertEquals(DeliverablesUx.Preview.Text, mode("a.log"))
        assertEquals(DeliverablesUx.Preview.Text, mode("a.txt"))
        assertEquals(DeliverablesUx.Preview.Browser, mode("a.bin"))
    }

    @Test
    fun mimeTypeDropsParametersAndFallsBack() {
        val withParams = CommentAttachments.parse(
            listOf(buildJsonObject { put("id", "u_a.txt"); put("url", "/api/x/u_a.txt"); put("content_type", "text/plain; charset=utf-8") }),
        ).single()
        assertEquals("text/plain", CommentAttachments.mimeType(withParams))
        val bare = CommentAttachments.parse(listOf(buildJsonObject { put("id", "u_a.csv"); put("url", "/api/x/u_a.csv") })).single()
        assertEquals("text/csv", CommentAttachments.mimeType(bare))
    }

    @Test
    fun labelsReadLikeTheWebChip() {
        val a = CommentAttachments.parse(
            listOf(buildJsonObject { put("id", "u_r.pdf"); put("name", "r.pdf"); put("url", "/api/x/u_r.pdf"); put("size", 1536); put("kind", "file") }),
        ).single()
        assertEquals("1.5\u00A0KB", CommentAttachments.sizeLabel(a))
        assertEquals("File attachment r.pdf, 1.5\u00A0KB", CommentAttachments.accessibilityLabel(a))
    }

    @Test
    fun failedImageLabelKeepsNameAndSizeThenTheReason() {
        val img = CommentAttachments.parse(
            listOf(buildJsonObject { put("id", "u_l.png"); put("name", "l.png"); put("url", "/api/x/u_l.png"); put("size", 32); put("kind", "image") }),
        ).single()
        assertEquals(
            "Image attachment l.png, 32\u00A0B. This image can't be previewed on the phone.",
            CommentAttachments.failedImageLabel(img, "This image can't be previewed on the phone."),
        )
        // no size on the ref: the label still names the file and never says "0 B"
        val noSize = CommentAttachments.parse(
            listOf(buildJsonObject { put("id", "u_n.png"); put("name", "n.png"); put("url", "/api/x/u_n.png"); put("kind", "image") }),
        ).single()
        assertEquals("Image attachment n.png. Couldn't load this image.", CommentAttachments.failedImageLabel(noSize, "Couldn't load this image."))
    }

    @Test
    fun previewTextIsCappedAndBomStripped() {
        val small = CommentAttachments.previewText("﻿hello".toByteArray())
        assertEquals("hello", small.text)
        assertFalse(small.truncated)
        val big = CommentAttachments.previewText(ByteArray(CommentAttachments.MAX_PREVIEW_CHARS + 10) { 'a'.code.toByte() })
        assertEquals(CommentAttachments.MAX_PREVIEW_CHARS, big.text.length)
        assertTrue(big.truncated)
    }

    @Test
    fun cacheFileNamesStayInOneFolder() {
        assertEquals("a_b.png", CommentAttachments.cacheFileName("a_b.png"))
        assertEquals("passwd", CommentAttachments.cacheFileName("../../etc/passwd"))
        assertEquals("file", CommentAttachments.cacheFileName(".."))
        assertEquals("my_file_1_.txt", CommentAttachments.cacheFileName("my file(1).txt"))
    }
}
