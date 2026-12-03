package com.redraft.ui.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.redraft.R
import kotlinx.coroutines.delay
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.ui.platform.LocalContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorPanel(
    state: EditorPanelState,
    onTextChange: (String) -> Unit,
    onFormatChange: (EditorPanelState) -> Unit,
    onApply: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }

    // Request focus (and the keyboard) ONCE when the panel is first shown. Run after
    // the first layout pass: a FocusRequester that is not attached yet throws.
    LaunchedEffect(Unit) {
        delay(1)
        runCatching { focusRequester.requestFocus() }
        keyboardController?.show()
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(16.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Title, with the document's real text colour as a small swatch so the
        // preview can use the theme colour without hiding that information.
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.edit_text_title), // "Edit Text"
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            val colorDesc = stringResource(R.string.cd_document_text_color)
            Box(
                Modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(Color(state.textColor))
                    .border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                        shape = CircleShape,
                    )
                    .semantics { contentDescription = colorDesc },
            )
        }

        // Inline notices (amber = primary)
        if (state.fontChangeNotice != null) {
            Text(
                text = stringResource(R.string.font_will_change, state.fontChangeNotice),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
            )
        }
        if (state.lengthWarning) {
            Text(
                text = stringResource(R.string.text_longer_than_line),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
            )
        }
        if (state.showUnsupportedChar != null) {
            Text(
                text = stringResource(R.string.unsupported_char_notice, state.showUnsupportedChar.toString()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            )
        }

        // Multi-line wrapping TextField so long lines stay visible while editing.
        // Always uses a comfortable, readable 16.sp font size regardless of whether
        // the PDF text is tiny body text or a huge heading; the PDF font size is
        // still controlled independently via the format bar below.
        val editingDesc = stringResource(R.string.cd_editing_line, state.originalText.take(30))
        TextField(
            value = state.draftText,
            onValueChange = { onTextChange(it.replace("\n", " ")) },
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = editingDesc }
                .focusRequester(focusRequester),
            singleLine = false,
            minLines = 1,
            maxLines = 4,
            enabled = !state.applyInProgress,
            keyboardOptions = KeyboardOptions(
                imeAction = ImeAction.Done,
                capitalization = KeyboardCapitalization.Sentences,
            ),
            keyboardActions = KeyboardActions(
                onDone = {
                    if (state.canApply && !state.applyInProgress) {
                        onApply()
                    } else {
                        keyboardController?.hide()
                    }
                },
            ),
            textStyle = MaterialTheme.typography.bodyLarge.copy(
                fontSize = 16.sp,
                fontWeight = if (state.selectedBold) FontWeight.Bold else FontWeight.Normal,
                fontStyle = if (state.selectedItalic) FontStyle.Italic else FontStyle.Normal,
            ),
            interactionSource = remember { MutableInteractionSource() },
        )

        // Every failure is reported here, inside the panel, not in a snackbar
        // that can sit behind the keyboard.
        state.applyError?.let { error ->
            val context = LocalContext.current
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            ) {
                Text(
                    text = error.message(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.fillMaxWidth(),
                )
                state.applyErrorDetail?.let { detail ->
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    )
                }
                Button(
                    onClick = {
                        val report = buildString {
                            appendLine("Redraft Edit Failure Details")
                            appendLine("==============================")
                            appendLine("Failure type: $error")
                            state.applyErrorCode?.let { appendLine("Native result code: $it") }
                            state.applyErrorPath?.let { appendLine("Path: $it") }
                            appendLine("Object count on line: ${state.lineObjectCount}")
                            appendLine("Editor text: ${state.applyErrorEditorText ?: state.draftText}")
                            state.applyErrorPdfText?.let { appendLine("PDF object text: $it") }
                            state.applyErrorFontName?.let { appendLine("Font name: $it") }
                            state.applyErrorFontSize?.let { appendLine("Font size: $it pt") }
                            appendLine("Device ABI: ${state.applyErrorAbi ?: Build.SUPPORTED_ABIS.firstOrNull() ?: Build.CPU_ABI ?: "unknown"}")
                            state.applyErrorStackTrace?.let { appendLine("Stack trace:\n$it") }
                        }
                        clipboard.setPrimaryClip(ClipData.newPlainText("edit-failure-details", report))
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    ),
                ) {
                    Text(text = stringResource(R.string.edit_copy_details))
                }
            }
        }

        // Format bar: size, bold, italic, colour (one row, horizontally scrollable on small screens)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Font size controls
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        val newSize = (state.effectiveFontSizePt - 2f).coerceAtLeast(6f)
                        onFormatChange(state.copy(selectedFontSizePt = newSize))
                    },
                    enabled = state.effectiveFontSizePt > 6f,
                ) {
                    Text(text = "A−", style = MaterialTheme.typography.bodyMedium)
                }
                Text(
                    text = "%.0f pt".format(state.effectiveFontSizePt),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
                TextButton(
                    onClick = {
                        onFormatChange(state.copy(selectedFontSizePt = state.effectiveFontSizePt + 2f))
                    },
                ) {
                    Text(text = "A+", style = MaterialTheme.typography.bodyMedium)
                }
            }

            Spacer(Modifier.width(1.dp).height(20.dp))

            // Bold
            Button(
                onClick = { onFormatChange(state.copy(selectedBold = !state.selectedBold)) },
                modifier = Modifier.defaultMinSize(minWidth = 40.dp, minHeight = 36.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (state.selectedBold) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                    contentColor = if (state.selectedBold) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                ),
            ) {
                Text(
                    text = "B",
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }

            // Italic
            Button(
                onClick = { onFormatChange(state.copy(selectedItalic = !state.selectedItalic)) },
                modifier = Modifier.defaultMinSize(minWidth = 40.dp, minHeight = 36.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (state.selectedItalic) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                    contentColor = if (state.selectedItalic) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                ),
            ) {
                Text(
                    text = "I",
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontStyle = FontStyle.Italic,
                    ),
                )
            }

            Spacer(Modifier.width(1.dp).height(20.dp))

            // Colour presets
            val colours = listOf(
                0xFF000000.toInt(), // Black
                0xFFFF0000.toInt(), // Red
                0xFF0000FF.toInt(), // Blue
                0xFF008000.toInt(), // Green
                0xFF800080.toInt(), // Purple
                0xFFFFA500.toInt(), // Orange
            )
            colours.forEach { color ->
                val selected = state.effectiveColor == color
                Box(
                    Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(Color(color))
                        .border(
                            width = if (selected) 2.dp else 0.dp,
                            color = MaterialTheme.colorScheme.onSurface,
                            shape = CircleShape,
                        )
                        .clickable { onFormatChange(state.copy(selectedColor = color)) }
                        .semantics { contentDescription = "text colour ${if (selected) "selected" else ""}" },
                )
            }
        }

        // Apply / Cancel buttons
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = onCancel) {
                Text(stringResource(R.string.cancel))
            }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = onApply,
                enabled = state.canApply && !state.applyInProgress,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                if (state.applyInProgress) {
                    androidx.compose.material3.CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Text(stringResource(R.string.apply))
                }
            }
        }
    }
}

@Composable
private fun EditorEditFailure.message(): String = stringResource(
    when (this) {
        EditorEditFailure.NO_ENGINE -> R.string.edit_error_no_engine
        EditorEditFailure.NO_SELECTION -> R.string.edit_error_no_selection
        EditorEditFailure.TARGET_NOT_FOUND -> R.string.edit_error_target_not_found
        EditorEditFailure.PIECES_DO_NOT_ADD_UP -> R.string.edit_error_pieces
        EditorEditFailure.FONT_FAILED -> R.string.edit_error_font
        EditorEditFailure.SAVE_FAILED -> R.string.edit_error_save
        EditorEditFailure.RERENDER_FAILED -> R.string.edit_error_rerender
        EditorEditFailure.UNSUPPORTED_CHARACTER -> R.string.edit_error_unsupported
        EditorEditFailure.GENERIC -> R.string.edit_error_generic
    },
)
