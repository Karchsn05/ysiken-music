package com.ysiken.music.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ysiken.music.core.common.toImmutableList
import com.ysiken.music.ui.AppViewModel
import com.ysiken.music.ui.navigation.BottomNavBar
import com.ysiken.music.ui.navigation.BottomTab
import com.ysiken.music.ui.navigation.Routes

private val BottomBarShape = androidx.compose.foundation.shape.RoundedCornerShape(32.dp)

@Composable
internal fun AnimatedBottomBar(
    backdrop: com.kyant.backdrop.Backdrop?,
    tintState: androidx.compose.runtime.State<Color>,
    currentRoute: String?,
    onTabSelect: (BottomTab) -> Unit,
) {
    com.ysiken.music.ui.components.GlassSurface(
        backdrop = backdrop,
        shape = BottomBarShape,
        tintProducer = { tintState.value },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 3.dp),
    ) {
        BottomNavBar(
            currentRoute = currentRoute,
            onTabSelect = onTabSelect,
        )
    }
}

@Composable
internal fun AppToastHost(
    appViewModel: AppViewModel,
    snackbarHostState: SnackbarHostState,
) {
    val toast by appViewModel.toast.collectAsStateWithLifecycle()
    LaunchedEffect(toast) {
        toast?.let {
            snackbarHostState.showSnackbar(it)
            appViewModel.consumeToast()
        }
    }
}

