package dev.ikyletwar.opencode.ui.about

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ikyletwar.opencode.R
import dev.ikyletwar.opencode.core.design.OpenCodeTheme
import dev.ikyletwar.opencode.core.design.OpenCodeTypography
import dev.ikyletwar.opencode.ui.CardGroup
import dev.ikyletwar.opencode.ui.Glyph
import dev.ikyletwar.opencode.ui.GlyphIcon
import dev.ikyletwar.opencode.ui.IconBadge
import dev.ikyletwar.opencode.ui.RowDivider
import dev.ikyletwar.opencode.ui.ScreenScaffold

/** The person behind this edition. Kept as a constant so the profile and card agree. */
private const val CREATOR_NAME = "Hizkia Letwar"

private const val PORTFOLIO_URL = "https://ikyletwar.github.io/personal-website-v2/"
private const val GITHUB_URL = "https://github.com/Ikyletwar"
private const val TELEGRAM_URL = "https://t.me/IkyZeroF"
private const val INSTAGRAM_URL = "https://www.instagram.com/ikyletwar/"
private const val EMAIL = "Manggadurian20@gmail.com"

private data class Link(val glyph: Glyph, val titleRes: Int, val shown: String, val url: String)

private val LINKS = listOf(
    Link(Glyph.Globe, R.string.about_portfolio, "ikyletwar.github.io", PORTFOLIO_URL),
    Link(Glyph.Code, R.string.about_github, "Ikyletwar", GITHUB_URL),
    Link(Glyph.Send, R.string.about_telegram, "@IkyZeroF", TELEGRAM_URL),
    Link(Glyph.Camera, R.string.about_instagram, "@ikyletwar", INSTAGRAM_URL),
    Link(Glyph.Mail, R.string.about_gmail, EMAIL, "mailto:$EMAIL"),
)

/** One principle shown in the Philosophy card. */
private data class Principle(val glyph: Glyph, val titleRes: Int, val bodyRes: Int)

private val PRINCIPLES = listOf(
    Principle(Glyph.Terminal, R.string.about_principle_local_title, R.string.about_principle_local_body),
    Principle(Glyph.Code, R.string.about_principle_real_title, R.string.about_principle_real_body),
    Principle(Glyph.Sliders, R.string.about_principle_control_title, R.string.about_principle_control_body),
    Principle(Glyph.Globe, R.string.about_principle_open_title, R.string.about_principle_open_body),
)

/**
 * About this app: why it exists, the ideas it is built on, who made this edition, and
 * the upstream credit it owes.
 *
 * Top to bottom: an app header, the story, the philosophy, the creator and their links,
 * then the upstream attribution. Links open in whatever the device uses for them.
 */
@Composable
fun AboutScreen(versionName: String, onBack: () -> Unit) {
    val spacing = OpenCodeTheme.tokens.spacing
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val failed = stringResource(R.string.about_open_failed)

    val open: (String) -> Unit = remember(uriHandler, failed) {
        { url ->
            try {
                uriHandler.openUri(url)
            } catch (_: Exception) {
                Toast.makeText(context, failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    ScreenScaffold(title = stringResource(R.string.about_title), onBack = onBack) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.lg, vertical = spacing.sm),
        ) {
            AppHeader(versionName)

            SectionLabel(R.string.about_story_title)
            ProseCard(R.string.about_story_body)

            SectionLabel(R.string.about_philosophy_title)
            CardGroup {
                PRINCIPLES.forEachIndexed { index, principle ->
                    if (index > 0) RowDivider(inset = spacing.md + 36.dp + spacing.md)
                    PrincipleRow(principle)
                }
            }

            SectionLabel(R.string.about_creator_title)
            CardGroup {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = spacing.lg, vertical = spacing.lg),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .clip(CircleShape)
                                .background(OpenCodeTheme.colors.accent),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = CREATOR_NAME.first().uppercase(),
                                style = OpenCodeTypography.title.copy(fontSize = 24.sp),
                                color = OpenCodeTheme.colors.onAccent,
                            )
                        }
                        Column(modifier = Modifier.padding(start = spacing.md)) {
                            Text(
                                text = CREATOR_NAME,
                                style = OpenCodeTypography.title,
                                color = OpenCodeTheme.colors.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.about_creator_role),
                                style = OpenCodeTypography.bodySmall,
                                color = OpenCodeTheme.colors.accent,
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.about_creator_bio),
                        style = OpenCodeTypography.bodySmall,
                        color = OpenCodeTheme.colors.onSurfaceMuted,
                        modifier = Modifier.padding(top = spacing.md),
                    )
                }
            }

            SectionLabel(R.string.about_section_links)
            CardGroup {
                LINKS.forEachIndexed { index, link ->
                    if (index > 0) RowDivider(inset = spacing.md + 36.dp + spacing.md)
                    LinkRow(link, onClick = { open(link.url) })
                }
            }

            SectionLabel(R.string.about_credits_title)
            ProseCard(R.string.about_credits_body)

            Text(
                text = stringResource(R.string.about_version, versionName),
                style = OpenCodeTypography.label,
                color = OpenCodeTheme.colors.onSurfaceFaint,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = spacing.xl),
            )
        }
    }
}

