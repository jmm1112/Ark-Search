@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.vis.ark.player

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Downloads
import dev.vis.ark.t
import dev.vis.ark.ui.AlertDialog
import dev.vis.ark.ui.ArkModalBottomSheet
import dev.vis.ark.ui.FullScreen
import dev.vis.ark.ui.MIcon
import dev.vis.ark.ui.Sym
import dev.vis.ark.ui.glassy
import dev.vis.ark.ui.segmentShape

/**
 * Full-screen zero-permission Local media hub styled with three expressive segmented cards
 * (Videos, Audio, Photos) that each open a dedicated full-screen browser without duplicate buttons.
 */
@Composable
fun OpenLocalMediaScreen(
    onBack: () -> Unit,
    isActive: Boolean = true,
    initialCategory: LocalMediaTab? = null,
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val audioState by ArkAudioHub.state.collectAsStateWithLifecycle()
    val playerPrefsRev by PlayerPrefs.syncRevision.collectAsStateWithLifecycle()
    val downloads = Downloads.all()

    var openCategory by rememberSaveable(initialCategory) { mutableStateOf(initialCategory) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showFoldersSheet by remember { mutableStateOf(false) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var addToPlaylistUri by remember { mutableStateOf<String?>(null) }
    var playlistToDelete by remember { mutableStateOf<LocalMediaPlaylist?>(null) }
    var playlistToRename by remember { mutableStateOf<LocalMediaPlaylist?>(null) }
    var entryToRename by remember { mutableStateOf<LocalMediaEntry?>(null) }
    var entryToDelete by remember { mutableStateOf<LocalMediaEntry?>(null) }
    val renameScope = rememberCoroutineScope()

    var videoView by remember { mutableStateOf(PlayerPrefs.getLocalMediaVideoView(ctx)) }
    var sort by remember { mutableStateOf(PlayerPrefs.getLocalMediaSort(ctx)) }
    var audioSection by remember { mutableStateOf(PlayerPrefs.getLocalMediaAudioSection(ctx)) }
    var playlists by remember { mutableStateOf(PlayerPrefs.getPlaylists(ctx)) }
    var favoriteUris by remember { mutableStateOf(PlayerPrefs.getFavorites(ctx)) }
    var linkedFolders by remember { mutableStateOf(LocalMediaStore.getLinkedFolders(ctx)) }

    var selectedVideoFolder by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedAudioFolder by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }

    var refreshTick by remember { mutableIntStateOf(0) }
    var scanning by remember { mutableStateOf(false) }
    var snapshot by remember { mutableStateOf(LocalMediaSnapshot()) }

    // Keep favorite heart toggles & player sync state updated from AudioPlayer / VideoPlayer / Local Sync.
    LaunchedEffect(audioState.isFavorite, audioState.currentItem?.uri) {
        favoriteUris = PlayerPrefs.getFavorites(ctx)
    }
    LaunchedEffect(playerPrefsRev) {
        if (playerPrefsRev > 0) {
            videoView = PlayerPrefs.getLocalMediaVideoView(ctx)
            sort = PlayerPrefs.getLocalMediaSort(ctx)
            audioSection = PlayerPrefs.getLocalMediaAudioSection(ctx)
            playlists = PlayerPrefs.getPlaylists(ctx)
            favoriteUris = PlayerPrefs.getFavorites(ctx)
        }
    }

    LaunchedEffect(downloads.size, linkedFolders, refreshTick) {
        scanning = true
        snapshot = LocalMediaScanner.scanAll(ctx, downloads, linkedFolders)
        scanning = false
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val ok = LocalMediaStore.addFolder(ctx, uri)
            if (ok) {
                linkedFolders = LocalMediaStore.getLinkedFolders(ctx)
                refreshTick++
                Browser.host?.snack("Folder added".t)
            } else {
                Browser.host?.snack("Couldn't keep access to this folder".t)
            }
        }
    }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            ArkMediaViewer.openLocalUris(ctx, uris, MediaViewerKind.VIDEO)
        }
    }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            ArkMediaViewer.openLocalUris(ctx, uris, MediaViewerKind.AUDIO)
        }
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        if (uris.isNotEmpty()) {
            ArkMediaViewer.openLocalUris(ctx, uris, MediaViewerKind.IMAGE)
        }
    }

    val filteredVideos = remember(snapshot.videos, searchQuery, sort) {
        LocalMediaUtils.filterAndSort(snapshot.videos, searchQuery, sort)
    }
    val filteredAudio = remember(snapshot.audio, searchQuery, sort) {
        LocalMediaUtils.filterAndSort(snapshot.audio, searchQuery, sort)
    }
    val filteredPhotos = remember(snapshot.photos, searchQuery, sort) {
        LocalMediaUtils.filterAndSort(snapshot.photos, searchQuery, sort)
    }

    fun navigateBackInsideCategory() {
        val hasActiveVideoFolder = selectedVideoFolder != null &&
            LocalMediaUtils.groupByFolder(filteredVideos).any { it.key == selectedVideoFolder }
        val hasActiveAudioFolder = selectedAudioFolder != null &&
            LocalMediaUtils.groupByFolder(filteredAudio).any { it.key == selectedAudioFolder }
        val hasActivePlaylist = selectedPlaylistId != null &&
            playlists.any { it.id == selectedPlaylistId }
        when {
            searchOpen -> {
                searchOpen = false
                searchQuery = ""
            }
            openCategory == LocalMediaTab.VIDEOS && hasActiveVideoFolder -> selectedVideoFolder = null
            openCategory == LocalMediaTab.AUDIO && hasActiveAudioFolder -> selectedAudioFolder = null
            openCategory == LocalMediaTab.AUDIO && hasActivePlaylist -> selectedPlaylistId = null
            initialCategory != null && openCategory == initialCategory -> onBack()
            openCategory != null -> {
                selectedVideoFolder = null
                selectedAudioFolder = null
                selectedPlaylistId = null
                openCategory = null
                searchOpen = false
                searchQuery = ""
            }
        }
    }

    val interceptBackForCategory = isActive &&
        openCategory != null &&
        ArkMediaViewer.current == null &&
        (
            initialCategory == null ||
                openCategory != initialCategory ||
                searchOpen ||
                (openCategory == LocalMediaTab.VIDEOS && selectedVideoFolder != null && LocalMediaUtils.groupByFolder(filteredVideos).any { it.key == selectedVideoFolder }) ||
                (openCategory == LocalMediaTab.AUDIO && ((selectedAudioFolder != null && LocalMediaUtils.groupByFolder(filteredAudio).any { it.key == selectedAudioFolder }) || (selectedPlaylistId != null && playlists.any { it.id == selectedPlaylistId })))
            )
    BackHandler(enabled = interceptBackForCategory) {
        navigateBackInsideCategory()
    }


    val showMiniAudio = shouldShowMiniAudioInLocalMedia(audioState)
    val contentBottomPadding = PaddingValues(
        start = 16.dp,
        end = 16.dp,
        top = 12.dp,
        bottom = if (showMiniAudio) 104.dp else 24.dp,
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(cs.surface),
    ) {
        AnimatedContent(
            targetState = openCategory,
            transitionSpec = {
                if (targetState != null && initialState == null) {
                    (slideInHorizontally(motion.defaultSpatialSpec()) { it / 4 } + fadeIn(motion.defaultEffectsSpec())) togetherWith
                        (slideOutHorizontally(motion.fastSpatialSpec()) { -it / 6 } + fadeOut(motion.fastEffectsSpec()))
                } else {
                    (slideInHorizontally(motion.defaultSpatialSpec()) { -it / 6 } + fadeIn(motion.defaultEffectsSpec())) togetherWith
                        (slideOutHorizontally(motion.fastSpatialSpec()) { it / 4 } + fadeOut(motion.fastEffectsSpec()))
                }
            },
            label = "localMediaCategoryTransition",
            modifier = Modifier.fillMaxSize(),
        ) { category ->
            if (category == null) {
                LocalMediaHubScreen(
                    videoCount = snapshot.videos.size,
                    audioCount = snapshot.audio.size,
                    photoCount = snapshot.photos.size,
                    scanning = scanning,
                    bottomInsetPadding = if (showMiniAudio) 104.dp else 24.dp,
                    onBack = onBack,
                    onOpenFolders = { showFoldersSheet = true },
                    onOpenCategory = { selected ->
                        searchOpen = false
                        searchQuery = ""
                        openCategory = selected
                    },
                )
            } else {
                val screenTitle = when (category) {
                    LocalMediaTab.VIDEOS -> if (initialCategory == LocalMediaTab.VIDEOS) "Local video".t else "Videos".t
                    LocalMediaTab.AUDIO -> "Audio".t
                    LocalMediaTab.PHOTOS -> "Photos".t
                }
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(cs.surface)
                        .statusBarsPadding(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 4.dp),
                    ) {
                        IconButton(
                            onClick = ::navigateBackInsideCategory,
                            modifier = Modifier.testTag("screen_back_button"),
                        ) {
                            MIcon(Sym.ArrowBack, "Back".t)
                        }
                        Text(
                            text = screenTitle,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 4.dp, end = 8.dp)
                                .semantics { heading() },
                        )
                        if (scanning) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(48.dp)) {
                                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                            }
                        } else {
                            IconButton(
                                onClick = { refreshTick++ },
                                modifier = Modifier.testTag("local_media_refresh_button"),
                            ) { MIcon(Sym.Refresh, "Refresh".t) }
                        }
                        IconButton(
                            onClick = {
                                searchOpen = !searchOpen
                                if (!searchOpen) searchQuery = ""
                            },
                            modifier = Modifier.testTag("local_media_search_toggle"),
                        ) { MIcon(if (searchOpen) Sym.Close else Sym.Search, if (searchOpen) "Close".t else "Search".t) }
                        IconButton(
                            onClick = { showFoldersSheet = true },
                            modifier = Modifier.testTag("local_media_folders_button"),
                        ) { MIcon(Sym.FolderOpen, "Linked folders".t) }
                    }

                    AnimatedVisibility(visible = searchOpen) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            shape = CircleShape,
                            placeholder = { Text("Search media…".t) },
                            leadingIcon = { MIcon(Sym.Search, null) },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        MIcon(Sym.Close, "Clear".t)
                                    }
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                                .testTag("local_media_search_input"),
                        )
                    }

                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        when (category) {
                            LocalMediaTab.VIDEOS -> VideosTabContent(
                                entries = filteredVideos,
                                videoView = videoView,
                                sort = sort,
                                selectedFolderKey = selectedVideoFolder,
                                favoriteUris = favoriteUris,
                                bottomPadding = contentBottomPadding,
                                onToggleVideoView = {
                                    videoView = it
                                    PlayerPrefs.setLocalMediaVideoView(ctx, it)
                                },
                                onSelectSort = {
                                    sort = it
                                    PlayerPrefs.setLocalMediaSort(ctx, it)
                                },
                                onSelectFolder = { selectedVideoFolder = it },
                                onOpenQuickPicker = { videoPicker.launch(arrayOf("video/*")) },
                                onOpenAddFolder = { showFoldersSheet = true },
                                onToggleFavorite = { uri ->
                                    PlayerPrefs.toggleFavorite(ctx, uri)
                                    favoriteUris = PlayerPrefs.getFavorites(ctx)
                                },
                                onRename = { entryToRename = it },
                                onDelete = { entryToDelete = it },
                                onPlayVideo = { queue, index ->
                                    ArkMediaViewer.open(
                                        MediaViewerRequest(
                                            kind = MediaViewerKind.VIDEO,
                                            items = queue.map { it.item },
                                            startIndex = index,
                                        ),
                                    )
                                },
                            )

                            LocalMediaTab.AUDIO -> AudioTabContent(
                                entries = filteredAudio,
                                audioSection = audioSection,
                                sort = sort,
                                playlists = playlists,
                                favoriteUris = favoriteUris,
                                currentAudioUri = if (audioState.isActive) audioState.currentItem?.uri else null,
                                selectedFolderKey = selectedAudioFolder,
                                selectedPlaylistId = selectedPlaylistId,
                                bottomPadding = contentBottomPadding,
                                onSelectSection = {
                                    audioSection = it
                                    PlayerPrefs.setLocalMediaAudioSection(ctx, it)
                                },
                                onSelectSort = {
                                    sort = it
                                    PlayerPrefs.setLocalMediaSort(ctx, it)
                                },
                                onSelectFolder = { selectedAudioFolder = it },
                                onSelectPlaylist = { selectedPlaylistId = it },
                                onOpenQuickPicker = { audioPicker.launch(arrayOf("audio/*")) },
                                onOpenAddFolder = { showFoldersSheet = true },
                                onCreatePlaylist = { showCreatePlaylist = true },
                                onRenamePlaylist = { playlistToRename = it },
                                onDeletePlaylist = { playlistToDelete = it },
                                onRemoveFromPlaylist = { plId, uri ->
                                    PlayerPrefs.removeTrackFromPlaylist(ctx, plId, uri)
                                    playlists = PlayerPrefs.getPlaylists(ctx)
                                },
                                onRequestAddToPlaylist = { uri -> addToPlaylistUri = uri },
                                onToggleFavorite = { uri ->
                                    PlayerPrefs.toggleFavorite(ctx, uri)
                                    favoriteUris = PlayerPrefs.getFavorites(ctx)
                                    ArkAudioHub.reloadFromPrefsIfActive(ctx)
                                },
                                onRename = { entryToRename = it },
                                onDelete = { entryToDelete = it },
                                onPlayQueue = { queue, index ->
                                    ArkMediaViewer.open(
                                        MediaViewerRequest(
                                            kind = MediaViewerKind.AUDIO,
                                            items = queue.map { it.item },
                                            startIndex = index,
                                            audioOrigin = AudioPlaybackOrigin.LOCAL_MEDIA,
                                        ),
                                    )
                                },
                            )

                            LocalMediaTab.PHOTOS -> PhotosTabContent(
                                entries = filteredPhotos,
                                sort = sort,
                                bottomPadding = contentBottomPadding,
                                onSelectSort = {
                                    sort = it
                                    PlayerPrefs.setLocalMediaSort(ctx, it)
                                },
                                onOpenQuickPicker = {
                                    imagePicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                    )
                                },
                                onOpenAddFolder = { showFoldersSheet = true },
                                onRename = { entryToRename = it },
                                onDelete = { entryToDelete = it },
                                onOpenPhoto = { queue, index ->
                                    ArkMediaViewer.open(
                                        MediaViewerRequest(
                                            kind = MediaViewerKind.IMAGE,
                                            items = queue.map { it.item },
                                            startIndex = index,
                                        ),
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }

        if (showMiniAudio) {
            MiniAudioPlayerBar(
                onExpand = { ArkMediaViewer.reopenAudioPlayer() },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
            )
        }
    }

    if (showFoldersSheet) {
        LinkedFoldersSheet(
            folders = linkedFolders,
            folderCounts = snapshot.folderCounts,
            downloadsCount = snapshot.folderCounts[LocalMediaUtils.DOWNLOADS_FOLDER_KEY] ?: 0,
            onDismiss = { showFoldersSheet = false },
            onAddFolder = { folderPicker.launch(null) },
            onRemoveFolder = { folder ->
                LocalMediaStore.removeFolder(ctx, folder.uri)
                linkedFolders = LocalMediaStore.getLinkedFolders(ctx)
                if (selectedVideoFolder?.startsWith(folder.uri) == true) selectedVideoFolder = null
                if (selectedAudioFolder?.startsWith(folder.uri) == true) selectedAudioFolder = null
                refreshTick++
            },
        )
    }

    if (showCreatePlaylist) {
        CreatePlaylistDialog(
            onDismiss = { showCreatePlaylist = false },
            onCreate = { name ->
                val initial = addToPlaylistUri?.let { listOf(it) } ?: emptyList()
                PlayerPrefs.createPlaylist(ctx, name, initial)
                playlists = PlayerPrefs.getPlaylists(ctx)
                addToPlaylistUri = null
                showCreatePlaylist = false
            },
        )
    }

    addToPlaylistUri?.let { targetUri ->
        if (!showCreatePlaylist) {
            AddToPlaylistDialog(
                playlists = playlists,
                trackUri = targetUri,
                onDismiss = { addToPlaylistUri = null },
                onSelect = { pl ->
                    PlayerPrefs.addTrackToPlaylist(ctx, pl.id, targetUri)
                    playlists = PlayerPrefs.getPlaylists(ctx)
                    addToPlaylistUri = null
                    Browser.host?.snack("Added to %s".t(pl.name))
                },
                onCreateNew = { showCreatePlaylist = true },
            )
        }
    }

    playlistToDelete?.let { pl ->
        AlertDialog(
            onDismissRequest = { playlistToDelete = null },
            title = { Text("Delete playlist?".t) },
            text = { Text("Remove \"%s\" from your playlists?".t(pl.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        PlayerPrefs.deletePlaylist(ctx, pl.id)
                        if (selectedPlaylistId == pl.id) selectedPlaylistId = null
                        playlists = PlayerPrefs.getPlaylists(ctx)
                        playlistToDelete = null
                    },
                ) { Text("Delete".t, color = cs.error) }
            },
            dismissButton = {
                TextButton(onClick = { playlistToDelete = null }) { Text("Cancel".t) }
            },
        )
    }

    playlistToRename?.let { pl ->
        RenamePlaylistDialog(
            initialName = pl.name,
            onDismiss = { playlistToRename = null },
            onSave = { newName ->
                PlayerPrefs.renamePlaylist(ctx, pl.id, newName)
                playlists = PlayerPrefs.getPlaylists(ctx)
                playlistToRename = null
            },
        )
    }

    entryToRename?.let { target ->
        RenameMediaEntryDialog(
            initialName = target.item.name,
            onDismiss = { entryToRename = null },
            onSave = { newName ->
                entryToRename = null
                renameScope.launch {
                    when (val result = LocalMediaActions.renameEntry(ctx, target, newName)) {
                        is LocalMediaRenameResult.Renamed -> {
                            snapshot = LocalMediaUtils.replaceSnapshotEntryUri(
                                snapshot = snapshot,
                                oldUri = result.oldUri,
                                newUri = result.newUri,
                                newName = result.newName,
                            )
                            playlists = PlayerPrefs.getPlaylists(ctx)
                            favoriteUris = PlayerPrefs.getFavorites(ctx)
                            refreshTick++
                            Browser.host?.snack("Renamed to %s".t(result.newName))
                        }
                        LocalMediaRenameResult.NoChange -> Unit
                        LocalMediaRenameResult.Failed -> {
                            val msg = if (!target.isDownload) {
                                "Couldn't rename. Re-add this folder to allow file changes.".t
                            } else {
                                "Couldn't rename file".t
                            }
                            Browser.host?.snack(msg)
                        }
                    }
                }
            },
        )
    }

    entryToDelete?.let { target ->
        DeleteMediaConfirmDialog(
            fileName = target.item.name,
            kind = target.kind,
            onDismiss = { entryToDelete = null },
            onConfirm = {
                entryToDelete = null
                renameScope.launch {
                    val deleted = LocalMediaActions.deleteEntry(ctx, target)
                    if (deleted) {
                        val uri = target.item.uri
                        snapshot = LocalMediaUtils.removeSnapshotEntryUri(snapshot, uri)
                        playlists = PlayerPrefs.getPlaylists(ctx)
                        favoriteUris = PlayerPrefs.getFavorites(ctx)
                        ArkAudioHub.removeUriFromQueue(uri)
                        ArkVideoHub.removeUriFromQueue(uri)
                        refreshTick++
                        Browser.host?.snack("File deleted".t)
                    } else {
                        Browser.host?.snack(LocalMediaActions.deleteFailureMessage(target.isDownload).t)
                    }
                }
            },
        )
    }
}

