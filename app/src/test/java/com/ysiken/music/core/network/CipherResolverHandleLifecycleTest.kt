package com.ysiken.music.core.network

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * JVM host'ta gerçek JNI yolu çalışmaz; bu sınıf Kotlin tarafındaki handle yaşam
 * döngüsünü (invalidateCache / generation / nativeLock) doğrular. UAF güvenliğinin
 * Rust tarafı Arc registry testleriyle, Kotlin tarafındaki kilit sözleşmesi ise
 * aşağıdaki kaynak-tarama testiyle belgelenir.
 */
class CipherResolverHandleLifecycleTest {

    private companion object {
        const val FAKE_JS_URL = "https://music.youtube.com/s/player/test/base.js"

        // CipherResolverTest'teki override testiyle aynı desen: STS=200733,
        // Xf decipher caller'ı (pz -> Slice(3)), Nf n caller'ı
        // (kS -> Reverse, pz(_,2) -> Slice(2)). Kotlin regex extractor'ları
        // (extractOps/extractNOps) bu metinden nOps=[Reverse, Slice(2)] üretir;
        // yani tohumlanmış cache ile birebir aynı "dcba" sonucunu verir.
        val FAKE_JS_BYTES: ByteArray = """
            var STS=200733;
            var Xf={pz:function(a,b){a.splice(0,b)},kS:function(a,b){a.reverse()}};
            Xf=function(a){a=a.split("");Xf.pz(a,3);return a.join("")};
            var Nf={pz:function(a,b){a.splice(0,b)},kS:function(a,b){a.reverse()}};
            Nf=function(a){a=a.split("");Nf.kS(a);Nf.pz(a,2);return a.join("")};
            var z=a.get("n");if(z){a.set("n",Nf(z));}
        """.trimIndent().toByteArray(Charsets.UTF_8)
    }

    @Test
    fun `invalidateCache twice does not throw and clears cached script`() {
        val resolver = CipherResolver(InnertubeClient(null))
        resolver.setCachedPlayerScriptForTesting(
            sts = 200733,
            ops = emptyList(),
            nOps = listOf(CipherResolver.Op.Reverse, CipherResolver.Op.Slice(2)),
        )

        resolver.invalidateCache()
        assertNull(resolver.cached.get())

        resolver.invalidateCache()
        assertNull(resolver.cached.get())
    }

    @Test
    fun `seeded cache deobfuscateN applies nOps exactly without invalidation`() {
        val resolver = CipherResolver(InnertubeClient(null))
        resolver.setCachedPlayerScriptForTesting(
            sts = 200733,
            ops = emptyList(),
            nOps = listOf(CipherResolver.Op.Reverse, CipherResolver.Op.Slice(2)),
        )

        // Tek thread + invalidateCache yok: tohumlanmış nOps ([Reverse, Slice(2)])
        // "abcdef" -> "fedcba" -> "dcba" sonucunu deterministik olarak vermeli.
        assertEquals("dcba", runBlocking { resolver.deobfuscateN("abcdef") })

        resolver.invalidateCache()
        assertNull(resolver.cached.get())
    }

    @Test
    fun `concurrent invalidateCache and deobfuscateN mix does not throw`() {
        val resolver = CipherResolver(InnertubeClient(null))
        // Test dikişi: cache miss durumunda loadPlayerScript gerçek ağa
        // (music.youtube.com + OkHttp timeout) çıkmaz; her zaman aynı fake
        // scripti döndürür. FAKE_JS_BYTES, tohumlanan nOps ile tutarlıdır
        // ([Reverse, Slice(2)], sts=200733). Yine de miss her zaman "dcba"
        // üretmez: yükleme sürerken generation değişirse loadPlayerScript
        // boş script döner (aşağıdaki oracle notu).
        resolver.playerScriptLoaderOverride = { FAKE_JS_URL to FAKE_JS_BYTES.copyOf() }
        resolver.setCachedPlayerScriptForTesting(
            sts = 200733,
            ops = emptyList(),
            nOps = listOf(CipherResolver.Op.Reverse, CipherResolver.Op.Slice(2)),
        )

        val executor = Executors.newFixedThreadPool(8)
        try {
            val futures = (0 until 8).map {
                executor.submit(Callable {
                    repeat(200) { iteration ->
                        // Tohumlama, deobfuscateN çağrısının hemen öncesinde ve
                        // runBlocking içinde yapılır; bu "dcba" kolunu sıklaştırır
                        // ama yarışı deterministik yapmaz.
                        val result = runBlocking {
                            resolver.setCachedPlayerScriptForTesting(
                                sts = 200733,
                                ops = emptyList(),
                                nOps = listOf(CipherResolver.Op.Reverse, CipherResolver.Op.Slice(2)),
                            )
                            resolver.deobfuscateN("abcdef")
                        }
                        // Oracle: yarış altında iki sonuç da meşru.
                        //  - "dcba": tohumlanmış (veya miss ile ağsız override
                        //    üzerinden yüklenmiş) scriptin nOps'u uygulandı.
                        //  - "abcdef": başka thread'in invalidateCache()'i seed
                        //    ile cache okuması arasına girdi; loadPlayerScript
                        //    generation değişimini görüp boş script döndü
                        //    (bayat script cache'lenmez, native handle'a
                        //    dokunulmaz — UAF/bozuk sonuç yok, istisna da yok).
                        // Kesin dönüşüm bu yarış testinde değil, invalidate'siz
                        // tek-thread testte kanıtlanır; orada tek geçerli sonuç
                        // tam "dcba"dır.
                        assertTrue(
                            "Unexpected deobfuscateN result: $result (expected one of: abcdef, dcba)",
                            result in setOf("abcdef", "dcba"),
                        )
                        if (iteration % 25 == 24) {
                            resolver.invalidateCache()
                        }
                    }
                    true
                })
            }
            futures.forEach { assertTrue(it.get(10, TimeUnit.SECONDS)) }
        } finally {
            executor.shutdownNow()
        }

        // Güçlü post-condition (yarış sonrası tutarlılık): tüm future'lar
        // bitti, artık eşzamanlı invalidate/seed yok. Cache yeniden
        // tohumlanınca sonuç tam "dcba" olmalı; yarıştaki "abcdef" kabulü
        // bu kesin dönüşüm iddiasını zayıflatmaz.
        resolver.setCachedPlayerScriptForTesting(
            sts = 200733,
            ops = emptyList(),
            nOps = listOf(CipherResolver.Op.Reverse, CipherResolver.Op.Slice(2)),
        )
        assertEquals("dcba", runBlocking { resolver.deobfuscateN("abcdef") })
    }

    @Test
    fun `native handle guard source contract is present`() {
        val source = cipherResolverSource()

        assertTrue(source.contains("synchronized(nativeLock)"))
        assertTrue(source.contains("cached.get()?.nativePtr != ptr"))
        assertTrue(source.contains("val generationAtStart = scriptGeneration.get()"))
        assertTrue(source.contains("scriptGeneration.get() != generationAtStart"))
    }

    private fun cipherResolverSource(): String {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").canonicalFile
        while (dir != null) {
            val candidates = listOf(
                File(dir, "app/src/main/java/com/ysiken/music/core/network/CipherResolver.kt"),
                File(dir, "src/main/java/com/ysiken/music/core/network/CipherResolver.kt"),
            )
            candidates.firstOrNull { it.isFile }?.let { return it.readText() }
            dir = dir.parentFile
        }
        error("CipherResolver.kt bulunamadı; user.dir=${System.getProperty("user.dir")}")
    }
}
