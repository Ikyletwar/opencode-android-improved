package dev.ikyletwar.opencode.ui.chat

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.webkit.MimeTypeMap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.ikyletwar.opencode.R
import dev.ikyletwar.opencode.core.design.OpenCodeTheme
import dev.ikyletwar.opencode.core.design.OpenCodeTypography
import dev.ikyletwar.opencode.ui.TextAction
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Files a Python run created, recognised from the paths it printed.
 *
 * The interpreter writes anywhere the user allows, so the chat cannot scan a
 * fixed folder. Trusting the paths in the answer keeps detection honest: a card
 * only appears when the file actually exists.
 */
private val FILE_PATH = Regex(
    """(/[^\s"'<>]+?\.(?:png|jpe?g|gif|webp|bmp|pdf|docx?|xlsx?|pptx?|csv|tsv|txt|md|json|zip))""",
    RegexOption.IGNORE_CASE,
)

private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")

internal fun filesIn(markdown: String): List<File> {
    if (markdown.isBlank()) return emptyList()
    return FILE_PATH.findAll(markdown)
        .map { it.value.trimEnd('.', ',', ')', ']', '}', '"', '`', '\'') }
        .distinct()
        .map(::File)
        .filter { it.isFile && it.length() > 0 }
        .take(8)
        .toList()
}

@Composable
fun OutputAttachments(markdown: String) {
    val files = androidx.compose.runtime.remember(markdown) { filesIn(markdown) }
    if (files.isEmpty()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = OpenCodeTheme.tokens.spacing.sm),
        verticalArrangement = Arrangement.spacedBy(OpenCodeTheme.tokens.spacing.sm),
    ) {
        files.forEach { file -> OutputFileCard(file) }
    }
}

@Composable
private fun OutputFileCard(file: File) {
    val colors = OpenCodeTheme.colors
    val spacing = OpenCodeTheme.tokens.spacing
    val context = LocalContext.current
    val extension = file.extension.lowercase()
    val isImage = extension in IMAGE_EXTENSIONS
    val preview by produceState<ImageBitmap?>(initialValue = null, file.absolutePath) {
        value = withContext(Dispatchers.IO) { decodePreview(file) }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(OpenCodeTheme.tokens.radius.md))
            .background(colors.surfaceRaised)
            .padding(spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
    ) {
        if (isImage) {
            preview?.let { bitmap ->
                Image(
                    bitmap = bitmap,
                    contentDescription = file.name,
                    modifier = Modifier
                        .size(72.dp)
                        .clip(RoundedCornerShape(OpenCodeTheme.tokens.radius.sm)),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = file.name,
                style = OpenCodeTypography.bodySmall,
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = file.parentFile?.absolutePath.orEmpty(),
                style = OpenCodeTypography.label,
                color = colors.onSurfaceFaint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.md)) {
                TextAction(
                    label = stringResource(R.string.output_open),
                    onClick = { openFile(context, file) },
                )
                TextAction(
                    label = stringResource(R.string.output_share),
                    onClick = { shareFile(context, file) },
                )
            }
        }
    }
}

private suspend fun decodePreview(file: File): ImageBitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    var sample = 1
    while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 512) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    BitmapFactory.decodeFile(file.absolutePath, options)?.asImageBitmap()
}.getOrNull()

private fun uriFor(context: Context, file: File) =
    FileProvider.getUriForFile(
        context,
        "${context.packageName}.files",
        runCatching { file.canonicalFile }.getOrDefault(file),
    )

private fun mimeFor(file: File): String =
    MimeTypeMap.getSingleton()
        .getMimeTypeFromExtension(file.extension.lowercase())
        ?: "*/*"

private fun openFile(context: Context, file: File) {
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uriFor(context, file), mimeFor(file))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        shareFile(context, file)
    } catch (_: IllegalArgumentException) {
        shareFile(context, file)
    }
}

private fun shareFile(context: Context, file: File) {
    runCatching {
        val uri = uriFor(context, file)
        val intent = Intent(Intent.ACTION_SEND)
            .setType(mimeFor(file))
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(intent, file.name))
    }
}
