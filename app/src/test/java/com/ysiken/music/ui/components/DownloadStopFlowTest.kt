package com.ysiken.music.ui.components

import com.ysiken.music.ui.components.DownloadStopFlow.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Görev J — aşağı kaydırarak durdurma akışının durum makinesi kontratı:
 *  1. LIVE'dan requestStop → STOPPING + kuyruk kesme callback'i BİR kez çağrılır.
 *  2. 1 sn'lik pencerede undo → RESTORED + geri yükleme callback'i çağrılır.
 *  3. Pencere dolarsa (undoWindowElapsed) → STOPPED; sonraki undo ETKİSİZDİR
 *     (kullanıcı isteği: 1 sn içinde tıklanmazsa indirmeler durur).
 *  4. STOPPING'de ikinci requestStop yok sayılır (çift iptal yok).
 *  5. settle sonrası makine LIVE'a döner; yeni durdurma kabul edilir.
 */
class DownloadStopFlowTest {

    private var stopCount = 0
    private var undoCount = 0

    private fun flow() = DownloadStopFlow(
        onStop = { stopCount++ },
        onUndo = { undoCount++ },
    )

    @Test
    fun `canlı durumdan durdurma isteği kuyruğu keser ve pencereyi açar`() {
        val f = flow()
        assertEquals(Phase.LIVE, f.phase.value)
        f.requestStop()
        assertEquals(Phase.STOPPING, f.phase.value)
        assertEquals(1, stopCount)
        assertEquals(0, undoCount)
    }

    @Test
    fun `pencere içinde geri al kuyruğu geri yükler`() {
        val f = flow()
        f.requestStop()
        f.undo()
        assertEquals(Phase.RESTORED, f.phase.value)
        assertEquals(1, undoCount)
        assertEquals(1, stopCount)
    }

    @Test
    fun `pencere dolarsa durdurma kesinleşir ve geri al etkisiz kalır`() {
        val f = flow()
        f.requestStop()
        f.undoWindowElapsed()
        assertEquals(Phase.STOPPED, f.phase.value)
        // 1 sn doldu: kullanıcı artık geri alamaz.
        f.undo()
        assertEquals(Phase.STOPPED, f.phase.value)
        assertEquals(0, undoCount)
    }

    @Test
    fun `stopping durumunda ikinci durdurma isteği yok sayılır`() {
        val f = flow()
        f.requestStop()
        f.requestStop()
        f.requestStop()
        assertEquals(Phase.STOPPING, f.phase.value)
        assertEquals(1, stopCount)
    }

    @Test
    fun `kesin durdurma sonrası makine canlıya döner ve yeni durdurma kabul eder`() {
        val f = flow()
        f.requestStop()
        f.undoWindowElapsed()
        f.settle()
        assertEquals(Phase.LIVE, f.phase.value)
        f.requestStop()
        assertEquals(Phase.STOPPING, f.phase.value)
        assertEquals(2, stopCount)
    }

    @Test
    fun `geri yükleme sonrası makine canlıya döner`() {
        val f = flow()
        f.requestStop()
        f.undo()
        f.settle()
        assertEquals(Phase.LIVE, f.phase.value)
        assertTrue(undoCount == 1 && stopCount == 1)
    }

    @Test
    fun `undoWindowElapsed yalnızca stopping durumunda geçiş yapar`() {
        val f = flow()
        // LIVE'dan elapsed: geçiş yok.
        f.undoWindowElapsed()
        assertEquals(Phase.LIVE, f.phase.value)
        // RESTORED'dan elapsed: geçiş yok (settle'e zamanlayıcı sahip).
        f.requestStop()
        f.undo()
        f.undoWindowElapsed()
        assertEquals(Phase.RESTORED, f.phase.value)
    }
}
