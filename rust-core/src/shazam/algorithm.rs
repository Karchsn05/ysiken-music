//! Shazam ses parmak izi motoru — Rust native port.
//!
//! Kaynak algoritma: SongRec (marin-m/SongRec, GPL-3.0) ve Audile'nin Rust
//! native portu (AudileTeam/Audile, GPL-3.0). Bu modül, projedeki SAF Kotlin
//! çevirisi (`ShazamFingerprint.kt`) ile BİREBİR aynı hesaplamayı yapar:
//! aynı Hanning formülü, aynı radix-2 FFT (önceden hesaplanmış twiddle
//! tabloları), aynı tepe yayma/tanınma eşikleri. Birebirlik, `tests::golden`
//! altın-girdi testiyle Kotlin birim testindeki aynı sabitle kilitlenir.
//!
//! realfft/rustfft bilinçli KULLANILMADI: farklı butterfly sıralaması
//! son ULP'de farklı büyüklükler üretir ve Kotlin hattıyla bayt-bayt
//! uyum bozulurdu. Önceden hesaplanmış twiddle tabloları + sıfır tahsisatlı
//! iç döngüler zaten Kotlin'in ~400-800 ms'sini ~10-15 ms'ye indirir.
//!
//! GİRİŞ: mono 16-bit 16 kHz PCM örnekleri (DirectByteBuffer'dan sıfır-kopya
//! dilim). ÇIKIŞ: encode edilmemiş imza (`DecodedSignature`).

pub const SAMPLE_RATE_HZ: u32 = 16_000;
const WINDOW: usize = 2048;
const HOP: usize = 128;
const FFT_BINS: usize = 1025; // 2048/2 + 1
const RING_MASK: usize = WINDOW - 1;
const SPREAD_RING: usize = 256;
const SPREAD_RING_MASK: usize = SPREAD_RING - 1;

/// Bir Shazam tepe noktası (FFT geçişi, log-büyüklük, düzeltilmiş frekans bin'i).
/// `peak_magnitude` Kotlin'deki gibi i32 tutulur; kutulama sırasında u16'ya
/// iki-tümleyen sarılır (negatif değerler SongRec sözleşmesiyle aynı baytları üretir).
#[derive(Debug, Clone)]
pub struct FrequencyPeak {
    pub fft_pass_number: u32,
    pub peak_magnitude: i32,
    pub corrected_peak_frequency_bin: u16,
}

/// Encode edilmemiş imza: örnek bilgisi + 4 frekans bandının tepe listeleri.
#[derive(Debug)]
pub struct DecodedSignature {
    pub sample_rate_hz: u32,
    pub number_samples: u32,
    pub frequency_band_to_sound_peaks: [Vec<FrequencyPeak>; 4],
}

/// numpy.hanning(2050)[1:-1] analitik karşılığı (Kotlin ile aynı formül):
/// HANNING[k] = 0.5 * (1 - cos(2π·(k+1)/2049)), k = 0..2047.
static HANNING: std::sync::OnceLock<[f32; WINDOW]> = std::sync::OnceLock::new();

fn hanning() -> &'static [f32; WINDOW] {
    HANNING.get_or_init(|| {
        let mut table = [0f32; WINDOW];
        for (k, slot) in table.iter_mut().enumerate() {
            *slot = (0.5 * (1.0 - (2.0 * std::f64::consts::PI * (k as f64 + 1.0) / 2049.0).cos())) as f32;
        }
        table
    })
}

/// Bit tersleme tablosu (radix-2, n=2048).
static BIT_REVERSAL: std::sync::OnceLock<[u32; WINDOW]> = std::sync::OnceLock::new();

fn bit_reversal() -> &'static [u32; WINDOW] {
    BIT_REVERSAL.get_or_init(|| {
        let mut bits = 0u32;
        while 1i32 << bits < WINDOW as i32 {
            bits += 1;
        }
        let mut rev = [0u32; WINDOW];
        for (i, slot) in rev.iter_mut().enumerate() {
            let mut x = i as u32;
            let mut r = 0u32;
            for _ in 0..bits {
                r = (r << 1) | (x & 1);
                x >>= 1;
            }
            *slot = r;
        }
        rev
    })
}

