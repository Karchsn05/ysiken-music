package com.ysiken.music.ui.settings

import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import kotlin.jvm.functions.Function0
import kotlin.jvm.functions.Function2

/**
 * v1.0.3 O3 — VK OAuth JS köprüsüz token yakalama hardening'i.
 *
 * `isBlankRedirect` / `parseAndDeliver` dosya-private olduğu için reflection
 * ile çağrılır. Amaç: access_token taşıyan YABANCI URL'lerin hiçbir koşulda
 * onSuccess'e ulaşmaması ve fragment (`#access_token=`) akışının korunması.
 */
@RunWith(RobolectricTestRunner::class)
class VkOAuthRedirectAdversarialTest {

    private val facade = Class.forName("com.ysiken.music.ui.settings.VkLoginDialogKt")

    private val isBlankRedirectMethod = facade
        .getDeclaredMethod("isBlankRedirect", String::class.java)
        .apply { isAccessible = true }

    private val parseAndDeliverMethod = facade
        .getDeclaredMethod(
            "parseAndDeliver",
            String::class.java,
            Function2::class.java,
            Function0::class.java,
        )
        .apply { isAccessible = true }

    private data class Delivery(
        val handled: Boolean,
        val tokens: List<Pair<String, String>>,
        val dismissed: Boolean,
    )

    @Test
    fun `blank redirect accepts only exact vk oauth host and blank page`() {
        assertTrue(blank("https://oauth.vk.com/blank.html#access_token=t"))
        assertTrue(blank("https://oauth.vk.ru/blank.html#access_token=t"))
        assertTrue(blank("https://OAUTH.VK.COM/blank.html#error=access_denied"))
        assertTrue(blank("https://oauth.vk.com/blank.html?x=1#access_token=t"))

        assertFalse(blank("https://oauth.vk.com.evil.example/blank.html#access_token=t"))
        assertFalse(blank("https://evil.example/oauth.vk.com/blank.html#access_token=t"))
        assertFalse(blank("https://oauth.vk.com/blank.html.evil#access_token=t"))
        assertFalse(blank("https://oauth.vk.com/blank.html/extra#access_token=t"))
        assertFalse(blank("https://oauth.vk.com/blank.html"))
        assertFalse(blank(""))
    }

    @Test
    fun `genuine blank redirect still delivers the fragment token`() {
        val delivery = deliver(
            "#access_token=REAL&user_id=42|||https://oauth.vk.com/blank.html#access_token=REAL&user_id=42",
        )

        assertTrue("genuine VK blank redirect must be handled", delivery.handled)
        assertEquals("exactly one success callback expected", 1, delivery.tokens.size)
        assertEquals("REAL", delivery.tokens.single().second)
    }

    @Test
    fun `plain foreign URLs carrying access_token are rejected`() {
        val direct = deliver("https://evil.example/#access_token=EVIL&user_id=9")
        assertFalse(direct.handled)
        assertTrue(direct.tokens.isEmpty())

        val combined = deliver("#access_token=EVIL|||https://evil.example/#access_token=EVIL")
        assertFalse(combined.handled)
        assertTrue(combined.tokens.isEmpty())
    }

    @Test
    fun `foreign page must not deliver a token just because its path embeds the vk blank URL`() {
        val delivery = deliver(
            "#access_token=EVIL|||https://evil.example/oauth.vk.com/blank.html#access_token=EVIL",
        )

        assertFalse(
            "parseAndDeliver must re-validate URL host/path; substring-only matching lets a " +
                "foreign page inject an attacker token",
            delivery.handled,
        )
        assertTrue(delivery.tokens.isEmpty())
    }

    // ─────────────────────────── yardımcılar ───────────────────────────

    private fun blank(url: String): Boolean =
        isBlankRedirectMethod.invoke(null, url) as Boolean

    private fun deliver(raw: String): Delivery {
        val delivered = mutableListOf<Pair<String, String>>()
        var dismissed = false

        val onSuccess = object : Function2<String, String, Unit> {
            override fun invoke(p1: String, p2: String) {
                delivered += p1 to p2
            }
        }
        val onDismiss = object : Function0<Unit> {
            override fun invoke() {
                dismissed = true
            }
        }

        val handled = parseAndDeliverMethod.invoke(null, raw, onSuccess, onDismiss) as Boolean
        shadowOf(Looper.getMainLooper()).idle()
        return Delivery(handled, delivered.toList(), dismissed)
    }
}
