package io.openorcha.mobile.ui.screens

import io.openorcha.mobile.ui.components.KeepInList
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clipToBounds
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.Settings
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.openorcha.mobile.domain.QaLoadError
import io.openorcha.mobile.domain.QaPictures
import io.openorcha.mobile.domain.QaViewerFrame
import io.openorcha.mobile.domain.QaZoom
import io.openorcha.mobile.ui.QaFrameStore
import io.openorcha.mobile.ui.QualityController
import io.openorcha.mobile.ui.components.LSpace
import io.openorcha.mobile.ui.components.LType
import io.openorcha.mobile.ui.components.decodeSampled
import io.openorcha.mobile.ui.components.ltype
import io.openorcha.mobile.ui.icons.OrchaIcons
import io.openorcha.mobile.ui.theme.Orcha
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/* The pictures of Quality: the thumbnail strip of a finding or a draft and the full-screen
   viewer. Every picture comes through the signed-in client, is decoded off the main thread
   and is kept by frame id. A picture loads only while its tile or its page is on screen. */

/** Decoded pictures by frame id: many small thumbnails, a few full pictures. */
private object QaDecoded {
    val thumbs = LruCache<String, Bitmap>(80)
    val full = LruCache<String, Bitmap>(4)
}

/** The longest edge of a decoded thumbnail, in pixels (the tile is 88 x 168 dp). */
private const val THUMB_EDGE_PX = 512

private fun decodeThumb(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= THUMB_EDGE_PX) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}

/** The file could not be read as a picture. */
private class QaPictureUnreadable : Exception("not a picture")

private suspend fun loadThumb(frames: QaFrameStore, fid: String): Bitmap {
    QaDecoded.thumbs.get(fid)?.let { return it }
    val bytes = frames.bytes(fid)
    val bitmap = withContext(Dispatchers.Default) { decodeThumb(bytes) } ?: throw QaPictureUnreadable()
    QaDecoded.thumbs.put(fid, bitmap)
    return bitmap
}

private suspend fun loadFull(frames: QaFrameStore, fid: String): Bitmap {
    QaDecoded.full.get(fid)?.let { return it }
    val bytes = frames.bytes(fid)
    val bitmap = withContext(Dispatchers.Default) { decodeSampled(bytes) } ?: throw QaPictureUnreadable()
    QaDecoded.full.put(fid, bitmap)
    return bitmap
}

/**
 * One scrolling row of 88 x 168 dp screenshot tiles. Each tile loads on its own; a tile that
 * fails is one "Couldn't load picture, Try again" button and the other tiles still show.
 */
@Composable
internal fun QaThumbnailStrip(store: QaFrameStore, frameIds: List<String>, emptyText: String, captions: List<String> = emptyList(), onOpen: (Int) -> Unit) {
    val p = Orcha.palette
    if (frameIds.isEmpty()) {
        Box(
            Modifier.size(width = 168.dp, height = 88.dp).background(p.surface2, RoundedCornerShape(p.radiusCard.dp)).padding(LSpace.s),
            contentAlignment = Alignment.Center,
        ) { Text(emptyText, style = ltype(LType.Meta), color = p.text2, textAlign = TextAlign.Center) }
        return
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(LSpace.s)) {
        itemsIndexed(frameIds, key = { i, fid -> "$i:$fid" }) { i, fid ->
            QaThumbnailTile(store, fid, QaPictures.thumbLabel(i, frameIds.size, captions.getOrNull(i))) { onOpen(i) }
        }
    }
}