static COS_TABLE: std::sync::OnceLock<[f32; WINDOW / 2]> = std::sync::OnceLock::new();
static SIN_TABLE: std::sync::OnceLock<[f32; WINDOW / 2]> = std::sync::OnceLock::new();

fn twiddle_tables() -> (&'static [f32; WINDOW / 2], &'static [f32; WINDOW / 2]) {
    let cos_t = COS_TABLE.get_or_init(|| {
        let mut t = [0f32; WINDOW / 2];
        for (i, slot) in t.iter_mut().enumerate() {
            *slot = (2.0 * std::f64::consts::PI * i as f64 / WINDOW as f64).cos() as f32;
        }
        t
    });
    let sin_t = SIN_TABLE.get_or_init(|| {
        let mut t = [0f32; WINDOW / 2];
        for (i, slot) in t.iter_mut().enumerate() {
            *slot = (2.0 * std::f64::consts::PI * i as f64 / WINDOW as f64).sin() as f32;
        }
        t
    });
    (cos_t, sin_t)
}

/// Kotlin `ln(Float)` anlamsızı (Double üzerinde hesaplayıp f32'ye kırpar):
/// f64 ln uygulamaları arasındaki 1-ULP farkı f32'ye kırpımda pratikte yok olur.
#[inline]
fn kotlin_ln_f32(x: f32) -> f32 {
    (x as f64).ln() as f32
}

/// Mono 16-bit 16 kHz örneklerden Shazam imzası üretir.
/// Girdi HOP'un katı olmasın sorun değil (kısa kuyruk atılır); boş girdi
/// tepe-içermeyen geçerli bir başlık imzası üretir.
pub fn make_signature_from_buffer(samples: &[i16]) -> DecodedSignature {
    let mut ring = [0i16; WINDOW];
    let mut ring_index = 0usize;
    // 2 × 256 × 1025 f32 ≈ 2 MB — JNI thread stack'ine sığmaz, heap'e alınır
    // (tanıma başına bir kez; JVM heap'ine hiç dokunmaz).
    let mut fft_outputs = vec![[0f32; FFT_BINS]; SPREAD_RING];
    let mut spread_outputs = vec![[0f32; FFT_BINS]; SPREAD_RING];
    let mut fft_index = 0usize;
    let mut spread_index = 0usize;
    let mut num_spread_ffts_done: u32 = 0;

    let estimated_peaks_per_band = samples.len() / HOP;
    let mut bands: [Vec<FrequencyPeak>; 4] =
        std::array::from_fn(|_| Vec::with_capacity(estimated_peaks_per_band));
    let mut reordered = [0f32; WINDOW];
    let mut fft_re = [0f32; WINDOW];
    let mut fft_im = [0f32; WINDOW];
    let mut spread_copy = [0f32; FFT_BINS];
    let hanning = hanning();

    let mut position = 0usize;
    while position + HOP <= samples.len() {
        // 1) 128 örneği ring buffer'a yaz
        for i in 0..HOP {
            ring[(ring_index + i) & RING_MASK] = samples[position + i];
        }
        ring_index = (ring_index + HOP) & RING_MASK;

        // 2) Yeniden sırala (en yeni veri sonda) + Hanning penceresi
        for i in 0..WINDOW {
            reordered[i] = ring[(i + ring_index) & RING_MASK] as f32 * hanning[i];
        }

        // 3) FFT → güç spektrumu (1<<17 normalize, min clamp 1e-10)
        fft_real_magnitude(&reordered, &mut fft_re, &mut fft_im, &mut fft_outputs[fft_index]);
        fft_index = (fft_index + 1) & SPREAD_RING_MASK;

        // 4) Tepe yayma: frekans alanı (pos..pos+2) + zaman alanı (1/3/6 geriye)
        {
            let current_spread = &mut spread_outputs[spread_index];
            current_spread.copy_from_slice(&fft_outputs[(fft_index + SPREAD_RING - 1) & SPREAD_RING_MASK]);
            for p in 0..=1022usize {
                if current_spread[p + 1] > current_spread[p] {
                    current_spread[p] = current_spread[p + 1];
                }
                if current_spread[p + 2] > current_spread[p] {
                    current_spread[p] = current_spread[p + 2];
                }
            }
        }
        spread_copy.copy_from_slice(&spread_outputs[spread_index]);
        for former in [1usize, 3, 6] {
            let former_spread = &mut spread_outputs[(spread_index + SPREAD_RING - former) & SPREAD_RING_MASK];
            for p in 0..FFT_BINS {
                if spread_copy[p] > former_spread[p] {
                    former_spread[p] = spread_copy[p];
                }
            }
        }
        spread_index = (spread_index + 1) & SPREAD_RING_MASK;
        num_spread_ffts_done += 1;

        // 5) Tepe tanıma (46. yaymadan itibaren)
        if num_spread_ffts_done >= 46 {
            recognize_peaks(
                &fft_outputs[(fft_index + SPREAD_RING - 46) & SPREAD_RING_MASK],
                &spread_outputs[(spread_index + SPREAD_RING - 49) & SPREAD_RING_MASK],
                &spread_outputs,
                spread_index,
                num_spread_ffts_done - 46,
                &mut bands,
            );
        }
        position += HOP;
    }

    DecodedSignature {
        sample_rate_hz: SAMPLE_RATE_HZ,
        number_samples: samples.len() as u32,
        frequency_band_to_sound_peaks: bands,
    }
}

