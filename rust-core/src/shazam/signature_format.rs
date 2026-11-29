//! Shazam imza kutusu formatı — `reference_signature_format.rs` (SongRec /
//! Audile, GPL-3.0) devrine dayalı Rust portu.
//!
//! Kaçış baytı deltası: fft_pass farkı ≥ 255 olduğunda her iki encoder da
//! `0xff + u32(mutlak geçiş) + delta-baytı(0)` yazar (6 bayt).

use crate::shazam::algorithm::{DecodedSignature, FrequencyPeak};
use crc32fast::Hasher;

const DATA_URI_PREFIX: &str = "data:audio/vnd.shazam.sig;base64,";

impl DecodedSignature {
    /// RawSignatureHeader (48 bayt) + bant paketleri; crc32 (IEEE, [8..))
    /// offset 4'e, boyut alanları offset 8 ve 52'ye yazılır.
    pub fn encode_to_binary(&self) -> Vec<u8> {
        let mut out: Vec<u8> = Vec::with_capacity(2048);

        // RawSignatureHeader alanları (referanstaki yorumlarla birebir):
        // magic1=0xcafe2580, crc32(sonra), size_minus_header(sonra),
        // magic2=0x94119c00, void1×3, shifted_sample_rate_id, void2×2,
        // number_samples_plus_divided_sample_rate, fixed_value.
        push_u32(&mut out, 0xcafe_2580); // magic1
        push_u32(&mut out, 0); // crc32 — sonda yazılır
        push_u32(&mut out, 0); // size_minus_header — sonda yazılır
        push_u32(&mut out, 0x9411_9c00); // magic2
        push_u32(&mut out, 0); // void1
        push_u32(&mut out, 0);
        push_u32(&mut out, 0);
        // shifted_sample_rate_id — struct yalnız 16 kHz ile kurulur; yine de
        // referans tablo korunur (16000→3). Tanımsız hızda 3'e düşer.
        let rate_id: u32 = match self.sample_rate_hz {
            8000 => 1,
            11025 => 2,
            16000 => 3,
            32000 => 4,
            44100 => 5,
            48000 => 6,
            _ => 3,
        };
        push_u32(&mut out, rate_id << 27);
        push_u32(&mut out, 0); // void2
        push_u32(&mut out, 0);
        // number_samples + sample_rate * 0.24 (Kotlin/referansla aynı f32 yuvarlaması)
        let samples_plus = self
            .number_samples
            .wrapping_add((self.sample_rate_hz as f32 * 0.24f32) as u32);
        push_u32(&mut out, samples_plus);
        push_u32(&mut out, (15 << 19) + 0x40000); // fixed_value

        push_u32(&mut out, 0x4000_0000); // gövde büyüsü
        push_u32(&mut out, 0); // size_minus_header — sonda yazılır

        for (band, peaks) in self.frequency_band_to_sound_peaks.iter().enumerate() {
            if peaks.is_empty() {
                continue;
            }
            let mut packet: Vec<u8> = Vec::with_capacity(peaks.len() * 5);
            let mut last_fft_pass: u32 = 0;
            for peak in peaks {
                debug_assert!(peak.fft_pass_number >= last_fft_pass);
                encode_peak(&mut packet, peak, &mut last_fft_pass);
            }

            push_u32(&mut out, 0x6003_0040 + band as u32);
            push_u32(&mut out, packet.len() as u32);
            out.extend_from_slice(&packet);
            // 4 bayta tamamla (referans padding)
            for _ in 0..((4 - packet.len() as u32 % 4) % 4) {
                out.push(0);
            }
        }

        let buffer_size = out.len() as u32;

        // Boyut alanlarını doldur (header içi offset 8; gövde içi offset 48+4)
        patch_u32(&mut out, 8, buffer_size - 48);
        patch_u32(&mut out, 52, buffer_size - 48);

        // crc32: ilk 8 bayt hariç her şey
        let mut hasher = Hasher::new();
        hasher.update(&out[8..]);
        patch_u32(&mut out, 4, hasher.finalize());

        out
    }

    /// discovery/v5 isteğindeki signature.uri değeri.
    pub fn encode_to_uri(&self) -> String {
        use base64::Engine as _;
        format!(
            "{}{}",
            DATA_URI_PREFIX,
            base64::engine::general_purpose::STANDARD.encode(self.encode_to_binary())
        )
    }
}

/// Tek tepe kaydını bant paketine yazar (referans `signature_format.rs` düzeni:
/// ≥255 farkta 0xff kaçışı + mutlak u32 geçiş + daima delta-baytı).
#[inline]
fn encode_peak(packet: &mut Vec<u8>, peak: &FrequencyPeak, last_fft_pass: &mut u32) {
    if peak.fft_pass_number - *last_fft_pass >= 255 {
        packet.push(0xff);
        packet.extend_from_slice(&peak.fft_pass_number.to_le_bytes());
        *last_fft_pass = peak.fft_pass_number;
    }
    packet.push((peak.fft_pass_number - *last_fft_pass) as u8);
    packet.extend_from_slice(&(peak.peak_magnitude as u16).to_le_bytes());
    packet.extend_from_slice(&peak.corrected_peak_frequency_bin.to_le_bytes());
    *last_fft_pass = peak.fft_pass_number;
}

#[inline]
fn push_u32(out: &mut Vec<u8>, v: u32) {
    out.extend_from_slice(&v.to_le_bytes());
}

#[inline]
fn patch_u32(buf: &mut [u8], offset: usize, v: u32) {
    buf[offset..offset + 4].copy_from_slice(&v.to_le_bytes());
}