@Composable
private fun QaThumbnailTile(frames: QaFrameStore, fid: String, label: String, onOpen: () -> Unit) {
    val p = Orcha.palette
    val shape = RoundedCornerShape(p.radiusCard.dp)
    var image by remember(fid) { mutableStateOf(QaDecoded.thumbs.get(fid)) }
    var failed by remember(fid) { mutableStateOf(false) }
    var attempt by remember(fid) { mutableIntStateOf(0) }
    // The download runs only while the tile is on screen and the app is in front: it stops when
    // the app leaves the front and starts again on return. A shown failure waits for the tap.
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(fid, attempt, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (image != null || failed) return@repeatOnLifecycle
            try {
                image = loadThumb(frames, fid)
            } catch (e: Throwable) {
                // A request that ran out of time is a failure the person can retry. Only a real
                // cancel (the tile left the screen, or the app left the front) passes on.
                if (QualityController.classify(e) == null) throw e
                failed = true
            }
        }
    }
    val frame = Modifier.size(width = 88.dp, height = 168.dp).clip(shape).background(p.surface2, shape).border(1.dp, p.border, shape)
    val shown = image
    when {
        shown != null -> Image(
            bitmap = shown.asImageBitmap(),
            contentDescription = label,
            contentScale = ContentScale.Crop,
            modifier = frame.clickable(role = Role.Button, onClickLabel = "Open the picture full screen", onClick = onOpen),
        )
        failed -> Column(
            frame
                .clickable(role = Role.Button, onClickLabel = "Try again") {
                    failed = false
                    attempt += 1
                }
                .padding(6.dp)
                .clearAndSetSemantics {
                    contentDescription = "$label, couldn't load picture"
                    role = Role.Button
                    onClick(label = "Try again") {
                        failed = false
                        attempt += 1
                        true
                    }
                },
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Couldn't load picture", style = ltype(LType.Micro), color = p.text2, textAlign = TextAlign.Center)
            Text("Try again", style = ltype(LType.Meta).copy(fontWeight = FontWeight.SemiBold), color = p.accent, textAlign = TextAlign.Center)
        }
        else -> Box(frame.semantics { contentDescription = "$label, loading" }, contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = p.muted)
        }
    }
}

// The viewer is a black stage in light and in dark, so its words use fixed light inks on black.
private val ViewerInk = Color.White
private val ViewerWords = Color(0xFFE6E6E9)
private val ViewerDotOff = Color.White.copy(alpha = 0.4f)
// The "Try again" button on the black stage, as the viewer board draws it.
private val ViewerButton = Color(0xFF1C1D21)
private val ViewerButtonEdge = Color(0xFF3A3B40)

/**
 * Full-screen screenshot viewer (board `viewer`): counter "2 of 3", caption, Share, Close.
 * Pinch up to 4x, double tap fit <-> 2.5x; a swipe changes the picture only at fit and pans
 * while zoomed. System Back closes it. The caption takes at most three tenths of the viewer's
 * height and scrolls when it is longer, so the picture keeps the rest at any text size.
 * Same behaviour as iOS.
 */