@Composable
private fun LocalMediaHubScreen(
    videoCount: Int,
    audioCount: Int,
    photoCount: Int,
    scanning: Boolean,
    bottomInsetPadding: androidx.compose.ui.unit.Dp,
    onBack: () -> Unit,
    onOpenFolders: () -> Unit,
    onOpenCategory: (LocalMediaTab) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    FullScreen(
        title = "Local media".t,
        onBack = onBack,
        actions = {
            if (scanning) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(48.dp)) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                }
            }
            IconButton(
                onClick = onOpenFolders,
                modifier = Modifier.testTag("local_media_hub_folders_button"),
            ) {
                MIcon(Sym.FolderOpen, "Linked folders".t)
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = bottomInsetPadding),
        ) {
            Text(
                text = "Play videos, audio, or photos directly from your device without extra permissions.".t,
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
            Spacer(Modifier.height(14.dp))
            val expressive = dev.vis.ark.ui.isExpressivePalette()
            val (videoBadgeBg, videoBadgeFg) = dev.vis.ark.ui.expressiveBadgeColors(cs, slot = 0, expressive = expressive)
            LocalMediaHubCard(
                title = "Videos".t,
                subtitle = if (videoCount > 0) {
                    "%s files".t(videoCount) + " · " + "MP4, MKV, WebM, MOV & more".t
                } else {
                    "MP4, MKV, WebM, MOV & more — gestures, subtitles, PiP".t
                },
                shape = segmentShape(0, 3),
                badgeShape = MaterialShapes.Cookie9Sided.toShape(),
                badgeColor = videoBadgeBg,
                iconContent = {
                    Icon(PlayerIcons.Movie, null, tint = videoBadgeFg, modifier = Modifier.size(26.dp))
                },
                testTag = "local_media_card_videos",
                onClick = { onOpenCategory(LocalMediaTab.VIDEOS) },
            )
            Spacer(Modifier.height(2.dp))
            val (audioBadgeBg, audioBadgeFg) = dev.vis.ark.ui.expressiveBadgeColors(cs, slot = 1, expressive = expressive)
            LocalMediaHubCard(
                title = "Audio".t,
                subtitle = if (audioCount > 0) {
                    "${"%s files".t(audioCount)} · MP3, M4A, FLAC, WAV, OPUS"
                } else {
                    "MP3, M4A, FLAC, WAV, OPUS — EQ, sleep timer, queue".t
                },
                shape = segmentShape(1, 3),
                badgeShape = MaterialShapes.Clover4Leaf.toShape(),
                badgeColor = audioBadgeBg,
                iconContent = {
                    Icon(PlayerIcons.MusicNote, null, tint = audioBadgeFg, modifier = Modifier.size(26.dp))
                },
                testTag = "local_media_card_audio",
                onClick = { onOpenCategory(LocalMediaTab.AUDIO) },
            )
            Spacer(Modifier.height(2.dp))
            val (photoBadgeBg, photoBadgeFg) = dev.vis.ark.ui.expressiveBadgeColors(cs, slot = 2, expressive = expressive)
            LocalMediaHubCard(
                title = "Photos".t,
                subtitle = if (photoCount > 0) {
                    "%s files".t(photoCount) + " · " + "Zoom, pan, rotate & EXIF".t
                } else {
                    "Zoom, pan, rotate, swipe gallery & EXIF inspector".t
                },
                shape = segmentShape(2, 3),
                badgeShape = MaterialShapes.Sunny.toShape(),
                badgeColor = photoBadgeBg,
                iconContent = {
                    MIcon(Sym.Image, null, Modifier.size(26.dp), tint = photoBadgeFg)
                },
                testTag = "local_media_card_photos",
                onClick = { onOpenCategory(LocalMediaTab.PHOTOS) },
            )
        }
    }
}

