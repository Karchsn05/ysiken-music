//! ARM64 NEON SIMD accelerated audio waveform extraction.
//! Computes peak amplitudes from 16-bit PCM samples with zero JVM allocation.

#[cfg(target_arch = "aarch64")]
use core::arch::aarch64::*;

pub const MAX_WAVEFORM_POINTS: usize = 8_192;

/// Extracts peaks from native-endian 16-bit PCM bytes without assuming alignment.
pub fn extract_waveform_from_bytes(
    sample_bytes: &[u8],
    chunk_size: usize,
    out_peaks: &mut [f32],
) -> usize {
    let sample_count = sample_bytes.len() / std::mem::size_of::<i16>();
    if sample_count == 0 || chunk_size == 0 || out_peaks.is_empty() {
        return 0;
    }

    if (sample_bytes.as_ptr() as usize) % std::mem::align_of::<i16>() == 0 {
        let samples = unsafe {
            std::slice::from_raw_parts(sample_bytes.as_ptr().cast::<i16>(), sample_count)
        };
        return extract_waveform_into(samples, chunk_size, out_peaks);
    }

    let mut written = 0usize;
    let mut sample_start = 0usize;
    while sample_start < sample_count && written < out_peaks.len() {
        let sample_end = sample_count.min(sample_start.saturating_add(chunk_size));
        let byte_start = sample_start * 2;
        let byte_end = sample_end * 2;
        let peak = sample_bytes[byte_start..byte_end]
            .chunks_exact(2)
            .map(|bytes| i16::from_ne_bytes([bytes[0], bytes[1]]))
            .map(|sample| {
                if sample == i16::MIN {
                    i16::MAX
                } else {
                    sample.abs()
                }
            })
            .max()
            .unwrap_or(0);

        out_peaks[written] = peak as f32 / 32768.0f32;
        written += 1;
        sample_start = sample_end;
    }
    written
}

/// Extracts peak waveform points from 16-bit PCM samples into a pre-allocated slice (Zero-allocation).
/// Each chunk produces one normalized peak value in 0.0..1.0. Returns number of peaks written.
pub fn extract_waveform_into(samples: &[i16], chunk_size: usize, out_peaks: &mut [f32]) -> usize {
    if samples.is_empty() || chunk_size == 0 || out_peaks.is_empty() {
        return 0;
    }

    let mut written = 0usize;
    for chunk in samples.chunks(chunk_size) {
        if written >= out_peaks.len() {
            break;
        }
        #[cfg(target_arch = "aarch64")]
        let peak = unsafe { chunk_peak_neon(chunk) };

        #[cfg(not(target_arch = "aarch64"))]
        let peak = chunk_peak_scalar(chunk);

        out_peaks[written] = peak as f32 / 32768.0f32;
        written += 1;
    }
    written
}

/// Extracts peak waveform points from 16-bit PCM samples.
/// Each chunk produces one normalized peak value in 0.0..1.0.
pub fn extract_waveform(samples: &[i16], chunk_size: usize) -> Vec<f32> {
    if samples.is_empty() || chunk_size == 0 {
        return Vec::new();
    }

    let max_chunk_size = 1 + (samples.len() - 1) / MAX_WAVEFORM_POINTS;
    let effective_chunk_size = chunk_size.max(max_chunk_size);
    let num_chunks = 1 + (samples.len() - 1) / effective_chunk_size;
    let mut peaks = vec![0.0f32; num_chunks];
    let written = extract_waveform_into(samples, effective_chunk_size, &mut peaks);
    peaks.truncate(written);
    peaks
}

#[cfg(target_arch = "aarch64")]
#[inline]
pub unsafe fn chunk_peak_neon(chunk: &[i16]) -> i16 {
    let mut max_vec = vdupq_n_s16(0);
    let mut i = 0usize;
    let len = chunk.len();
    let ptr = chunk.as_ptr();

    while i + 8 <= len {
        let v = vld1q_s16(ptr.add(i));
        let abs_v = vqabsq_s16(v);
        max_vec = vmaxq_s16(max_vec, abs_v);
        i += 8;
    }

    let mut max_val = vmaxvq_s16(max_vec);

    // Remaining scalar elements
    while i < len {
        let val = *ptr.add(i);
        let abs_val = if val == i16::MIN { i16::MAX } else { val.abs() };
        if abs_val > max_val {
            max_val = abs_val;
        }
        i += 1;
    }

    max_val
}

#[inline]
pub fn chunk_peak_scalar(chunk: &[i16]) -> i16 {
    let mut max_val = 0i16;
    for &sample in chunk {
        let abs_val = if sample == i16::MIN { i16::MAX } else { sample.abs() };
        if abs_val > max_val {
            max_val = abs_val;
        }
    }
    max_val
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_extract_waveform_basic() {
        let samples: Vec<i16> = vec![0, 1000, -2000, 3000, -4000, 5000, -6000, 7000, -8000, 9000];
        let waveform = extract_waveform(&samples, 5);
        assert_eq!(waveform.len(), 2);
        assert!((waveform[0] - (4000.0 / 32768.0)).abs() < 1e-5);
        assert!((waveform[1] - (9000.0 / 32768.0)).abs() < 1e-5);
    }

    #[test]
    fn vector_extraction_caps_points_and_covers_the_end_of_input() {
        let mut samples = vec![0_i16; MAX_WAVEFORM_POINTS * 2 + 1];
        *samples.last_mut().unwrap() = 16_384;

        let waveform = extract_waveform(&samples, 1);

        assert!(waveform.len() <= MAX_WAVEFORM_POINTS);
        assert_eq!(waveform.last(), Some(&0.5));
    }

    #[test]
    fn byte_extraction_handles_unaligned_pcm() {
        let samples = [0_i16, -2, i16::MIN, 4];
        let mut bytes = vec![0xAA];
        for sample in samples {
            bytes.extend_from_slice(&sample.to_ne_bytes());
        }
        let mut peaks = [0.0_f32; 2];

        let written = extract_waveform_from_bytes(&bytes[1..], 2, &mut peaks);

        assert_eq!(written, 2);
        assert_eq!(peaks[0], 2.0 / 32768.0);
        assert_eq!(peaks[1], 32767.0 / 32768.0);
    }
}
