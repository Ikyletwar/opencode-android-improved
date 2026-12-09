package dev.ikyletwar.opencode.ui.chat

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.ikyletwar.opencode.R
import dev.ikyletwar.opencode.core.design.OpenCodeTheme
import dev.ikyletwar.opencode.core.design.OpenCodeTypography
import dev.ikyletwar.opencode.ui.Glyph
import dev.ikyletwar.opencode.ui.GlyphIcon

/**
 * Message input.
 *
 * One bordered box in two lines. On top, the text. Underneath, mode and model as plain text on
 * the left (see `ChatControls`), and dictation and send at the right end. Mode and model are
 * decided right before typing, so they sit with the input.
 *
 * The field grows with its content up to a cap, then scrolls, so a long prompt does not
 * push the conversation off screen. Send becomes stop while the agent is working, in the
 * same position, because stopping is what the user wants at that moment.
 */
@Composable
fun Composer(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    busy: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    workspacePath: String? = null,
    controls: @Composable () -> Unit = {},
) {
    val colors = OpenCodeTheme.colors
    val spacing = OpenCodeTheme.tokens.spacing
    val dims = OpenCodeTheme.tokens.dimensions

    val canSend = enabled && value.isNotBlank() && !busy
    val shape = RoundedCornerShape(20.dp)
    val context = LocalContext.current
    val attachLabel = stringResource(R.string.composer_attach)
    val attachFailed = stringResource(R.string.composer_attach_failed)
    val videoUnsupported = stringResource(R.string.composer_attach_video)

    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val workspace = workspacePath
        if (workspace.isNullOrBlank()) {
            Toast.makeText(context, attachFailed, Toast.LENGTH_SHORT).show()
            return@rememberLauncherForActivityResult
        }
        var skippedVideo = false
        val paths = uris.mapNotNull { uri ->
            if (context.contentResolver.getType(uri)?.startsWith("video/") == true) {
                skippedVideo = true
                null
            } else {
                copyAttachment(context, uri, File(workspace))
            }
        }
        if (paths.isEmpty()) {
            Toast.makeText(context, if (skippedVideo) videoUnsupported else attachFailed, Toast.LENGTH_SHORT).show()
        } else {
            onValueChange(appendAttachments(value, paths))
            if (skippedVideo) Toast.makeText(context, videoUnsupported, Toast.LENGTH_SHORT).show()
        }
    }

    Column(
        modifier = modifier
            .animateContentSize(tween(160, easing = FastOutSlowInEasing))
            .fillMaxWidth()
            .padding(horizontal = spacing.md, vertical = spacing.sm)
            .background(colors.surfaceRaised, shape)
            .border(1.dp, colors.outline, shape)
            .padding(start = spacing.lg, end = spacing.sm, top = spacing.md, bottom = spacing.sm),
    ) {
        // `decorationBox` rather than a sibling Text: the field itself must own the
        // placeholder and the layout, otherwise it collapses to zero height and the IME
        // connection never attaches to it.
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            textStyle = OpenCodeTypography.input.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.accent),
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = dims.composerMaxHeight)
                .padding(end = spacing.sm, bottom = spacing.xs),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) {
                        // While the agent runs the button is Stop and send() refuses, so the
                        // field only accumulates a draft for after the run.
                        Text(
                            text = stringResource(
                                when {
                                    !enabled -> R.string.composer_not_ready
                                    busy -> R.string.composer_busy
                                    else -> R.string.composer_hint
                                },
                            ),
                            style = OpenCodeTypography.input,
                            color = colors.onSurfaceFaint,
                        )
                    }
                    inner()
                }
            },
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) { controls() }

            if (enabled && !busy) {
                SquareButton(
                    description = attachLabel,
                    onClick = { pickFiles.launch("*/*") },
                ) {
                    GlyphIcon(Glyph.File, tint = colors.onSurfaceMuted, size = 21.dp)
                }
            }

            // Dictation is offered only while there is nothing typed to send.
            if (enabled && !busy && value.isEmpty()) {
                DictationButton(onText = { spoken -> onValueChange((value + " " + spoken).trim()) })
            }
            ActionButton(
                busy = busy,
                canSend = canSend,
                onClick = { if (busy) onStop() else onSend() },
            )
        }
    }
}

