package com.ysiken.music.ui.library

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ysiken.music.data.importer.ImportProgress
import com.ysiken.music.ui.components.GlassDialog
import com.ysiken.music.ui.components.GlassDialogHeader
import com.ysiken.music.ui.components.GlassDialogPanel
import com.ysiken.music.ui.components.GlassTextField

/**
 * Paste-a-link import dialog: URL entry while idle, live progress while working,
 * summary (with open action) when done, error message with retry when failed.
 *
 * WorkingDialog iptal EDİLMEZ: "Arka Planda Sürdür" yalnız diyalogu kapatır,
 * import PlaylistImporter'ın uygulama-özgü StateFlow'unda akmaya devam eder
 * (terminal duruma — Done/Error — ulaşınca LibraryScreen diyalogu yeniden açar).
 *
 * REV9/P1-5 + P2-9: 4 × M3 AlertDialog TEK cam dile indirildi — hepsi ORTAK
 * GlassDialog kabuğunda (fadeIn+scaleIn açılış, fade çıkış) 320dp
 * GlassDialogPanel içinde çizilir; WorkingDialog'un hibrit tek-GlassSurface
 * butonu kaldırıldı (pencerenin kendisi zaten cam). Tek-form birleştirme
 * yapılmadı (lead kararı: minimum kabuk+animasyon yeterli).
 */
@Composable
fun ImportPlaylistDialog(
    progress: ImportProgress,
    onImport: (String) -> Unit,
    onDismiss: () -> Unit,
    onOpenPlaylist: (Long) -> Unit,
    onContinueInBackground: () -> Unit = {},
    glassTint: Color = Color.Unspecified,
) {
    when (progress) {
        is ImportProgress.Idle -> UrlEntryDialog(onImport, onDismiss, glassTint)

        is ImportProgress.Detecting,
        is ImportProgress.Fetching,
        is ImportProgress.Matching,
        is ImportProgress.Saving -> WorkingDialog(progress, onContinueInBackground, glassTint)

        is ImportProgress.Done -> DoneDialog(progress, onDismiss, onOpenPlaylist, glassTint)

        is ImportProgress.Error -> ErrorDialog(progress, onDismiss, glassTint)
    }
}

