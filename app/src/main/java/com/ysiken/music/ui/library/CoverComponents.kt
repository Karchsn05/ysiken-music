package com.ysiken.music.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.ysiken.music.core.database.SongEntity
import com.ysiken.music.core.network.parser.lowResThumbnail
import java.io.File

/**
 * SongItem ile aynı öncelik: yerel indirilmiş thumb dosyası → localCoverPath → uzak thumbnail.
 */
fun coverThumbModel(localThumbPath: String?, thumbnail: String, localCoverPath: String? = null): Any? = when {
    !localThumbPath.isNullOrBlank() -> localThumbPath
    !localCoverPath.isNullOrBlank() -> localCoverPath
    thumbnail.isNotBlank() -> lowResThumbnail(thumbnail)
    else -> null
}

fun SongEntity.coverThumbModel(): Any? = coverThumbModel(localThumbPath, thumbnail, localCoverPath)

/**
 * Tek mozaik hücresi: görsel varsa kırpılmış thumbnail, yoksa nota rozeti.
 */
@Composable
fun PlaylistCoverCell(model: Any?, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.background(Color(0xFF1E1E1E)),
        contentAlignment = Alignment.Center,
    ) {
        if (model != null) {
            val context = androidx.compose.ui.platform.LocalContext.current
            val isLowSpec = com.ysiken.music.core.util.DevicePerformanceManager.rememberIsLowSpecDevice()
            val request = androidx.compose.runtime.remember(model, isLowSpec) {
                coil.request.ImageRequest.Builder(context)
                    .data(model)
                    .size(if (isLowSpec) 96 else 128)
                    .bitmapConfig(if (isLowSpec) android.graphics.Bitmap.Config.RGB_565 else android.graphics.Bitmap.Config.HARDWARE)
                    .allowHardware(!isLowSpec)
                    .crossfade(false)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                Icons.Filled.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * Otomatik kapak mozaiği: 1 şarkı ise tek kare, 2-4 ise 2x2 mozaik, boşsa nota ikonu.
 */
@Composable
fun PlaylistCoverMosaic(
    models: List<Any?>,
    modifier: Modifier = Modifier,
) {
    val slice = models.take(4)
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        when {
            slice.isEmpty() -> {
                PlaylistCoverCell(model = null, modifier = Modifier.fillMaxSize())
            }
            slice.size == 1 -> {
                PlaylistCoverCell(model = slice.first(), modifier = Modifier.fillMaxSize())
            }
            else -> {
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.weight(1f)) {
                        PlaylistCoverCell(slice.getOrNull(0), Modifier.weight(1f).fillMaxHeight())
                        PlaylistCoverCell(slice.getOrNull(1), Modifier.weight(1f).fillMaxHeight())
                    }
                    Row(Modifier.weight(1f)) {
                        PlaylistCoverCell(slice.getOrNull(2), Modifier.weight(1f).fillMaxHeight())
                        PlaylistCoverCell(slice.getOrNull(3), Modifier.weight(1f).fillMaxHeight())
                    }
                }
            }
        }
    }
}
