package com.ysiken.music.core.network

import com.ysiken.music.core.native.NativeBridge
import com.ysiken.music.core.native.RustBridge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URLDecoder
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * YouTube cipher resolver with zero-copy Native Rust core acceleration and pure Kotlin fallback.
 *
 * Mobile clients (IOS / ANDROID_VR) return pre-signed stream URLs, so deciphering is
 * only needed as a fallback for WEB_REMIX `signatureCipher` payloads.
 */
@Singleton
class CipherResolver @Inject constructor(private val client: InnertubeClient) {

    internal sealed interface Op {
        data class Swap(val index: Int) : Op
        data class Slice(val index: Int) : Op
        data object Reverse : Op
    }

    private enum class Kind { REVERSE, SLICE, SWAP }

    internal data class PlayerScript(
        val sts: Int?,
        val ops: List<Op>,
        val nOps: List<Op> = emptyList(),
        val nativePtr: Long = 0L,
        val fallbackJsUrl: String? = null,
    )

    @androidx.annotation.VisibleForTesting
    internal val cached = AtomicReference<PlayerScript?>(null)

    /**
     * test-only; üretimde her zaman null; ağ olmadan cipher hattını test etmeyi sağlar
     */
    internal var playerScriptLoaderOverride: (suspend () -> Pair<String, ByteArray>)? = null

    /**
     * test-only; üretimde her zaman null; [ensureKotlinFallback] indirmesini
     * ağ olmadan saymayı sağlar ([playerScriptLoaderOverride] deseninin aynısı)
     */
    internal var fallbackJsLoaderOverride: (suspend (String) -> ByteArray)? = null

    private val mutex = Mutex()
    private val fallbackMutex = Mutex()
    private val nativeLock = Any()
    private val scriptGeneration = AtomicLong(0L)

    suspend fun deobfuscateN(scrambled: String): String {
        if (scrambled.isEmpty()) return ""
        return try {
            val script = loadPlayerScript()
            var effectiveScript = script
            if (RustBridge.isAvailable) {
                val res = runCatching {
                    if (script.nativePtr != 0L) {
                        withNativeHandle(script) { ptr ->
                            RustBridge.nativeDeobfuscateNWithPtr(ptr, scrambled)
                        } ?: ""
                    } else {
                        RustBridge.nativeDeobfuscateN(scrambled)
                    }
                }.getOrDefault("")
                if (res.isEmpty() || res == scrambled) {
                    // Yalnız cache hâlâ aynı script ise bir kez Kotlin fallback'i hesapla;
                    // invalidation sonrası bayat script için ~4 MB yeniden indirme yapma.
                    if (cached.get() === script) {
                        effectiveScript = ensureKotlinFallback(script)
                    }
                    if (effectiveScript.nOps.isNotEmpty()) {
                        applyOps(scrambled, effectiveScript.nOps)
                    } else if (script.nOps.isNotEmpty()) {
                        applyOps(scrambled, script.nOps)
                    } else {
                        scrambled
                    }
                } else {
                    res
                }
            } else if (script.nOps.isNotEmpty()) {
                applyOps(scrambled, script.nOps)
            } else {
                if (cached.get() === script) {
                    effectiveScript = ensureKotlinFallback(script)
                }
                if (effectiveScript.nOps.isNotEmpty()) {
                    applyOps(scrambled, effectiveScript.nOps)
                } else {
                    scrambled
                }
            }
        } catch (t: Throwable) {
            scrambled
        }
    }

    suspend fun deobfuscateUrl(url: String): String {
        val nMatch = N_PARAM_REGEX.find(url) ?: return url
        val prefix = nMatch.groupValues[1]
        val nVal = nMatch.groupValues[2]
        if (nVal.isEmpty()) return url
        val resolvedN = runCatching { deobfuscateN(nVal) }.getOrNull() ?: nVal
        return url.replaceRange(nMatch.range, "$prefix$resolvedN")
    }

    suspend fun signatureTimestamp(): Int? = loadPlayerScript().sts

    fun invalidateCache() {
        synchronized(nativeLock) {
            val old = cached.getAndSet(null)
            scriptGeneration.incrementAndGet()
            if (old != null && old.nativePtr != 0L) {
                NativeBridge.freeCipherScript(old.nativePtr)
            }
        }
    }

    /**
     * Native handle'ı yalnızca cache hâlâ aynı ptr'ı tutarken ve [nativeLock] altında kullanır.
     * Handle artık cache'de değilse native çağrı yapılmadan null döner; böylece
     * invalidateCache'in ptr'ı serbest bırakmasıyla eşzamanlı kullanım (UAF) engellenir.
     */
    private fun <T> withNativeHandle(script: PlayerScript, block: (Long) -> T?): T? {
        return synchronized(nativeLock) {
            val ptr = script.nativePtr
            if (ptr == 0L) return@synchronized null
            if (cached.get()?.nativePtr != ptr) return@synchronized null
            block(ptr)
        }
    }

