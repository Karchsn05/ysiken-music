package com.ysiken.music.ui.components

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

private val DragItemShape = RoundedCornerShape(14.dp)

/**
 * Minimal long-press drag & drop reordering helper for LazyColumn rows.
 * Rows register their height; dragging past half a row triggers a move.
 *
 * Reorder fix (2026-10-03): state artık tek kez oluşturulur ve onMove
 * rememberUpdatedState ile her recomposition'da tazelenir. Eski hata
 * remember(onMove) idi — sıra her güncellendiğinde (yani HER taşımadan sonra)
 * state sıfırlanıyor, pointerInput yeniden başlıyor ve sürükleme jesti
 * ölüyordu; parça en fazla 1 adım hareket edebiliyordu.
 */
class ReorderState {
    var itemCount: Int = 0
    var onMove: (Int, Int) -> Unit = { _, _ -> }
    internal var listState: LazyListState? = null

    internal val rowHeights = mutableMapOf<Int, Int>()
    internal var draggingIndex: Int by mutableStateOf(-1)
    internal var dragOffsetPx: Float by mutableFloatStateOf(0f)

    internal fun beginDrag(index: Int) {
        draggingIndex = index
        dragOffsetPx = 0f
    }

    internal fun onDrag(deltaY: Float) {
        if (draggingIndex < 0) return
        dragOffsetPx += deltaY

        val visibleItems = listState?.layoutInfo?.visibleItemsInfo
        val rowHeight = (
            visibleItems?.firstOrNull { it.index == draggingIndex }?.size
                ?: visibleItems?.firstOrNull()?.size
                ?: rowHeights[draggingIndex]
            )?.toFloat() ?: return
        if (rowHeight <= 0f) return
        val shift = (dragOffsetPx / rowHeight).roundToInt()
        if (shift == 0) return

        val target = (draggingIndex + shift).coerceIn(0, (itemCount - 1).coerceAtLeast(0))
        if (target != draggingIndex) {
            rowHeights[draggingIndex]?.let { rowHeights[target] = it }
            onMove(draggingIndex, target)
            draggingIndex = target
            dragOffsetPx -= shift * rowHeight
        }
    }

    internal fun endDrag() {
        draggingIndex = -1
        dragOffsetPx = 0f
    }

    /** Sürükleme etkin mi (satırlar arası canlı yerel swap akıyor)? Kuyruk
     *  sheet'i bunu okuyarak animateItem placement animasyonunu sürükleme
     *  boyunca snap()'e indirir ve VM sync'ini sürükleme bitene dek erteler
     *  (reorder animasyon fırtınası fix'i, 2026-10-06). */
    val isDragging: Boolean by derivedStateOf { draggingIndex >= 0 }
}

@Composable
fun rememberReorderState(
    listState: LazyListState? = null,
    onMove: (Int, Int) -> Unit,
): ReorderState {
    val state = remember { ReorderState() }
    val currentOnMove by rememberUpdatedState(onMove)
    SideEffect {
        state.onMove = currentOnMove
        state.listState = listState
    }
    return state
}

@Composable
fun Modifier.reorderItem(state: ReorderState, index: Int): Modifier {
    val currentIndex by rememberUpdatedState(index)
    val isItemDragging by remember(state, index) {
        derivedStateOf { state.draggingIndex == index }
    }
    val measureIfNeeded = if (state.listState == null && state.isDragging) {
        Modifier.onGloballyPositioned { coords -> state.rowHeights[index] = coords.size.height }
    } else {
        Modifier
    }
    return this
        .then(measureIfNeeded)
        .zIndex(if (isItemDragging) 1f else 0f)
        // Sürükleme görseli: tutulan satır büyür + gölgelenir; bırakınca
        // geri küçülür (kullanıcı: "koyunca dinamik bir efekt", 2026-10-03).
        .graphicsLayer {
            val dragging = state.draggingIndex == index
            translationY = if (dragging) state.dragOffsetPx else 0f
            val scale = if (dragging) 1.045f else 1f
            scaleX = scale
            scaleY = scale
            shadowElevation = if (dragging) 28f else 0f
            shape = DragItemShape
            clip = false
        }
        // pointerInput yalnız state'e bağlı: bir taşıma sonrası index değişse de
        // jest ÖLMEZ — kullanıcı parçayı tek uzun basışta istediği yere sürükler.
        .pointerInput(state) {
            detectDragGesturesAfterLongPress(
                onDragStart = { state.beginDrag(currentIndex) },
                onDrag = { change, dragAmount ->
                    change.consume()
                    state.onDrag(dragAmount.y)
                },
                onDragEnd = { state.endDrag() },
                onDragCancel = { state.endDrag() },
            )
        }
}
