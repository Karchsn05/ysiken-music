package com.ysiken.music.ui.player

import com.ysiken.music.ui.player.MorphOscillationGuard.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * REV11 Görev F — morph salınım guard'ı (PlayerSheetState) saf birim testleri.
 *
 * Senaryo kökü: konfig değişimi (wm size / BT fare) sonrası oynatıcı↔liste
 * salınımı — expand/collapse tetiklerinin kısa sürede ZIT YÖNLERDE ardışık
 * ateşlenmesi. Guard "kısa pencerede 3+ zıt yön tetiği"ni salınım ilan edip
 * keser; normal tek-jest akışı (tek tetik) asla yakalanmaz.
 */
class MorphOscillationGuardTest {

    private var now = 0L

    private fun guard() = MorphOscillationGuard(nowMs = { now })

    @Test
    fun `tek açılış tetiği serbesttir`() {
        val g = guard()
        assertEquals(Decision.Allow, g.register(true))
    }

    @Test
    fun `aynı yönde ardışık tetikler salınım sayılmaz`() {
        val g = guard()
        assertEquals(Decision.Allow, g.register(true))
        now += 100
        assertEquals(Decision.Allow, g.register(true))
        now += 100
        assertEquals(Decision.Allow, g.register(true))
        now += 100
        assertEquals(Decision.Allow, g.register(true))
    }

    @Test
    fun `pencere dışına düşen tetikler sayılmaz - yavaş açık-kapa serbesttir`() {
        val g = guard()
        assertEquals(Decision.Allow, g.register(true)) // t0: kullanıcı açar
        now += 1_500 // tween/animasyon süresi geçer
        assertEquals(Decision.Allow, g.register(false)) // t1.5: kullanıcı kapatır
        now += 1_500
        assertEquals(Decision.Allow, g.register(true)) // t3: tekrar açar
    }

    @Test
    fun `kısa sürede zıt yönlü 3 tetik salınım ilan eder ve eski niyete yerleşir`() {
        val g = guard()
        assertEquals(Decision.Allow, g.register(true)) // t0: açık niyeti
        now += 200
        assertEquals(Decision.Allow, g.register(false)) // t0.2: ters tetik
        now += 200
        // t0.4: üçüncü tetik — salınım; EN ESKİ tetiğin hedefi (true) önerilir
        val d = g.register(true)
        assertTrue(d is Decision.Suppress)
        assertEquals(true, (d as Decision.Suppress).settleTarget)
    }

    @Test
    fun `ters yönlü salınımda da eski niyet önerilir`() {
        val g = guard()
        assertEquals(Decision.Allow, g.register(false)) // t0: kapalı niyeti (liste)
        now += 150
        assertEquals(Decision.Allow, g.register(true))
        now += 150
        val d = g.register(false)
        assertTrue(d is Decision.Suppress)
        assertEquals(false, (d as Decision.Suppress).settleTarget)
    }

    @Test
    fun `salınım sonrası hold devrededir - ilk tetik hold'u yumuşakça bırakır`() {
        val g = guard()
        g.register(true)
        now += 100
        g.register(false)
        now += 100
        val d = g.register(true)
        assertTrue(d is Decision.Suppress)
        // hold aktif: hemen gelen tetik YOKSAYILIRDI — ama ilk tetik hold'u
        // bırakır (kullanıcı dokunuşu öncelikli) → Allow döner.
        now += 50
        assertEquals(Decision.Allow, g.register(false))
        assertFalse(g.isHolding())
    }

    @Test
    fun `eski tetikler pencereden düşer - gecikmiş zıt tetik salınım değildir`() {
        val g = guard()
        assertEquals(Decision.Allow, g.register(true))
        now += 1_100 // hâlâ pencere içinde (1200ms)
        assertEquals(Decision.Allow, g.register(false))
        now += 1_100 // İLK tetik artık pencere DIŞI
        // pencerede yalnız tek tetik kaldı → Allow
        assertEquals(Decision.Allow, g.register(true))
    }

    @Test
    fun `holdFor doğrudan hold açar ve süre dolunca kalkar`() {
        val g = guard()
        g.holdFor(1_000)
        assertTrue(g.isHolding())
        now += 1_001
        assertFalse(g.isHolding())
        // hold bittikten sonra tetikler normal işler
        assertEquals(Decision.Allow, g.register(true))
    }
}
