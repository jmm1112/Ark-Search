@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.vis.ark.player

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.TextButton
import dev.vis.ark.t
import dev.vis.ark.ui.AlertDialog
import dev.vis.ark.ui.ArkDropdownMenu
import dev.vis.ark.ui.FitText
import dev.vis.ark.ui.MIcon
import dev.vis.ark.ui.Sym
import dev.vis.ark.ui.arkDialogProperties
import dev.vis.ark.ui.arkPopupProperties
import dev.vis.ark.ui.rd
import dev.vis.ark.ui.segmentShape
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

@Composable
internal fun VideosTabContent(
    entries: List<LocalMediaEntry>,
    videoView: LocalMediaVideoView,
    sort: LocalMediaSort,
    selectedFolderKey: String?,
    favoriteUris: Set<String>,
    bottomPadding: PaddingValues,
    onToggleVideoView: (LocalMediaVideoView) -> Unit,
    onSelectSort: (LocalMediaSort) -> Unit,
    onSelectFolder: (String?) -> Unit,
    onOpenQuickPicker: () -> Unit,
    onOpenAddFolder: () -> Unit,
    onToggleFavorite: (String) -> Unit,
    onRename: (LocalMediaEntry) -> Unit,
    onDelete: (LocalMediaEntry) -> Unit,
    onPlayVideo: (List<LocalMediaEntry>, Int) -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val sorted = remember(entries, sort) { entries }
    val folderGroups = remember(sorted) { LocalMediaUtils.groupByFolder(sorted) }
    val activeFolder = remember(folderGroups, selectedFolderKey) {
        selectedFolderKey?.let { key -> folderGroups.firstOrNull { it.key == key } }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                FilledTonalButton(
                    onClick = onOpenQuickPicker,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("open_local_video_button"),
                ) {
                    Icon(PlayerIcons.Movie, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    FitText("Open video".t)
                }
                Spacer(Modifier.weight(1f))
                SortChipMenu(sort = sort, testTag = "local_media_videos_sort", onSelect = onSelectSort)
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth().testTag("local_media_video_view_toggle"),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                val viewOptions = LocalMediaVideoView.entries
                viewOptions.forEachIndexed { i, option ->
                    ToggleButton(
                        checked = videoView == option,
                        onCheckedChange = {
                            if (videoView != option) {
                                onSelectFolder(null)
                                onToggleVideoView(option)
                            }
                        },
                        shapes = if (i == 0) ButtonGroupDefaults.connectedLeadingButtonShapes()
                        else ButtonGroupDefaults.connectedTrailingButtonShapes(),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("local_media_video_view_${option.name.lowercase()}"),
                    ) {
                        MIcon(
                            if (option == LocalMediaVideoView.FOLDERS) Sym.FolderOpen else Sym.ViewList,
                            null,
                            Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        FitText(if (option == LocalMediaVideoView.FOLDERS) "Folders".t else "All".t)
                    }
                }
            }
        }

        AnimatedContent(
            targetState = Triple(videoView, activeFolder?.key, entries.isEmpty()),
            transitionSpec = {
                fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
            },
            label = "videosViewTransition",
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) { (viewMode, folderKey, isEmpty) ->
            val currentFolder = folderKey?.let { key -> folderGroups.firstOrNull { it.key == key } }
            LazyColumn(
                contentPadding = bottomPadding,
                modifier = Modifier.fillMaxSize().navigationBarsPadding(),
            ) {
                if (isEmpty) {
                    item(key = "videos_empty") {
                        EmptyMediaState(
                            title = "No videos yet".t,
                            message = "Your Ark downloads appear automatically. Add a folder to list videos from your device.".t,
                            onAddFolder = onOpenAddFolder,
                        )
                    }
                } else if (viewMode == LocalMediaVideoView.FOLDERS && currentFolder == null) {
                    itemsIndexed(folderGroups, key = { _, g -> "vf_${g.key}" }) { i, group ->
                        FolderRowCard(
                            name = if (group.isDownloadGroup) "Ark Downloads".t else group.name,
                            count = group.entries.size,
                            totalBytes = group.totalBytes,
                            isDownloads = group.isDownloadGroup,
                            shape = segmentShape(i, folderGroups.size),
                            onClick = { onSelectFolder(group.key) },
                        )
                        if (i < folderGroups.lastIndex) Spacer(Modifier.height(2.dp))
                    }
                } else {
                    val listToShow = if (currentFolder != null) currentFolder.entries else sorted
                    if (currentFolder != null) {
                        item(key = "videos_folder_header") {
                            FolderDrillHeader(
                                name = if (currentFolder.isDownloadGroup) "Ark Downloads".t else currentFolder.name,
                                count = currentFolder.entries.size,
                                onBack = { onSelectFolder(null) },
                            )
                        }
                    }
                    itemsIndexed(listToShow, key = { _, e -> "v_${e.item.uri}" }) { i, entry ->
                        VideoEntryRow(
                            entry = entry,
                            isFavorite = entry.item.uri in favoriteUris,
                            shape = segmentShape(i, listToShow.size),
                            onPlay = { onPlayVideo(listToShow, i) },
                            onToggleFavorite = { onToggleFavorite(entry.item.uri) },
                            onRename = { onRename(entry) },
                            onDelete = { onDelete(entry) },
                            onShare = { ArkMediaViewer.shareItem(ctx, entry.item) },
                            onOpenExternal = { ArkMediaViewer.openExternally(ctx, entry.item) },
                        )
                        if (i < listToShow.lastIndex) Spacer(Modifier.height(2.dp))
                    }
                }
            }
        }
    }
}