#[allow(clippy::needless_range_loop)]
fn recognize_peaks(
    fft_minus_46: &[f32; FFT_BINS],
    fft_minus_49: &[f32; FFT_BINS],
    spread: &[[f32; FFT_BINS]],
    spread_index: usize,
    fft_pass_number: u32,
    bands: &mut [Vec<FrequencyPeak>; 4],
) {
    for bin in 10..=1014usize {
        let magnitude = fft_minus_46[bin];
        if magnitude < 1.0f32 / 64.0 || magnitude < fft_minus_49[bin - 1] {
            continue;
        }

        // Frekans alanında yerel tepe (komşu offset'ler SongRec sözleşmesi)
        let mut max_neighbor = 0f32;
        for offset in [-10i32, -7, -4, -3, 1, 2, 5, 8] {
            let v = fft_minus_49[(bin as i32 + offset) as usize];
            if v > max_neighbor {
                max_neighbor = v;
            }
        }
        if magnitude <= max_neighbor {
            continue;
        }

        // Zaman alanında yerel tepe (diğer yayma tamponları)
        for offset in [
            -53i32, -45, 165, 172, 179, 186, 193, 200, 214, 221, 228, 235, 242, 249,
        ] {
            let v = spread[((spread_index as i32 + offset) & SPREAD_RING_MASK as i32) as usize][bin - 1];
            if v > max_neighbor {
                max_neighbor = v;
            }
        }
        if magnitude <= max_neighbor {
            continue;
        }

        let peak_magnitude = kotlin_ln_f32(magnitude.max(1.0f32 / 64.0)) * 1477.3f32 + 6144.0f32;
        let peak_before = kotlin_ln_f32(fft_minus_46[bin - 1].max(1.0f32 / 64.0)) * 1477.3f32 + 6144.0f32;
        let peak_after = kotlin_ln_f32(fft_minus_46[bin + 1].max(1.0f32 / 64.0)) * 1477.3f32 + 6144.0f32;

        let variation1 = peak_magnitude * 2.0f32 - peak_before - peak_after;
        // Tepe eğriliği pozitif olmalı; 0/negatif bozuklukta çöp peak yazma
        // (referans assert ediyor, Kotlin güvenli biçimde atlıyor).
        if variation1 <= 0.0f32 {
            continue;
        }
        let variation2 = (peak_after - peak_before) * 32.0f32 / variation1;

        let corrected_bin = ((bin as i32 * 64) + (variation2 as i32)) as u16;
        let frequency_hz = corrected_bin as f64 * (SAMPLE_RATE_HZ as f64 / 2.0 / 1024.0 / 64.0);

        let band = match frequency_hz as i32 {
            250..=519 => 0usize,
            520..=1449 => 1,
            1450..=3499 => 2,
            3500..=5500 => 3,
            _ => continue,
        };
        bands[band].push(FrequencyPeak {
            fft_pass_number,
            peak_magnitude: peak_magnitude as i32,
            corrected_peak_frequency_bin: corrected_bin,
        });
    }
}