    // Test-only: üretimde cache yalnızca loadPlayerScript tarafından kurulur.
    internal fun setCachedPlayerScriptForTesting(
        sts: Int?,
        ops: List<Op>,
        nOps: List<Op> = emptyList(),
        nativePtr: Long = 0L,
        fallbackJsUrl: String? = null,
    ) {
        synchronized(nativeLock) {
            scriptGeneration.incrementAndGet()
            cached.set(PlayerScript(sts, ops, nOps, nativePtr, fallbackJsUrl))
        }
    }

    /** Decodes a `s=...&sp=sig&url=...` signatureCipher into a playable URL. */
    suspend fun decipher(signatureCipher: String): String? {
        val params = signatureCipher.split('&').mapNotNull {
            val idx = it.indexOf('=')
            if (idx <= 0) null else {
                URLDecoder.decode(it.substring(0, idx), "UTF-8") to
                    URLDecoder.decode(it.substring(idx + 1), "UTF-8")
            }
        }.toMap()
        val url = params["url"] ?: return null
        val scrambled = params["s"] ?: return url
        val script = loadPlayerScript()

        var effectiveScript = script
        var deciphered: String? = if (script.nativePtr != 0L) {
            withNativeHandle(script) { ptr -> NativeBridge.decipher(ptr, scrambled) }
        } else {
            null
        }

        if (deciphered.isNullOrEmpty()) {
            // Native başarısızsa yalnız cache hâlâ aynı script iken bir kez Kotlin fallback'i hesapla;
            // invalidation sonrası bayat script için ~4 MB yeniden indirme yapma.
            if (cached.get() === script) {
                effectiveScript = ensureKotlinFallback(script)
            }
            deciphered = if (effectiveScript.ops.isNotEmpty()) {
                applyOps(scrambled, effectiveScript.ops)
            } else if (script.ops.isNotEmpty()) {
                applyOps(scrambled, script.ops)
            } else {
                null
            }
        }

        if (deciphered.isNullOrEmpty()) return null
        return url + "&" + (params["sp"] ?: "sig") + "=" + deciphered
    }

    private suspend fun loadPlayerScript(): PlayerScript {
        val generationAtStart = scriptGeneration.get()
        cached.get()?.let { return it }
        return mutex.withLock {
            cached.get()?.let { return@withLock it }
            val loaded = runCatching {
                val (jsUrl, jsBytes) = if (playerScriptLoaderOverride != null) {
                    playerScriptLoaderOverride!!.invoke()
                } else {
                    val html = client.getBody("https://music.youtube.com/")
                    val normalized = html.replace("\\/", "/")
                    val jsPath = PLAYER_JS_URL.find(normalized)?.value ?: return@runCatching PlayerScript(null, emptyList())
                    val resolvedJsUrl = "https://music.youtube.com$jsPath"
                    resolvedJsUrl to client.getBytes(resolvedJsUrl)
                }

                // N1: Native parse önce denenir. Başarılı ve sts pozitifse UTF-8 çözümü
                // hiç çalışmaz. Native sts pozitif değilse yalnız bu dalda tek STS_REGEX
                // taraması yapılır; ops çıkarımı çalışmaz ve metin cache'e yazılmaz.
                if (NativeBridge.isNativeAvailable && jsBytes.isNotEmpty()) {
                    val ptr = NativeBridge.parseCipherScript(jsBytes)
                    if (ptr != 0L) {
                        val nativeSts = NativeBridge.getCipherSts(ptr)
                        val sts = if (nativeSts > 0) {
                            nativeSts
                        } else {
                            val fallbackSts = STS_REGEX.findAll(jsBytes.toString(Charsets.UTF_8))
                                .firstNotNullOfOrNull { it.groupValues[1].toIntOrNull() }
                            fallbackSts
                        }
                        return@runCatching PlayerScript(sts, emptyList(), emptyList(), nativePtr = ptr, fallbackJsUrl = jsUrl)
                    }
                }

                val baseJs = jsBytes.toString(Charsets.UTF_8)
                val fallbackSts = STS_REGEX.findAll(baseJs)
                    .firstNotNullOfOrNull { it.groupValues[1].toIntOrNull() }
                val fallbackOps = extractOps(baseJs)
                val fallbackNOps = extractNOps(baseJs)

                PlayerScript(fallbackSts, fallbackOps, fallbackNOps, nativePtr = 0L)
            }.getOrDefault(PlayerScript(null, emptyList()))

            // Sadece geçerli çözümleyici veya sts içeren script önbelleğe alınır;
            // ağ hatası veya boş dönüş durumunda zehirli boş kayıt kilitlenmez.
            val isCacheable = loaded.nativePtr != 0L || loaded.ops.isNotEmpty() ||
                loaded.nOps.isNotEmpty() || loaded.sts != null
            synchronized(nativeLock) {
                if (scriptGeneration.get() != generationAtStart) {
                    if (loaded.nativePtr != 0L) {
                        NativeBridge.freeCipherScript(loaded.nativePtr)
                    }
                    return@withLock PlayerScript(null, emptyList())
                }
                if (isCacheable) {
                    cached.compareAndSet(null, loaded)
                }
            }
            cached.get() ?: loaded
        }
    }

