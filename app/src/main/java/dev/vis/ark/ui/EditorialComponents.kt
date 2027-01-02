@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)

package dev.vis.ark.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import kotlin.math.roundToInt
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.vis.ark.browser.AiSummary
import dev.vis.ark.browser.Search
import dev.vis.ark.browser.SummaryChat
import dev.vis.ark.net.EditorialImages
import dev.vis.ark.net.rememberEditorialBitmap
import dev.vis.ark.t
import kotlin.math.PI
import kotlin.math.sin

/** Maps semantic section icon keys from AI output onto Ark's built-in Material Symbols. */
internal fun sectionSymbol(iconKey: String): String = when (iconKey.lowercase().trim()) {
    "summary" -> Sym.Description
    "numbers", "stats", "metrics" -> Sym.GridView
    "pros", "positive" -> Sym.Check
    "cons", "warning", "caveats" -> Sym.Block
    "steps", "howto" -> Sym.FormatListBulleted
    "quote" -> Sym.Comment
    "takeaway", "verdict" -> Sym.Bolt
    "context", "background" -> Sym.Public
    else -> Sym.Widgets
}

/** Semantic highlight background color adapted for crisp readability in both light and dark/OLED modes. */
@Composable
internal fun editorialHighlightBg(): Color {
    val cs = MaterialTheme.colorScheme
    return if (cs.surface.luminance() < 0.5f) cs.primaryContainer.copy(alpha = 0.72f) else cs.primary.copy(alpha = 0.16f)
}

@Composable
internal fun editorialHighlightFg(): Color {
    val cs = MaterialTheme.colorScheme
    return if (cs.surface.luminance() < 0.5f) cs.onPrimaryContainer else cs.onSurface
}

/** Lightbox state carrying the photo list and starting slide index. */
data class EditorialLightboxPayload(
    val photos: List<SummaryChat.GalleryPhoto>,
    val initialIndex: Int = 0,
)

/**
 * Magazine-style hero header card used by both Summarise and Full-Screen Browse for Me.
 * Implements strict 0 / 1 / 4-5 photo display rules:
 * - 0 photos: clean typographic editorial header (nothing broken or empty shown).
 * - 1 photo: single clean full-bleed cover photo (no slider dots or counter).
 * - 2-5 photos: smooth horizontal photo slider ([HorizontalPager]) with slide dots & counter.
 */
