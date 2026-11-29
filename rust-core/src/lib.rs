#[macro_use]
pub mod jni_guard;
pub mod buffer;
pub mod cipher;
pub mod palette;
pub mod search;
pub mod shazam;
pub mod waveform;

use buffer::flat_store::{FlatSongReader, FlatSongRecord, FlatSongStore};
use byteorder::{ByteOrder, LittleEndian};
use cipher::{apply_ops, validate_script_ptr, NativePlayerScript};
use jni::objects::{JByteBuffer, JClass, JString};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_FALSE, JNI_TRUE, JNI_VERSION_1_6};
use jni::{JNIEnv, JavaVM};
use parking_lot::RwLock;
use search::matcher::{normalize_turkish, rank_records};
use std::sync::OnceLock;

static GLOBAL_STORE: OnceLock<RwLock<FlatSongStore>> = OnceLock::new();

fn get_store() -> &'static RwLock<FlatSongStore> {
    GLOBAL_STORE.get_or_init(|| RwLock::new(FlatSongStore::new()))
}

/// Validates and extracts the raw pointer and capacity of a DirectByteBuffer.
/// Throws java/lang/IllegalArgumentException if the buffer object is null,
/// if get_direct_buffer_address returns null (e.g. heap-allocated buffer),
/// or if capacity cannot be determined.
fn get_direct_buffer_checked(
    env: &mut JNIEnv,
    buf: &JByteBuffer,
    name: &str,
) -> Result<(*mut u8, usize), i32> {
    if buf.as_raw().is_null() {
        let _ = env.throw_new(
            "java/lang/IllegalArgumentException",
            format!("Direct buffer '{}' is null", name),
        );
        return Err(-1);
    }
    let ptr = match env.get_direct_buffer_address(buf) {
        Ok(p) => p,
        Err(_) => {
            let _ = env.throw_new(
                "java/lang/IllegalArgumentException",
                format!("Failed to retrieve direct buffer address for '{}'", name),
            );
            return Err(-1);
        }
    };
    if ptr.is_null() {
        let _ = env.throw_new(
            "java/lang/IllegalArgumentException",
            format!("Direct buffer '{}' pointer is null (heap-allocated buffer rejected)", name),
        );
        return Err(-1);
    }
    let cap = match env.get_direct_buffer_capacity(buf) {
        Ok(c) => c,
        Err(_) => {
            let _ = env.throw_new(
                "java/lang/IllegalArgumentException",
                format!("Failed to retrieve direct buffer capacity for '{}'", name),
            );
            return Err(-1);
        }
    };
    Ok((ptr, cap))
}

/// JNI_OnLoad hook: initializes Android logcat logger, installs panic hook to log
/// panics with file/line/column/payload before crashing, and reports JNI_VERSION_1_6.
#[no_mangle]
pub extern "system" fn JNI_OnLoad(
    _vm: JavaVM,
    _reserved: *mut std::ffi::c_void,
) -> jint {
    #[cfg(target_os = "android")]
    {
        android_logger::init_once(
            android_logger::Config::default()
                .with_tag("RustCore")
                .with_max_level(log::LevelFilter::Info),
        );
    }

    std::panic::set_hook(Box::new(|info| {
        let payload = if let Some(s) = info.payload().downcast_ref::<&str>() {
            *s
        } else if let Some(s) = info.payload().downcast_ref::<String>() {
            s.as_str()
        } else {
            "Box<Any>"
        };
        let location = info
            .location()
            .map(|l| format!("{}:{}:{}", l.file(), l.line(), l.column()))
            .unwrap_or_else(|| "unknown location".to_string());
        log::error!("Rust panic caught in RustCore at {}: {}", location, payload);
    }));

    log::info!("JNI_OnLoad initialized RustCore runtime and panic hook");
    JNI_VERSION_1_6
}

/// Initializes native logger and confirms SIMD core viability.
#[no_mangle]
pub extern "system" fn Java_com_ysiken_music_core_native_NativeBridge_nativeInit(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    jni_safe_call!(JNI_FALSE, {
        #[cfg(target_os = "android")]
        {
            android_logger::init_once(
                android_logger::Config::default()
                    .with_tag("ysiken-rust-core")
                    .with_max_level(log::LevelFilter::Info),
            );
        }
        log::info!("ysiken-core initialized successfully with SIMD acceleration");
        JNI_TRUE
    })
}

