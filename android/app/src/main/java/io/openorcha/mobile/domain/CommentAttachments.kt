package io.openorcha.mobile.domain

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * GH #423: the files and images posted with a task comment.
 *
 * The thread route returns them on every message (`TaskThreadMessage.attachments` in
 * `/openapi.json`). The spec types each item only as a free-form object, so the shape here
 * follows the server's `attachment_ref_for` (`portal_backend/attachment_references.py`):
 * `id`, `name`, `size`, `content_type`, `kind` ("image" | "file"), `url`, and an optional
 * `extracted_text` the phone does not need. Parsing is lenient: a malformed item is skipped,
 * never allowed to break the comment it rides on.
 */
object CommentAttachments {

    enum class Kind { Image, File }

    data class Attachment(
        /** The stored name (uuid-prefixed); unique within the task. */
        val id: String,
        /** What the person attached it as, e.g. "screenshot.png". */
        val name: String,
        val size: Long?,
        val contentType: String?,
        val kind: Kind,
        /** Server-relative download path, e.g. `/api/tasks/{tid}/attachments/{id}`. */
        val url: String,
    ) {
        val ext: String get() = extOf(name).ifEmpty { extOf(id) }
    }

    /** The server serves these inline (`ATTACHMENT_INLINE_EXT`); the web portal shows them as images. */
    private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "gif", "webp")

    fun extOf(name: String): String =
        name.substringAfterLast('/').let { if ('.' in it) it.substringAfterLast('.').lowercase() else "" }

    /** Typed refs from the raw `attachments` array, in server order. */
    fun parse(raw: List<JsonElement>): List<Attachment> = raw.mapNotNull(::parseOne)

    private fun parseOne(el: JsonElement): Attachment? {
        val o = el as? JsonObject ?: return null
        fun str(key: String): String? = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
        val id = str("id") ?: return null
        val url = str("url")?.takeIf(::isServerPath) ?: return null
        val name = str("name") ?: id.substringAfter('_', id)
        val size = (o["size"] as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }
        val kind = when (str("kind")) {
            "image" -> Kind.Image
            "file" -> Kind.File
            // Older or future rows without a known kind: decide the way the server does, by extension.
            else -> if (extOf(name) in IMAGE_EXT || extOf(id) in IMAGE_EXT) Kind.Image else Kind.File
        }
        return Attachment(id = id, name = name, size = size, contentType = str("content_type"), kind = kind, url = url)
    }

    /**
     * Only a path on the paired server is fetched (with the phone's bearer token). An absolute
     * or protocol-relative URL would send that token to another host, so it is dropped.
     */
    fun isServerPath(url: String): Boolean =
        url.startsWith("/api/") && !url.startsWith("//") && "://" !in url && "\\" !in url

    /** How the in-app viewer shows it; the same previewers as task deliverables. */
    fun preview(a: Attachment): DeliverablesUx.Preview = when {
        a.kind == Kind.Image -> DeliverablesUx.Preview.Image
        else -> when (a.ext) {
            "pdf" -> DeliverablesUx.Preview.Pdf
            "md" -> DeliverablesUx.Preview.Markdown
            "csv" -> DeliverablesUx.Preview.Csv
            "json" -> DeliverablesUx.Preview.Json
            "txt", "log" -> DeliverablesUx.Preview.Text
            else -> DeliverablesUx.Preview.Browser
        }
    }

    /** MIME type for handing the file to another app: the server's, minus parameters, else by extension. */
    fun mimeType(a: Attachment): String =
        a.contentType?.substringBefore(';')?.trim()?.takeIf { '/' in it } ?: when (a.ext) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "pdf" -> "application/pdf"
            "md" -> "text/markdown"
            "csv" -> "text/csv"
            "json" -> "application/json"
            "txt", "log" -> "text/plain"
            else -> "application/octet-stream"
        }

    /** Web `fmtSize` (`TaskDetail.tsx`); a missing size shows nothing rather than "0 B". */
    fun sizeLabel(a: Attachment): String? = a.size?.let(DeliverablesUx::formatBytes)

    /** Characters the phone renders from a text attachment (the server allows files up to 10 MiB). */
    const val MAX_PREVIEW_CHARS = 200_000

    data class PreviewText(val text: String, val truncated: Boolean)

    /** UTF-8 text for the in-app viewer, capped at [MAX_PREVIEW_CHARS]. */
    fun previewText(bytes: ByteArray): PreviewText {
        val all = bytes.toString(Charsets.UTF_8).removePrefix("﻿")
        return if (all.length <= MAX_PREVIEW_CHARS) PreviewText(all, false)
        else PreviewText(all.substring(0, MAX_PREVIEW_CHARS), true)
    }

    /** A file name that is safe as one path segment in the phone's cache (Share hand-off). */
    fun cacheFileName(raw: String): String =
        raw.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.').ifEmpty { "file" }.take(120)

    /** Screen-reader label for a chip or thumbnail. */
    fun accessibilityLabel(a: Attachment): String =
        (if (a.kind == Kind.Image) "Image attachment " else "File attachment ") + a.name +
            (sizeLabel(a)?.let { ", $it" } ?: "")

    /**
     * Screen-reader label for an image the phone can't show (it won't decode, or the download
     * failed): the same name and size as a working thumbnail, then the reason.
     */
    fun failedImageLabel(a: Attachment, message: String): String = accessibilityLabel(a) + ". " + message
}