@Composable
fun EditorialHeroCard(
    title: String,
    subtitle: String,
    category: String,
    favicon: String?,
    faviconFallback: String,
    heroImageUrl: String? = null,
    photos: List<SummaryChat.GalleryPhoto> = emptyList(),
    isPrivate: Boolean,
    metaLine: String = "",
    badgeText: String = "",
    useArkBadge: Boolean = false,
    onInspectPhoto: ((String, String) -> Unit)? = null,
    onInspectGallery: ((List<SummaryChat.GalleryPhoto>, Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val slidePhotos = remember(photos, heroImageUrl, title) {
        val raw = if (photos.isNotEmpty()) {
            photos
        } else if (!heroImageUrl.isNullOrBlank()) {
            listOf(SummaryChat.GalleryPhoto(heroImageUrl, title))
        } else {
            emptyList()
        }
        EditorialImages.deduplicateCandidates(raw, limit = 5)
    }

    // Verify first slide bitmap immediately so if zero photos are loadable, we show the clean typographic header.
    val leadPhoto = slidePhotos.firstOrNull()
    val leadBitmap = rememberEditorialBitmap(
        url = leadPhoto?.url,
        isPrivate = isPrivate,
        maxWidth = 1080,
        maxHeight = 720,
    )
    val shape = RoundedCornerShape(rd(28.dp))

    if (leadPhoto != null && leadBitmap != null) {
        val isMulti = slidePhotos.size > 1
        val pagerState = rememberPagerState(initialPage = 0, pageCount = { slidePhotos.size })

        fun inspectAt(index: Int) {
            val safeIdx = index.coerceIn(0, slidePhotos.lastIndex)
            val chosen = slidePhotos[safeIdx]
            if (onInspectGallery != null) {
                onInspectGallery(slidePhotos, safeIdx)
            } else {
                onInspectPhoto?.invoke(chosen.url, chosen.caption.ifBlank { title })
            }
        }

        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(238.dp)
                .clip(shape)
                .testTag("editorial_hero_photo_card"),
        ) {
            if (isMulti) {
                HorizontalPager(
                    state = pagerState,
                    beyondViewportPageCount = 1,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("editorial_hero_photo_pager"),
                ) { page ->
                    val item = slidePhotos[page]
                    val bmp = if (page == 0) leadBitmap else rememberEditorialBitmap(
                        url = item.url,
                        isPrivate = isPrivate,
                        maxWidth = 1080,
                        maxHeight = 720,
                    )
                    Box(
                        Modifier
                            .fillMaxSize()
                            .clickable(enabled = onInspectGallery != null || onInspectPhoto != null) {
                                inspectAt(page)
                            },
                    ) {
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = item.caption.ifBlank { title },
                                contentScale = ContentScale.Crop,
                                alignment = androidx.compose.ui.BiasAlignment(0f, -0.35f),
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            // Seamless fallback while off-screen slide finishes decoding
                            Image(
                                bitmap = leadBitmap.asImageBitmap(),
                                contentDescription = item.caption.ifBlank { title },
                                contentScale = ContentScale.Crop,
                                alignment = androidx.compose.ui.BiasAlignment(0f, -0.35f),
                                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = 0.35f },
                            )
                        }
                    }
                }
            } else {
                Image(
                    bitmap = leadBitmap.asImageBitmap(),
                    contentDescription = leadPhoto.caption.ifBlank { title },
                    contentScale = ContentScale.Crop,
                    alignment = androidx.compose.ui.BiasAlignment(0f, -0.35f),
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(enabled = onInspectGallery != null || onInspectPhoto != null) {
                            inspectAt(0)
                        },
                )
            }

            // Editorial gradient scrim for crisp contrast on any photo
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.36f),
                            0.42f to Color.Black.copy(alpha = 0.12f),
                            0.72f to Color.Black.copy(alpha = 0.70f),
                            1f to Color.Black.copy(alpha = 0.90f),
                        ),
                    ),
            )

            // Top row: editorial category pill + badge + slide counter / expand icon
            Row(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopStart)
                    .padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (category.isNotBlank()) {
                    Surface(shape = CircleShape, color = cs.primaryContainer.copy(alpha = 0.94f)) {
                        Text(
                            category.uppercase(),
                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.8.sp),
                            fontWeight = FontWeight.Bold,
                            color = cs.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
                if (badgeText.isNotBlank()) {
                    Surface(shape = CircleShape, color = cs.tertiaryContainer.copy(alpha = 0.92f)) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            MIcon(Sym.Shield, null, Modifier.size(13.dp), tint = cs.onTertiaryContainer)
                            Spacer(Modifier.width(4.dp))
                            Text(badgeText, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = cs.onTertiaryContainer)
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                if (isMulti) {
                    Surface(
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.48f),
                        modifier = Modifier.testTag("editorial_hero_photo_counter"),
                    ) {
                        Text(
                            "${pagerState.currentPage + 1} / ${slidePhotos.size}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }
                if (onInspectGallery != null || onInspectPhoto != null) {
                    Surface(
                        onClick = { inspectAt(if (isMulti) pagerState.currentPage else 0) },
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.46f),
                    ) {
                        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                            MIcon(Sym.ZoomOutMap, "View photo".t, Modifier.size(16.dp), tint = Color.White)
                        }
                    }
                }
            }

            // Bottom overlay: headline + source/author/date + animated slider pill dots
            Column(
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomStart)
                    .padding(horizontal = 18.dp, vertical = 14.dp),
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    if (useArkBadge) {
                        ArkPillLogoBadge(active = true, size = 22.dp)
                    } else {
                        Favicon(favicon, faviconFallback, 22.dp, shape = CircleShape, container = Color.White.copy(alpha = 0.22f))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        listOf(subtitle, metaLine).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.88f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (isMulti) {
                        Spacer(Modifier.width(8.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.testTag("editorial_hero_photo_dots"),
                        ) {
                            repeat(slidePhotos.size) { idx ->
                                val active = pagerState.currentPage == idx
                                val dotWidth by animateDpAsState(
                                    targetValue = if (active) 16.dp else 6.dp,
                                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.78f),
                                    label = "heroDotW_$idx",
                                )
                                Box(
                                    Modifier
                                        .size(width = dotWidth, height = 6.dp)
                                        .clip(CircleShape)
                                        .background(if (active) Color.White else Color.White.copy(alpha = 0.45f)),
                                )
                            }
                        }
                    }
                }
            }
        }
    } else {
        // Typographic editorial card when no photo is available (or in private-tab Summarise)
        Surface(
            shape = shape,
            color = cs.surfaceContainerHigh,
            modifier = modifier.fillMaxWidth().testTag("editorial_hero_text_card"),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.linearGradient(
                            listOf(
                                cs.primaryContainer.copy(alpha = if (isAppDark()) 0.34f else 0.42f),
                                cs.surfaceContainerHigh,
                            ),
                        ),
                    )
                    .padding(18.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (category.isNotBlank() || badgeText.isNotBlank()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (category.isNotBlank()) {
                                Surface(shape = CircleShape, color = cs.primaryContainer) {
                                    Text(
                                        category.uppercase(),
                                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.8.sp),
                                        fontWeight = FontWeight.Bold,
                                        color = cs.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
                                    )
                                }
                            }
                            if (badgeText.isNotBlank()) {
                                Surface(shape = CircleShape, color = cs.tertiaryContainer) {
                                    Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                                        MIcon(Sym.Shield, null, Modifier.size(13.dp), tint = cs.onTertiaryContainer)
                                        Spacer(Modifier.width(4.dp))
                                        Text(badgeText, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = cs.onTertiaryContainer)
                                    }
                                }
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.Top) {
                        if (useArkBadge) {
                            DynamicArkIcon(
                                size = 42.dp,
                                active = true,
                                clipShape = MaterialShapes.Cookie9Sided.toShape(),
                            )
                        } else {
                            Favicon(favicon, faviconFallback, 42.dp, shape = MaterialShapes.Cookie9Sided.toShape(), container = cs.primaryContainer)
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                title,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                listOf(subtitle, metaLine).filter { it.isNotBlank() }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Expressive spring-sliding segmented depth switcher: Quick · Balanced · Deep. */
@Composable
fun DepthSegmentedBar(
    activeDepth: AiSummary.SummaryDepth,
    enabled: Boolean,
    onSelect: (AiSummary.SummaryDepth) -> Unit,
    testTagPrefix: String = "summary_depth",
    barTestTag: String = "summary_depth_bar",
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val entries = listOf(
        AiSummary.SummaryDepth.Quick to "Quick".t,
        AiSummary.SummaryDepth.Balanced to "Balanced".t,
        AiSummary.SummaryDepth.Deep to "Deep".t,
    )
    val selectedIdx = entries.indexOfFirst { it.first == activeDepth }.coerceAtLeast(0)

    Surface(
        shape = CircleShape,
        color = cs.surfaceContainerHigh,
        modifier = modifier.fillMaxWidth().testTag(barTestTag),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(4.dp)) {
            val segWidth = (maxWidth - 8.dp) / 3f
            val pillOffset by animateDpAsState(
                targetValue = (segWidth + 4.dp) * selectedIdx,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.80f),
                label = "depthPillSlide",
            )
            Box(
                Modifier
                    .offset(x = pillOffset)
                    .size(width = segWidth, height = 40.dp)
                    .clip(CircleShape)
                    .background(cs.primary),
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                entries.forEach { (depth, label) ->
                    val isSelected = activeDepth == depth
                    val fg by animateColorAsState(
                        if (isSelected) cs.onPrimary else cs.onSurfaceVariant,
                        label = "depthFg_${depth.name}",
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(CircleShape)
                            .clickable(enabled = enabled, role = Role.Tab) { onSelect(depth) }
                            .semantics { selected = isSelected }
                            .testTag("${testTagPrefix}_${depth.name.lowercase()}"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = fg,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** Highlighted executive TL;DR callout card supporting **bold**, ==highlight==, and optional [n] citations. */
@Composable
fun EditorialTldrCard(
    tldr: String,
    title: String = "Quick take".t,
    onCitationClick: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val hlBg = editorialHighlightBg()
    val hlFg = editorialHighlightFg()
    val annotated = remember(tldr, cs.primary, cs.surfaceContainerHighest, hlBg, hlFg, onCitationClick) {
        inlineRichText(tldr, cs.primary, cs.surfaceContainerHighest, hlBg, hlFg, onCitationClick)
    }
    Surface(
        shape = RoundedCornerShape(rd(26.dp)),
        color = cs.primaryContainer.copy(alpha = if (cs.surface.luminance() < 0.5f) 0.36f else 0.45f),
        modifier = modifier.fillMaxWidth().testTag("editorial_tldr_card"),
    ) {
        SelectionContainer {
            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(cs.primary),
                        contentAlignment = Alignment.Center,
                    ) {
                        MIcon(Sym.Bolt, null, Modifier.size(15.dp), tint = cs.onPrimary)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        title,
                        style = MaterialTheme.typography.labelLarge.copy(letterSpacing = 0.6.sp),
                        fontWeight = FontWeight.Bold,
                        color = cs.primary,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    annotated,
                    style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp),
                    color = cs.onSurface,
                )
            }
        }
    }
}

private val KEY_FACT_CITE_RE = Regex("""\s*\[\d{1,2}]""")

/** Horizontal strip of crisp key-fact metric chips (e.g., Price, Release Date, Verdict, Score). */
@Composable
fun EditorialKeyFactsStrip(
    facts: List<AiSummary.KeyFact>,
    modifier: Modifier = Modifier,
) {
    if (facts.isEmpty()) return
    val cs = MaterialTheme.colorScheme
    LazyRow(
        modifier = modifier.fillMaxWidth().testTag("editorial_key_facts_strip"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(facts) { fact ->
            val cleanValue = remember(fact.value) { fact.value.replace(KEY_FACT_CITE_RE, "").trim() }
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = cs.surfaceContainerHighest.glassy,
                modifier = Modifier.widthIn(min = 112.dp, max = 210.dp),
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
                    Text(
                        fact.label.uppercase(),
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.6.sp),
                        color = cs.primary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        cleanValue,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = cs.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Cohesive single-card summary layout for the Summarise screen: combines the overview paragraph
 * and unified key bullet points inside one continuous container instead of splitting into multiple
 * category cards.
 */
@Composable
fun UnifiedSummaryCard(
    overview: String,
    bullets: List<String>,
    headerTitle: String = "Summary".t,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val hlBg = editorialHighlightBg()
    val hlFg = editorialHighlightFg()
    val richOverview = remember(overview, cs.primary, cs.surfaceContainerLow, hlBg, hlFg) {
        if (overview.isNotBlank()) inlineRichText(overview, cs.primary, cs.surfaceContainerLow, hlBg, hlFg) else null
    }
    Surface(
        shape = RoundedCornerShape(rd(26.dp)),
        color = cs.surfaceContainerHighest.glassy,
        modifier = modifier.fillMaxWidth().testTag("unified_summary_card"),
    ) {
        SelectionContainer {
            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(cs.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        MIcon(Sym.Bolt, null, Modifier.size(16.dp), tint = cs.onPrimaryContainer)
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        headerTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = cs.onSurface,
                    )
                }
                if (richOverview != null) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        richOverview,
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp),
                        color = cs.onSurface,
                    )
                }
                if (richOverview != null && bullets.isNotEmpty()) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 14.dp),
                        color = cs.outlineVariant.copy(alpha = 0.55f),
                    )
                } else if (bullets.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                }
                bullets.forEachIndexed { idx, bullet ->
                    Box(Modifier.padding(top = if (idx == 0 && richOverview != null) 0.dp else 10.dp)) {
                        EditorialSectionItem(
                            item = bullet,
                            hlBg = hlBg,
                            hlFg = hlFg,
                            onCitationClick = null,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Renders one item inside an editorial section card: preserves the signature faceted dot for
 * bullets (including indented sub-bullets) while seamlessly rendering Markdown tables, code blocks,
 * blockquotes, sub-headings, and numbered steps.
 */
@Composable
private fun EditorialSectionItem(
    item: String,
    hlBg: Color,
    hlFg: Color,
    onCitationClick: ((Int) -> Unit)?,
) {
    val cs = MaterialTheme.colorScheme
    val trimmed = item.trim()
    val isBlockMarkdown = trimmed.startsWith("```") ||
        trimmed.startsWith("|") ||
        trimmed.startsWith("> ") ||
        trimmed.startsWith("###") ||
        trimmed.matches(Regex("^\\d+[.)]\\s+.*"))
    if (isBlockMarkdown) {
        MarkdownText(
            markdown = trimmed,
            highlightBg = hlBg,
            highlightFg = hlFg,
            onCitationClick = onCitationClick,
            modifier = Modifier.fillMaxWidth(),
        )
        return
    }

    val lines = trimmed.lines()
    val lead = lines.firstOrNull().orEmpty()
    val subLines = lines.drop(1).map { it.trim() }.filter { it.isNotEmpty() }
    val rich = remember(lead, cs.primary, cs.surfaceContainerLow, hlBg, hlFg, onCitationClick) {
        inlineRichText(lead, cs.primary, cs.surfaceContainerLow, hlBg, hlFg, onCitationClick)
    }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            Box(
                Modifier
                    .padding(top = 8.dp)
                    .size(7.dp)
                    .clip(MaterialShapes.Cookie4Sided.toShape())
                    .background(cs.primary),
            )
            Spacer(Modifier.width(12.dp))
            Text(
                rich,
                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 23.sp),
                color = cs.onSurface,
                modifier = Modifier.weight(1f),
            )
        }
        if (subLines.isNotEmpty()) {
            Column(
                Modifier.fillMaxWidth().padding(start = 22.dp, top = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                subLines.forEach { sub ->
                    val cleanSub = sub.removePrefix("- ").removePrefix("* ").removePrefix("• ").trim()
                    val subRich = remember(cleanSub, cs.primary, cs.surfaceContainerLow, hlBg, hlFg, onCitationClick) {
                        inlineRichText(cleanSub, cs.primary, cs.surfaceContainerLow, hlBg, hlFg, onCitationClick)
                    }
                    Row(Modifier.fillMaxWidth()) {
                        Text(
                            "◦",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.width(14.dp),
                        )
                        Text(
                            subRich,
                            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.sp),
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

/** Arc-style categorized section card with semantic icon badge, bold heading, and highlighted scannable bullets. */
@Composable
fun EditorialSectionCard(
    section: AiSummary.Section,
    onCitationClick: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val hlBg = editorialHighlightBg()
    val hlFg = editorialHighlightFg()
    val sym = remember(section.icon) { sectionSymbol(section.icon) }
    val (secBadgeBg, secBadgeFg) = primaryBadgeColors(cs)
    val badgeBg = when (section.icon.lowercase()) {
        "cons", "warning" -> cs.errorContainer
        "takeaway", "verdict" -> cs.tertiaryContainer
        else -> secBadgeBg
    }
    val badgeFg = when (section.icon.lowercase()) {
        "cons", "warning" -> cs.onErrorContainer
        "takeaway", "verdict" -> cs.onTertiaryContainer
        else -> secBadgeFg
    }

    Surface(
        shape = RoundedCornerShape(rd(26.dp)),
        color = cs.surfaceContainerHighest.glassy,
        modifier = modifier.fillMaxWidth().testTag("editorial_section_card"),
    ) {
        SelectionContainer {
            Column(Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(badgeBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        MIcon(sym, null, Modifier.size(18.dp), tint = badgeFg)
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        section.heading,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = cs.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(6.dp))
                section.bullets.forEach { bullet ->
                    Box(Modifier.padding(top = 10.dp)) {
                        EditorialSectionItem(
                            item = bullet,
                            hlBg = hlBg,
                            hlFg = hlFg,
                            onCitationClick = onCitationClick,
                        )
                    }
                }
            }
        }
    }
}

/** Horizontal gallery strip of relevant in-article photos; tapping opens the full-screen lightbox. */
@Composable
fun EditorialPhotoStrip(
    photos: List<SummaryChat.GalleryPhoto>,
    isPrivate: Boolean,
    onInspect: (String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (photos.isEmpty()) return
    val cs = MaterialTheme.colorScheme
    Column(modifier = modifier.fillMaxWidth().testTag("editorial_photo_strip")) {
        Row(
            Modifier.padding(start = 4.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MIcon(Sym.Image, null, Modifier.size(16.dp), tint = cs.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
            Text("Photos from this page".t, style = MaterialTheme.typography.titleSmall, color = cs.onSurfaceVariant)
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(photos, key = { it.url }) { photo ->
                val bmp = rememberEditorialBitmap(photo.url, isPrivate = isPrivate, maxWidth = 560, maxHeight = 420)
                if (bmp != null) {
                    Box(
                        Modifier
                            .size(width = 168.dp, height = 114.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .border(0.5.dp, cs.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(18.dp))
                            .clickable { onInspect(photo.url, photo.caption) },
                    ) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = photo.caption.ifBlank { "Article photo".t },
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (photo.caption.isNotBlank()) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.BottomStart)
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f)),
                                        ),
                                    )
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    photo.caption,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Dismissible swipeable full-screen lightbox for inspecting 1 or more editorial photos.
 * Supports HorizontalPager swiping with a `1 / N` counter badge when multiple photos exist.
 */
@Composable
fun EditorialPhotoLightbox(
    photos: List<SummaryChat.GalleryPhoto>,
    initialIndex: Int = 0,
    isPrivate: Boolean,
    onDismiss: () -> Unit,
) {
    val clean = remember(photos) { photos.filter { it.url.isNotBlank() } }
    if (clean.isEmpty()) {
        onDismiss()
        return
    }
    BackHandler(onBack = onDismiss)
    val startIdx = initialIndex.coerceIn(0, clean.lastIndex)
    val pagerState = rememberPagerState(initialPage = startIdx, pageCount = { clean.size })

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.94f))
            .clickable(onClick = onDismiss)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("editorial_photo_lightbox"),
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            key = { clean[it].url },
        ) { page ->
            val item = clean[page]
            val bmp = rememberEditorialBitmap(item.url, isPrivate = isPrivate, maxWidth = 1600, maxHeight = 1600)
            Box(
                Modifier
                    .fillMaxSize()
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = item.caption.ifBlank { "Photo preview".t },
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp, vertical = 68.dp),
                    )
                }
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .align(Alignment.TopStart)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (clean.size > 1) {
                Surface(
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.16f),
                    modifier = Modifier.testTag("lightbox_counter"),
                ) {
                    Text(
                        "${pagerState.currentPage + 1} / ${clean.size}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.16f)),
            ) {
                MIcon(Sym.Close, "Close photo".t, tint = Color.White)
            }
        }

        val currentCaption = clean.getOrNull(pagerState.currentPage)?.caption.orEmpty()
        if (currentCaption.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color.Black.copy(alpha = 0.68f),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 20.dp, vertical = 22.dp),
            ) {
                Text(
                    currentCaption,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
    }
}

/** Single-photo convenience overload delegating to the swipeable [EditorialPhotoLightbox]. */
@Composable
fun EditorialPhotoLightbox(
    url: String,
    caption: String,
    isPrivate: Boolean,
    onDismiss: () -> Unit,
) {
    EditorialPhotoLightbox(
        photos = listOf(SummaryChat.GalleryPhoto(url, caption)),
        initialIndex = 0,
        isPrivate = isPrivate,
        onDismiss = onDismiss,
    )
}

/**
 * Dynamic Ark emblem synchronized with the user's selected app icon style ([Prefs.appIcon]),
 * active accent/Material You colors, and Light/Dark theme.
 */
@Composable
fun DynamicArkIcon(
    size: Dp,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    clipShape: Shape = CircleShape,
) {
    val cs = MaterialTheme.colorScheme
    val dark = isAppDark()
    val style = dev.vis.ark.data.Prefs.appIcon.coerceIn(0, AppIcons.STYLE_COUNT - 1)
    if (style > 0) {
        val res = AppIcons.styleMipmapRes(
            style = style,
            accent = currentAccentForIcons(),
            dynamicColor = currentDynamicForIcons(),
            themeMode = dev.vis.ark.data.Prefs.themeMode,
            primaryArgb = cs.primary.toArgb(),
        )
        Box(
            modifier = modifier
                .size(size)
                .clip(clipShape),
            contentAlignment = Alignment.Center,
        ) {
            IconArt(
                res = res,
                size = size,
                modifier = Modifier.graphicsLayer {
                    val s = if (clipShape == CircleShape) 1.08f else 1f
                    scaleX = s
                    scaleY = s
                    alpha = if (active) 1f else 0.78f
                },
            )
        }
    } else {
        val backing by animateColorAsState(
            targetValue = if (active) {
                if (dark) Color(0xFF1A1B20) else Color.White
            } else {
                cs.surfaceContainerHigh
            },
            label = "dynamicArkIconBacking",
        )
        Box(
            modifier = modifier
                .size(size)
                .clip(clipShape)
                .background(backing),
            contentAlignment = Alignment.Center,
        ) {
            ThemedArkLogo(
                modifier = Modifier
                    .requiredSize(size * 1.54f)
                    .graphicsLayer { alpha = if (active) 1f else 0.88f },
            )
        }
    }
}

/** Compact Ark full-color emblem sized cleanly for pills and badges, matching [Prefs.appIcon]. */
@Composable
fun ArkPillLogoBadge(
    active: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 30.dp,
) {
    DynamicArkIcon(
        size = size,
        modifier = modifier,
        active = active,
        clipShape = CircleShape,
    )
}

/**
 * Arc-Search-style floating dual-icon segmented pill anchored in the bottom-right corner.
 * Features a sliding liquid-wave shimmer and stretchy spring active capsule indicator between
 * Ark's full-color two-card logo (left) and the active Search Engine logo (right).
 */
@Composable
fun FloatingArkSearchPill(
    engine: Search.EngineDef,
    aiSelected: Boolean,
    isPrivate: Boolean,
    onSelectAi: () -> Unit,
    onSelectEngine: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val darkNeutralPrivate = isPrivate && isDarkNeutralPrivateTheme(dev.vis.ark.data.Prefs.privateTheme)
    val pillScheme = if (darkNeutralPrivate) ArkIncognitoDarkScheme else cs
    val pillBg = when {
        darkNeutralPrivate -> ArkIncognitoDarkScheme.surfaceContainer.copy(alpha = 0.96f)
        isPrivate -> cs.tertiaryContainer.copy(alpha = 0.96f)
        isAppDark() -> cs.surfaceContainerHighest.copy(alpha = 0.96f)
        else -> cs.surfaceContainerHighest
    }
    val activeBg = when {
        darkNeutralPrivate -> ArkIncognitoDarkScheme.tertiary
        isPrivate -> cs.tertiary
        else -> cs.primary
    }
    val waveTint = when {
        darkNeutralPrivate -> Color(0xFFD5D5DB)
        isPrivate -> cs.onTertiaryContainer.copy(alpha = 0.35f)
        else -> cs.primaryContainer
    }
    val pillBorder = when {
        darkNeutralPrivate -> ArkIncognitoDarkScheme.outlineVariant.copy(alpha = 0.75f)
        isPrivate -> cs.tertiary.copy(alpha = 0.45f)
        else -> cs.outlineVariant.copy(alpha = 0.55f)
    }
    val inactiveCircleBg = when {
        darkNeutralPrivate -> ArkIncognitoDarkScheme.surfaceContainerHigh
        isPrivate -> androidx.compose.ui.graphics.lerp(cs.tertiaryContainer, cs.tertiary, 0.16f)
        else -> cs.surfaceContainerHigh
    }

    val segWidth = 46.dp
    val segHeight = 44.dp
    val gap = 4.dp

    // Continuous 0f (Ark AI) -> 1f (Search Engine) spring progress drives stretch & liquid wave phase
    val slideFraction by animateFloatAsState(
        targetValue = if (aiSelected) 0f else 1f,
        animationSpec = spring(stiffness = 380f, dampingRatio = 0.72f),
        label = "arkPillSlideFraction",
    )
    val waveBurst = remember { Animatable(0f) }
    var firstEmission by remember { mutableStateOf(true) }
    LaunchedEffect(aiSelected) {
        if (firstEmission) {
            firstEmission = false
        } else {
            waveBurst.snapTo(1f)
            waveBurst.animateTo(0f, tween(durationMillis = 480, easing = FastOutSlowInEasing))
        }
    }

    val clampedSlide = slideFraction.coerceIn(0f, 1f)
    val stretchFactor = 1f + sin(clampedSlide * PI).toFloat() * 0.24f
    val indicatorWidth = segWidth * stretchFactor
    val maxOffset = (segWidth + gap) - (indicatorWidth - segWidth).coerceAtLeast(0.dp)
    val indicatorOffset = ((segWidth + gap) * clampedSlide - (indicatorWidth - segWidth) * 0.5f)
        .coerceIn(0.dp, maxOffset.coerceAtLeast(0.dp))

    val aiScale by animateFloatAsState(
        if (aiSelected) 1f else 0.90f,
        spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "arkPillAiScale",
    )
    val engScale by animateFloatAsState(
        if (!aiSelected) 1f else 0.90f,
        spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "arkPillEngScale",
    )

    val glass = LocalGlass.current != null
    MaterialTheme(colorScheme = pillScheme) {
    Surface(
        shape = CircleShape,
        color = if (glass) Color.Transparent else pillBg,
        shadowElevation = if (glass) 0.dp else 10.dp,
        tonalElevation = if (glass) 0.dp else 6.dp,
        modifier = modifier
            .then(if (glass) Modifier.glass(pillBg, CircleShape) else Modifier)
            .border(1.dp, pillBorder, CircleShape)
            .testTag("floating_ark_search_pill"),
    ) {
        Box(
            Modifier
                .padding(4.dp)
                .clip(CircleShape),
        ) {
            // Sliding sinusoidal wave trail behind the active capsule during transitions
            if (waveBurst.value > 0.01f || slideFraction in 0.01f..0.99f) {
                Canvas(
                    Modifier
                        .size(width = segWidth * 2 + gap, height = segHeight)
                        .clip(CircleShape),
                ) {
                    val amplitude = size.height * 0.22f * (0.35f + 0.65f * waveBurst.value)
                    val centerY = size.height * 0.54f
                    val phase = slideFraction * (PI.toFloat() * 2.4f) + waveBurst.value * 3.1f
                    val path = Path().apply {
                        moveTo(0f, size.height)
                        val steps = 28
                        for (i in 0..steps) {
                            val t = i / steps.toFloat()
                            val x = t * size.width
                            val y = centerY + sin(t * PI.toFloat() * 2.5f + phase) * amplitude
                            lineTo(x, y)
                        }
                        lineTo(size.width, size.height)
                        close()
                    }
                    drawPath(
                        path = path,
                        brush = Brush.horizontalGradient(
                            listOf(
                                activeBg.copy(alpha = 0.28f * waveBurst.value),
                                waveTint.copy(alpha = 0.42f * waveBurst.value),
                                activeBg.copy(alpha = 0.28f * waveBurst.value),
                            ),
                        ),
                    )
                    val strokePath = Path().apply {
                        val steps = 28
                        for (i in 0..steps) {
                            val t = i / steps.toFloat()
                            val x = t * size.width
                            val y = centerY + sin(t * PI.toFloat() * 2.5f + phase) * amplitude
                            if (i == 0) moveTo(x, y) else lineTo(x, y)
                        }
                    }
                    drawPath(
                        path = strokePath,
                        color = activeBg.copy(alpha = 0.55f * waveBurst.value),
                        style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
            }

            // Stretchy spring-driven sliding active capsule indicator
            Box(
                Modifier
                    .offset(x = indicatorOffset)
                    .size(width = indicatorWidth, height = segHeight)
                    .clip(CircleShape)
                    .background(activeBg),
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Left segment: Full-color two-card Ark browser logo
                Box(
                    modifier = Modifier
                        .size(width = segWidth, height = segHeight)
                        .graphicsLayer { scaleX = aiScale; scaleY = aiScale }
                        .clip(CircleShape)
                        .clickable(role = Role.Tab, onClick = onSelectAi)
                        .semantics {
                            selected = aiSelected
                            contentDescription = "Switch to Ark AI brief".t
                        }
                        .testTag("floating_ark_ai_segment"),
                    contentAlignment = Alignment.Center,
                ) {
                    ArkPillLogoBadge(active = aiSelected, size = 30.dp)
                }

                // Right segment: Search engine logo (Google G, DuckDuckGo, Brave, Bing, etc.)
                Box(
                    modifier = Modifier
                        .size(width = segWidth, height = segHeight)
                        .graphicsLayer { scaleX = engScale; scaleY = engScale }
                        .clip(CircleShape)
                        .clickable(role = Role.Tab, onClick = onSelectEngine)
                        .semantics {
                            selected = !aiSelected
                            contentDescription = "Switch to %s search results".t(engine.name)
                        }
                        .testTag("floating_search_engine_segment"),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(if (!aiSelected) Color.White else inactiveCircleBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        SearchEngineLogo(
                            engine = engine,
                            size = 24.dp,
                            modifier = Modifier
                                .clip(CircleShape)
                                .graphicsLayer { alpha = if (!aiSelected) 1f else 0.78f },
                        )
                    }
                }
            }
        }
    }
    }
}

/** Shared topic chip row opening tapped topics in a new tab (respecting Normal/Private mode). */
@Composable
fun EditorialTopicsRow(
    topics: List<String>,
    onTopicClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (topics.isEmpty()) return
    val cs = MaterialTheme.colorScheme
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            "Explore topics".t,
            style = MaterialTheme.typography.titleSmall,
            color = cs.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
        )
        val (chipBg, chipFg) = primaryBadgeColors(cs)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            topics.forEach { topic ->
                Surface(
                    shape = CircleShape,
                    color = chipBg,
                    onClick = { onTopicClick(topic) },
                ) {
                    Text(
                        topic,
                        style = MaterialTheme.typography.labelLarge,
                        color = chipFg,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

/** Shared user message bubble with long-press Copy/Edit menu and inline editor for Summarise & Browse for Me. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EditorialUserMessageBubble(
    turn: SummaryChat.Turn,
    canEdit: Boolean,
    isEditing: Boolean,
    editingText: String,
    onEditingTextChange: (String) -> Unit,
    onStartEdit: () -> Unit,
    onCancelEdit: () -> Unit,
    onSaveEdit: () -> Unit,
    onCopy: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var menuExpanded by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        if (isEditing) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = cs.surfaceContainerHighest,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text("Edit message".t, style = MaterialTheme.typography.labelMedium, color = cs.primary)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = editingText,
                        onValueChange = onEditingTextChange,
                        shape = RoundedCornerShape(16.dp),
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth().testTag("inline_edit_input"),
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onCancelEdit, modifier = Modifier.testTag("inline_edit_cancel")) { Text("Cancel".t) }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            enabled = editingText.isNotBlank(),
                            onClick = onSaveEdit,
                            modifier = Modifier.testTag("inline_edit_save"),
                        ) { Text("Save".t) }
                    }
                }
            }
        } else {
            Box {
                Surface(
                    shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 22.dp, bottomEnd = 6.dp),
                    color = cs.primaryContainer,
                    contentColor = cs.onPrimaryContainer,
                    modifier = Modifier
                        .widthIn(max = 310.dp)
                        .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp, bottomStart = 22.dp, bottomEnd = 6.dp))
                        .combinedClickable(
                            onClick = {},
                            onLongClick = { menuExpanded = true },
                            onLongClickLabel = "Message options".t,
                        )
                        .testTag("user_message_${turn.id}"),
                ) {
                    Text(
                        turn.text,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
                ArkDropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    properties = arkPopupProperties(),
                ) {
                    if (canEdit) {
                        DropdownMenuItem(
                            text = { Text("Edit".t) },
                            leadingIcon = { MIcon(Sym.Edit, null, Modifier.size(18.dp)) },
                            onClick = { menuExpanded = false; onStartEdit() },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Copy".t) },
                        leadingIcon = { MIcon(Sym.ContentCopy, null, Modifier.size(18.dp)) },
                        onClick = { menuExpanded = false; onCopy() },
                    )
                }
            }
        }
    }
}

/**
 * Collapsible Material 3 pill displaying live AI reasoning/thinking progress and optional
 * reasoning trace. Renders animated "Thinking…" while reasoning tokens stream and collapses
 * neatly into "Thought for %ss" / "Thought process" once the answer begins.
 */
@Composable
fun EditorialThinkingPill(
    thinkingText: String,
    isThinking: Boolean,
    elapsedSec: Int,
    modifier: Modifier = Modifier,
) {
    if (!isThinking && thinkingText.isBlank()) return
    val cs = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    val hasTrace = thinkingText.isNotBlank()
    val label = when {
        isThinking && elapsedSec > 0 -> "Thinking… (%ss)".t(elapsedSec)
        isThinking -> "Thinking…".t
        elapsedSec > 0 -> "Thought for %ss".t(elapsedSec)
        else -> "Thought process".t
    }

    Surface(
        shape = RoundedCornerShape(rd(20.dp)),
        color = cs.surfaceContainerHigh.glassy,
        modifier = modifier.fillMaxWidth().testTag("editorial_thinking_pill"),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .clip(RoundedCornerShape(rd(20.dp)))
                    .then(
                        if (hasTrace) Modifier.clickable(
                            role = Role.Button,
                            onClickLabel = label,
                        ) { expanded = !expanded }
                        else Modifier,
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MIcon(
                    if (isThinking) Sym.Bolt else Sym.Schedule,
                    null,
                    Modifier.size(16.dp),
                    tint = if (isThinking) cs.primary else cs.onSurfaceVariant,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isThinking) cs.primary else cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (hasTrace) {
                    MIcon(
                        if (expanded) Sym.KeyboardArrowUp else Sym.KeyboardArrowDown,
                        null,
                        Modifier.size(18.dp),
                        tint = cs.onSurfaceVariant,
                    )
                }
            }
            if (isThinking) {
                LinearWavyProgressIndicator(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 10.dp),
                )
            }
            AnimatedVisibility(
                visible = expanded && hasTrace,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                SelectionContainer {
                    Text(
                        thinkingText.trim(),
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                        color = cs.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                    )
                }
            }
        }
    }
}

/** Shared streaming assistant reply card with Stop, Copy, Share, Regenerate, and clickable citations. */
@Composable
internal fun EditorialAssistantMessageCard(
    turn: SummaryChat.Turn,
    canModify: Boolean,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onRegenerate: () -> Unit,
    onTryModel: (() -> Unit)? = null,
    onCitationClick: ((Int) -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(topStart = 6.dp, topEnd = 24.dp, bottomStart = 24.dp, bottomEnd = 24.dp),
        color = cs.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth().testTag("assistant_message_${turn.id}"),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MIcon(Sym.Bolt, null, Modifier.size(16.dp), tint = cs.primary)
                Spacer(Modifier.width(6.dp))
                Text(
                    if (turn.streaming) "Answering…".t else "Ark AI".t,
                    style = MaterialTheme.typography.labelLarge,
                    color = cs.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(6.dp))
            val showThinkingPill = turn.thinkingText.isNotBlank()
            if (showThinkingPill) {
                EditorialThinkingPill(
                    thinkingText = turn.thinkingText,
                    isThinking = turn.streaming && turn.text.isBlank(),
                    elapsedSec = (turn.thinkingMs / 1000L).toInt(),
                )
                Spacer(Modifier.height(8.dp))
            }
            when {
                turn.error != null -> {
                    Surface(shape = RoundedCornerShape(14.dp), color = cs.errorContainer, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(turn.error!!, style = MaterialTheme.typography.bodySmall, color = cs.onErrorContainer, modifier = Modifier.weight(1f))
                            TextButton(enabled = canModify, onClick = onRegenerate) { Text("Retry".t, maxLines = 1, softWrap = false) }
                        }
                    }
                }

                turn.streaming && turn.text.isBlank() -> {
                    if (!showThinkingPill) {
                        LinearWavyProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 10.dp))
                    }
                }

                else -> {
                    MarkdownText(
                        markdown = turn.text,
                        modifier = Modifier.fillMaxWidth(),
                        onCitationClick = onCitationClick,
                    )
                    if (turn.streaming) {
                        Spacer(Modifier.height(8.dp))
                        LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            }

            if (!turn.streaming && turn.error == null && turn.text.isNotBlank()) {
                Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    if (turn.model.isNotBlank()) {
                        Text(
                            turn.model,
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.End,
                    ) {
                        IconButton(onClick = onCopy) {
                            MIcon(Sym.ContentCopy, "Copy answer".t, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                        }
                        IconButton(onClick = onShare) {
                            MIcon(Sym.Share, "Share answer".t, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                        }
                        if (onTryModel != null) {
                            IconButton(enabled = canModify, onClick = onTryModel) {
                                MIcon(Sym.FormatListBulleted, "Try model".t, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                            }
                        }
                        IconButton(enabled = canModify, onClick = onRegenerate) {
                            MIcon(Sym.Refresh, "Regenerate answer".t, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

/** Shared bottom-anchored follow-up question input bar used once a Summary or Browse brief is ready. */
@Composable
internal fun EditorialFollowUpInputBar(
    draft: String,
    onDraftChange: (String) -> Unit,
    isGenerating: Boolean,
    onSubmit: () -> Unit,
    onStop: () -> Unit,
    inputTestTag: String,
    sendTestTag: String,
    stopTestTag: String,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        color = cs.surfaceContainerLow,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Surface(
                shape = RoundedCornerShape(26.dp),
                color = cs.surfaceContainerHighest,
                modifier = Modifier.weight(1f),
            ) {
                Box(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                    if (draft.isEmpty()) {
                        Text(
                            "Ask a follow-up question…".t,
                            style = MaterialTheme.typography.bodyLarge,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = onDraftChange,
                        maxLines = 4,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = cs.onSurface),
                        cursorBrush = SolidColor(cs.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { onSubmit() }),
                        modifier = Modifier.fillMaxWidth().testTag(inputTestTag),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            if (isGenerating) {
                FilledIconButton(
                    onClick = onStop,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = cs.errorContainer, contentColor = cs.onErrorContainer),
                    modifier = Modifier.size(48.dp).testTag(stopTestTag),
                ) {
                    MIcon(Sym.Close, "Stop generation".t)
                }
            } else {
                FilledIconButton(
                    enabled = draft.isNotBlank(),
                    onClick = onSubmit,
                    modifier = Modifier.size(48.dp).testTag(sendTestTag),
                ) {
                    MIcon(Sym.ArrowForward, "Send question".t)
                }
            }
        }
    }
}

/**
 * Scroll-direction tracker matching Browser.onScroll thresholds (> 48px down hides, < -48px up or atTop reveals).
 */
internal class ScrollHideTracker {
    var hidden by mutableStateOf(false)
        private set
    private var run = 0

    fun reset() {
        hidden = false
        run = 0
    }

    fun onDelta(dyPx: Int, atTop: Boolean): Boolean {
        if (atTop) {
            hidden = false
            run = 0
            return false
        }
        if (dyPx == 0) return hidden
        if ((dyPx > 0) != (run > 0)) run = 0
        run += dyPx
        when {
            run > 48 -> hidden = true
            run < -48 -> hidden = false
        }
        return hidden
    }
}

@Composable
internal fun rememberEditorialScrollHideConnection(
    listState: LazyListState,
    enabled: Boolean,
    onDelta: (dyPx: Int, atTop: Boolean) -> Unit,
): NestedScrollConnection {
    val latestOnDelta = androidx.compose.runtime.rememberUpdatedState(onDelta)
    val latestEnabled = androidx.compose.runtime.rememberUpdatedState(enabled)
    return remember(listState) {
        var frac = 0f
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (!latestEnabled.value || source != NestedScrollSource.UserInput) {
                    frac = 0f
                    return Offset.Zero
                }
                val rawDy = -consumed.y
                if (rawDy == 0f) return Offset.Zero
                frac += rawDy
                val dy = frac.toInt()
                if (dy != 0) {
                    frac -= dy
                    val atTop = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset <= 24
                    latestOnDelta.value(dy, atTop)
                }
                return Offset.Zero
            }
        }
    }
}

@Composable
internal fun Modifier.collapsibleEditorialTopBar(hidden: Boolean): Modifier {
    val progress by animateFloatAsState(
        targetValue = if (hidden) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "editorialTopBarHide",
    )
    if (progress <= 0.001f) return this
    return this
        .clipToBounds()
        .layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            val p = progress.coerceIn(0f, 1f)
            val visibleHeight = (placeable.height * (1f - p)).roundToInt().coerceAtLeast(0)
            layout(placeable.width, visibleHeight) {
                placeable.placeRelative(0, visibleHeight - placeable.height)
            }
        }
        .graphicsLayer {
            alpha = (1f - progress * 1.4f).coerceIn(0f, 1f)
        }
}