/// Returns detected SIMD instruction set.
#[no_mangle]
pub extern "system" fn Java_com_ysiken_music_core_native_NativeBridge_nativeGetSimdBackend(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    jni_safe_call!(env, std::ptr::null_mut(), {
        let backend = if cfg!(target_arch = "aarch64") {
            "ARM64 NEON SIMD"
        } else if cfg!(target_arch = "x86_64") {
            "x86_64 AVX2 / SSE4.2"
        } else {
            "Scalar Generic"
        };

        env.new_string(backend)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    })
}

/// Zero-copy batch song ranking:
/// Takes DirectByteBuffer containing encoded candidate songs, scores them in native memory,
/// and writes surviving sorted original indices into `out_indices_buffer`.
#[no_mangle]
pub extern "system" fn Java_com_ysiken_music_core_native_NativeBridge_nativeRankBatch(
    mut env: JNIEnv,
    _class: JClass,
    j_query: JString,
    in_buffer: JByteBuffer,
    in_size: jint,
    out_indices_buffer: JByteBuffer,
) -> jint {
    jni_safe_call!(env, -1, {
        if j_query.as_raw().is_null() {
            let _ = env.throw_new(
                "java/lang/IllegalArgumentException",
                "j_query string cannot be null",
            );
            return -1;
        }

        let query_str = match env.get_string(&j_query) {
            Ok(s) => s.to_str().unwrap_or("").to_string(),
            Err(_) => return -1,
        };
        let clean_query = normalize_turkish(&query_str);

        let (in_ptr, in_cap) = match get_direct_buffer_checked(&mut env, &in_buffer, "in_buffer") {
            Ok(res) => res,
            Err(_) => return -1,
        };
        let safe_in_size = (in_size.max(0) as usize).min(in_cap);
        if safe_in_size == 0 {
            return 0;
        }

        let (out_ptr, out_cap) = match get_direct_buffer_checked(&mut env, &out_indices_buffer, "out_indices_buffer") {
            Ok(res) => res,
            Err(_) => return -1,
        };

        let in_bytes = unsafe { std::slice::from_raw_parts(in_ptr, safe_in_size) };
        let reader = match FlatSongReader::parse(in_bytes) {
            Ok(r) => r,
            Err(err) => {
                log::error!("FlatSongReader parse failed: {}", err);
                return -1;
            }
        };

        let count = reader.count();
        let mut records: Vec<FlatSongRecord> = Vec::with_capacity(count);
        for i in 0..count {
            if let Some(r) = reader.get(i) {
                records.push(r);
            }
        }

        let ranked = rank_records(&clean_query, &records);
        let max_indices = out_cap / 4;
        let out_count = ranked.len().min(max_indices);
        if out_count == 0 {
            return 0;
        }

        // Write u32 indices directly into output buffer (bounded by buffer capacity)
        let out_bytes = unsafe { std::slice::from_raw_parts_mut(out_ptr, out_count * 4) };
        for (i, &(orig_idx, _score)) in ranked.iter().take(out_count).enumerate() {
            LittleEndian::write_u32(&mut out_bytes[i * 4..(i + 1) * 4], orig_idx as u32);
        }

        out_count as jint
    })
}

/// Stores songs into native off-heap storage from a DirectByteBuffer.
#[no_mangle]
pub extern "system" fn Java_com_ysiken_music_core_native_NativeBridge_nativeStoreUpsert(
    mut env: JNIEnv,
    _class: JClass,
    in_buffer: JByteBuffer,
    in_size: jint,
) -> jint {
    jni_safe_call!(env, -1, {
        let (in_ptr, in_cap) = match get_direct_buffer_checked(&mut env, &in_buffer, "in_buffer") {
            Ok(res) => res,
            Err(_) => return -1,
        };
        let safe_in_size = (in_size.max(0) as usize).min(in_cap);
        if safe_in_size == 0 {
            return 0;
        }
        let in_bytes = unsafe { std::slice::from_raw_parts(in_ptr, safe_in_size) };
        let reader = match FlatSongReader::parse(in_bytes) {
            Ok(r) => r,
            Err(_) => return -1,
        };

        let mut store = get_store().write();
        let total = store.upsert_batch(&reader);
        total as jint
    })
}

