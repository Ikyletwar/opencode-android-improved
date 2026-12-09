package dev.ikyletwar.opencode.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ikyletwar.opencode.OpenCodeApplication
import dev.ikyletwar.opencode.R
import dev.ikyletwar.opencode.core.design.OpenCodeTheme
import dev.ikyletwar.opencode.core.design.OpenCodeTypography
import dev.ikyletwar.opencode.engine.EngineConfigStore.SavedInfo
import dev.ikyletwar.opencode.ui.CardGroup
import dev.ikyletwar.opencode.ui.RowDivider
import dev.ikyletwar.opencode.ui.ScreenScaffold
import java.util.UUID

/**
 * Gemini-style "Saved info": a list of free-form facts the assistant keeps across
 * every conversation. Each entry is persisted in the engine config and injected as
 * persistent context, separate from the single global instruction.
 */
@Composable
fun SavedInfoScreen(app: OpenCodeApplication, onBack: () -> Unit) {
    val colors = OpenCodeTheme.colors
    val spacing = OpenCodeTheme.tokens.spacing
    val radius = OpenCodeTheme.tokens.radius
    var items by remember { mutableStateOf(app.engineConfig.savedInfo()) }
    var editing by remember { mutableStateOf<SavedInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun persist(next: List<SavedInfo>) {
        runCatching { app.engineConfig.setSavedInfo(next) }
            .onSuccess {
                items = next
                error = null
                app.restartEngine()
            }
            .onFailure { error = it.message ?: it.javaClass.simpleName }
    }

    val draft = editing
    if (draft != null) {
        var text by remember(draft.id) { mutableStateOf(draft.text) }
        ScreenScaffold(
            title = stringResource(if (draft.text.isEmpty()) R.string.saved_add else R.string.saved_edit),
            onBack = { editing = null },
            actions = {
                TextButton(
                    enabled = text.isNotBlank(),
                    onClick = {
                        val next = items.toMutableList()
                        val index = next.indexOfFirst { it.id == draft.id }
                        val entry = draft.copy(text = text)
                        if (index >= 0) next[index] = entry else next += entry
                        persist(next)
                        editing = null
                    },
                ) {
                    Text(stringResource(R.string.common_save))
                }
            },
        ) {
            Column(Modifier.fillMaxSize().padding(horizontal = spacing.lg, vertical = spacing.sm)) {
                Text(
                    text = stringResource(R.string.saved_editor_body),
                    style = OpenCodeTypography.bodySmall,
                    color = colors.onSurfaceMuted,
                    modifier = Modifier.padding(bottom = spacing.sm),
                )
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    textStyle = OpenCodeTypography.body.copy(color = colors.onSurface),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .background(colors.surfaceRaised, RoundedCornerShape(radius.md))
                        .padding(spacing.md),
                    decorationBox = { inner ->
                        if (text.isEmpty()) {
                            Text(
                                text = stringResource(R.string.saved_hint),
                                style = OpenCodeTypography.body,
                                color = colors.onSurfaceFaint,
                            )
                        }
                        inner()
                    },
                )
            }
        }
        return
    }

    ScreenScaffold(
        title = stringResource(R.string.saved_title),
        onBack = onBack,
        actions = {
            TextButton(onClick = { editing = SavedInfo(UUID.randomUUID().toString(), "") }) {
                Text(stringResource(R.string.saved_add))
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.lg, vertical = spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Text(
                text = stringResource(R.string.saved_body),
                style = OpenCodeTypography.bodySmall,
                color = colors.onSurfaceMuted,
            )
            if (items.isEmpty()) {
                Text(
                    text = stringResource(R.string.saved_empty),
                    style = OpenCodeTypography.body,
                    color = colors.onSurfaceFaint,
                    modifier = Modifier.padding(vertical = spacing.lg),
                )
            } else {
                CardGroup {
                    items.forEachIndexed { index, item ->
                        if (index > 0) RowDivider(inset = spacing.md)
                        ItemRow(
                            item = item,
                            onEdit = { editing = item },
                            onDelete = { persist(items.filterNot { it.id == item.id }) },
                        )
                    }
                }
            }
            error?.let {
                Text(it, style = OpenCodeTypography.label, color = colors.danger)
            }
            Text(
                text = stringResource(R.string.saved_note),
                style = OpenCodeTypography.label,
                color = colors.onSurfaceFaint,
            )
        }
    }
}

@Composable
private fun ItemRow(item: SavedInfo, onEdit: () -> Unit, onDelete: () -> Unit) {
    val colors = OpenCodeTheme.colors
    val spacing = OpenCodeTheme.tokens.spacing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onEdit)
            .padding(horizontal = spacing.md, vertical = spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
    ) {
        Text(
            text = item.text,
            style = OpenCodeTypography.body,
            color = colors.onSurface,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onDelete) {
            Text(stringResource(R.string.common_delete), color = colors.danger)
        }
    }
}
