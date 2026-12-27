package io.openorcha.mobile.ui.screens

import android.util.Log
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors

/** The live camera picture of the scanner. [onCode] gets the text of a QR code, on the main thread. */
@Composable
internal fun PairingCamera(modifier: Modifier = Modifier, onCode: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val latest by rememberUpdatedState(onCode)
    val view = remember { PreviewView(context) }
    DisposableEffect(owner) {
        val camera = CodeCamera(view) { latest(it) }
        camera.start(owner)
        onDispose { camera.stop() }
    }
    AndroidView(factory = { view }, modifier = modifier)
}

/**
 * The size of the pictures that the code reader gets. CameraX gives 640 x 480 when nobody asks: then
 * one square of a pairing code is smaller than two pixels, and the reader finds no code. A camera
 * without this size gives its nearest one.
 */
internal val CODE_PICTURE = Size(1920, 1080)

internal fun codePictures(): ResolutionSelector = ResolutionSelector.Builder()
    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
    .setResolutionStrategy(ResolutionStrategy(CODE_PICTURE, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
    .build()

/** The camera and the code reader, from [start] to [stop]. Both on the main thread. */
private class CodeCamera(private val view: PreviewView, private val onCode: (String) -> Unit) {
    private val main = ContextCompat.getMainExecutor(view.context)
    // Not the main thread: the pictures are large, and a busy screen must not hold them back.
    private val pictures = Executors.newSingleThreadExecutor()
    private var provider: ProcessCameraProvider? = null
    private var stopped = false
    private val reader = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build(),
    )
    private val untilCode = UntilCode(::read, onCode)

    fun start(owner: LifecycleOwner) {
        val waiting = ProcessCameraProvider.getInstance(view.context)
        waiting.addListener({
            if (!stopped) runCatching { waiting.get() }
                .onSuccess { bind(owner, it) }
                .onFailure { Log.w(TAG, "scanner: no camera", it) }
        }, main)
    }

    fun stop() {
        stopped = true
        untilCode.stop()
        provider?.unbindAll()
        pictures.shutdown()
        reader.close()
    }

    private fun bind(owner: LifecycleOwner, provider: ProcessCameraProvider) {
        this.provider = provider
        // The second try is for a camera that can't give large pictures next to its preview.
        for (selector in listOf(codePictures(), null)) {
            val preview = Preview.Builder().apply { selector?.let { setResolutionSelector(wide()) } }.build()
            preview.surfaceProvider = view.surfaceProvider
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .apply { selector?.let(::setResolutionSelector) }
                .build()
            analysis.setAnalyzer(pictures, untilCode)
            val bound = runCatching {
                provider.unbindAll()
                provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            }
            if (bound.isSuccess) return
            Log.w(TAG, "scanner: the camera did not start", bound.exceptionOrNull())
        }
    }

    /** The same shape as the code pictures, so the frame on the screen shows what the reader sees. */
    private fun wide() = ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY).build()

    @OptIn(ExperimentalGetImage::class)
    private fun read(picture: ImageProxy): Task<List<String?>>? = picture.image?.let { image ->
        reader.process(InputImage.fromMediaImage(image, picture.imageInfo.rotationDegrees))
            .continueWith(Runnable::run) { codes -> codes.result.map { it.rawValue } }
    }
}

/**
 * Gives each picture to [read] until one has a code, then [onCode] gets its text, once. After that,
 * and after [stop], a picture is only closed: the phone then calculates the key of the pairing.
 */
internal class UntilCode(
    /** Works on its own thread and answers on the main thread. Null: this picture can't be read. */
    private val read: (ImageProxy) -> Task<List<String?>>?,
    private val onCode: (String) -> Unit,
) : ImageAnalysis.Analyzer {
    @Volatile private var done = false
    private var sizeSeen = false

    fun stop() {
        done = true
    }

    override fun analyze(picture: ImageProxy) {
        if (done) return picture.close()
        if (!sizeSeen) {
            sizeSeen = true
            Log.i(TAG, "scanner pictures: ${picture.width}x${picture.height}")
        }
        val reading = runCatching { read(picture) }.getOrNull() ?: return picture.close() // null too when the reader closed meanwhile
        // In this order: the camera sends the next picture after the close, and it must see that a code was found.
        reading.addOnSuccessListener { codes ->
            val text = codes.firstNotNullOfOrNull { it?.ifBlank { null } }
            if (text != null && !done) {
                done = true
                onCode(text)
            }
        }
        reading.addOnCompleteListener { picture.close() }
    }
}

private const val TAG = "OrchaApp"