/// Returns count of tracks cached in off-heap native memory.
#[no_mangle]
pub extern "system" fn Java_com_ysiken_music_core_native_NativeBridge_nativeStoreCount(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    jni_safe_call!(0, {
        get_store().read().len() as jint
    })
}

/// Clears off-heap store.
#[no_mangle]
pub extern "system" fn Java_com_ysiken_music_core_native_NativeBridge_nativeStoreClear(
    _env: JNIEnv,
    _class: JClass,
) {
    jni_safe_call!((), {
        get_store().write().clear();
    })
}

// ---------------------------------------------------------------------------
// FAZ 1 — Shazam ses parmak izi motoru (sıfır-kopya JNI)
// ---------------------------------------------------------------------------

/// Mono 16-bit 16 kHz PCM örneklerinden Shazam imza URI'si üretir.
#[no_mangle]
pub extern "system" fn Java_com_ysiken_music_core_native_NativeBridge_nativeGenerateShazamSignature(
    mut env: JNIEnv,
    _class: JClass,
    samples_buffer: JByteBuffer,
    sample_count: jint,
) -> jstring {
    jni_safe_call!(env, std::ptr::null_mut(), {
        let (ptr, cap) = match get_direct_buffer_checked(&mut env, &samples_buffer, "samples_buffer") {
            Ok(res) => res,
            Err(_) => return std::ptr::null_mut(),
        };
        // i16 örnek sayısı; kapasite dışına taşma asla okunmaz
        let count = (sample_count.max(0) as usize).min(cap / 2);
        if count == 0 {
            return std::ptr::null_mut();
        }

        let samples = unsafe { jni_guard::read_unaligned_values::<i16>(ptr, count) };
        let signature = shazam::make_signature_from_buffer(&samples);
        let uri = signature.encode_to_uri();

        env.new_string(uri)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    })
}

// ---------------------------------------------------------------------------
// FAZ 2 — YouTube cipher deobfuscation (sıfır-kopya bayt taraması)
// ---------------------------------------------------------------------------

/// base.js baytlarını (DirectByteBuffer, UTF-8) ayrıştırır ve native
/// PlayerScript handle'ı (jlong) döndürür; 0 = başarısız (Kotlin fallback).
#[no_mangle]
pub extern "system" fn Java_com_ysiken_music_core_native_NativeBridge_nativeParseCipherScript(
    mut env: JNIEnv,
    _class: JClass,
    js_bytes: JByteBuffer,
    js_len: jint,
) -> jlong {
    jni_safe_call!(env, 0, {
        let (ptr, cap) = match get_direct_buffer_checked(&mut env, &js_bytes, "js_bytes") {
            Ok(res) => res,
            Err(_) => return 0,
        };
        let len = (js_len.max(0) as usize).min(cap);
        if len == 0 {
            return 0;
        }
        let js = unsafe { std::slice::from_raw_parts(ptr, len) };
        let parsed: NativePlayerScript = cipher::parse_player_script(js);
        if parsed.ops.is_empty() && parsed.sts.is_none() {
            return 0;
        }
        cipher::registry::register_script(parsed)
    })
}

/// Handle'daki ops'u karıştırılmış imzaya uygular (Kotlin applyOps ile birebir
/// UTF-16 anlamsızlığı). ops boşsa / handle geçersizse null döner — Kotlin
/// kendi Regex hattına düşer.
#[no_mangle]
pub extern "system" fn Java_com_ysiken_music_core_native_NativeBridge_nativeDecipher(
    mut env: JNIEnv,
    _class: JClass,
    script_ptr: jlong,
    scrambled: JString,
) -> jstring {
    jni_safe_call!(env, std::ptr::null_mut(), {
        let Some(script) = validate_script_ptr(script_ptr) else {
            return std::ptr::null_mut();
        };
        if script.ops.is_empty() {
            return std::ptr::null_mut();
        }
        if scrambled.as_raw().is_null() {
            return std::ptr::null_mut();
        }
        let Ok(scrambled_str) = env.get_string(&scrambled) else {
            return std::ptr::null_mut();
        };
        let scrambled_rust: String = scrambled_str.to_str().unwrap_or("").to_string();

        // Kotlin String.toCharArray() = UTF-16 kod birimleri — birebir aynı
        let units: Vec<u16> = scrambled_rust.encode_utf16().collect();
        let deciphered = apply_ops(units, &script.ops);
        let Ok(result) = String::from_utf16(&deciphered) else {
            return std::ptr::null_mut();
        };

        env.new_string(result)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    })
}

