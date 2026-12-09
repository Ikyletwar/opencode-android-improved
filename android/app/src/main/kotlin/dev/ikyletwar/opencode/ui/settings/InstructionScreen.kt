package dev.ikyletwar.opencode.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.ikyletwar.opencode.OpenCodeApplication
import dev.ikyletwar.opencode.R
import dev.ikyletwar.opencode.core.design.OpenCodeTheme
import dev.ikyletwar.opencode.core.design.OpenCodeTypography
import dev.ikyletwar.opencode.ui.ScreenScaffold

/**
 * Editor for the single global instruction.
 *
 * The text is written to the engine config and registered at the front of the
 * `instructions` list, so every session and agent receives it before anything
 * project-specific. Saving restarts the engine because configuration is read at
 * process start; that is what makes the change global instead of next-session.
 *
 * There is deliberately no length cap: the text view scrolls internally and the
 * file is written exactly as typed.
 */
@Composable
fun InstructionScreen(app: OpenCodeApplication, onBack: () -> Unit) {
    val colors = OpenCodeTheme.colors
    val spacing = OpenCodeTheme.tokens.spacing
    val radius = OpenCodeTheme.tokens.radius
    var text by remember { mutableStateOf(app.engineConfig.globalInstruction()) }
    var saved by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    ScreenScaffold(
        title = stringResource(R.string.instruction_title),
        onBack = onBack,
        actions = {
            TextButton(
                onClick = {
                    runCatching { app.engineConfig.setGlobalInstruction(text) }
                        .onSuccess {
                            saved = true
                            error = null
                            app.restartEngine()
                        }
                        .onFailure { error = it.message ?: it.javaClass.simpleName }
                },
            ) {
                Text(stringResource(R.string.common_save))
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = spacing.lg, vertical = spacing.sm),
        ) {
            Text(
                text = stringResource(R.string.instruction_body),
                style = OpenCodeTypography.bodySmall,
                color = colors.onSurfaceMuted,
                modifier = Modifier.padding(bottom = spacing.sm),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(colors.surfaceRaised, RoundedCornerShape(radius.md))
                    .padding(spacing.md),
            ) {
                BasicTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        saved = false
                    },
                    textStyle = OpenCodeTypography.body.copy(color = colors.onSurface),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier.fillMaxSize(),
                    decorationBox = { inner ->
                        Box {
                            if (text.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.instruction_hint),
                                    style = OpenCodeTypography.body,
                                    color = colors.onSurfaceFaint,
                                )
                            }
                            inner()
                        }
                    },
                )
            }
            Text(
                text = when {
                    error != null -> error.orEmpty()
                    saved -> stringResource(R.string.instruction_saved)
                    else -> stringResource(R.string.instruction_note)
                },
                style = OpenCodeTypography.label,
                color = when {
                    error != null -> colors.danger
                    saved -> colors.success
                    else -> colors.onSurfaceFaint
                },
                textAlign = TextAlign.Start,
                modifier = Modifier.padding(top = spacing.sm),
            )
        }
    }
}
