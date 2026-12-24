package io.openorcha.mobile.ui.components

/** The text field of the message boxes (chat and task comments). */

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.openorcha.mobile.ui.theme.Orcha

/**
 * When the app puts text in the box (a message taken back, a hint, dictated words), the cursor goes to the
 * end of all the text. A plain String field keeps the old cursor place, so the next words land in the middle.
 */
@Composable
internal fun MessageField(text: String, onText: (String) -> Unit, label: String) {
    val p = Orcha.palette
    var held by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    val field = if (held.text == text) held else TextFieldValue(text, TextRange(text.length))
    SideEffect { if (held != field) held = field }
    BasicTextField(
        value = field,
        onValueChange = { new ->
            val changed = new.text != held.text
            held = new
            if (changed) onText(new.text)
        },
        textStyle = ltype(LType.Body).copy(color = p.text),
        cursorBrush = SolidColor(p.accent),
        maxLines = 5,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
    )
}