@Composable
internal fun AudioTabContent(
    entries: List<LocalMediaEntry>,
    audioSection: LocalMediaAudioSection,
    sort: LocalMediaSort,
    playlists: List<LocalMediaPlaylist>,
    favoriteUris: Set<String>,
    currentAudioUri: String?,
    selectedFolderKey: String?,
    selectedPlaylistId: String?,
    bottomPadding: PaddingValues,
    onSelectSection: (LocalMediaAudioSection) -> Unit,
    onSelectSort: (LocalMediaSort) -> Unit,
    onSelectFolder: (String?) -> Unit,
    onSelectPlaylist: (String?) -> Unit,
    onOpenQuickPicker: () -> Unit,
    onOpenAddFolder: () -> Unit,
    onCreatePlaylist: () -> Unit,
    onRenamePlaylist: (LocalMediaPlaylist) -> Unit,
    onDeletePlaylist: (LocalMediaPlaylist) -> Unit,
    onRemoveFromPlaylist: (String, String) -> Unit,
    onRequestAddToPlaylist: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onRename: (LocalMediaEntry) -> Unit,
    onDelete: (LocalMediaEntry) -> Unit,
    onPlayQueue: (List<LocalMediaEntry>, Int) -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val folderGroups = remember(entries) { LocalMediaUtils.groupByFolder(entries) }
    val activeFolder = remember(folderGroups, selectedFolderKey) {
        selectedFolderKey?.let { key -> folderGroups.firstOrNull { it.key == key } }
    }
    val activePlaylist = remember(playlists, selectedPlaylistId) {
        selectedPlaylistId?.let { id -> playlists.firstOrNull { it.id == id } }
    }
    val favoriteEntries = remember(entries, favoriteUris) {
        entries.filter { it.item.uri in favoriteUris }
    }
    val entryByUri = remember(entries) { entries.associateBy { it.item.uri } }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                FilledTonalButton(
                    onClick = onOpenQuickPicker,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("open_local_audio_button"),
                ) {
                    Icon(PlayerIcons.MusicNote, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Open audio / playlist".t, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.weight(1f))
                SortChipMenu(sort = sort, testTag = "local_media_audio_sort", onSelect = onSelectSort)
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            ) {
                val sections = LocalMediaAudioSection.entries
                sections.forEachIndexed { i, section ->
                    val label = when (section) {
                        LocalMediaAudioSection.SONGS -> "Songs".t
                        LocalMediaAudioSection.FOLDERS -> "Folders".t
                        LocalMediaAudioSection.PLAYLISTS -> "Playlists".t
                        LocalMediaAudioSection.FAVORITES -> "Favorites".t
                    }
                    ToggleButton(
                        checked = audioSection == section,
                        onCheckedChange = {
                            if (audioSection != section) {
                                onSelectFolder(null)
                                onSelectPlaylist(null)
                                onSelectSection(section)
                            }
                        },
                        shapes = when (i) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            sections.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("local_media_audio_section_${section.name.lowercase()}"),
                    ) {
                        FitText(label)
                    }
                }
            }
        }

        AnimatedContent(
            targetState = Triple(audioSection, selectedFolderKey, selectedPlaylistId),
            transitionSpec = {
                fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
            },
            label = "audioSectionTransition",
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) { (sectionMode, folderKey, plId) ->
            val currentFolder = folderKey?.let { key -> folderGroups.firstOrNull { it.key == key } }
            val currentPlaylist = plId?.let { id -> playlists.firstOrNull { it.id == id } }
            LazyColumn(
                contentPadding = bottomPadding,
                modifier = Modifier.fillMaxSize().navigationBarsPadding(),
            ) {
                when (sectionMode) {
                    LocalMediaAudioSection.PLAYLISTS -> {
                        if (currentPlaylist != null) {
                            val tracks = currentPlaylist.uris.mapNotNull { entryByUri[it] }
                            item(key = "pl_header") {
                                FolderDrillHeader(
                                    name = currentPlaylist.name,
                                    count = tracks.size,
                                    onBack = { onSelectPlaylist(null) },
                                    trailing = {
                                        IconButton(
                                            onClick = { onRenamePlaylist(currentPlaylist) },
                                            modifier = Modifier.testTag("playlist_header_edit_${currentPlaylist.id}"),
                                        ) {
                                            MIcon(Sym.Edit, "Rename playlist".t, tint = cs.onSurfaceVariant)
                                        }
                                    },
                                )
                            }
                            if (tracks.isEmpty()) {
                                item(key = "pl_empty") {
                                    Text(
                                        "This playlist is empty. Add songs from the menu next to any track.".t,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = cs.onSurfaceVariant,
                                        modifier = Modifier.padding(16.dp),
                                    )
                                }
                            } else {
                                itemsIndexed(tracks, key = { _, e -> "pl_${currentPlaylist.id}_${e.item.uri}" }) { i, entry ->
                                    AudioEntryRow(
                                        entry = entry,
                                        isCurrent = entry.item.uri == currentAudioUri,
                                        isFavorite = entry.item.uri in favoriteUris,
                                        shape = segmentShape(i, tracks.size),
                                        showRemoveFromPlaylist = true,
                                        onPlay = { onPlayQueue(tracks, i) },
                                        onToggleFavorite = { onToggleFavorite(entry.item.uri) },
                                        onAddToPlaylist = { onRequestAddToPlaylist(entry.item.uri) },
                                        onRemoveFromPlaylist = { onRemoveFromPlaylist(currentPlaylist.id, entry.item.uri) },
                                        onRename = { onRename(entry) },
                                        onDelete = { onDelete(entry) },
                                        onShare = { ArkMediaViewer.shareItem(ctx, entry.item) },
                                        onOpenExternal = { ArkMediaViewer.openExternally(ctx, entry.item) },
                                    )
                                    if (i < tracks.lastIndex) Spacer(Modifier.height(2.dp))
                                }
                            }
                        } else {
                            item(key = "pl_create") {
                                OutlinedButton(
                                    onClick = onCreatePlaylist,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 10.dp)
                                        .heightIn(min = 48.dp)
                                        .testTag("local_media_create_playlist_button"),
                                ) {
                                    MIcon(Sym.Add, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("New playlist".t)
                                }
                            }
                            if (playlists.isEmpty()) {
                                item(key = "pl_none") {
                                    Text(
                                        "Create playlists to organize your favorite tracks and downloaded audio.".t,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = cs.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                                    )
                                }
                            } else {
                                itemsIndexed(playlists, key = { _, pl -> "pl_card_${pl.id}" }) { i, pl ->
                                    val availableCount = pl.uris.count { it in entryByUri }
                                    PlaylistRowCard(
                                        playlist = pl,
                                        availableCount = availableCount,
                                        shape = segmentShape(i, playlists.size),
                                        onOpen = { onSelectPlaylist(pl.id) },
                                        onPlayAll = {
                                            val tracks = pl.uris.mapNotNull { entryByUri[it] }
                                            if (tracks.isNotEmpty()) onPlayQueue(tracks, 0)
                                        },
                                        onRename = { onRenamePlaylist(pl) },
                                        onDelete = { onDeletePlaylist(pl) },
                                    )
                                    if (i < playlists.lastIndex) Spacer(Modifier.height(2.dp))
                                }
                            }
                        }
                    }

                    LocalMediaAudioSection.FOLDERS -> {
                        if (entries.isEmpty()) {
                            item(key = "audio_folders_empty") {
                                EmptyMediaState(
                                    title = "No audio yet".t,
                                    message = "Your Ark downloads appear automatically. Add a folder to list audio from your device.".t,
                                    onAddFolder = onOpenAddFolder,
                                )
                            }
                        } else if (currentFolder == null) {
                            itemsIndexed(folderGroups, key = { _, g -> "af_${g.key}" }) { i, group ->
                                FolderRowCard(
                                    name = if (group.isDownloadGroup) "Ark Downloads".t else group.name,
                                    count = group.entries.size,
                                    totalBytes = group.totalBytes,
                                    isDownloads = group.isDownloadGroup,
                                    shape = segmentShape(i, folderGroups.size),
                                    onClick = { onSelectFolder(group.key) },
                                )
                                if (i < folderGroups.lastIndex) Spacer(Modifier.height(2.dp))
                            }
                        } else {
                            item(key = "audio_folder_header") {
                                FolderDrillHeader(
                                    name = if (currentFolder.isDownloadGroup) "Ark Downloads".t else currentFolder.name,
                                    count = currentFolder.entries.size,
                                    onBack = { onSelectFolder(null) },
                                )
                            }
                            itemsIndexed(currentFolder.entries, key = { _, e -> "af_t_${e.item.uri}" }) { i, entry ->
                                AudioEntryRow(
                                    entry = entry,
                                    isCurrent = entry.item.uri == currentAudioUri,
                                    isFavorite = entry.item.uri in favoriteUris,
                                    shape = segmentShape(i, currentFolder.entries.size),
                                    onPlay = { onPlayQueue(currentFolder.entries, i) },
                                    onToggleFavorite = { onToggleFavorite(entry.item.uri) },
                                    onAddToPlaylist = { onRequestAddToPlaylist(entry.item.uri) },
                                    onRename = { onRename(entry) },
                                    onDelete = { onDelete(entry) },
                                    onShare = { ArkMediaViewer.shareItem(ctx, entry.item) },
                                    onOpenExternal = { ArkMediaViewer.openExternally(ctx, entry.item) },
                                )
                                if (i < currentFolder.entries.lastIndex) Spacer(Modifier.height(2.dp))
                            }
                        }
                    }

                    LocalMediaAudioSection.FAVORITES -> {
                        if (favoriteEntries.isEmpty()) {
                            item(key = "audio_favs_empty") {
                                Text(
                                    "No favorite tracks yet. Tap the heart icon on any song to save it here.".t,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.padding(16.dp),
                                )
                            }
                        } else {
                            itemsIndexed(favoriteEntries, key = { _, e -> "fav_${e.item.uri}" }) { i, entry ->
                                AudioEntryRow(
                                    entry = entry,
                                    isCurrent = entry.item.uri == currentAudioUri,
                                    isFavorite = true,
                                    shape = segmentShape(i, favoriteEntries.size),
                                    onPlay = { onPlayQueue(favoriteEntries, i) },
                                    onToggleFavorite = { onToggleFavorite(entry.item.uri) },
                                    onAddToPlaylist = { onRequestAddToPlaylist(entry.item.uri) },
                                    onRename = { onRename(entry) },
                                    onDelete = { onDelete(entry) },
                                    onShare = { ArkMediaViewer.shareItem(ctx, entry.item) },
                                    onOpenExternal = { ArkMediaViewer.openExternally(ctx, entry.item) },
                                )
                                if (i < favoriteEntries.lastIndex) Spacer(Modifier.height(2.dp))
                            }
                        }
                    }

                    LocalMediaAudioSection.SONGS -> {
                        if (entries.isEmpty()) {
                            item(key = "audio_empty") {
                                EmptyMediaState(
                                    title = "No audio yet".t,
                                    message = "Your Ark downloads appear automatically. Add a folder to list audio from your device.".t,
                                    onAddFolder = onOpenAddFolder,
                                )
                            }
                        } else {
                            itemsIndexed(entries, key = { _, e -> "s_${e.item.uri}" }) { i, entry ->
                                AudioEntryRow(
                                    entry = entry,
                                    isCurrent = entry.item.uri == currentAudioUri,
                                    isFavorite = entry.item.uri in favoriteUris,
                                    shape = segmentShape(i, entries.size),
                                    onPlay = { onPlayQueue(entries, i) },
                                    onToggleFavorite = { onToggleFavorite(entry.item.uri) },
                                    onAddToPlaylist = { onRequestAddToPlaylist(entry.item.uri) },
                                    onRename = { onRename(entry) },
                                    onDelete = { onDelete(entry) },
                                    onShare = { ArkMediaViewer.shareItem(ctx, entry.item) },
                                    onOpenExternal = { ArkMediaViewer.openExternally(ctx, entry.item) },
                                )
                                if (i < entries.lastIndex) Spacer(Modifier.height(2.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PhotosTabContent(
    entries: List<LocalMediaEntry>,
    sort: LocalMediaSort,
    bottomPadding: PaddingValues,
    onSelectSort: (LocalMediaSort) -> Unit,
    onOpenQuickPicker: () -> Unit,
    onOpenAddFolder: () -> Unit,
    onRename: (LocalMediaEntry) -> Unit,
    onDelete: (LocalMediaEntry) -> Unit,
    onOpenPhoto: (List<LocalMediaEntry>, Int) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val grouped = remember(entries, sort) {
        if (sort == LocalMediaSort.NEWEST || sort == LocalMediaSort.OLDEST) {
            LocalMediaUtils.groupPhotosByDay(entries).let { list ->
                if (sort == LocalMediaSort.OLDEST) list.reversed() else list
            }
        } else {
            emptyList()
        }
    }
    val indexByUri = remember(entries) {
        entries.mapIndexed { idx, entry -> entry.item.uri to idx }.toMap()
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val cols = when {
            maxWidth >= 840.dp -> 5
            maxWidth >= 560.dp -> 4
            else -> 3
        }
        LazyColumn(
            contentPadding = bottomPadding,
            modifier = Modifier.fillMaxSize().navigationBarsPadding(),
        ) {
            item(key = "photos_actions") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                ) {
                    FilledTonalButton(
                        onClick = onOpenQuickPicker,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("open_local_images_button"),
                    ) {
                        MIcon(Sym.Image, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Open photos".t, maxLines = 1)
                    }
                    Spacer(Modifier.weight(1f))
                    SortChipMenu(sort = sort, testTag = "local_media_photos_sort", onSelect = onSelectSort)
                }
            }

            if (entries.isEmpty()) {
                item(key = "photos_empty") {
                    EmptyMediaState(
                        title = "No photos yet".t,
                        message = "Your Ark downloads appear automatically. Add a folder to browse photos from your device.".t,
                        onAddFolder = onOpenAddFolder,
                    )
                }
                return@LazyColumn
            }

            if (grouped.isNotEmpty()) {
                grouped.forEach { (bucketMs, dayEntries) ->
                    item(key = "ph_hdr_$bucketMs") {
                        Text(
                            text = formatDayBucketLabel(bucketMs),
                            style = MaterialTheme.typography.labelLarge,
                            color = cs.primary,
                            modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 6.dp),
                        )
                    }
                    val rows = dayEntries.chunked(cols)
                    itemsIndexed(rows, key = { rowIdx, _ -> "ph_r_${bucketMs}_$rowIdx" }) { _, rowItems ->
                        PhotoGridRow(
                            rowItems = rowItems,
                            columns = cols,
                            onTap = { entry ->
                                val idx = indexByUri[entry.item.uri] ?: 0
                                onOpenPhoto(entries, idx)
                            },
                            onRename = onRename,
                            onDelete = onDelete,
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                }
            } else {
                val rows = entries.chunked(cols)
                itemsIndexed(rows, key = { rowIdx, _ -> "ph_flat_$rowIdx" }) { _, rowItems ->
                    PhotoGridRow(
                        rowItems = rowItems,
                        columns = cols,
                        onTap = { entry ->
                            val idx = indexByUri[entry.item.uri] ?: 0
                            onOpenPhoto(entries, idx)
                        },
                        onRename = onRename,
                        onDelete = onDelete,
                    )
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
    }
}

@Composable
private fun PhotoGridRow(
    rowItems: List<LocalMediaEntry>,
    columns: Int,
    onTap: (LocalMediaEntry) -> Unit,
    onRename: (LocalMediaEntry) -> Unit,
    onDelete: (LocalMediaEntry) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        rowItems.forEach { entry ->
            PhotoGridTile(
                entry = entry,
                modifier = Modifier.weight(1f),
                onClick = { onTap(entry) },
                onRename = { onRename(entry) },
                onDelete = { onDelete(entry) },
            )
        }
        repeat((columns - rowItems.size).coerceAtLeast(0)) {
            Spacer(Modifier.weight(1f))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhotoGridTile(
    entry: LocalMediaEntry,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val thumb = rememberLocalThumbnail(entry.item.uri, MediaViewerKind.IMAGE)
    var menuExpanded by remember { mutableStateOf(false) }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(rd(14.dp)))
            .background(cs.surfaceContainerHighest)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    menuExpanded = true
                },
            )
            .semantics {
                customActions = listOf(
                    CustomAccessibilityAction("Rename".t) {
                        onRename()
                        true
                    },
                    CustomAccessibilityAction("Delete".t) {
                        onDelete()
                        true
                    },
                )
            },
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb.asImageBitmap(),
                contentDescription = entry.item.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            MIcon(Sym.Image, entry.item.name, Modifier.size(26.dp), tint = cs.onSurfaceVariant)
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .size(48.dp)
                .clickable { menuExpanded = true }
                .testTag("photo_more_${entry.item.uri.hashCode()}"),
            contentAlignment = Alignment.TopEnd,
        ) {
            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.48f),
                modifier = Modifier.padding(top = 6.dp, end = 6.dp).size(24.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    MIcon(Sym.MoreVert, "More options".t, Modifier.size(15.dp), tint = Color.White)
                }
            }
            ArkDropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                properties = arkPopupProperties(),
            ) {
                DropdownMenuItem(
                    text = { Text("Rename".t) },
                    onClick = { menuExpanded = false; onRename() },
                    modifier = Modifier.testTag("photo_rename_menu_item"),
                )
                DropdownMenuItem(
                    text = { Text("Share".t) },
                    onClick = { menuExpanded = false; ArkMediaViewer.shareItem(ctx, entry.item) },
                )
                DropdownMenuItem(
                    text = { Text("Open externally".t) },
                    onClick = { menuExpanded = false; ArkMediaViewer.openExternally(ctx, entry.item) },
                )
                DropdownMenuItem(
                    text = { Text("Delete".t, color = cs.error) },
                    onClick = { menuExpanded = false; onDelete() },
                    modifier = Modifier.testTag("photo_delete_menu_item"),
                )
            }
        }
    }
}

@Composable
private fun VideoEntryRow(
    entry: LocalMediaEntry,
    isFavorite: Boolean,
    shape: Shape,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onShare: () -> Unit,
    onOpenExternal: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val thumb = rememberLocalThumbnail(entry.item.uri, MediaViewerKind.VIDEO)
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        onClick = onPlay,
        shape = shape,
        color = cs.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .width(88.dp)
                    .height(54.dp)
                    .clip(RoundedCornerShape(rd(12.dp)))
                    .background(cs.primaryContainer),
            ) {
                if (thumb != null) {
                    Image(
                        bitmap = thumb.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.55f)),
                    ) {
                        MIcon(Sym.PlayArrow, null, Modifier.size(16.dp), tint = Color.White)
                    }
                } else {
                    Icon(PlayerIcons.Movie, null, tint = cs.onPrimaryContainer, modifier = Modifier.size(24.dp))
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    entry.item.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                val folderLabel = if (entry.isDownload) "Ark Downloads".t else entry.folderName
                val meta = listOfNotNull(
                    folderLabel.takeIf { it.isNotBlank() },
                    entry.item.extension.takeIf { it.isNotBlank() },
                    PlayerUtils.formatFileSize(entry.item.size).takeIf { it.isNotBlank() },
                ).joinToString(" · ")
                Text(
                    meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    MIcon(Sym.MoreVert, "More options".t)
                }
                ArkDropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    properties = arkPopupProperties(),
                ) {
                    DropdownMenuItem(
                        text = { Text(if (isFavorite) "Unlike".t else "Like".t) },
                        onClick = { menuExpanded = false; onToggleFavorite() },
                    )
                    DropdownMenuItem(
                        text = { Text("Rename".t) },
                        onClick = { menuExpanded = false; onRename() },
                        modifier = Modifier.testTag("video_rename_menu_item"),
                    )
                    DropdownMenuItem(
                        text = { Text("Share".t) },
                        onClick = { menuExpanded = false; onShare() },
                    )
                    DropdownMenuItem(
                        text = { Text("Open externally".t) },
                        onClick = { menuExpanded = false; onOpenExternal() },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete".t, color = cs.error) },
                        onClick = { menuExpanded = false; onDelete() },
                        modifier = Modifier.testTag("video_delete_menu_item"),
                    )
                }
            }
        }
    }
}

@Composable
private fun AudioEntryRow(
    entry: LocalMediaEntry,
    isCurrent: Boolean,
    isFavorite: Boolean,
    shape: Shape,
    showRemoveFromPlaylist: Boolean = false,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onRemoveFromPlaylist: () -> Unit = {},
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onShare: () -> Unit,
    onOpenExternal: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val thumb = rememberLocalThumbnail(entry.item.uri, MediaViewerKind.AUDIO)
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        onClick = onPlay,
        shape = shape,
        color = if (isCurrent) cs.primaryContainer.copy(alpha = 0.55f) else cs.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 12.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
        ) {
            val (trackBg, trackFg) = dev.vis.ark.ui.primaryBadgeColors(cs)
            val trackShape = MaterialShapes.Cookie9Sided.toShape()
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .clip(trackShape)
                    .background(if (isCurrent) cs.primary else trackBg),
            ) {
                if (thumb != null) {
                    Image(
                        bitmap = thumb.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        PlayerIcons.MusicNote,
                        null,
                        tint = if (isCurrent) cs.onPrimary else trackFg,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    entry.item.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                    color = if (isCurrent) cs.primary else cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val folderLabel = if (entry.isDownload) "Ark Downloads".t else entry.folderName
                val meta = listOfNotNull(
                    folderLabel.takeIf { it.isNotBlank() },
                    entry.item.extension.takeIf { it.isNotBlank() },
                    PlayerUtils.formatFileSize(entry.item.size).takeIf { it.isNotBlank() },
                ).joinToString(" · ")
                Text(
                    meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onToggleFavorite) {
                Icon(
                    imageVector = if (isFavorite) PlayerIcons.Favorite else PlayerIcons.FavoriteBorder,
                    contentDescription = if (isFavorite) "Unlike".t else "Like".t,
                    tint = if (isFavorite) cs.primary else cs.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    MIcon(Sym.MoreVert, "More options".t)
                }
                ArkDropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    properties = arkPopupProperties(),
                ) {
                    DropdownMenuItem(
                        text = { Text("Add to playlist".t) },
                        onClick = { menuExpanded = false; onAddToPlaylist() },
                    )
                    if (showRemoveFromPlaylist) {
                        DropdownMenuItem(
                            text = { Text("Remove from playlist".t) },
                            onClick = { menuExpanded = false; onRemoveFromPlaylist() },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Rename".t) },
                        onClick = { menuExpanded = false; onRename() },
                        modifier = Modifier.testTag("audio_rename_menu_item"),
                    )
                    DropdownMenuItem(
                        text = { Text("Share".t) },
                        onClick = { menuExpanded = false; onShare() },
                    )
                    DropdownMenuItem(
                        text = { Text("Open externally".t) },
                        onClick = { menuExpanded = false; onOpenExternal() },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete".t, color = cs.error) },
                        onClick = { menuExpanded = false; onDelete() },
                        modifier = Modifier.testTag("audio_delete_menu_item"),
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderRowCard(
    name: String,
    count: Int,
    totalBytes: Long,
    isDownloads: Boolean,
    shape: Shape,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = shape,
        color = cs.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            val (folderBg, folderFg) = dev.vis.ark.ui.primaryBadgeColors(cs)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(rd(14.dp)))
                    .background(if (isDownloads) cs.primaryContainer else folderBg),
            ) {
                MIcon(
                    if (isDownloads) Sym.Download else Sym.FolderOpen,
                    null,
                    Modifier.size(22.dp),
                    tint = if (isDownloads) cs.onPrimaryContainer else folderFg,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val sizeLabel = PlayerUtils.formatFileSize(totalBytes)
                val sub = if (sizeLabel.isNotBlank()) "${"%s files".t(count)} · $sizeLabel" else "%s files".t(count)
                Text(sub, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            MIcon(Sym.ArrowForward, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
        }
    }
}

@Composable
private fun FolderDrillHeader(
    name: String,
    count: Int,
    onBack: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    ) {
        IconButton(onClick = onBack, modifier = Modifier.testTag("local_media_folder_back")) {
            MIcon(Sym.ArrowBack, "Back".t)
        }
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("%s files".t(count), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
        trailing?.invoke()
    }
}

@Composable
private fun PlaylistRowCard(
    playlist: LocalMediaPlaylist,
    availableCount: Int,
    shape: Shape,
    onOpen: () -> Unit,
    onPlayAll: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onOpen,
        shape = shape,
        color = cs.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        ) {
            val expressive = dev.vis.ark.ui.isExpressivePalette()
            val (playlistBg, playlistFg) = dev.vis.ark.ui.expressiveBadgeColors(cs, slot = 1, expressive = expressive)
            val playlistShape = MaterialShapes.Clover4Leaf.toShape()
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(44.dp)
                    .clip(playlistShape)
                    .background(playlistBg),
            ) {
                Icon(PlayerIcons.QueueMusic, null, tint = playlistFg, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(playlist.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("%s files".t(availableCount), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            if (availableCount > 0) {
                IconButton(onClick = onPlayAll) {
                    MIcon(Sym.PlayArrow, "Play".t, tint = cs.primary)
                }
            }
            IconButton(
                onClick = onRename,
                modifier = Modifier.testTag("playlist_edit_${playlist.id}"),
            ) {
                MIcon(Sym.Edit, "Rename playlist".t, tint = cs.onSurfaceVariant)
            }
            IconButton(onClick = onDelete) {
                MIcon(Sym.Delete, "Delete".t, tint = cs.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SortChipMenu(
    sort: LocalMediaSort,
    testTag: String,
    onSelect: (LocalMediaSort) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    Box {
        Surface(
            onClick = { expanded = true },
            shape = CircleShape,
            color = cs.surfaceContainerHighest,
            modifier = Modifier.heightIn(min = 48.dp).testTag(testTag),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(
                    text = sort.label.t,
                    style = MaterialTheme.typography.labelLarge,
                    color = cs.onSurface,
                    maxLines = 1,
                )
                Spacer(Modifier.width(4.dp))
                MIcon(Sym.KeyboardArrowDown, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
            }
        }
        ArkDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            properties = arkPopupProperties(),
        ) {
            LocalMediaSort.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label.t) },
                    trailingIcon = if (option == sort) ({ MIcon(Sym.Check, null, tint = cs.primary) }) else null,
                    onClick = {
                        expanded = false
                        onSelect(option)
                    },
                )
            }
        }
    }
}

@Composable
private fun EmptyMediaState(
    title: String,
    message: String,
    onAddFolder: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(rd(24.dp)),
        color = cs.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(24.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(message, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            FilledTonalButton(onClick = onAddFolder, modifier = Modifier.heightIn(min = 48.dp)) {
                MIcon(Sym.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Add folder".t)
            }
        }
    }
}

@Composable
private fun rememberLocalThumbnail(uri: String, kind: MediaViewerKind): Bitmap? {
    val ctx = LocalContext.current
    val initial = remember(uri) { LocalMediaThumbnails.get(uri) }
    val bmp by produceState<Bitmap?>(initialValue = initial, key1 = uri, key2 = kind) {
        if (value == null) {
            value = LocalMediaThumbnails.load(ctx, uri, kind)
        }
    }
    return bmp
}

private fun formatDayBucketLabel(bucketMs: Long): String {
    if (bucketMs <= 0L) return "Earlier".t
    val today = LocalMediaUtils.dayBucketStart(System.currentTimeMillis())
    val yesterday = Calendar.getInstance().apply {
        timeInMillis = today
        add(Calendar.DAY_OF_YEAR, -1)
    }.timeInMillis
    return when (bucketMs) {
        today -> "Today".t
        yesterday -> "Yesterday".t
        else -> DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(bucketMs))
    }
}

/** Shared destructive confirmation dialog for deleting a local video, audio track, or photo. */
@Composable
internal fun DeleteMediaConfirmDialog(
    fileName: String,
    kind: MediaViewerKind,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val title = when (kind) {
        MediaViewerKind.VIDEO -> "Delete video?".t
        MediaViewerKind.AUDIO -> "Delete audio?".t
        MediaViewerKind.IMAGE -> "Delete image?".t
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { MIcon(Sym.Delete, null, tint = cs.error) },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Permanently remove this file from your device?".t)
                if (fileName.isNotBlank()) {
                    Text(
                        fileName,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = cs.error, contentColor = cs.onError),
                modifier = Modifier.testTag("media_delete_confirm_button"),
            ) { Text("Delete".t) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel".t) }
        },
        properties = arkDialogProperties(),
    )
}