#[cfg(target_arch = "aarch64")]
#[inline]
unsafe fn butterfly_stage_neon(
    re: &mut [f32; WINDOW],
    im: &mut [f32; WINDOW],
    cos_table: &[f32; WINDOW / 2],
    sin_table: &[f32; WINDOW / 2],
    half: usize,
    step: usize,
    start: usize,
) {
    use core::arch::aarch64::*;
    let mut tw = 0usize;
    let mut k = start;
    let end = start + half;

    if half >= 4 {
        let four_step = step * 4;
        while k + 3 < end {
            let c_arr = [cos_table[tw], cos_table[tw + step], cos_table[tw + step * 2], cos_table[tw + step * 3]];
            let s_arr = [sin_table[tw], sin_table[tw + step], sin_table[tw + step * 2], sin_table[tw + step * 3]];
            tw += four_step;

            let c = vld1q_f32(c_arr.as_ptr());
            let s = vld1q_f32(s_arr.as_ptr());

            let yr = vld1q_f32(re.as_ptr().add(k + half));
            let yi = vld1q_f32(im.as_ptr().add(k + half));

            // tre = yr * c + yi * s
            let tre = vaddq_f32(vmulq_f32(yr, c), vmulq_f32(yi, s));
            // tim = yi * c - yr * s
            let tim = vsubq_f32(vmulq_f32(yi, c), vmulq_f32(yr, s));

            let rk = vld1q_f32(re.as_ptr().add(k));
            let ik = vld1q_f32(im.as_ptr().add(k));

            vst1q_f32(re.as_mut_ptr().add(k + half), vsubq_f32(rk, tre));
            vst1q_f32(im.as_mut_ptr().add(k + half), vsubq_f32(ik, tim));
            vst1q_f32(re.as_mut_ptr().add(k), vaddq_f32(rk, tre));
            vst1q_f32(im.as_mut_ptr().add(k), vaddq_f32(ik, tim));

            k += 4;
        }
    }

    while k < end {
        let c = cos_table[tw];
        let s = sin_table[tw];
        tw += step;
        let yr = re[k + half];
        let yi = im[k + half];
        let tre = yr * c + yi * s;
        let tim = yi * c - yr * s;
        re[k + half] = re[k] - tre;
        im[k + half] = im[k] - tim;
        re[k] += tre;
        im[k] += tim;
        k += 1;
    }
}

#[cfg(target_arch = "aarch64")]
#[inline]
unsafe fn calc_power_neon(re: &[f32; WINDOW], im: &[f32; WINDOW], out: &mut [f32; FFT_BINS]) {
    use core::arch::aarch64::*;
    let inv_scale = vdupq_n_f32(1.0f32 / 131_072.0f32);
    let min_p = vdupq_n_f32(1e-10f32);
    let simd_end = FFT_BINS - (FFT_BINS % 4);
    let mut k = 0usize;
    while k < simd_end {
        let r = vld1q_f32(re.as_ptr().add(k));
        let i = vld1q_f32(im.as_ptr().add(k));
        let rr = vmulq_f32(r, r);
        let ii = vmulq_f32(i, i);
        let sum = vaddq_f32(rr, ii);
        let scaled = vmulq_f32(sum, inv_scale);
        let clamped = vmaxq_f32(scaled, min_p);
        vst1q_f32(out.as_mut_ptr().add(k), clamped);
        k += 4;
    }
    while k < FFT_BINS {
        let r = *re.get_unchecked(k);
        let i = *im.get_unchecked(k);
        let p = (r * r + i * i) / 131_072.0f32;
        *out.get_unchecked_mut(k) = if p < 1e-10f32 { 1e-10f32 } else { p };
        k += 1;
    }
}