@Composable
private fun UrlEntryDialog(
    onImport: (String) -> Unit,
    onDismiss: () -> Unit,
    glassTint: Color = Color.Unspecified,
) {
    var url by remember { mutableStateOf("") }
    GlassDialog(onDismiss = onDismiss) { requestClose ->
        GlassDialogPanel(
            glassTint = glassTint,
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .widthIn(max = 400.dp)
                .fillMaxWidth(),
        ) {
            GlassDialogHeader(
                title = "Çalma Listesi İçe Aktar",
                onClose = requestClose,
            )
            Text(
                "Spotify, YouTube Music, Deezer veya Apple Music çalma listesi bağlantısını yapıştır.",
                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                color = Color.White.copy(alpha = 0.70f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                softWrap = true,
            )
            GlassTextField(
                value = url,
                onValueChange = { url = it },
                placeholder = "https://…",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 22.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .clickable(onClick = requestClose)
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                ) {
                    Text(
                        "İptal",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White.copy(alpha = 0.85f),
                        maxLines = 1,
                    )
                }
                val enabled = url.isNotBlank()
                val primaryColor = if (glassTint != Color.Unspecified && glassTint != Color.Transparent) {
                    glassTint
                } else {
                    MaterialTheme.colorScheme.primary
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (enabled) primaryColor.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.05f))
                        .border(
                            1.dp,
                            if (enabled) primaryColor.copy(alpha = 0.65f) else Color.White.copy(alpha = 0.12f),
                            RoundedCornerShape(14.dp),
                        )
                        .then(
                            if (enabled) {
                                Modifier.clickable {
                                    onImport(url.trim())
                                    requestClose()
                                }
                            } else Modifier,
                        )
                        .padding(horizontal = 18.dp, vertical = 9.dp),
                ) {
                    Text(
                        "İçe Aktar",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = if (enabled) primaryColor else Color.White.copy(alpha = 0.35f),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkingDialog(
    progress: ImportProgress,
    onContinueInBackground: () -> Unit,
    glassTint: Color = Color.Unspecified,
) {
    val (title, detail, fraction) = when (progress) {
        is ImportProgress.Detecting -> Triple("Bağlantı çözümleniyor…", null, null)
        is ImportProgress.Fetching -> Triple(
            "${progress.platform.label} listesi çekiliyor…",
            // FAZ 4 — canlı sayaç: YouTube continuation sayfaları geldikçe
            // "N / toplam şarkı aktarılıyor…" (toplam bilinmiyorsa yalnız N).
            when {
                progress.fetched <= 0 -> null
                progress.total != null && progress.total > 0 ->
                    "${progress.fetched} / ${progress.total} şarkı aktarılıyor…"
                else -> "${progress.fetched} şarkı aktarılıyor…"
            },
            if (progress.fetched > 0 && progress.total != null && progress.total > 0) {
                (progress.fetched.toFloat() / progress.total).coerceIn(0f, 1f)
            } else null,
        )
        is ImportProgress.Matching -> Triple(
            "\"${progress.playlistName}\" eşleştiriliyor",
            "${progress.completed}/${progress.total} işlendi · ${progress.matched} eşleşti · ${progress.currentTitle}",
            progress.fraction,
        )
        is ImportProgress.Saving -> Triple(
            "\"${progress.playlistName}\" kaydediliyor",
            "${progress.matched}/${progress.total} şarkı eklendi",
            null,
        )
        else -> Triple("", null, null)
    }
    GlassDialog(onDismiss = onContinueInBackground) { requestClose ->
        GlassDialogPanel(
            glassTint = glassTint,
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .widthIn(max = 400.dp)
                .fillMaxWidth(),
        ) {
            GlassDialogHeader(
                title = title,
                onClose = requestClose,
            )
            Spacer(Modifier.height(16.dp))
            LinearProgressIndicator(
                progress = { fraction ?: 0f },
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp)),
            )
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 19.sp),
                    color = Color.White.copy(alpha = 0.70f),
                    softWrap = true,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 22.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.10f))
                        .border(1.dp, Color.White.copy(alpha = 0.20f), RoundedCornerShape(14.dp))
                        .clickable(onClick = requestClose)
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                ) {
                    Text(
                        "Arka Planda Sürdür",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White.copy(alpha = 0.90f),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun DoneDialog(
    progress: ImportProgress.Done,
    onDismiss: () -> Unit,
    onOpenPlaylist: (Long) -> Unit,
    glassTint: Color = Color.Unspecified,
) {
    GlassDialog(onDismiss = onDismiss) { requestClose ->
        GlassDialogPanel(
            glassTint = glassTint,
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .widthIn(max = 400.dp)
                .fillMaxWidth(),
        ) {
            GlassDialogHeader(
                title = "İçe aktarma tamamlandı",
                onClose = requestClose,
            )
            Text(
                "\"${progress.playlistName}\" — ${progress.matched}/${progress.total} şarkı eşleştirildi (${progress.platform.label}).",
                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                color = Color.White.copy(alpha = 0.78f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                softWrap = true,
            )
            if (progress.failed > 0) {
                Text(
                    "Eşleşmeyen: " + progress.missing.take(5).joinToString(", ") +
                        if (progress.missing.size > 5) " +${progress.missing.size - 5}" else "",
                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                    color = Color.White.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    softWrap = true,
                )
            }
            progress.notice?.let { notice ->
                // FAZ 4 — kısmi içe aktarma uyarısı (ör. Spotify embed 100 sınırı).
                Text(
                    notice,
                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                    color = Color.White.copy(alpha = 0.72f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    softWrap = true,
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
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .clickable(onClick = requestClose)
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                ) {
                    Text(
                        "Kapat",
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White.copy(alpha = 0.85f),
                        maxLines = 1,
                    )
                }
                val primaryColor = if (glassTint != Color.Unspecified && glassTint != Color.Transparent) {
                    glassTint
                } else {
                    MaterialTheme.colorScheme.primary
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(primaryColor.copy(alpha = 0.25f))
                        .border(1.dp, primaryColor.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                        .clickable {
                            onOpenPlaylist(progress.playlistId)
                            requestClose()
                        }
                        .padding(horizontal = 18.dp, vertical = 9.dp),
                ) {
                    Text(
                        "Listeyi Aç",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = primaryColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun ErrorDialog(
    progress: ImportProgress.Error,
    onDismiss: () -> Unit,
    glassTint: Color = Color.Unspecified,
) {
    GlassDialog(onDismiss = onDismiss) { requestClose ->
        GlassDialogPanel(
            glassTint = glassTint,
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .widthIn(max = 400.dp)
                .fillMaxWidth(),
        ) {
            GlassDialogHeader(
                title = "İçe aktarma başarısız",
                onClose = requestClose,
            )
            Text(
                progress.message,
                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                color = Color.White.copy(alpha = 0.78f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                softWrap = true,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 22.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.error.copy(alpha = 0.22f))
                        .border(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                        .clickable(onClick = requestClose)
                        .padding(horizontal = 18.dp, vertical = 9.dp),
                ) {
                    Text(
                        "Tamam",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
