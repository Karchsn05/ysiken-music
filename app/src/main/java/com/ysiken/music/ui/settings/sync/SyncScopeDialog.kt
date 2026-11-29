package com.ysiken.music.ui.settings.sync

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ysiken.music.R
import com.ysiken.music.data.sync.SyncScope
import com.ysiken.music.ui.components.GlassColors
import com.ysiken.music.ui.components.GlassDialog
import com.ysiken.music.ui.components.GlassDialogHeader
import com.ysiken.music.ui.components.GlassDialogPanel

private val ShieldGreen = Color(0xFF5DD9A1)

/**
 * Faz 5b — ZORUNLU onay ve kapsam seçimi penceresi.
 *
 * "Şimdi Eşitle" veya hesap bağlandığında doğrudan ağa çıkılmaz: önce bu
 * pencere açılır. Varsayılanlar [SettingsRepository]'de saklanan son seçimdir
 * (ilk açılışta üçü de seçili). En az bir kutu seçili değilse başlatma pasiftir.
 */
@Composable
fun SyncScopeDialog(
    initialScope: SyncScope,
    onDismiss: () -> Unit,
    onStart: (SyncScope) -> Unit,
) {
    var liked by rememberSaveable(initialScope) {
        mutableStateOf(initialScope.syncLikedSongs)
    }
    var artists by rememberSaveable(initialScope) {
        mutableStateOf(initialScope.syncArtists)
    }
    var playlists by rememberSaveable(initialScope) {
        mutableStateOf(initialScope.syncPlaylists)
    }
    val selectedScope = SyncScope(
        syncLikedSongs = liked,
        syncArtists = artists,
        syncPlaylists = playlists,
    )

    GlassDialog(onDismiss = onDismiss) { requestClose ->
        GlassDialogPanel(
            modifier = Modifier
                .padding(horizontal = 18.dp)
                .widthIn(max = 440.dp)
                .fillMaxWidth()
                .heightIn(max = 640.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            GlassDialogHeader(
                title = stringResource(R.string.yt_sync_title),
                onClose = requestClose,
            )

            Text(
                text = stringResource(R.string.yt_sync_description),
                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                color = Color.White.copy(alpha = 0.70f),
                modifier = Modifier.padding(top = 4.dp, bottom = 14.dp),
            )

            ScopeCheckboxRow(
                label = stringResource(R.string.yt_sync_liked_label),
                description = stringResource(R.string.yt_sync_liked_desc),
                checked = liked,
                onCheckedChange = { liked = it },
            )
            ScopeCheckboxRow(
                label = stringResource(R.string.yt_sync_artists_label),
                description = stringResource(R.string.yt_sync_artists_desc),
                checked = artists,
                onCheckedChange = { artists = it },
            )
            ScopeCheckboxRow(
                label = stringResource(R.string.yt_sync_playlists_label),
                description = stringResource(R.string.yt_sync_playlists_desc),
                checked = playlists,
                onCheckedChange = { playlists = it },
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(ShieldGreen.copy(alpha = 0.10f))
                    .border(1.dp, ShieldGreen.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 11.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Filled.Security,
                    contentDescription = null,
                    tint = ShieldGreen,
                    modifier = Modifier
                        .padding(end = 10.dp)
                        .size(20.dp),
                )
                Text(
                    text = stringResource(R.string.yt_sync_safety_note),
                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 17.sp),
                    color = Color.White.copy(alpha = 0.80f),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 22.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(14.dp))
                        .background(GlassColors.White08)
                        .clickable(onClick = requestClose)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.yt_sync_cancel),
                        style = MaterialTheme.typography.labelLarge,
                        color = GlassColors.White85,
                        maxLines = 1,
                    )
                }

                val enabled = selectedScope.hasSelection
                val startBg = if (enabled) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.26f)
                } else {
                    GlassColors.White05
                }
                val startBorder = if (enabled) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.70f)
                } else {
                    GlassColors.White14
                }
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(14.dp))
                        .background(startBg)
                        .border(1.dp, startBorder, RoundedCornerShape(14.dp))
                        .clickable(enabled = enabled) {
                            if (enabled) onStart(selectedScope)
                        }
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.yt_sync_start),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = if (enabled) Color.White else GlassColors.White40,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun ScopeCheckboxRow(
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        val boxColor = if (checked) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.24f)
        } else {
            GlassColors.White08
        }
        val borderColor = if (checked) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.80f)
        } else {
            GlassColors.White25
        }
        Box(
            modifier = Modifier
                .padding(top = 1.dp, end = 12.dp)
                .size(22.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(boxColor)
                .border(1.dp, borderColor, RoundedCornerShape(7.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 17.sp),
                color = Color.White.copy(alpha = 0.58f),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
    Spacer(Modifier.height(2.dp))
}