@Composable
private fun LocalMediaHubCard(
    title: String,
    subtitle: String,
    shape: Shape,
    badgeShape: Shape,
    badgeColor: Color,
    iconContent: @Composable () -> Unit,
    testTag: String,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = shape,
        color = cs.surfaceContainerHighest,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 96.dp)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(56.dp)
                    .clip(badgeShape)
                    .background(badgeColor),
            ) {
                iconContent()
            }
            Spacer(Modifier.width(18.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.dp))
            MIcon(
                Sym.ArrowForward,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = cs.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LinkedFoldersSheet(
    folders: List<LocalMediaFolder>,
    folderCounts: Map<String, Int>,
    downloadsCount: Int,
    onDismiss: () -> Unit,
    onAddFolder: () -> Unit,
    onRemoveFolder: (LocalMediaFolder) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    ArkModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            Text(
                "Linked folders".t,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "Choose device folders once to browse videos, audio, and photos with zero broad storage permissions.".t,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))

            // Built-in Ark Downloads entry (always available)
            Surface(
                shape = segmentShape(0, folders.size + 1),
                color = cs.surfaceContainerHigh.glassy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    MIcon(Sym.Download, null, Modifier.size(22.dp), tint = cs.primary)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Ark Downloads".t, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            "%s files".t(downloadsCount) + " · " + "Built-in".t,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            }

            if (folders.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                LazyColumn(
                    modifier = Modifier.heightIn(max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    itemsIndexed(folders, key = { _, f -> f.uri }) { i, folder ->
                        Surface(
                            shape = segmentShape(i + 1, folders.size + 1),
                            color = cs.surfaceContainerHigh.glassy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                            ) {
                                MIcon(Sym.FolderOpen, null, Modifier.size(22.dp), tint = cs.secondary)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(folder.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("%s files".t(folderCounts[folder.uri] ?: 0), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                                }
                                IconButton(
                                    onClick = { onRemoveFolder(folder) },
                                    modifier = Modifier.testTag("remove_linked_folder_${i}"),
                                ) {
                                    MIcon(Sym.Delete, "Remove".t, tint = cs.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onAddFolder,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("local_media_add_folder_button"),
            ) {
                MIcon(Sym.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Add folder".t)
            }
        }
    }
}

@Composable
private fun CreatePlaylistDialog(
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New playlist".t) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                shape = CircleShape,
                placeholder = { Text("Playlist name".t) },
                modifier = Modifier.fillMaxWidth().testTag("playlist_name_input"),
            )
        },
        confirmButton = {
            Button(
                onClick = { onCreate(name) },
                enabled = name.trim().isNotEmpty(),
                modifier = Modifier.testTag("playlist_create_confirm"),
            ) { Text("Create".t) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel".t) }
        },
    )
}

@Composable
private fun RenamePlaylistDialog(
    initialName: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var name by rememberSaveable(initialName) { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename playlist".t) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                shape = CircleShape,
                placeholder = { Text("Playlist name".t) },
                modifier = Modifier.fillMaxWidth().testTag("playlist_rename_input"),
            )
        },
        confirmButton = {
            Button(
                onClick = { onSave(name) },
                enabled = name.trim().isNotEmpty() && name.trim() != initialName.trim(),
                modifier = Modifier.testTag("playlist_rename_confirm"),
            ) { Text("Save".t) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel".t) }
        },
    )
}

@Composable
private fun RenameMediaEntryDialog(
    initialName: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var name by rememberSaveable(initialName) { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename file".t) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    shape = CircleShape,
                    placeholder = { Text("File name".t) },
                    modifier = Modifier.fillMaxWidth().testTag("local_media_rename_input"),
                )
                Text(
                    "The original file extension is kept automatically if omitted.".t,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(name) },
                enabled = name.trim().isNotEmpty() && name.trim() != initialName.trim(),
                modifier = Modifier.testTag("local_media_rename_confirm"),
            ) { Text("Save".t) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel".t) }
        },
    )
}

@Composable
private fun AddToPlaylistDialog(
    playlists: List<LocalMediaPlaylist>,
    trackUri: String,
    onDismiss: () -> Unit,
    onSelect: (LocalMediaPlaylist) -> Unit,
    onCreateNew: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to playlist".t) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (playlists.isEmpty()) {
                    Text(
                        "No playlists yet. Create one below.".t,
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )
                } else {
                    playlists.forEachIndexed { i, pl ->
                        val alreadyIn = trackUri in pl.uris
                        Surface(
                            onClick = { if (!alreadyIn) onSelect(pl) },
                            shape = segmentShape(i, playlists.size),
                            color = cs.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            ) {
                                Text(
                                    pl.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (alreadyIn) {
                                    MIcon(Sym.Check, null, Modifier.size(18.dp), tint = cs.primary)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onCreateNew) { Text("New playlist".t) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel".t) }
        },
    )
}
