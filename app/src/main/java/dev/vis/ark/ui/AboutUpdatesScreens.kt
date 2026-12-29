package dev.vis.ark.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.vis.ark.BuildConfig
import dev.vis.ark.MainActivity
import dev.vis.ark.data.Prefs
import dev.vis.ark.net.Net
import dev.vis.ark.t
import dev.vis.ark.update.Release
import dev.vis.ark.update.UpdateState
import dev.vis.ark.update.Updater

private const val CREATOR_NAME = "Jagamohan Mahapatra"
private const val CREATOR_HANDLE = "@jmm1112"
private const val CREATOR_GITHUB = "https://github.com/jmm1112"
private const val CREATOR_AVATAR_URL = "https://github.com/jmm1112.png?size=240"
private const val ARK_SEARCH_WEBSITE = "https://ark-search.netlify.app"
private const val ARK_SEARCH_REPO = "https://github.com/jmm1112/Ark-Search"
private const val ARK_SEARCH_LICENSE = "https://github.com/jmm1112/Ark-Search/blob/main/LICENSE"
private const val UPSTREAM_ARK_REPO = "https://github.com/visiuun/ark-browser"

private data class AboutCredit(
    val name: String,
    val roleKey: String,
    val url: String,
)

private val ABOUT_CREDITS = listOf(
    AboutCredit("Jagamohan Mahapatra", "Fork maintainer · @jmm1112", CREATOR_GITHUB),
    AboutCredit("visiuun", "Original creator of Ark Browser", UPSTREAM_ARK_REPO),
    AboutCredit("Mozilla GeckoView", "Firefox web engine (MPL 2.0)", "https://mozilla.github.io/geckoview/"),
    AboutCredit("yt-dlp", "Media & video extraction (Unlicense)", "https://github.com/yt-dlp/yt-dlp"),
    AboutCredit("youtubedl-android", "JunkFood02 · Android wrapper for yt-dlp (GPL 3.0)", "https://github.com/JunkFood02/youtubedl-android"),
    AboutCredit("FFmpeg", "Media muxing & transcoding (LGPL 2.1 / GPL)", "https://ffmpeg.org"),
    AboutCredit("aria2", "Multi-connection download engine (GPL 2.0)", "https://github.com/aria2/aria2"),
    AboutCredit("NewPipeExtractor", "TeamNewPipe · Stream extraction (GPL 3.0)", "https://github.com/TeamNewPipe/NewPipeExtractor"),
    AboutCredit("AndroidX Media3", "Google · Video, audio & ExoPlayer (Apache 2.0)", "https://github.com/androidx/media"),
    AboutCredit("uBlock Origin", "Raymond Hill · Built-in ad blocker (GPL 3.0)", "https://github.com/gorhill/uBlock"),
    AboutCredit("Dark Reader", "Dark Reader Ltd · Website darkening (MIT)", "https://github.com/darkreader/darkreader"),
    AboutCredit("Zen Browser", "Inspiration & site restyling (MPL 2.0)", "https://github.com/zen-browser/desktop"),
    AboutCredit("meowarex", "Customize site restyle code", "https://git.cafe/meowarex"),
    AboutCredit("Material Symbols", "Google · Icons (Apache 2.0)", "https://github.com/google/material-design-icons"),
    AboutCredit("Open-Meteo", "Weather forecasts", "https://open-meteo.com"),
    AboutCredit("OpenStreetMap Nominatim", "Location search", "https://nominatim.org"),
    AboutCredit("Wikipedia", "Featured home content", "https://www.wikipedia.org"),
    AboutCredit("Hacker News", "Top stories feed", "https://news.ycombinator.com"),
    AboutCredit("DuckDuckGo", "Search suggestions", "https://duckduckgo.com"),
)