@Composable
internal fun QaScreenshotViewer(store: QaFrameStore, frames: List<QaViewerFrame>, start: Int, onClose: () -> Unit) {
    if (frames.isEmpty()) return
    val context = LocalContext.current
    val scope = rememberQaScope()
    val pager = rememberPagerState(initialPage = start.coerceIn(0, frames.size - 1)) { frames.size }
    var zoomed by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(emptySet<String>()) }
    // "Remove animations" in the system settings: the zoom and the page change do not animate.
    val reduceMotion = remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    val page = pager.currentPage
    fun go(to: Int) {
        if (to !in frames.indices) return
        scope.launch { if (reduceMotion) pager.scrollToPage(to) else pager.animateScrollToPage(to) }
    }
    KeepInList()
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // The screen behind the viewer is fully dark, so the strips at the status bar and at the
        // navigation bar are black as the stage is, in light and in dark.
        val dialogView = androidx.compose.ui.platform.LocalView.current
        androidx.compose.runtime.DisposableEffect(dialogView) {
            (dialogView.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.setDimAmount(1f)
            onDispose {}
        }
        // A black stage: the bar, the picture between the bar and its caption, the page dots.
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
            // The caption's share of the viewer; the picture takes the height that is left.
            val captionMax = QaPictures.captionMaxHeight(maxHeight.value).dp
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(48.dp).clickable(role = Role.Button, onClickLabel = "Close", onClick = onClose),
                        contentAlignment = Alignment.Center,
                    ) { Icon(OrchaIcons.Close, "Close", tint = ViewerInk, modifier = Modifier.size(22.dp)) }
                    Text(
                        QaPictures.counter(page, frames.size),
                        style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
                        color = ViewerInk,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f).semantics { contentDescription = QaPictures.counterSpoken(page, frames.size) },
                    )
                    val fid = frames[page].id
                    // No Share before the picture is there (row 410); the space stays, so the counter does not move.
                    if (fid !in ready) Box(Modifier.size(48.dp)) else Box(
                        Modifier.size(48.dp).clickable(role = Role.Button, onClickLabel = "Share") {
                            scope.launch {
                                runCatching { shareFrame(context, store, fid) }.onFailure {
                                    if (it is kotlinx.coroutines.CancellationException) throw it
                                    android.widget.Toast.makeText(context, "Couldn't share the picture. Try again.", android.widget.Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                        contentAlignment = Alignment.Center,
                    ) { Icon(OrchaIcons.Share, "Share", tint = ViewerInk, modifier = Modifier.size(22.dp)) }
                }
                HorizontalPager(
                    state = pager,
                    userScrollEnabled = !zoomed,
                    // A zoomed picture stays inside the stage: it does not cover the bar or the caption.
                    modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds().semantics {
                        customActions = listOfNotNull(
                            CustomAccessibilityAction("Next picture") { go(page + 1); true }.takeIf { page < frames.size - 1 },
                            CustomAccessibilityAction("Previous picture") { go(page - 1); true }.takeIf { page > 0 },
                        )
                    },
                ) { i ->
                    // A page that is not in front is always at fit; its zoom does not lock the pager.
                    QaViewerPage(store, frames[i].id, current = i == page, reduceMotion = reduceMotion, onReady = { ready = ready + frames[i].id }) { if (i == page) zoomed = it }
                }
                Column(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = LSpace.l, vertical = LSpace.m),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(LSpace.m),
                ) {
                    frames[page].caption?.let { caption ->
                        // A long caption scrolls inside its share, so the bar and the picture stay in
                        // place at any text size; a short caption stays short. Each picture's caption
                        // starts at its top.
                        key(page) {
                            Text(
                                caption,
                                style = TextStyle(fontSize = 15.sp),
                                color = ViewerWords,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().heightIn(max = captionMax).verticalScroll(rememberScrollState()),
                            )
                        }
                    }
                    // The page dots repeat the counter for the eye; TalkBack reads the counter.
                    if (frames.size > 1) {
                        Row(Modifier.clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            frames.indices.forEach { i ->
                                Box(Modifier.size(6.dp).background(if (i == page) ViewerInk else ViewerDotOff, CircleShape))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** One picture: loading, the picture with zoom, the words of a missing picture, or an error with Try again. */
@Composable
private fun QaViewerPage(frames: QaFrameStore, fid: String, current: Boolean, reduceMotion: Boolean, onReady: () -> Unit = {}, onZoomed: (Boolean) -> Unit) {
    var image by remember(fid) { mutableStateOf(QaDecoded.full.get(fid)) }
    var error by remember(fid) { mutableStateOf<QaLoadError?>(null) }
    var attempt by remember(fid) { mutableIntStateOf(0) }
    LaunchedEffect(image) { if (image != null) onReady() }
    // As the thumbnail: the download stops when the app leaves the front and starts again on return.
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(fid, attempt, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (image != null || error != null) return@repeatOnLifecycle
            try {
                image = loadFull(frames, fid)
            } catch (e: Throwable) {
                error = QualityController.classify(e) ?: throw e
            }
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val shown = image
        val failed = error
        when {
            shown != null -> QaZoomableImage(shown, current, reduceMotion, onZoomed)
            failed != null -> Column(
                Modifier.padding(30.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(QaPictures.errorWords(failed), style = TextStyle(fontSize = 15.sp), color = ViewerWords, textAlign = TextAlign.Center)
                if (QaPictures.canRetry(failed)) {
                    val shape = RoundedCornerShape(8.dp)
                    Box(
                        Modifier
                            .heightIn(min = 48.dp)
                            .clip(shape)
                            .background(ViewerButton, shape)
                            .border(1.dp, ViewerButtonEdge, shape)
                            .clickable(role = Role.Button) {
                                error = null
                                attempt += 1
                            }
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text("Try again", style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold), color = ViewerInk) }
                }
            }
            else -> Column(verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(Modifier.size(32.dp), strokeWidth = 3.dp, color = ViewerInk)
                Text("Loading picture", style = TextStyle(fontSize = 15.sp), color = ViewerWords)
            }
        }
    }
}

/** A picture at fit that zooms: pinch to 4x, double tap fit <-> 2.5x, drag to pan while zoomed. */
@Composable
private fun QaZoomableImage(bitmap: Bitmap, current: Boolean, reduceMotion: Boolean, onZoomed: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    var stage by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    fun clamp(o: Offset, s: Float) = Offset(QaZoom.clampOffset(o.x, stage.width.toFloat(), s), QaZoom.clampOffset(o.y, stage.height.toFloat(), s))
    fun set(s: Float, o: Offset) {
        scale = QaZoom.clampScale(s)
        offset = if (QaZoom.isZoomed(scale)) clamp(o, scale) else Offset.Zero
        onZoomed(QaZoom.isZoomed(scale))
    }
    // A page that leaves the front goes back to fit.
    LaunchedEffect(current) { if (!current && scale != 1f) set(1f, Offset.Zero) }
    Image(
        bitmap = bitmap.asImageBitmap(),
        contentDescription = "Screenshot",
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { stage = it }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { tap ->
                        val to = QaZoom.afterDoubleTap(scale)
                        val toOffset = if (to == 1f) {
                            Offset.Zero
                        } else {
                            Offset(
                                QaZoom.offsetForTap(tap.x, stage.width.toFloat(), to),
                                QaZoom.offsetForTap(tap.y, stage.height.toFloat(), to),
                            )
                        }
                        if (reduceMotion) {
                            set(to, toOffset)
                        } else {
                            val fromScale = scale
                            val fromOffset = offset
                            scope.launch {
                                Animatable(0f).animateTo(1f) {
                                    set(fromScale + (to - fromScale) * value, fromOffset + (toOffset - fromOffset) * value)
                                }
                                set(to, toOffset)
                            }
                        }
                    },
                )
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val fingers = event.changes.count { it.pressed }
                        // One finger at fit belongs to the pager (next or previous picture).
                        if (fingers > 1 || QaZoom.isZoomed(scale)) {
                            val next = QaZoom.clampScale(scale * event.calculateZoom())
                            set(next, offset + event.calculatePan())
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            },
    )
}

/** Writes the picture under cache/attachments/ (the FileProvider's only path) and opens the share sheet. */
private suspend fun shareFrame(context: Context, frames: QaFrameStore, fid: String) {
    val bytes = frames.bytes(fid)
    val name = "screenshot-${fid.take(8)}.jpg"
    val file = withContext(Dispatchers.IO) {
        val dir = File(File(context.cacheDir, "attachments"), "qa").apply { mkdirs() }
        File(dir, name).apply { writeBytes(bytes) }
    }
    val uri = FileProvider.getUriForFile(context, context.packageName + ".attachments", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("image/jpeg")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(name, uri)
    context.startActivity(Intent.createChooser(send, "Share screenshot"))
}
