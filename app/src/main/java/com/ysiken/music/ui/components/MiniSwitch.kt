package com.ysiken.music.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * MİNİ SWITCH (Görev G, 2026-10-06 — REV9 E4'te ORTAK bileşene taşındı):
 * 36x20dp ray + 16dp topuz — M3 Switch'in 52x32dp varsayılanı kullanıcıya
 * "devasa" geliyordu. Durum animasyonu 150ms.
 *
 * Dokunma hedefi SAHİP SATIRDIR (satır onClick = toggle; Kitaplık menüsündeki
 * MenuRowSwitch ve Ayarlar SettingSwitchRow bu sözleşmeyle kullanır) — burada
 * clickable YOK, yalnız görsel.
 */
@Composable
fun MiniSwitch(checked: Boolean) {
    val trackColor = if (checked) {
        MaterialTheme.colorScheme.primary
    } else {
        Color.White.copy(alpha = 0.18f)
    }
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 18.dp else 2.dp,
        animationSpec = tween(150),
        label = "miniSwitchThumb",
    )
    Box(
        modifier = Modifier
            .size(width = 36.dp, height = 20.dp)
            .clip(CircleShape)
            .background(trackColor),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .padding(start = thumbOffset)
                .size(16.dp)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}