/** Compact clickable About card displayed inside Settings › Advanced & about. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AboutSummaryCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = segmentShape(0, 1),
        color = cs.surfaceContainerHighest,
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_about_card"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 72.dp)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(MaterialShapes.Cookie9Sided.toShape())
                    .background(cs.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                DynamicArkIcon(size = 40.dp, active = true)
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Ark Search",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "Version %s · Details, updates & credits".t(BuildConfig.VERSION_NAME),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            MIcon(
                Sym.ArrowForward,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = cs.onSurfaceVariant,
            )
        }
    }
}

/** Full-screen About page styled in Ark's Material 3 Expressive design. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AboutScreen(
    onBack: () -> Unit,
    onOpenUpdates: () -> Unit,
    onOpenPage: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val updateState = Updater.state.value
    val latestRel = Updater.latest.value
    val hasUpdate = updateState == UpdateState.AVAILABLE ||
        updateState == UpdateState.DOWNLOADING ||
        updateState == UpdateState.INSTALLING
    var creatorAvatar by remember { mutableStateOf(Net.cachedImage(CREATOR_AVATAR_URL)) }

    LaunchedEffect(Unit) {
        if (creatorAvatar == null) {
            creatorAvatar = Net.image(CREATOR_AVATAR_URL)
        }
    }

    LaunchedEffect(Prefs.autoUpdate) {
        if (Prefs.autoUpdate) Updater.checkIfDue()
    }

    FullScreen("About".t, onBack = onBack) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 48.dp),
        ) {
            // Dynamic logo hero card
            item(key = "about_hero") {
                val heroGradient = Brush.verticalGradient(
                    colors = listOf(
                        cs.primaryContainer.copy(alpha = 0.55f),
                        cs.surfaceContainerHigh,
                    ),
                )
                Surface(
                    shape = RoundedCornerShape(rd(28.dp)),
                    color = cs.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("about_hero_card"),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(heroGradient)
                            .padding(horizontal = 24.dp, vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(96.dp)
                                .clip(MaterialShapes.Cookie12Sided.toShape())
                                .background(cs.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            DynamicArkIcon(size = 82.dp, active = true)
                        }
                        Spacer(Modifier.height(16.dp))
                        Text(
                            "Ark Search",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = cs.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = cs.primary,
                            ) {
                                Text(
                                    "Version %s".t(BuildConfig.VERSION_NAME),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.onPrimary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                )
                            }
                            val (geckoBg, geckoFg) = primaryBadgeColors(cs)
                            Surface(
                                shape = CircleShape,
                                color = geckoBg,
                            ) {
                                Text(
                                    "GeckoView %s".t(org.mozilla.geckoview.BuildConfig.MOZ_APP_VERSION),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = geckoFg,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "Fast, private Android browser built on Firefox's GeckoView engine.".t,
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }

            // Creator profile with live GitHub avatar
            item(key = "about_creator_label") { SectionLabel("Creator".t) }
            item(key = "about_creator_card") {
                Surface(
                    onClick = { onOpenPage(CREATOR_GITHUB) },
                    shape = segmentShape(0, 1),
                    color = cs.surfaceContainerHighest,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("about_creator_card"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 76.dp)
                            .padding(start = 18.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .clip(MaterialShapes.Cookie9Sided.toShape())
                                .background(cs.tertiaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            val bmp = creatorAvatar
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp,
                                    contentDescription = CREATOR_NAME,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                Text(
                                    "JM",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = cs.onTertiaryContainer,
                                )
                            }
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                CREATOR_NAME,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "Creator & maintainer · %s".t(CREATOR_HANDLE),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = { onOpenPage(CREATOR_GITHUB) },
                            modifier = Modifier.testTag("about_creator_github_button"),
                        ) {
                            MIcon(
                                Sym.OpenInNew,
                                contentDescription = "GitHub",
                                modifier = Modifier.size(20.dp),
                                tint = cs.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // Check for updates row -> full-screen UpdatesScreen
            item(key = "about_updates_label") { SectionLabel("Updates".t) }
            item(key = "about_updates_card") {
                val subtitle = when (updateState) {
                    UpdateState.AVAILABLE, UpdateState.DOWNLOADING, UpdateState.INSTALLING ->
                        "Ark %s is available".t(latestRel?.version ?: "")
                    UpdateState.UP_TO_DATE -> "You're up to date".t
                    UpdateState.CHECKING -> "Checking for updates…".t
                    UpdateState.ERROR -> "Couldn't check for updates".t
                    UpdateState.IDLE -> "Installed: Ark %s".t(Updater.currentVersion)
                }
                val badgeIcon = when {
                    hasUpdate -> Sym.Download
                    updateState == UpdateState.UP_TO_DATE -> Sym.Check
                    else -> Sym.Refresh
                }
                val hi = updateHighlightColors(cs)
                val (idleBadgeBg, idleBadgeFg) = primaryBadgeColors(cs)
                Surface(
                    onClick = onOpenUpdates,
                    shape = segmentShape(0, 1),
                    color = if (hasUpdate) hi.cardBg else cs.surfaceContainerHighest,
                    contentColor = if (hasUpdate) hi.cardFg else cs.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("about_check_updates_row"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 68.dp)
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(
                                    if (hasUpdate) hi.badgeBg else idleBadgeBg,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (updateState == UpdateState.CHECKING) {
                                LoadingIndicator(Modifier.size(24.dp))
                            } else {
                                MIcon(
                                    badgeIcon,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                    tint = if (hasUpdate) hi.badgeFg else idleBadgeFg,
                                )
                            }
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Check for updates".t,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (hasUpdate) hi.cardFg else cs.onSurface,
                            )
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (hasUpdate) hi.cardFg.copy(alpha = 0.85f) else cs.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (hasUpdate) {
                            Surface(
                                shape = CircleShape,
                                color = hi.badgeBg,
                                modifier = Modifier.padding(end = 8.dp),
                            ) {
                                Text(
                                    "New".t,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = hi.badgeFg,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                        MIcon(
                            Sym.ArrowForward,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = if (hasUpdate) hi.cardFg else cs.onSurfaceVariant,
                        )
                    }
                }
            }

            // Contact section (Website + GitHub only)
            item(key = "about_contact_label") { SectionLabel("Contact".t) }
            item(key = "about_contact_website") {
                AboutLinkRow(
                    icon = Sym.Public,
                    title = "Website".t,
                    subtitle = "ark-search.netlify.app",
                    index = 0,
                    count = 2,
                    testTag = "about_website_row",
                    onClick = { onOpenPage(ARK_SEARCH_WEBSITE) },
                )
            }
            item(key = "about_contact_github") {
                AboutLinkRow(
                    icon = Sym.Code,
                    title = "GitHub",
                    subtitle = "github.com/jmm1112/Ark-Search",
                    index = 1,
                    count = 2,
                    testTag = "about_github_row",
                    onClick = { onOpenPage(ARK_SEARCH_REPO) },
                )
            }

            // Legal section
            item(key = "about_legal_label") { SectionLabel("Legal".t) }
            item(key = "about_legal_license") {
                AboutLinkRow(
                    icon = Sym.Shield,
                    title = "License".t,
                    subtitle = "PolyForm Noncommercial 1.0.0 + Ark terms".t,
                    index = 0,
                    count = 3,
                    testTag = "about_license_row",
                    onClick = { onOpenPage(ARK_SEARCH_LICENSE) },
                )
            }
            item(key = "about_legal_origin") {
                AboutLinkRow(
                    icon = Sym.Description,
                    title = "Original project".t,
                    subtitle = "Based on Ark by visiuun".t + ": " + UPSTREAM_ARK_REPO,
                    index = 1,
                    count = 3,
                    testTag = "about_upstream_row",
                    onClick = { onOpenPage(UPSTREAM_ARK_REPO) },
                )
            }
            item(key = "about_legal_privacy") {
                Surface(
                    shape = segmentShape(2, 3),
                    color = cs.surfaceContainerHighest,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MIcon(
                            Sym.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = cs.primary,
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Privacy & fork notice".t,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface,
                            )
                            Text(
                                "Modified fork of Ark Browser. No ads, no tracking, no accounts.".t,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // Credits section (every item clickable)
            item(key = "about_credits_label") { SectionLabel("Credits".t) }
            items(ABOUT_CREDITS.size, key = { "about_credit_$it" }) { idx ->
                val credit = ABOUT_CREDITS[idx]
                AboutLinkRow(
                    icon = Sym.Link,
                    title = credit.name,
                    subtitle = credit.roleKey.t,
                    index = idx,
                    count = ABOUT_CREDITS.size,
                    testTag = "about_credit_${idx}",
                    onClick = { onOpenPage(credit.url) },
                )
            }
        }
    }
}

@Composable
private fun AboutLinkRow(
    icon: String,
    title: String,
    subtitle: String,
    index: Int,
    count: Int,
    testTag: String,
    trailingIcon: String = Sym.OpenInNew,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = segmentShape(index, count),
        color = cs.surfaceContainerHighest,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 2.dp)
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 58.dp)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MIcon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = cs.primary,
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            MIcon(
                trailingIcon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = cs.onSurfaceVariant,
            )
        }
    }
}

/** Full-screen Updates screen with automatic checks, pre-release opt-in, and Changelog entry card. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun UpdatesScreen(
    onBack: () -> Unit,
    onOpenChangelog: () -> Unit,
    onOpenPage: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val activity = ctx as? MainActivity
    val hasPermission: () -> Boolean = {
        Build.VERSION.SDK_INT < 33 ||
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    var hasNotifyPerm by remember(ctx) { mutableStateOf(hasPermission()) }
    var toggleVersion by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, ctx) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasNotifyPerm = hasPermission()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val notifyLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        activity?.ownSheet(false)
        hasNotifyPerm = granted || hasPermission()
    }

    val state = Updater.state.value
    val rel = Updater.latest.value
    val autoCheckOn = Prefs.autoUpdate
    val preReleaseOn = Prefs.updateIncludePreRelease
    val wifiOnlyOn = Prefs.updateWifiOnly
    val skippedVer = Prefs.updateSkippedVersion
    val needsNotify = Build.VERSION.SDK_INT >= 33 && autoCheckOn && !hasNotifyPerm
    val hasUpdate = state == UpdateState.AVAILABLE ||
        state == UpdateState.DOWNLOADING ||
        state == UpdateState.INSTALLING

    LaunchedEffect(autoCheckOn, wifiOnlyOn) {
        Updater.syncBackgroundSchedule()
        if (autoCheckOn) Updater.checkIfDue()
    }

    FullScreen("Updates".t, onBack = onBack) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 48.dp),
        ) {
            // Hero status card
            item(key = "updates_hero") {
                val hi = updateHighlightColors(cs)
                val (idleBadgeBg, idleBadgeFg) = primaryBadgeColors(cs)
                Surface(
                    shape = RoundedCornerShape(rd(28.dp)),
                    color = if (hasUpdate) hi.cardBg else cs.surfaceContainerHighest,
                    contentColor = if (hasUpdate) hi.cardFg else cs.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("updates_status_card"),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(68.dp)
                                .clip(MaterialShapes.Cookie9Sided.toShape())
                                .background(if (hasUpdate) hi.badgeBg else idleBadgeBg),
                            contentAlignment = Alignment.Center,
                        ) {
                            when (state) {
                                UpdateState.CHECKING -> LoadingIndicator(Modifier.size(34.dp))
                                UpdateState.AVAILABLE, UpdateState.DOWNLOADING, UpdateState.INSTALLING ->
                                    MIcon(Sym.Download, null, Modifier.size(30.dp), tint = hi.badgeFg)
                                UpdateState.UP_TO_DATE ->
                                    MIcon(Sym.Check, null, Modifier.size(30.dp), tint = idleBadgeFg)
                                else ->
                                    MIcon(Sym.Refresh, null, Modifier.size(30.dp), tint = idleBadgeFg)
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            when (state) {
                                UpdateState.AVAILABLE, UpdateState.DOWNLOADING, UpdateState.INSTALLING ->
                                    "Ark %s is available".t(rel?.version ?: "")
                                UpdateState.UP_TO_DATE -> "You're up to date".t
                                UpdateState.CHECKING -> "Checking for updates…".t
                                UpdateState.ERROR -> "Couldn't check for updates".t
                                UpdateState.IDLE -> "Check for updates".t
                            },
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (hasUpdate) hi.cardFg else cs.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        if (rel?.isPreRelease == true && hasUpdate) {
                            Spacer(Modifier.height(6.dp))
                            Surface(
                                shape = CircleShape,
                                color = hi.cardFg.copy(alpha = 0.14f),
                            ) {
                                Text(
                                    "Pre-release".t,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = hi.cardFg,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        val sizeSuffix = if ((state == UpdateState.AVAILABLE || state == UpdateState.DOWNLOADING) && rel != null) {
                            Updater.formatSize(ctx, rel.apkSize).let { if (it.isNotEmpty()) " · $it" else "" }
                        } else ""
                        Text(
                            "Installed: Ark %s".t(Updater.currentVersion) + sizeSuffix,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (hasUpdate) hi.cardFg.copy(alpha = 0.85f) else cs.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(16.dp))
                        if (hasUpdate) {
                            UpdateAction(onOpenPage = onOpenPage, highlighted = true, centered = true)
                        } else {
                            Button(
                                onClick = { Updater.check() },
                                enabled = state != UpdateState.CHECKING,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("updates_check_now_button"),
                            ) {
                                Text(
                                    if (state == UpdateState.CHECKING) "Checking for updates…".t else "Check now".t,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (state == UpdateState.ERROR && Updater.message.value.isNotEmpty()) {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                Updater.message.value,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.error,
                                textAlign = TextAlign.Center,
                            )
                            TextButton(
                                onClick = { onOpenPage(Updater.RELEASES_PAGE) },
                                modifier = Modifier.testTag("updates_error_releases_button"),
                            ) {
                                Text("GitHub Releases".t)
                            }
                        }
                    }
                }
            }

            if (skippedVer.isNotBlank() && !hasUpdate) {
                item(key = "updates_skipped_banner") {
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = segmentShape(0, 1),
                        color = cs.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth().testTag("updates_skipped_card"),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 20.dp, end = 12.dp, top = 14.dp, bottom = 6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MIcon(
                                    Sym.SkipNext,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                    tint = cs.primary,
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "Ark %s is skipped".t(skippedVer),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = cs.onSurface,
                                    )
                                    Text(
                                        "Notifications for this version are muted.".t,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                    )
                                }
                            }
                            TextButton(
                                onClick = {
                                    Updater.clearSkippedVersion()
                                    toggleVersion++
                                },
                                modifier = Modifier
                                    .align(Alignment.End)
                                    .heightIn(min = 48.dp)
                                    .testTag("updates_restore_skipped_button"),
                            ) {
                                Text(
                                    "Restore".t,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            // Changelog card (opens full-screen version history)
            item(key = "updates_changelog_label") { SectionLabel("Changelog".t) }
            item(key = "updates_changelog_card") {
                AboutLinkRow(
                    icon = Sym.History,
                    title = "Changelog".t,
                    subtitle = "Version history & release notes".t,
                    index = 0,
                    count = 1,
                    testTag = "updates_changelog_row",
                    trailingIcon = Sym.ArrowForward,
                    onClick = onOpenChangelog,
                )
            }

            // Update settings
            item(key = "updates_settings_label") { SectionLabel("Update settings".t) }
            val settingsCount = if (needsNotify) 4 else 3
            item(key = "updates_auto_toggle") {
                ToggleRow(
                    title = "Automatic update checks".t,
                    checked = autoCheckOn,
                    index = 0,
                    count = settingsCount,
                    subtitle = "Checks GitHub releases automatically in the background and when you open Ark. You get a notification when a new version is out.".t,
                    modifier = Modifier.testTag("updates_auto_toggle"),
                ) {
                    Prefs.autoUpdate = it
                    toggleVersion++
                    Updater.syncBackgroundSchedule()
                    if (it) Updater.checkIfDue()
                }
            }
            item(key = "updates_wifi_toggle") {
                ToggleRow(
                    title = "Only check on Wi‑Fi".t,
                    checked = wifiOnlyOn,
                    index = 1,
                    count = settingsCount,
                    subtitle = "Run automatic update checks only on unmetered Wi‑Fi networks.".t,
                    modifier = Modifier.testTag("updates_wifi_only_toggle"),
                ) {
                    Prefs.updateWifiOnly = it
                    toggleVersion++
                    Updater.syncBackgroundSchedule()
                    if (Prefs.autoUpdate) Updater.checkIfDue()
                }
            }
            item(key = "updates_prerelease_toggle") {
                ToggleRow(
                    title = "Include pre-release builds".t,
                    checked = preReleaseOn,
                    index = 2,
                    count = settingsCount,
                    subtitle = "Receive beta and preview releases before they become stable.".t,
                    modifier = Modifier.testTag("updates_prerelease_toggle"),
                ) {
                    Prefs.updateIncludePreRelease = it
                    toggleVersion++
                    Updater.onPreReleaseChannelChanged(it)
                }
            }
            if (needsNotify) {
                item(key = "updates_notify_row") {
                    Surface(
                        shape = segmentShape(3, settingsCount),
                        color = cs.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 2.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Allow notifications to hear about updates".t,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(8.dp))
                            TextButton(
                                onClick = {
                                    activity?.ownSheet(true)
                                    runCatching { notifyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                                        .onFailure { activity?.ownSheet(false) }
                                },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("updates_allow_notify_button"),
                            ) {
                                Text(
                                    "Allow".t,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            // All releases link
            item(key = "updates_more_label") { SectionLabel("Releases".t) }
            item(key = "updates_all_releases") {
                AboutLinkRow(
                    icon = Sym.OpenInNew,
                    title = "GitHub Releases".t,
                    subtitle = "Browse all stable and preview builds".t,
                    index = 0,
                    count = 1,
                    testTag = "updates_all_releases_row",
                    onClick = { onOpenPage(Updater.RELEASES_PAGE) },
                )
            }
        }
    }
}

/** Full-screen version history / changelog modeled on Vedic in Ark's Material 3 Expressive style. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ChangelogScreen(
    onBack: () -> Unit,
    onOpenPage: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val includePreRelease = Prefs.updateIncludePreRelease
    val entries = Updater.changelog.value
    val loading = Updater.changelogLoading.value
    val error = Updater.changelogError.value
    val expanded = remember { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(includePreRelease) {
        Updater.loadChangelog(includePreReleases = includePreRelease)
    }

    FullScreen(
        title = "Changelog".t,
        onBack = onBack,
        actions = {
            IconButton(
                onClick = { Updater.loadChangelog(force = true, includePreReleases = includePreRelease) },
                enabled = !loading,
                modifier = Modifier.testTag("changelog_refresh_button"),
            ) {
                MIcon(Sym.Refresh, "Refresh".t)
            }
        },
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 48.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Summary header card
            item(key = "changelog_header") {
                Surface(
                    shape = RoundedCornerShape(rd(24.dp)),
                    color = cs.primaryContainer.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth().testTag("changelog_summary_card"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(MaterialShapes.Cookie9Sided.toShape())
                                .background(cs.primaryContainer),
                            contentAlignment = Alignment.Center,
                        ) {
                            DynamicArkIcon(size = 36.dp, active = true)
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Ark Search",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface,
                            )
                            Text(
                                "Installed: Ark %s".t(Updater.currentVersion),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Surface(
                            shape = CircleShape,
                            color = cs.surfaceContainerHighest,
                        ) {
                            Text(
                                if (includePreRelease) "All builds".t else "Stable only".t,
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }

            if (loading && entries.isEmpty()) {
                item(key = "changelog_loading") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        LoadingIndicator(Modifier.size(44.dp))
                        Text(
                            "Loading version history…".t,
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            } else if (error.isNotEmpty() && entries.isEmpty()) {
                item(key = "changelog_error") {
                    Surface(
                        shape = RoundedCornerShape(rd(24.dp)),
                        color = cs.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                error,
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.error,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(14.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = { Updater.loadChangelog(force = true, includePreReleases = includePreRelease) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("changelog_retry_button"),
                                ) {
                                    Text("Retry".t)
                                }
                                FilledTonalButton(
                                    onClick = { onOpenPage(Updater.RELEASES_PAGE) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("changelog_open_github_button"),
                                ) {
                                    Text("GitHub Releases".t)
                                }
                            }
                        }
                    }
                }
            } else if (entries.isEmpty()) {
                item(key = "changelog_empty") {
                    Surface(
                        shape = RoundedCornerShape(rd(24.dp)),
                        color = cs.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                "No releases found yet.".t,
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(12.dp))
                            FilledTonalButton(
                                onClick = { onOpenPage(Updater.RELEASES_PAGE) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("GitHub Releases".t)
                            }
                        }
                    }
                }
            } else {
                items(entries.size, key = { "changelog_${entries[it].version}" }) { idx ->
                    val release = entries[idx]
                    val isExpanded = expanded[release.version] ?: (idx < 2)
                    val isCurrent = release.version.removePrefix("v") == Updater.currentVersion.removePrefix("v")
                    val isLatestNewer = idx == 0 && Updater.isNewer(release.version, Updater.currentVersion)
                    ChangelogReleaseCard(
                        release = release,
                        isExpanded = isExpanded,
                        isCurrent = isCurrent,
                        isLatestNewer = isLatestNewer,
                        onToggleExpand = { expanded[release.version] = !isExpanded },
                        onOpenRelease = { onOpenPage(release.page.ifBlank { Updater.RELEASES_PAGE }) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ChangelogReleaseCard(
    release: Release,
    isExpanded: Boolean,
    isCurrent: Boolean,
    isLatestNewer: Boolean,
    onToggleExpand: () -> Unit,
    onOpenRelease: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val dateLabel = remember(release.publishedAt) { Updater.formatReleaseDate(release.publishedAt) }

    val hi = updateHighlightColors(cs)
    val (latestBg, latestFg) = primaryBadgeColors(cs)

    Surface(
        shape = RoundedCornerShape(rd(24.dp)),
        color = if (isCurrent) hi.cardBg else cs.surfaceContainerHighest,
        contentColor = if (isCurrent) hi.cardFg else cs.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("changelog_card_${release.version}"),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Surface(
                onClick = onToggleExpand,
                color = androidx.compose.ui.graphics.Color.Transparent,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 64.dp)
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "v${release.version.removePrefix("v")}",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (isCurrent) hi.cardFg else cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (isCurrent) {
                                Surface(shape = CircleShape, color = hi.badgeBg) {
                                    Text(
                                        "Current".t,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = hi.badgeFg,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                            } else if (isLatestNewer) {
                                Surface(shape = CircleShape, color = latestBg) {
                                    Text(
                                        "Latest".t,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = latestFg,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                            }
                            if (release.isPreRelease) {
                                Surface(
                                    shape = CircleShape,
                                    color = if (isCurrent) hi.cardFg.copy(alpha = 0.14f) else cs.tertiaryContainer,
                                ) {
                                    Text(
                                        "Pre-release".t,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isCurrent) hi.cardFg else cs.onTertiaryContainer,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                            }
                        }
                        if (dateLabel.isNotEmpty()) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                dateLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isCurrent) hi.cardFg.copy(alpha = 0.85f) else cs.onSurfaceVariant,
                            )
                        }
                    }
                    MIcon(
                        if (isExpanded) Sym.KeyboardArrowUp else Sym.KeyboardArrowDown,
                        contentDescription = if (isExpanded) "Collapse".t else "Expand".t,
                        modifier = Modifier.size(22.dp),
                        tint = if (isCurrent) hi.cardFg else cs.onSurfaceVariant,
                    )
                }
            }
            AnimatedVisibility(
                visible = isExpanded,
                enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
                exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 18.dp, bottom = 16.dp),
                ) {
                    MarkdownText(
                        markdown = release.notes.ifBlank { "No release notes provided.".t },
                        textColor = if (isCurrent) hi.cardFg.copy(alpha = 0.88f) else cs.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    if (isCurrent) {
                        Button(
                            onClick = onOpenRelease,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = hi.badgeBg,
                                contentColor = hi.badgeFg,
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("changelog_view_github_${release.version}"),
                        ) {
                            MIcon(Sym.OpenInNew, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("View on GitHub".t)
                        }
                    } else {
                        FilledTonalButton(
                            onClick = onOpenRelease,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("changelog_view_github_${release.version}"),
                        ) {
                            MIcon(Sym.OpenInNew, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("View on GitHub".t)
                        }
                    }
                }
            }
        }
    }
}
