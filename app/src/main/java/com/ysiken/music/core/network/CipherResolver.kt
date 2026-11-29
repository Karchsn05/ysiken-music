package com.ysiken.music.core.network

import com.ysiken.music.core.native.NativeBridge
import com.ysiken.music.core.native.RustBridge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URLDecoder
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
    )

    private val cached = AtomicReference<PlayerScript?>(null)
    private val mutex = Mutex()

    suspend fun deobfuscateN(scrambled: String): String {
        if (scrambled.isEmpty()) return ""
        return try {
            val script = loadPlayerScript()
            if (RustBridge.isAvailable) {
                val res = runCatching {
                    if (script.nativePtr != 0L) {
                        RustBridge.nativeDeobfuscateNWithPtr(script.nativePtr, scrambled)
                    } else {
                        RustBridge.nativeDeobfuscateN(scrambled)
                    }
                }.getOrDefault("")
                if (res.isEmpty() || res == scrambled) {
                    if (script.nOps.isNotEmpty()) applyOps(scrambled, script.nOps) else scrambled
                } else {
                    res
                }
            } else if (script.nOps.isNotEmpty()) {
                applyOps(scrambled, script.nOps)
            } else {
                scrambled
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
        val old = cached.getAndSet(null)
        if (old != null && old.nativePtr != 0L) {
            NativeBridge.freeCipherScript(old.nativePtr)
        }
    }

    internal fun setCachedPlayerScriptForTesting(
        sts: Int?,
        ops: List<Op>,
        nOps: List<Op> = emptyList(),
        nativePtr: Long = 0L,
    ) {
        cached.set(PlayerScript(sts, ops, nOps, nativePtr))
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

        val deciphered = if (script.nativePtr != 0L) {
            NativeBridge.decipher(script.nativePtr, scrambled) ?: if (script.ops.isNotEmpty()) applyOps(scrambled, script.ops) else null
        } else if (script.ops.isNotEmpty()) {
            applyOps(scrambled, script.ops)
        } else null

        if (deciphered.isNullOrEmpty()) return null
        return url + "&" + (params["sp"] ?: "sig") + "=" + deciphered
    }

    private suspend fun loadPlayerScript(): PlayerScript {
        cached.get()?.let { return it }
        return mutex.withLock {
            cached.get()?.let { return@withLock it }
            val loaded = runCatching {
                val html = client.getBody("https://music.youtube.com/")
                val normalized = html.replace("\\/", "/")
                val jsPath = PLAYER_JS_URL.find(normalized)?.value ?: return@runCatching PlayerScript(null, emptyList())
                val jsBytes = client.getBytes("https://music.youtube.com$jsPath")

                val baseJs = jsBytes.toString(Charsets.UTF_8)
                val fallbackSts = STS_REGEX.findAll(baseJs)
                    .firstNotNullOfOrNull { it.groupValues[1].toIntOrNull() }
                val fallbackOps = extractOps(baseJs)
                val fallbackNOps = extractNOps(baseJs)

                if (NativeBridge.isNativeAvailable && jsBytes.isNotEmpty()) {
                    val ptr = NativeBridge.parseCipherScript(jsBytes)
                    if (ptr != 0L) {
                        val nativeSts = NativeBridge.getCipherSts(ptr)
                        val sts = if (nativeSts > 0) nativeSts else fallbackSts
                        return@runCatching PlayerScript(sts, fallbackOps, fallbackNOps, nativePtr = ptr)
                    }
                }

                PlayerScript(fallbackSts, fallbackOps, fallbackNOps, nativePtr = 0L)
            }.getOrDefault(PlayerScript(null, emptyList()))

            // Sadece geçerli çözümleyici veya sts içeren script önbelleğe alınır;
            // ağ hatası veya boş dönüş durumunda zehirli boş kayıt kilitlenmez.
            if (loaded.nativePtr != 0L || loaded.ops.isNotEmpty() || loaded.nOps.isNotEmpty() || loaded.sts != null) {
                cached.compareAndSet(null, loaded)
            }
            cached.get() ?: loaded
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
