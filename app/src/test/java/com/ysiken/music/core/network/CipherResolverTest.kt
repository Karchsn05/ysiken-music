package com.ysiken.music.core.network

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class CipherResolverTest {

    @Test
    fun `deobfuscateN returns input directly when input is empty`() = runBlocking {
        val resolver = CipherResolver(InnertubeClient(null))
        val result = resolver.deobfuscateN("")
        assertEquals("", result)
    }

    @Test
    fun `deobfuscateN returns input string safely without error on JVM host fallback`() = runBlocking {
        val resolver = CipherResolver(InnertubeClient(null))
        val token = "dummy_n_sig_token_12345"
        val result = resolver.deobfuscateN(token)
        assertEquals(token, result)
    }

    @Test
    fun `extractNOps extracts reverse and slice ops from base js`() {
        val resolver = CipherResolver(InnertubeClient(null))
        val sampleJs = """
            var STS=200733;
            var Xf={pz:function(a,b){a.splice(0,b)},kS:function(a,b){a.reverse()}};
            Xf=function(a){a=a.split("");Xf.pz(a,3);return a.join("")};
            var Nf={pz:function(a,b){a.splice(0,b)},kS:function(a,b){a.reverse()}};
            Nf=function(a){a=a.split("");Nf.kS(a);Nf.pz(a,2);return a.join("")};
            var z=a.get("n");if(z){a.set("n",Nf(z));}
        """.trimIndent()

        val decipherOps = resolver.extractOps(sampleJs)
        assertEquals(listOf(CipherResolver.Op.Slice(3)), decipherOps)

        val nOps = resolver.extractNOps(sampleJs)
        assertEquals(listOf(CipherResolver.Op.Reverse, CipherResolver.Op.Slice(2)), nOps)
    }

    @Test
    fun `deobfuscateN transforms scrambled token when nOps are present`() = runBlocking {
        val resolver = CipherResolver(InnertubeClient(null))
        resolver.setCachedPlayerScriptForTesting(
            sts = 200733,
            ops = listOf(CipherResolver.Op.Slice(3)),
            nOps = listOf(CipherResolver.Op.Reverse, CipherResolver.Op.Slice(2)),
        )

        val result = resolver.deobfuscateN("abcdef")
        // "abcdef" reversed -> "fedcba", slice(2) -> "dcba"
        assertEquals("dcba", result)
    }

    @Test
    fun `deobfuscateN uses playerScriptLoaderOverride without network`() = runBlocking {
        val resolver = CipherResolver(InnertubeClient(null))
        var loaderInvoked = false
        val fakeJs = """
            var STS=200733;
            var Xf={pz:function(a,b){a.splice(0,b)},kS:function(a,b){a.reverse()}};
            Xf=function(a){a=a.split("");Xf.pz(a,3);return a.join("")};
            var Nf={pz:function(a,b){a.splice(0,b)},kS:function(a,b){a.reverse()}};
            Nf=function(a){a=a.split("");Nf.kS(a);Nf.pz(a,2);return a.join("")};
            var z=a.get("n");if(z){a.set("n",Nf(z));}
        """.trimIndent()
        resolver.playerScriptLoaderOverride = {
            loaderInvoked = true
            "https://music.youtube.com/s/player/test/base.js" to fakeJs.toByteArray(Charsets.UTF_8)
        }

        val result = resolver.deobfuscateN("abcdef")

        assertTrue(loaderInvoked)
        // "abcdef" reversed -> "fedcba", slice(2) -> "dcba"
        assertEquals("dcba", result)
    }

    @Test
    fun `deobfuscateUrl replaces n parameter when present in query`() = runBlocking {
        val resolver = CipherResolver(InnertubeClient(null))
        resolver.setCachedPlayerScriptForTesting(
            sts = 200733,
            ops = emptyList(),
            nOps = listOf(CipherResolver.Op.Reverse),
        )

        val urlWithN = "https://rr1---sn.googlevideo.com/videoplayback?expire=123&n=abcdef&sparams=expire"
        val transformed = resolver.deobfuscateUrl(urlWithN)
        assertEquals("https://rr1---sn.googlevideo.com/videoplayback?expire=123&n=fedcba&sparams=expire", transformed)

        val urlWithNFirst = "https://rr1---sn.googlevideo.com/videoplayback?n=abcdef&sparams=expire"
        val transformedFirst = resolver.deobfuscateUrl(urlWithNFirst)
        assertEquals("https://rr1---sn.googlevideo.com/videoplayback?n=fedcba&sparams=expire", transformedFirst)
    }

    @Test
    fun `deobfuscateUrl preserves pre-signed url when no n parameter is present`() = runBlocking {
        val resolver = CipherResolver(InnertubeClient(null))
        val urlWithoutN = "https://rr1---sn.googlevideo.com/videoplayback?expire=123&sparams=expire&sig=valid_signature"
        val result = resolver.deobfuscateUrl(urlWithoutN)
        assertEquals(urlWithoutN, result)
    }

    @Test
    fun `TRANSFORM_CALL matches two-argument transform calls`() {
        val regex = Regex("[A-Za-z0-9_\\$]{1,32}\\.([A-Za-z0-9_\\$]{1,32})\\(\\s*[A-Za-z0-9_\\$]{1,32}\\s*(?:,\\s*(\\d+))?\\s*\\)")
        val match = regex.find("Xf.pz(a, 3)")
        assertNotNull(match)
        assertEquals("pz", match!!.groupValues[1])
        assertEquals("3", match.groupValues[2])
    }

    @Test
    fun `TRANSFORM_CALL matches single-argument reverse transform calls`() {
        val regex = Regex("[A-Za-z0-9_\\$]{1,32}\\.([A-Za-z0-9_\\$]{1,32})\\(\\s*[A-Za-z0-9_\\$]{1,32}\\s*(?:,\\s*(\\d+))?\\s*\\)")
        val match = regex.find("Xf.kS(a)")
        assertNotNull(match)
        assertEquals("kS", match!!.groupValues[1])
        assertEquals("", match.groupValues[2])
    }

    @Test
    fun `TRANSFORM_CALL and helper regexes support up to 32 character identifiers`() {
        val transformRegex = Regex("[A-Za-z0-9_\\$]{1,32}\\.([A-Za-z0-9_\\$]{1,32})\\(\\s*[A-Za-z0-9_\\$]{1,32}\\s*(?:,\\s*(\\d+))?\\s*\\)")
        val helperObjRegex = Regex("var\\s+([A-Za-z0-9_\\$]{1,32})\\s*=\\s*\\{(.*?)\\}\\s*;", RegexOption.DOT_MATCHES_ALL)
        val callerRegex = Regex(
            "\\b([A-Za-z0-9_\\$]{1,32})\\s*=\\s*function\\(\\s*([A-Za-z0-9_\\$]{1,32})\\s*\\)\\s*\\{" +
                "\\s*\\2\\s*=\\s*\\2\\.split\\(\\s*\"\"\\s*\\)\\s*;(.{5,800}?)return\\s+\\2\\.join\\(\\s*\"\"\\s*\\)\\s*\\}",
            RegexOption.DOT_MATCHES_ALL,
        )

        val longCaller = "_helper_obj_long_name_32_chars_$=function(a){a=a.split(\"\");_helper_obj_long_name_32_chars_$.kS_method_with_long_name_32_char(a);return a.join(\"\")}"
        val callerMatch = callerRegex.find(longCaller)
        assertNotNull(callerMatch)
        assertEquals("_helper_obj_long_name_32_chars_$", callerMatch!!.groupValues[1])

        val longHelper = "var _helper_obj_long_name_32_chars_$={kS_method_with_long_name_32_char:function(a){a.reverse()}};"
        val helperMatch = helperObjRegex.find(longHelper)
        assertNotNull(helperMatch)
        assertEquals("_helper_obj_long_name_32_chars_$", helperMatch!!.groupValues[1])

        val longCall = "_helper_obj_long_name_32_chars_$.kS_method_with_long_name_32_char(a)"
        val callMatch = transformRegex.find(longCall)
        assertNotNull(callMatch)
        assertEquals("kS_method_with_long_name_32_char", callMatch!!.groupValues[1])
    }

    @Test
    fun `N_FUNC_CALL_REGEX matches both short-circuit and get-set n patterns with dollar identifiers`() {
        val shortCircuit = """b=a.get("n")&&(b=${'$'}Nf_1(b))"""
        val match1 = CipherResolver.N_FUNC_CALL_REGEX.find(shortCircuit)
        assertNotNull(match1)
        assertEquals("${'$'}Nf_1", match1!!.groupValues[1])

        val getSet = """var z=a.get("n");if(z){a.set("n",_nFunc${'$'}2(z));}"""
        val match2 = CipherResolver.N_FUNC_CALL_REGEX.find(getSet)
        assertNotNull(match2)
        assertEquals("_nFunc${'$'}2", match2!!.groupValues[1])
    }

    @Test
    fun `extractNOps selects explicit n caller over decoy caller and supports leading dollar identifier`() {
        val resolver = CipherResolver(InnertubeClient(null))
        val sampleJs = """
            var STS=200733;
            var Xf={pz:function(a,b){a.splice(0,b)}};
            Xf=function(a){a=a.split("");Xf.pz(a,3);return a.join("")};
            var Decoy={pz:function(a,b){a.splice(0,b)}};
            Decoy=function(a){a=a.split("");Decoy.pz(a,1);return a.join("")};
            var ${'$'}Nf={pz:function(a,b){a.splice(0,b)},kS:function(a){a.reverse()}};
            ${'$'}Nf=function(a){a=a.split("");${'$'}Nf.kS(a);${'$'}Nf.pz(a,2);return a.join("")};
            var z=a.get("n");if(z){a.set("n",${'$'}Nf(z));}
        """.trimIndent()

        val nOps = resolver.extractNOps(sampleJs)
        assertEquals(listOf(CipherResolver.Op.Reverse, CipherResolver.Op.Slice(2)), nOps)
    }

    @Test
    fun `deobfuscateN falls back to Kotlin nOps when nativePtr is set but native returns unchanged`() = runBlocking {
        val resolver = CipherResolver(InnertubeClient(null))
        resolver.setCachedPlayerScriptForTesting(
            sts = 200733,
            ops = listOf(CipherResolver.Op.Slice(3)),
            nOps = listOf(CipherResolver.Op.Reverse, CipherResolver.Op.Slice(1)),
            nativePtr = 999999L,
        )

        val result = resolver.deobfuscateN("abcdef")
        // "abcdef" reversed -> "fedcba", slice(1) -> "edcba"
        assertEquals("edcba", result)
    }

    @Test
    fun `concurrent deobfuscateN calls download Kotlin fallback JS only once`() = runBlocking {
        val resolver = CipherResolver(InnertubeClient(null))
        val downloadCount = AtomicInteger(0)
        val fakeJs = """
            var STS=200733;
            var Xf={pz:function(a,b){a.splice(0,b)},kS:function(a,b){a.reverse()}};
            Xf=function(a){a=a.split("");Xf.pz(a,3);return a.join("")};
            var Nf={pz:function(a,b){a.splice(0,b)},kS:function(a,b){a.reverse()}};
            Nf=function(a){a=a.split("");Nf.kS(a);Nf.pz(a,2);return a.join("")};
            var z=a.get("n");if(z){a.set("n",Nf(z));}
        """.trimIndent()
        // Sayaçlı sahte loader: indirme sürerken bekletir; mutex olmasaydı iki korutin de
        // burada sayacı artırırdı. Mutex + kilit sonrası çift-kontrol tek indirme bırakır.
        resolver.fallbackJsLoaderOverride = { requestedUrl ->
            assertEquals("https://music.youtube.com/s/player/test/base.js", requestedUrl)
            downloadCount.incrementAndGet()
            delay(200)
            fakeJs.toByteArray(Charsets.UTF_8)
        }
        // Native başarısı sonrası durum: ops/nOps boş, fallbackJsUrl dolu.
        resolver.setCachedPlayerScriptForTesting(
            sts = 200733,
            ops = emptyList(),
            nOps = emptyList(),
            nativePtr = 0L,
            fallbackJsUrl = "https://music.youtube.com/s/player/test/base.js",
        )

        val results = listOf(
            async { resolver.deobfuscateN("abcdef") },
            async { resolver.deobfuscateN("abcdef") },
        ).awaitAll()

        assertEquals(1, downloadCount.get())
        // "abcdef" reversed -> "fedcba", slice(2) -> "dcba"
        assertEquals(listOf("dcba", "dcba"), results)
        assertTrue(resolver.cached.get()?.fallbackJsUrl == null)
        assertTrue(resolver.cached.get()?.nOps?.isNotEmpty() == true)
    }

    @Test
    fun `decipher ignores out-of-bounds Op Slice without throwing`() = runBlocking {
        val resolver = CipherResolver(InnertubeClient(null))
        resolver.setCachedPlayerScriptForTesting(
            sts = 200733,
            ops = listOf(CipherResolver.Op.Slice(10), CipherResolver.Op.Reverse),
            nOps = emptyList(),
        )

        val result = resolver.decipher("s=ab&url=https%3A%2F%2Fexample.com%2Fvideoplayback")
        assertEquals("https://example.com/videoplayback&sig=ba", result)
    }

    @Test
    fun `native parse is attempted before Kotlin fallback extraction`() {
        val source = cipherResolverSource()
        val nativeIndex = source.indexOf("NativeBridge.parseCipherScript")
        val fallbackStsIndex = source.indexOf("val fallbackSts =")
        val fallbackOpsIndex = source.indexOf("val fallbackOps = extractOps(baseJs)")

        assertTrue("NativeBridge.parseCipherScript bulunamadı", nativeIndex >= 0)
        assertTrue("val fallbackSts = bulunamadı", fallbackStsIndex >= 0)
        assertTrue("val fallbackOps = extractOps(baseJs) bulunamadı", fallbackOpsIndex >= 0)
        assertTrue(
            "Native parse, Kotlin fallbackSts hesabından önce denenmelidir",
            nativeIndex < fallbackStsIndex,
        )
        assertTrue(
            "Native parse, Kotlin fallbackOps hesabından önce denenmelidir",
            nativeIndex < fallbackOpsIndex,
        )
    }

    @Test
    fun `native success uses positive native sts and STS_REGEX fallback only when native sts is not positive`() {
        val source = cipherResolverSource()
        val ptrIndex = source.indexOf("if (ptr != 0L)")
        val nativeStsIndex = source.indexOf("if (nativeSts > 0)", ptrIndex)
        val fallbackIndex = source.indexOf("val fallbackSts =", ptrIndex)
        val stsRegexIndex = source.indexOf("STS_REGEX.findAll(jsBytes.toString(Charsets.UTF_8))", ptrIndex)
        val returnIndex = source.indexOf(
            "return@runCatching PlayerScript(sts, emptyList(), emptyList(), nativePtr = ptr, fallbackJsUrl = jsUrl)",
            ptrIndex,
        )

        assertTrue("if (ptr != 0L) bulunamadı", ptrIndex >= 0)
        assertTrue("if (nativeSts > 0) bulunamadı", nativeStsIndex >= 0)
        assertTrue("val fallbackSts = bulunamadı", fallbackIndex >= 0)
        assertTrue("STS_REGEX fallback taraması bulunamadı", stsRegexIndex >= 0)
        assertTrue("native başarı dönüşü bulunamadı", returnIndex >= 0)
        assertTrue(
            "Native sts pozitif yolu, STS_REGEX fallback'inden önce olmalıdır",
            ptrIndex < nativeStsIndex && nativeStsIndex < stsRegexIndex,
        )
        assertTrue(
            "STS_REGEX fallback'i, native başarı dönüşünden önce aynı dalda olmalıdır",
            stsRegexIndex < returnIndex && fallbackIndex < returnIndex,
        )

        val nativeBranch = source.substring(ptrIndex, returnIndex)
        assertTrue(
            "Native başarı dalında baseJs tutulmamalıdır",
            !nativeBranch.contains("val baseJs"),
        )
        assertTrue(
            "Native başarı dalında extractOps çalıştırılmamalıdır",
            !nativeBranch.contains("extractOps"),
        )
        assertTrue(
            "Native başarı dalında extractNOps çalıştırılmamalıdır",
            !nativeBranch.contains("extractNOps"),
        )

        val positiveBranch = source.substring(nativeStsIndex, source.indexOf("} else {", nativeStsIndex))
        assertTrue(
            "Native sts pozitifse native değer kullanılmalıdır",
            positiveBranch.contains("nativeSts"),
        )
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
