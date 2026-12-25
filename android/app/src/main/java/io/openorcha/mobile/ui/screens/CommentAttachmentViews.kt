package io.openorcha.mobile.ui.screens

/**
 * GH #423: a task comment's attachments, under its text on the task page (Activity) and in the
 * thread. Web parity (`TaskDetail.tsx` `AttRow`): an image shows as a preview, any other file as a
 * chip with its name and size. Tapping either opens an in-app viewer with a Share action.
 * Bytes always come through the shared authenticated client; nothing is fetched off-server.
 */

import io.openorcha.mobile.ui.components.KeepInList
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.util.LruCache
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import io.openorcha.mobile.data.getTaskAttachment
import io.openorcha.mobile.domain.CommentAttachments
import io.openorcha.mobile.domain.CommentAttachments.Attachment
import io.openorcha.mobile.domain.ConnectionErrorCopy
import io.openorcha.mobile.domain.DeliverablesUx
import io.openorcha.mobile.ui.TaskInsightsController
import io.openorcha.mobile.ui.components.Banner
import io.openorcha.mobile.ui.components.BannerKind
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.MarkdownText
import io.openorcha.mobile.ui.components.RawImagePreview
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Loads one attachment's bytes from its server-relative `url`. */
internal typealias AttachmentLoader = suspend (url: String) -> ByteArray

/** For previews and tests with no paired server: every load fails into the "couldn't load" state. */
internal val NoAttachmentLoader: AttachmentLoader = { throw IllegalStateException("Not connected to a server.") }

internal const val COMMENT_ATTACHMENTS_TAG = "comment-attachments"
internal const val FAILED_IMAGE_TAG = "comment-attachment-failed-image"

/** Bytes per process, so scrolling a thread or reopening the viewer doesn't refetch. */
private object AttachmentBytesCache {
    private const val MAX_TOTAL = 8 * 1024 * 1024
    private const val MAX_ONE = 4 * 1024 * 1024
    private val cache = object : LruCache<String, ByteArray>(MAX_TOTAL) {
        override fun sizeOf(key: String, value: ByteArray) = value.size
    }

    suspend fun get(key: String, fetch: suspend () -> ByteArray): ByteArray =
        cache.get(key) ?: fetch().also { if (it.size <= MAX_ONE) cache.put(key, it) }
}

/** The loader for the paired server at [baseUrl] (bearer auth rides the shared client). */
@Composable
internal fun rememberAttachmentLoader(baseUrl: String?): AttachmentLoader = remember(baseUrl) {
    if (baseUrl == null) NoAttachmentLoader
    else { url -> AttachmentBytesCache.get(baseUrl + url) { TaskInsightsController.sharedApi.getTaskAttachment(baseUrl, url) } }
}

/** Images as previews, other files as chips; tap opens [AttachmentViewer]. Nothing when empty. */
@Composable
internal fun CommentAttachmentList(
    attachments: List<Attachment>,
    load: AttachmentLoader,
    modifier: Modifier = Modifier,
) {
    if (attachments.isEmpty()) return
    var open by remember { mutableStateOf<Attachment?>(null) }
    Column(
        modifier.fillMaxWidth().testTag(COMMENT_ATTACHMENTS_TAG),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        attachments.forEach { a ->
            when (a.kind) {
                CommentAttachments.Kind.Image -> RawImagePreview(
                    key = a.url,
                    description = CommentAttachments.accessibilityLabel(a),
                    modifier = Modifier
                        .widthIn(max = 280.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClickLabel = "Open image", role = Role.Button) { open = a },
                    maxHeight = 200.dp,
                    failedText = "Couldn't load this image.",
                    failedContent = { message -> FailedImageTile(a, message) },
                ) { load(a.url) }
                CommentAttachments.Kind.File -> AttachmentChip(a) { open = a }
            }
        }
    }
    open?.let { a -> AttachmentViewer(a, load, onDismiss = { open = null }) }
}