@Composable
internal fun NetworkBannerHost(
    appViewModel: AppViewModel,
    backdrop: com.kyant.backdrop.Backdrop?,
    targetGlassTint: Color,
) {
    val bannerState by appViewModel.networkBannerState.collectAsStateWithLifecycle()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(100f),
        contentAlignment = androidx.compose.ui.Alignment.TopCenter,
    ) {
        AnimatedVisibility(
            visible = bannerState != AppViewModel.NetworkBannerState.Hidden,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier
                .statusBarsPadding()
                .padding(top = 12.dp),
        ) {
            val (icon, iconTint, text) = when (bannerState) {
                AppViewModel.NetworkBannerState.OfflineForced ->
                    Triple(Icons.Filled.CloudOff, Color(0xFFFFB74D), "Çevrimdışı mod")
                AppViewModel.NetworkBannerState.OfflineAuto ->
                    Triple(Icons.Filled.CloudOff, Color(0xFFFF8A65), "Çevrimdışı mod")
                else ->
                    Triple(Icons.Filled.CloudDone, Color(0xFF81C784), "Bağlantı sağlandı")
            }

            GlassPill(
                backdrop = backdrop,
                tint = targetGlassTint,
                onClick = null,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
internal fun AppDialogsHost(
    appViewModel: AppViewModel,
    currentTabGraph: () -> String,
    navController: androidx.navigation.NavController,
) {
    val suggestionSong by appViewModel.jamController.songSuggestion.collectAsStateWithLifecycle()
    val jamState by appViewModel.jamController.state.collectAsStateWithLifecycle()
    val optionsSong by appViewModel.optionsSong.collectAsStateWithLifecycle()
    val likedIds by appViewModel.likedIds.collectAsStateWithLifecycle()
    val optionsDownloaded by appViewModel.optionsDownloaded.collectAsStateWithLifecycle()
    val isOptionsArtistFollowed by appViewModel.isOptionsArtistFollowed.collectAsStateWithLifecycle()
    val followConflict by appViewModel.followConflict.collectAsStateWithLifecycle()
    val playlists by appViewModel.playlists.collectAsStateWithLifecycle()
    var showPlaylistDialog by remember { mutableStateOf(false) }

    suggestionSong?.let { song ->
        val context = androidx.compose.ui.platform.LocalContext.current
        val hostName = jamState.hostName?.ifBlank { "DJ" } ?: "DJ"
        com.ysiken.music.ui.components.SongSuggestionSheet(
            song = song,
            hostName = hostName,
            onDismiss = appViewModel.jamController::dismissSongSuggestion,
            onRequestPlay = {
                appViewModel.jamController.requestPlay(song)
                android.widget.Toast.makeText(context, "İstek $hostName'a iletildi", android.widget.Toast.LENGTH_SHORT).show()
                appViewModel.jamController.dismissSongSuggestion()
            },
            onAddToQueue = {
                appViewModel.jamController.addToHostQueue(song)
                android.widget.Toast.makeText(context, "İstek $hostName'a iletildi", android.widget.Toast.LENGTH_SHORT).show()
                appViewModel.jamController.dismissSongSuggestion()
            },
        )
    }

    optionsSong?.let { song ->
        val context = androidx.compose.ui.platform.LocalContext.current
        val isLiked = likedIds.contains(song.videoId)
        OptionsSheet(
            song = song,
            isDownloaded = optionsDownloaded,
            isLiked = isLiked,
            artistFollowed = isOptionsArtistFollowed,
            guestMode = jamState.role == com.ysiken.music.data.jam.JamController.Role.GUEST,
            onDismiss = appViewModel::closeOptions,
            onToggleLike = { appViewModel.toggleLikeFromOptions(song) },
            onToggleArtistFollow = { appViewModel.toggleArtistFollow(song) },
            onHiFiSearch = {
                appViewModel.openHiFiForSong(song)
                navController.navigate(Routes.hifiIn(currentTabGraph()))
                appViewModel.closeOptions()
            },
            onJamShare = { appViewModel.shareViaJam(song) },
            onRadio = { appViewModel.startRadio(song) },
            onAction = { option ->
                when (option) {
                    SongOption.AddToQueue -> appViewModel.addToQueue(song)
                    SongOption.PlayNext -> appViewModel.playNext(song)
                    SongOption.AddToPlaylist -> showPlaylistDialog = true
                    SongOption.GoToArtist -> {
                        song.artistBrowseId?.let {
                            navController.navigate(Routes.browseIn(currentTabGraph(), it))
                        }
                        appViewModel.closeOptions()
                    }
                    SongOption.GoToAlbum -> {
                        song.albumId?.let {
                            navController.navigate(Routes.browseIn(currentTabGraph(), it))
                        }
                        appViewModel.closeOptions()
                    }
                    SongOption.Export -> appViewModel.export(song)
                    SongOption.Download -> appViewModel.download(song)
                    SongOption.DeleteDownload -> appViewModel.deleteDownload(song)
                    SongOption.Share -> appViewModel.share(song)
                    SongOption.RemoveLiked -> appViewModel.closeOptions()
                    SongOption.DislikeSong -> appViewModel.dislikeSong(song)
                    SongOption.DislikeArtist -> appViewModel.dislikeArtist(song.artist)
                    SongOption.JamSuggest -> {
                        appViewModel.jamController.requestPlay(song)
                        android.widget.Toast.makeText(context, "Şarkı ev sahibine önerildi", android.widget.Toast.LENGTH_SHORT).show()
                        appViewModel.closeOptions()
                    }
                    SongOption.JamAddToQueue -> {
                        appViewModel.jamController.addToHostQueue(song)
                        android.widget.Toast.makeText(context, "Şarkı Jam sırasına eklendi", android.widget.Toast.LENGTH_SHORT).show()
                        appViewModel.closeOptions()
                    }
                }
            },
        )
    }

    if (showPlaylistDialog) {
        optionsSong?.let { song ->
            AddToPlaylistDialog(
                playlists = playlists.toImmutableList(),
                onDismiss = { showPlaylistDialog = false },
                onCreateAndAdd = { name ->
                    appViewModel.addToNewPlaylist(song, name)
                    showPlaylistDialog = false
                },
                onSelect = { playlist ->
                    appViewModel.addToExistingPlaylist(playlist, song)
                    showPlaylistDialog = false
                },
            )
        }
    }

    followConflict?.let { conflict ->
        ArtistFollowConflictDialog(
            artistName = conflict.name,
            existing = conflict.existing.toImmutableList(),
            onKeepExisting = { appViewModel.resolveFollowConflict(false) },
            onMergeFollowNew = { appViewModel.resolveFollowConflict(true) },
        )
    }
}