/// Handle'daki signature timestamp (STS); 0 = yok / geçersiz handle.
#[no_mangle]
pub extern "system" fn Java_com_ysiken_music_core_native_NativeBridge_nativeCipherSts(
    _env: JNIEnv,
    _class: JClass,
    script_ptr: jlong,
) -> jint {
    jni_safe_call!(0, {
        match validate_script_ptr(script_ptr) {
            Some(script) => script.sts.unwrap_or(0),
            None => 0,
        }
    })
}

/// Frees a native player script handle from registry.
#[no_mangle]
pub extern "system" fn Java_com_ysiken_music_core_native_NativeBridge_nativeFreeCipherScript(
    _env: JNIEnv,
    _class: JClass,
    script_ptr: jlong,
) -> jboolean {
    jni_safe_call!(JNI_FALSE, {
        if cipher::registry::unregister_script(script_ptr) {
            JNI_TRUE
        } else {
            JNI_FALSE
        }
    })
}


/// Extracts waveform peak samples (0.0..1.0) into `out_waveform_buffer`.
#[no_mangle]
pub extern "system" fn Java_com_ysiken_music_core_native_NativeBridge_nativeExtractWaveform(
    mut env: JNIEnv,
    _class: JClass,
    samples_buffer: JByteBuffer,
    sample_count: jint,
    chunk_size: jint,
    out_waveform_buffer: JByteBuffer,
) -> jint {
    jni_safe_call!(env, -1, {
        let (in_ptr, in_cap) = match get_direct_buffer_checked(&mut env, &samples_buffer, "samples_buffer") {
            Ok(res) => res,
            Err(_) => return -1,
        };
        let count = (sample_count.max(0) as usize).min(in_cap / 2);
        if count == 0 || chunk_size <= 0 {
            return 0;
        }

        let (out_ptr, out_cap) = match get_direct_buffer_checked(&mut env, &out_waveform_buffer, "out_waveform_buffer") {
            Ok(res) => res,
            Err(_) => return -1,
        };

        let max_peaks = (out_cap / std::mem::size_of::<f32>())
            .min(waveform::MAX_WAVEFORM_POINTS);
        if max_peaks == 0 {
            return 0;
        }
        let mut peaks = vec![0.0_f32; max_peaks];
        let sample_bytes = unsafe { std::slice::from_raw_parts(in_ptr, count * 2) };
        let written = waveform::extract_waveform_from_bytes(
            sample_bytes,
            chunk_size as usize,
            &mut peaks,
        );
        unsafe {
            jni_guard::write_unaligned_values(out_ptr, &peaks[..written]);
        }

        written as jint
    })
}

/// Extracts dominant ARGB colors from pixel buffer.
#[no_mangle]
pub extern "system" fn Java_com_ysiken_music_core_native_NativeBridge_nativeExtractPalette(
    mut env: JNIEnv,
    _class: JClass,
    pixels_buffer: JByteBuffer,
    pixel_count: jint,
    k: jint,
    out_colors_buffer: JByteBuffer,
) -> jint {
    jni_safe_call!(env, -1, {
        let (in_ptr, in_cap) = match get_direct_buffer_checked(&mut env, &pixels_buffer, "pixels_buffer") {
            Ok(res) => res,
            Err(_) => return -1,
        };
        let count = (pixel_count.max(0) as usize).min(in_cap / 4);
        if count == 0 || k <= 0 {
            return 0;
        }

        let (out_ptr, out_cap) = match get_direct_buffer_checked(&mut env, &out_colors_buffer, "out_colors_buffer") {
            Ok(res) => res,
            Err(_) => return -1,
        };

        let sample_step = 1 + (count - 1) / palette::MAX_SAMPLED_PIXELS;
        let sampled_pixels: Vec<u32> = (0..count)
            .step_by(sample_step)
            .map(|index| unsafe {
                std::ptr::read_unaligned(in_ptr.add(index * 4).cast::<u32>())
            })
            .collect();
        let colors = palette::extract_dominant_colors(&sampled_pixels, k as usize);

        let max_colors = out_cap / 4;
        let written = colors.len().min(max_colors);
        unsafe {
            jni_guard::write_unaligned_values(out_ptr, &colors[..written]);
        }

        written as jint
    })
}