/// Gerçek girişli radix-2 FFT (n=2048); güç spektrumu out[0..1024]'e yazılır.
/// Kotlin `fftRealMagnitude` ile birebir (aynı twiddle/bit-reversal düzeni).
fn fft_real_magnitude(
    input: &[f32; WINDOW],
    re: &mut [f32; WINDOW],
    im: &mut [f32; WINDOW],
    out: &mut [f32; FFT_BINS],
) {
    let bitrev = bit_reversal();
    let (cos_table, sin_table) = twiddle_tables();

    for i in 0..WINDOW {
        let j = bitrev[i] as usize;
        re[j] = input[i];
        im[j] = 0.0;
    }

    let mut size = 2usize;
    while size <= WINDOW {
        let half = size / 2;
        let step = WINDOW / size;
        let mut start = 0usize;
        while start < WINDOW {
            #[cfg(target_arch = "aarch64")]
            unsafe {
                butterfly_stage_neon(re, im, &cos_table, &sin_table, half, step, start);
            }
            #[cfg(not(target_arch = "aarch64"))]
            {
                let mut tw = 0usize;
                for k in start..start + half {
                    let c = cos_table[tw];
                    let s = sin_table[tw];
                    tw += step;
                    let yr = re[k + half];
                    let yi = im[k + half];
                    let tre = yr * c + yi * s;
                    let tim = yi * c - yr * s;
                    re[k + half] = re[k] - tre;
                    im[k + half] = im[k] - tim;
                    re[k] += tre;
                    im[k] += tim;
                }
            }
            start += size;
        }
        size <<= 1;
    }

    #[cfg(target_arch = "aarch64")]
    unsafe {
        calc_power_neon(re, im, out);
    }
    #[cfg(not(target_arch = "aarch64"))]
    {
        for k in 0..FFT_BINS {
            let p = (re[k] * re[k] + im[k] * im[k]) / 131_072.0f32; // 1 << 17
            out[k] = if p < 1e-10f32 { 1e-10f32 } else { p };
        }
    }
}

// ---------------------------------------------------------------------------
// Host testleri (cargo test) — altın girdi Kotlin birim testiyle AYNI saf
// tamsayı aritmetiğini kullanır (sin/ln yok) → JVM/Rust bağımsız determinizm.
// ---------------------------------------------------------------------------

#[cfg(test)]
mod tests {
    use super::*;

    /// Altın girdi: LCG beyaz gürültüsü + LCG'den türetilen yavaş zarf
    /// (512 örnekte bir güncellenir). Durağan olmayan spektrum → gerçek
    /// Shazam tepe kapıları açılır. Tamamı tamsayı işlemleri → her iki
    /// platformda bit-biti aynı örnekler.
    pub fn golden_input() -> Vec<i16> {
        let n = 16_000usize;
        let mut s1: i64 = -6196717295094154321;
        let mut s2: i64 = 7905747953502321511;
        let mut env_amp: i64 = 8000;
        let mut samples = Vec::with_capacity(n);
        for i in 0..n {
            s1 = s1
                .wrapping_mul(6364136223846793005)
                .wrapping_add(1442695040888963407);
            let noise = ((s1 >> 33) & 0xFFFF) - 32768;
            if i % 512 == 0 {
                s2 = s2
                    .wrapping_mul(6364136223846793005)
                    .wrapping_add(1442695040888963407);
                env_amp = 2000 + ((s2 >> 33) & 0x1FFF);
            }
            samples.push(((noise * env_amp) / 32768) as i16);
        }
        samples
    }