    /**
     * Native decipher/deobfuscate başarısız olduğunda Kotlin fallback'ini yalnız o an bir kez
     * hesaplar. Başarılı hesapta fallbackJsUrl temizlenir; ağ hatasında veya boş bayt
     * dönüşünde de retry fırtınasını önlemek için cache'deki kopyada fallbackJsUrl temizlenir.
     *
     * Eşzamanlı çağrılar [fallbackMutex] ile tek uçuş (single-flight) yapılır: kilit
     * yalnız indirmeyi sarar; kilit alındıktan sonra cache yeniden kontrol edilir, böylece
     * ilk korutinin indirmesi bitince bekleyen korutin aynı JS'i tekrar indirmez.
     * Bu fonksiyon [nativeLock] veya [mutex] tutmaz ve içeriden de almaz (deadlock yok).
     */
    private suspend fun ensureKotlinFallback(script: PlayerScript): PlayerScript {
        return fallbackMutex.withLock {
            val current = cached.get()
            if (current !== script || current?.fallbackJsUrl == null) return@withLock current ?: script
            val fallbackJsUrl = script.fallbackJsUrl ?: return@withLock script
            val updated = try {
                val bytes = fallbackJsLoaderOverride?.invoke(fallbackJsUrl) ?: client.getBytes(fallbackJsUrl)
                if (bytes.isEmpty()) {
                    cached.compareAndSet(script, script.copy(fallbackJsUrl = null))
                    return@withLock script
                }
                val baseJs = bytes.toString(Charsets.UTF_8)
                script.copy(
                    ops = extractOps(baseJs),
                    nOps = extractNOps(baseJs),
                    fallbackJsUrl = null,
                )
            } catch (t: Throwable) {
                cached.compareAndSet(script, script.copy(fallbackJsUrl = null))
                return@withLock script
            }
            cached.compareAndSet(script, updated)
            updated
        }
    }

    internal fun extractOps(baseJs: String): List<Op> {
        val caller = DECIPHER_CALLER.find(baseJs) ?: return emptyList()
        val helperName = caller.groupValues[1]
        val callerBody = caller.groupValues[3]

        val helperObject = HELPER_OBJECT_REGEX.findAll(baseJs)
            .firstOrNull { it.groupValues[1] == helperName }
            ?.groupValues?.get(2) ?: return emptyList()

        val kinds = mutableMapOf<String, Kind>()
        for (member in FUNCTION_MEMBER_REGEX.findAll(helperObject)) {
            val name = member.groupValues[1]
            val body = member.groupValues[3]
            kinds[name] = when {
                "reverse" in body -> Kind.REVERSE
                "splice" in body -> Kind.SLICE
                "%" in body -> Kind.SWAP
                else -> return emptyList() // unknown transform → give up safely
            }
        }

        val ops = mutableListOf<Op>()
        for (match in TRANSFORM_CALL.findAll(callerBody)) {
            val method = match.groupValues[1]
            val kind = kinds[method] ?: return emptyList()
            val arg = match.groupValues[2].toIntOrNull()
            ops.add(
                when (kind) {
                    Kind.REVERSE -> Op.Reverse
                    Kind.SLICE -> Op.Slice(arg ?: return emptyList())
                    Kind.SWAP -> Op.Swap(arg ?: return emptyList())
                }
            )
        }
        return ops
    }