/// Deobfuscates YouTube 'n' streaming token using native cipher engine.
#[no_mangle]
pub extern "system" fn Java_com_ysiken_music_core_native_RustBridge_nativeDeobfuscateN(
    mut env: JNIEnv,
    _class: JClass,
    j_scrambled: JString,
) -> jstring {
    jni_safe_call!(env, std::ptr::null_mut(), {
        if j_scrambled.as_raw().is_null() {
            let _ = env.throw_new(
                "java/lang/IllegalArgumentException",
                "scrambled n-token string cannot be null",
            );
            return std::ptr::null_mut();
        }
        let scrambled_str = match env.get_string(&j_scrambled) {
            Ok(s) => s.to_str().unwrap_or("").to_string(),
            Err(_) => return std::ptr::null_mut(),
        };
        if scrambled_str.is_empty() {
            return env
                .new_string("")
                .map(|s| s.into_raw())
                .unwrap_or(std::ptr::null_mut());
        }

        let resolved = match cipher::deobfuscate_n(0, &scrambled_str) {
            Some(res) => res,
            None => scrambled_str,
        };

        env.new_string(resolved)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    })
}

/// Deobfuscates YouTube 'n' streaming token using native cipher engine with explicit script handle.
#[no_mangle]
pub extern "system" fn Java_com_ysiken_music_core_native_RustBridge_nativeDeobfuscateNWithPtr(
    mut env: JNIEnv,
    _class: JClass,
    script_ptr: jlong,
    j_scrambled: JString,
) -> jstring {
    jni_safe_call!(env, std::ptr::null_mut(), {
        if j_scrambled.as_raw().is_null() {
            let _ = env.throw_new(
                "java/lang/IllegalArgumentException",
                "scrambled n-token string cannot be null",
            );
            return std::ptr::null_mut();
        }
        let scrambled_str = match env.get_string(&j_scrambled) {
            Ok(s) => s.to_str().unwrap_or("").to_string(),
            Err(_) => return std::ptr::null_mut(),
        };
        if scrambled_str.is_empty() {
            return env
                .new_string("")
                .map(|s| s.into_raw())
                .unwrap_or(std::ptr::null_mut());
        }

        let resolved = match cipher::deobfuscate_n(script_ptr, &scrambled_str) {
            Some(res) => res,
            None => scrambled_str,
        };

        env.new_string(resolved)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    })
}

/// Compatibility export for NativeBridge
#[no_mangle]
pub extern "system" fn Java_com_ysiken_music_core_native_NativeBridge_nativeDeobfuscateN(
    env: JNIEnv,
    class: JClass,
    j_scrambled: JString,
) -> jstring {
    Java_com_ysiken_music_core_native_RustBridge_nativeDeobfuscateN(env, class, j_scrambled)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn null_jstring_and_jbytebuffer_raw_guards_detect_null() {
        let null_str = JString::default();
        assert!(null_str.as_raw().is_null());

        let null_buf = JByteBuffer::default();
        assert!(null_buf.as_raw().is_null());
    }

    #[test]
    fn jni_capacity_clamping_prevents_out_of_bounds_slices() {
        let cap: usize = 64;
        let negative_len: jint = -10;
        let oversized_len: jint = 1024;
        assert_eq!((negative_len.max(0) as usize).min(cap), 0);
        assert_eq!((oversized_len.max(0) as usize).min(cap), 64);
    }

    #[test]
    fn cipher_registry_and_validate_script_ptr_reject_invalid_handles() {
        assert!(validate_script_ptr(0).is_none());
        assert!(validate_script_ptr(-1).is_none());
        assert!(!cipher::registry::unregister_script(0));
    }
}