    /// Kotlin ShazamFingerprintGoldenTest'teki sabitle birebir kilitli.
    /// İki uygulama aynı anda kayarsa testler ayrı ayrı kırmızıya döner.
    const GOLDEN_HEX: &str = "8025feca10d93c69e4010000009c1194000000000000000000000000000000180000000000000000804d000000007c0000000040e401000040000360190000000e855e6c0e013c607c0b00ea5e520f03b062a80831a562520b00000041000360500000000d8d62872a01ef61c918024f63a921040c604813019262662d08c45d19250c7761e91410da61d816004e62c01b0115608d2408c063cb1802e062f0110079646c2a010f63ae1e01aa64fe29077d632d1b42000360af0000000dc55cc434012b620558019a63a74800ae61186d019b60814201a460ff3f00bf61674d00ac612e5b01ba609b3e02bd5da4330026624554008061006603fc5d013107545d92520bbf60d337004161fa590912602250039e5fbd4700c160424b03a5637560011c61f23602fb63ca3900ba61584e01ce62c74300915f746b012a6106470511624a62011661eb4e00c163565e014e63d256015d62b63400ef628f5b00aa6515660769623f65029361005d0043000360a00000000cf4606c91007b6189990150613c7202135fbcae0133614475001e65147c045961b38b007261d5a000835eaaad01f55fce8200ff6205a50ab56000820ad361c88301b760cf930ef460b49c038f63a88a00f25eb6a6029460ceac04de60029302a764918e0059653996007d62e9a50140657d70004b623086013264707500ba62877d00616386800044664caa01736001920094615c9905c5613c8f02d360b981";

    #[test]
    fn golden_input_dort_bantta_dolu_tepe_uretir() {
        let sig = make_signature_from_buffer(&golden_input());
        let counts: Vec<usize> = sig
            .frequency_band_to_sound_peaks
            .iter()
            .map(|b| b.len())
            .collect();
        let total: usize = counts.iter().sum();
        assert!(total >= 30, "tepe sayısı az: {:?}", counts);
        for (band, c) in counts.iter().enumerate() {
            assert!(*c > 0, "bant {} boş: {:?}", band, counts);
        }
    }

    #[test]
    fn golden_hex_kotlin_hattiyla_bayt_bayt_uyumlu() {
        let bin = make_signature_from_buffer(&golden_input()).encode_to_binary();
        let hex: String = bin.iter().map(|b| format!("{:02x}", b)).collect();
        println!("GOLDEN_HEX({} bayt): {}", bin.len(), hex);
        assert_eq!(hex, GOLDEN_HEX, "Rust hattı altın sabitten saptı");
    }

    #[test]
    fn peak_bands_reserve_capacity_from_sample_length() {
        let samples = vec![0i16; HOP * 24];
        let signature = make_signature_from_buffer(&samples);
        for band in signature.frequency_band_to_sound_peaks {
            assert!(band.capacity() >= samples.len() / HOP);
        }
    }

    #[test]
    fn bos_ve_kisa_girdi_paniklemeksizin_gecerli_kutu_uretir() {
        for len in [0usize, 1, 127, 128, 129, 511] {
            let input: Vec<i16> = (0..len).map(|i| (i as i16).wrapping_mul(37)).collect();
            let bin = make_signature_from_buffer(&input).encode_to_binary();
            assert!(bin.len() >= 56, "len={} kutu çok küçük", len);
            assert_eq!(
                u32::from_le_bytes(bin[0..4].try_into().unwrap()),
                0xcafe_2580,
                "len={} magic1 bozuk",
                len
            );
            let stored = u32::from_le_bytes(bin[8..12].try_into().unwrap());
            assert_eq!(stored as usize, bin.len() - 48, "len={} boyut alanı", len);
        }
    }
}