/** A rounded-square button in the composer's second line. */
@Composable
private fun SquareButton(
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fill: androidx.compose.ui.graphics.Color = OpenCodeTheme.colors.surfaceVariant,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .padding(start = OpenCodeTheme.tokens.spacing.sm)
            .size(width = 46.dp, height = 40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(fill)
            .semantics { contentDescription = description }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
        content = { content() },
    )
}

@Composable
private fun DictationButton(onText: (String) -> Unit) {
    val colors = OpenCodeTheme.colors
    val context = LocalContext.current
    val voicePrompt = stringResource(R.string.composer_voice_prompt)
    val voiceUnavailable = stringResource(R.string.composer_voice_unavailable)
    val voiceLabel = stringResource(R.string.composer_voice)
    val dictation = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val spoken = result.data
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()
        if (result.resultCode == Activity.RESULT_OK && !spoken.isNullOrBlank()) onText(spoken)
    }

    SquareButton(
        description = voiceLabel,
        onClick = {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, voicePrompt)
            // No resolveActivity check: package visibility would hide a recognizer that exists.
            try {
                dictation.launch(intent)
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, voiceUnavailable, Toast.LENGTH_SHORT).show()
            }
        },
    ) {
        GlyphIcon(Glyph.Mic, tint = colors.onSurfaceMuted, size = 22.dp)
    }
}

@Composable
private fun ActionButton(busy: Boolean, canSend: Boolean, onClick: () -> Unit) {
    val colors = OpenCodeTheme.colors
    val active = busy || canSend

    SquareButton(
        description = stringResource(if (busy) R.string.composer_stop else R.string.composer_send),
        onClick = onClick,
        enabled = active,
        // Sending is the one primary action on this screen, so it carries the brand accent.
        fill = if (active) colors.accent else colors.surfaceVariant,
    ) {
        Crossfade(targetState = busy, animationSpec = tween(160), label = "action") { isBusy ->
            if (isBusy) {
                // A filled square reads as "stop" without needing an icon.
                Box(
                    Modifier
                        .size(12.dp)
                        .background(colors.onAccent, RoundedCornerShape(2.dp)),
                )
            } else {
                GlyphIcon(
                    glyph = Glyph.ArrowUp,
                    tint = if (canSend) colors.onAccent else colors.onSurfaceFaint,
                    size = 22.dp,
                )
            }
        }
    }
}

/**
 * Copies a picked `content://` document into the workspace.
 *
 * The engine and the model work with POSIX paths, not content URIs, so a picked
 * file is materialized once at attach time. `.opencode/attachments` is inside the
 * project so the agent can also open it with its normal file tools.
 */
private fun copyAttachment(context: Context, uri: Uri, workspace: File): String? = runCatching {
    val resolver = context.contentResolver
    val display = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    val base = (display ?: "file")
        .substringAfterLast('/')
        .replace(Regex("[^A-Za-z0-9._-]"), "_")
        .take(80)
        .ifBlank { "file" }
    val dir = File(workspace, ".opencode/attachments").apply { mkdirs() }
    val target = File(dir, "${System.currentTimeMillis()}-$base")
    resolver.openInputStream(uri)?.use { input ->
        target.outputStream().use { output -> input.copyTo(output) }
    } ?: return null
    if (target.length() == 0L) {
        target.delete()
        return null
    }
    target.absolutePath
}.getOrNull()

/** Appends attachment paths as plain prompt text so the engine sees real files. */
private fun appendAttachments(current: String, paths: List<String>): String {
    val block = "Attached files:\n" + paths.joinToString("\n") { "- $it" }
    return if (current.isBlank()) block else current.trimEnd() + "\n\n" + block
}
