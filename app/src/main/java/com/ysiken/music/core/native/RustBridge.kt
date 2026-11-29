package com.ysiken.music.core.native

import android.util.Log

/**
 * JNI Bridge connecting Kotlin directly to libysiken_core.so for YouTube cipher and n-sig deobfuscation.
 */
object RustBridge {
    private const val TAG = "RustBridge"

    val isAvailable: Boolean

    init {
        var loaded = false
        try {
            System.loadLibrary("ysiken_core")
            loaded = true
        } catch (t: Throwable) {
            Log.w(TAG, "RustBridge: ysiken_core native library load failed: ${t.message}")
            loaded = false
        }
        isAvailable = loaded
    }

    external fun nativeDeobfuscateN(scrambled: String): String
    external fun nativeDeobfuscateNWithPtr(scriptPtr: Long, scrambled: String): String
}