@Composable
private fun AttachmentChip(a: Attachment, onClick: () -> Unit) {
    val p = Orcha.palette
    val shape = RoundedCornerShape(8.dp)
    val label = CommentAttachments.accessibilityLabel(a)
    Row(
        Modifier
            .widthIn(max = 320.dp)
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(p.surface2, shape)
            .border(1.dp, p.border, shape)
            .clickable(onClickLabel = "Open file", role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = label }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(OrchaIcons.File, contentDescription = null, tint = p.text2, modifier = Modifier.size(18.dp))
        Text(
            a.name,
            style = ltype(LType.Meta), color = p.text,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        CommentAttachments.sizeLabel(a)?.let { Text(it, style = ltype(LType.Micro), color = p.faint) }
    }
}

/**
 * An image the phone can't show (it won't decode, or the download failed) keeps its name and size,
 * like a file chip, with the reason under them. The label rides the surrounding "Open image"
 * button, so a screen reader still hears which file it is.
 */
@Composable
private fun FailedImageTile(a: Attachment, message: String) {
    val p = Orcha.palette
    val label = CommentAttachments.failedImageLabel(a, message)
    Column(
        Modifier
            .fillMaxWidth()
            .testTag(FAILED_IMAGE_TAG)
            .semantics { contentDescription = label }
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(OrchaIcons.File, contentDescription = null, tint = p.text2, modifier = Modifier.size(18.dp))
            Text(
                a.name,
                style = ltype(LType.Meta), color = p.text,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            CommentAttachments.sizeLabel(a)?.let { Text(it, style = ltype(LType.Micro), color = p.faint) }
        }
        Text(message, style = ltype(LType.Meta), color = p.faint)
    }
}

/** Full-screen viewer: the file itself (images, PDFs, text kinds) and a Share hand-off. */
@Composable
internal fun AttachmentViewer(a: Attachment, load: AttachmentLoader, onDismiss: () -> Unit) {
    val p = Orcha.palette
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sharing by remember(a.url) { mutableStateOf(false) }
    var shareError by remember(a.url) { mutableStateOf<String?>(null) }
    KeepInList()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            containerColor = p.bg,
            topBar = {
                LTopBar(title = a.name, onBack = onDismiss, subtitle = CommentAttachments.sizeLabel(a), backIsClose = true) {
                    IconButton(
                        onClick = {
                            scope.launch {
                                sharing = true
                                shareError = null
                                runCatching { shareAttachment(context, a, load(a.url)) }
                                    .onFailure { shareError = "Couldn't share ${a.name}. " + ConnectionErrorCopy.friendly(it) }
                                sharing = false
                            }
                        },
                        enabled = !sharing,
                    ) { Icon(OrchaIcons.Share, "Share ${a.name}", tint = p.text2) }
                }
            },
        ) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(LSpace.l),
                verticalArrangement = Arrangement.spacedBy(LSpace.m),
            ) {
                shareError?.let { Banner(BannerKind.Danger, it) }
                AttachmentPreviewBody(a, load)
            }
        }
    }
}

private const val CANT_PREVIEW = "This file can't be previewed on the phone. Use Share to open it in another app."

@Composable
private fun AttachmentPreviewBody(a: Attachment, load: AttachmentLoader) {
    val p = Orcha.palette
    when (val mode = CommentAttachments.preview(a)) {
        DeliverablesUx.Preview.Image -> RawImagePreview(
            key = "viewer:" + a.url, description = a.name, maxHeight = 2000.dp, failedText = "Couldn't load this image.",
        ) { load(a.url) }
        DeliverablesUx.Preview.Pdf -> PdfPreview(key = "attachment:" + a.url, description = a.name, height = 560.dp, failedText = CANT_PREVIEW) { load(a.url) }
        DeliverablesUx.Preview.Browser -> Text(CANT_PREVIEW, style = ltype(LType.Meta), color = p.faint)
        else -> {
            var text by remember(a.url) { mutableStateOf<CommentAttachments.PreviewText?>(null) }
            var failed by remember(a.url) { mutableStateOf(false) }
            LaunchedEffect(a.url) {
                runCatching { load(a.url) }
                    .onSuccess { bytes -> text = withContext(Dispatchers.Default) { CommentAttachments.previewText(bytes) } }
                    .onFailure { failed = true }
            }
            val t = text
            when {
                failed -> Text("Couldn't load ${a.name}.", style = ltype(LType.Meta), color = p.danger)
                t == null -> Text("Loading preview…", style = ltype(LType.Meta), color = p.faint)
                else -> {
                    if (t.truncated) {
                        Text("Showing the first part of this file. Use Share to see all of it.", style = ltype(LType.Meta), color = p.faint)
                    }
                    PreviewFrame {
                        when (mode) {
                            DeliverablesUx.Preview.Markdown -> MarkdownText(t.text, Modifier.padding(LSpace.m))
                            DeliverablesUx.Preview.Csv -> CsvTable(t.text, a.name)
                            DeliverablesUx.Preview.Json -> MonoText(if (t.truncated) t.text else DeliverablesUx.prettyJson(t.text))
                            else -> MonoText(t.text)
                        }
                    }
                }
            }
        }
    }
}

/** Writes the bytes under cache/attachments/ (the FileProvider's only path) and opens the share sheet. */
private suspend fun shareAttachment(context: Context, a: Attachment, bytes: ByteArray) {
    val file = withContext(Dispatchers.IO) {
        val dir = File(File(context.cacheDir, "attachments"), CommentAttachments.cacheFileName(a.id)).apply { mkdirs() }
        File(dir, CommentAttachments.cacheFileName(a.name)).apply { writeBytes(bytes) }
    }
    val uri = FileProvider.getUriForFile(context, context.packageName + ".attachments", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType(CommentAttachments.mimeType(a))
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(a.name, uri)
    context.startActivity(Intent.createChooser(send, "Share ${a.name}"))
}