/** The app itself: the mark, its name, a one-line pitch, and the build version. */
@Composable
private fun AppHeader(versionName: String) {
    val colors = OpenCodeTheme.colors
    val spacing = OpenCodeTheme.tokens.spacing

    CardGroup(modifier = Modifier.padding(top = spacing.md)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.lg, vertical = spacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(
                painter = painterResource(R.drawable.brand_mark),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .size(76.dp)
                    .clip(RoundedCornerShape(OpenCodeTheme.tokens.radius.lg)),
            )
            Text(
                text = stringResource(R.string.about_app_name),
                style = OpenCodeTypography.title,
                color = colors.onSurface,
                modifier = Modifier.padding(top = spacing.md),
            )
            Text(
                text = stringResource(R.string.about_tagline),
                style = OpenCodeTypography.bodySmall,
                color = colors.onSurfaceMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = spacing.xs),
            )
            Text(
                text = stringResource(R.string.about_version, versionName),
                style = OpenCodeTypography.label,
                color = colors.accent,
                modifier = Modifier
                    .padding(top = spacing.md)
                    .clip(CircleShape)
                    .background(colors.accent.copy(alpha = 0.14f))
                    .padding(horizontal = spacing.md, vertical = spacing.xs),
            )
        }
    }
}

/** A short uppercase label that introduces a card. */
@Composable
private fun SectionLabel(titleRes: Int) {
    val colors = OpenCodeTheme.colors
    val spacing = OpenCodeTheme.tokens.spacing

    Text(
        text = stringResource(titleRes).uppercase(),
        style = OpenCodeTypography.label,
        color = colors.onSurfaceFaint,
        modifier = Modifier.padding(start = spacing.xs, top = spacing.xl, bottom = spacing.sm),
    )
}

/** A body of prose inside the shared card surface. */
@Composable
private fun ProseCard(bodyRes: Int) {
    val colors = OpenCodeTheme.colors
    val spacing = OpenCodeTheme.tokens.spacing

    CardGroup {
        Text(
            text = stringResource(bodyRes),
            style = OpenCodeTypography.bodySmall,
            color = colors.onSurfaceMuted,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.lg, vertical = spacing.lg),
        )
    }
}

@Composable
private fun PrincipleRow(principle: Principle) {
    val colors = OpenCodeTheme.colors
    val spacing = OpenCodeTheme.tokens.spacing

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.md, vertical = spacing.md),
        verticalAlignment = Alignment.Top,
    ) {
        IconBadge(principle.glyph)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = spacing.md),
        ) {
            Text(
                text = stringResource(principle.titleRes),
                style = OpenCodeTypography.body,
                color = colors.onSurface,
            )
            Text(
                text = stringResource(principle.bodyRes),
                style = OpenCodeTypography.bodySmall,
                color = colors.onSurfaceMuted,
                modifier = Modifier.padding(top = spacing.xxs),
            )
        }
    }
}

@Composable
private fun LinkRow(link: Link, onClick: () -> Unit) {
    val colors = OpenCodeTheme.colors
    val spacing = OpenCodeTheme.tokens.spacing

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = spacing.md, vertical = spacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        IconBadge(link.glyph)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = spacing.md),
        ) {
            Text(stringResource(link.titleRes), style = OpenCodeTypography.body, color = colors.onSurface)
            Text(
                text = link.shown,
                style = OpenCodeTypography.bodySmall,
                color = colors.onSurfaceMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        GlyphIcon(
            Glyph.External,
            tint = colors.onSurfaceFaint,
            size = 18.dp,
            modifier = Modifier.padding(start = spacing.sm),
        )
    }
}
