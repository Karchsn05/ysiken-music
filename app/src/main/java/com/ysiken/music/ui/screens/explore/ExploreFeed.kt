package com.ysiken.music.ui.screens.explore

import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import com.ysiken.music.R
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.ysiken.music.domain.model.Song
import com.ysiken.music.ui.cover.coverModel
import com.ysiken.music.ui.cover.rememberBrandLogoCoverPainter

// 120Hz VSYNC Motion Fluidity: Hoisted static shapes (prevents per-frame allocation churn)
private val ExploreCardShape = RoundedCornerShape(12.dp)
private val ExploreThumbShape = RoundedCornerShape(8.dp)
private val ExploreChipShape = RoundedCornerShape(16.dp)

@Composable
fun ExploreFeed(
    songs: List<Song>,
    onSongClick: (Song) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val distinctSongs = remember(songs) { songs.distinctBy { it.videoId } }
    LazyColumn(
        modifier = modifier,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(distinctSongs, key = { it.videoId }) { song ->
            ExploreFeedItem(
                song = song,
                onClick = { onSongClick(song) },
            )
        }
    }
}

@Composable
fun ExploreFeedItem(
    song: Song,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val itemRipple = remember { ripple(bounded = true) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(ExploreCardShape)
            .background(Color.White.copy(alpha = 0.05f))
            .clickable(
                interactionSource = interactionSource,
                indication = itemRipple,
                onClick = onClick,
            )
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val context = LocalContext.current
        val isLowSpec = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
        val coverModel = remember(song.videoId, song.localThumbPath, song.localCoverPath, song.thumbnailHigh, song.thumbnail) {
            song.coverModel(preferHighRes = false)
        }
        val thumbRequest = remember(coverModel, context, isLowSpec) {
            coverModel?.let { model ->
                coil.request.ImageRequest.Builder(context)
                    .data(model)
                    .size(if (isLowSpec) 96 else 144, if (isLowSpec) 96 else 144)
                    .bitmapConfig(if (isLowSpec) android.graphics.Bitmap.Config.RGB_565 else android.graphics.Bitmap.Config.HARDWARE)
                    .allowHardware(!isLowSpec)
                    .crossfade(false)
                    .memoryCachePolicy(coil.request.CachePolicy.ENABLED)
                    .diskCachePolicy(coil.request.CachePolicy.ENABLED)
                    .build()
            }
        }
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(ExploreThumbShape),
            contentAlignment = Alignment.Center,
        ) {
            if (thumbRequest == null) {
                com.ysiken.music.ui.cover.SongCover(
                    title = song.title,
                    artist = song.artist,
                    modifier = Modifier.fillMaxSize(),
                    cornerRadius = 8.dp,
                )
            } else {
                val brandLogoPainter = rememberBrandLogoCoverPainter()
                AsyncImage(
                    model = thumbRequest,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    error = brandLogoPainter,
                    fallback = brandLogoPainter,
                    modifier = Modifier.size(48.dp),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = song.artist,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.70f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