    internal fun extractNOps(baseJs: String): List<Op> {
        val allCallers = DECIPHER_CALLER.findAll(baseJs).toList()
        if (allCallers.isEmpty()) return emptyList()

        val decipherCaller = allCallers.first()

        // 1. Search for explicit .get("n") reference
        val nMatch = N_FUNC_CALL_REGEX.find(baseJs)
        val nFuncName = nMatch?.groupValues?.get(1)

        val nCaller = if (nFuncName != null) {
            allCallers.firstOrNull { it.groupValues[1] == nFuncName }
        } else {
            null
        } ?: allCallers.firstOrNull { it.groupValues[1] != decipherCaller.groupValues[1] }
          ?: return emptyList()

        val helperName = nCaller.groupValues[1]
        val callerBody = nCaller.groupValues[3]

        val helperObject = HELPER_OBJECT_REGEX.findAll(baseJs)
            .firstOrNull { it.groupValues[1] == helperName }
            ?.groupValues?.get(2) ?: return emptyList()

        val kinds = mutableMapOf<String, Kind>()
        for (member in FUNCTION_MEMBER_REGEX.findAll(helperObject)) {
            val name = member.groupValues[1]
            val body = member.groupValues[3]
            kinds[name] = when {
                "reverse" in body -> Kind.REVERSE
                "splice" in body -> Kind.SLICE
                "%" in body -> Kind.SWAP
                else -> return emptyList() // unknown transform → give up safely
            }
        }

        val ops = mutableListOf<Op>()
        for (match in TRANSFORM_CALL.findAll(callerBody)) {
            val method = match.groupValues[1]
            val kind = kinds[method] ?: return emptyList()
            val arg = match.groupValues[2].toIntOrNull()
            ops.add(
                when (kind) {
                    Kind.REVERSE -> Op.Reverse
                    Kind.SLICE -> Op.Slice(arg ?: return emptyList())
                    Kind.SWAP -> Op.Swap(arg ?: return emptyList())
                }
            )
        }
        return ops
    }

    private fun applyOps(input: String, ops: List<Op>): String {
        var chars = input.toCharArray()
        for (op in ops) {
            when (op) {
                is Op.Reverse -> chars.reverse()
                is Op.Slice -> if (op.index in 0..chars.size) chars = chars.copyOfRange(op.index, chars.size)
                is Op.Swap -> if (chars.isNotEmpty()) {
                    val pos = op.index % chars.size
                    val tmp = chars[0]
                    chars[0] = chars[pos]
                    chars[pos] = tmp
                }
            }
        }
        return String(chars)
    }

    companion object {
        private val PLAYER_JS_URL = Regex("""/s/player/[A-Za-z0-9$/_\\-]+/base\.js""")
        private val STS_REGEX = Regex("""["']?STS["']?\s*[:=]\s*"?(\d{5,})"?""")
        private val N_PARAM_REGEX = Regex("([?&]n=)([^&]+)")
        internal val N_FUNC_CALL_REGEX = Regex(
            """(?:\.get\(["']n["']\)|\[["']n["']\]|\bget\(["']n["']\))(?:\s*(?:&&|\?\.|\.)\s*(?:\([A-Za-z0-9_$]{1,32}\s*=\s*)?|[\s\S]{0,120}?\.set\(["']n["']\s*,\s*(?:\(?[A-Za-z0-9_$]{1,32}\s*=\s*)?)([A-Za-z0-9_$]{1,32})\s*(?:\(|\[)"""
        )

        // Xf=function(a){a=a.split("");Xf.pz(a,3);...;return a.join("")}
        internal val DECIPHER_CALLER = Regex(
            "(?<![A-Za-z0-9_\\$])([A-Za-z0-9_\\$]{1,32})\\s*=\\s*function\\(\\s*([A-Za-z0-9_\\$]{1,32})\\s*\\)\\s*\\{" +
                "\\s*(?:var\\s+)?\\2\\s*=\\s*\\2\\.split\\(\\s*\"\"\\s*\\)\\s*;(.{5,800}?)return\\s+\\2\\.join\\(\\s*\"\"\\s*\\)\\s*\\}",
            RegexOption.DOT_MATCHES_ALL,
        )

        // var Xf = {pz:function(a,b){a.splice(0,b)}, kS:function(a){a.reverse()}, ...};
        internal val HELPER_OBJECT_REGEX = Regex(
            "var\\s+([A-Za-z0-9_\\$]{1,32})\\s*=\\s*\\{(.*?)\\}\\s*;",
            RegexOption.DOT_MATCHES_ALL,
        )

        internal val FUNCTION_MEMBER_REGEX = Regex(
            "([A-Za-z0-9_\\$]{1,32})\\s*:\\s*function\\s*\\(([^)]*)\\)\\s*\\{(.{0,300}?)\\}",
            RegexOption.DOT_MATCHES_ALL,
        )

        // Xf.pz(a,3) / Xf.kS(a,40) / Xf.kS(a)
        internal val TRANSFORM_CALL = Regex("[A-Za-z0-9_\\$]{1,32}\\.([A-Za-z0-9_\\$]{1,32})\\(\\s*[A-Za-z0-9_\\$]{1,32}\\s*(?:,\\s*(\\d+))?\\s*\\)")
    }
}
