package io.openorcha.mobile.ui.components

/** Voice typing for the message boxes: the phone's own speech window, one shared microphone button. */

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.openorcha.mobile.ui.theme.Orcha

/** The words heard go after the text already in the box; the person reads them before they send. */
internal fun withDictation(draft: String, heard: String): String = when {
    heard.isBlank() -> draft
    draft.isBlank() -> heard
    else -> "${draft.trimEnd()} $heard"
}

/**
 * Microphone button of a message box. It opens the phone's speech window, so the app needs no
 * microphone permission. A phone without a speech service shows no button.
 */
@Composable
internal fun DictationMicButton(draft: String, onDraft: (String) -> Unit) {
    val current by rememberUpdatedState(draft)
    val update by rememberUpdatedState(onDraft)
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val heard = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (result.resultCode == Activity.RESULT_OK && heard != null) update(withDictation(current, heard))
    }
    val context = LocalContext.current
    val canDictate = remember {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).resolveActivity(context.packageManager) != null
    }
    if (!canDictate) return
    IconButton(
        onClick = {
            // The speech service can go away while the screen is open.
            runCatching {
                speech.launch(
                    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM),
                )
            }
        },
    ) {
        Icon(MicIcon, "Dictate a message", tint = Orcha.palette.muted, modifier = Modifier.size(20.dp))
    }
}

/** Microphone glyph (24dp viewport) — the icon set has none. */
private val MicIcon: ImageVector by lazy {
    ImageVector.Builder("Mic", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            // capsule
            moveTo(12f, 3f)
            curveTo(10.34f, 3f, 9f, 4.34f, 9f, 6f)
            lineTo(9f, 12f)
            curveTo(9f, 13.66f, 10.34f, 15f, 12f, 15f)
            curveTo(13.66f, 15f, 15f, 13.66f, 15f, 12f)
            lineTo(15f, 6f)
            curveTo(15f, 4.34f, 13.66f, 3f, 12f, 3f)
            close()
            // cradle
            moveTo(5.5f, 11f)
            curveTo(5.5f, 14.6f, 8.4f, 17.5f, 12f, 17.5f)
            curveTo(15.6f, 17.5f, 18.5f, 14.6f, 18.5f, 11f)
            // stem
            moveTo(12f, 17.5f)
            lineTo(12f, 21f)
        }
    }.build()
}
