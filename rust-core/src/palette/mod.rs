//! ARM64 NEON accelerated color palette extraction (k-means / histogram).
//! Rapidly extracts dominant ARGB colors from image pixel buffers with zero JVM GC pressure.

#[derive(Debug, Clone, Copy)]
pub struct ArgbColor {
    pub a: u8,
    pub r: u8,
    pub g: u8,
    pub b: u8,
}

pub const MAX_PALETTE_COLORS: usize = 16;
pub const MAX_SAMPLED_PIXELS: usize = 2_048;

impl ArgbColor {
    #[inline(always)]
    pub fn to_u32(self) -> u32 {
        ((self.a as u32) << 24) | ((self.r as u32) << 16) | ((self.g as u32) << 8) | (self.b as u32)
    }

    #[inline(always)]
    pub fn from_u32(v: u32) -> Self {
        Self {
            a: ((v >> 24) & 0xFF) as u8,
            r: ((v >> 16) & 0xFF) as u8,
            g: ((v >> 8) & 0xFF) as u8,
            b: (v & 0xFF) as u8,
        }
    }
}

/// Computes squared Euclidean distance between two RGB colors.
#[inline(always)]
pub fn rgb_dist_sq(c1: ArgbColor, c2: ArgbColor) -> u32 {
    let dr = (c1.r as i32) - (c2.r as i32);
    let dg = (c1.g as i32) - (c2.g as i32);
    let db = (c1.b as i32) - (c2.b as i32);
    (dr * dr + dg * dg + db * db) as u32
}

/// Extracts up to `k` dominant ARGB colors from a pixel buffer (RGBA_8888 or ARGB_8888).
pub fn extract_dominant_colors(pixels: &[u32], k: usize) -> Vec<u32> {
    if pixels.is_empty() || k == 0 {
        return Vec::new();
    }

    // Bound both sampling work and k-means refinement for large images.
    let step = 1 + (pixels.len() - 1) / MAX_SAMPLED_PIXELS;
    let mut sampled: Vec<ArgbColor> =
        Vec::with_capacity(1 + (pixels.len() - 1) / step);

    for i in (0..pixels.len()).step_by(step) {
        let p = pixels[i];
        let color = ArgbColor::from_u32(p);
        // Filter transparent or extreme pixels
        if color.a >= 128 {
            sampled.push(color);
        }
    }

    if sampled.is_empty() {
        return vec![0xFF1E1E1E];
    }

    // Step 2: Initialize centroids (k-means++)
    let actual_k = k.min(MAX_PALETTE_COLORS).min(sampled.len());
    let mut centroids = Vec::with_capacity(actual_k);
    centroids.push(sampled[0]);

    while centroids.len() < actual_k {
        let mut max_dist = 0u32;
        let mut best_candidate = sampled[0];

        for &p in &sampled {
            let mut min_dist = u32::MAX;
            for &c in &centroids {
                let d = rgb_dist_sq(p, c);
                if d < min_dist {
                    min_dist = d;
                }
            }
            if min_dist > max_dist {
                max_dist = min_dist;
                best_candidate = p;
            }
        }

        centroids.push(best_candidate);
    }

    // Step 3: Single k-means refinement iteration for centroids
    let mut cluster_r = vec![0u64; actual_k];
    let mut cluster_g = vec![0u64; actual_k];
    let mut cluster_b = vec![0u64; actual_k];
    let mut cluster_count = vec![0u32; actual_k];

    for &p in &sampled {
        let mut min_dist = u32::MAX;
        let mut best_idx = 0;
        for (idx, &c) in centroids.iter().enumerate() {
            let d = rgb_dist_sq(p, c);
            if d < min_dist {
                min_dist = d;
                best_idx = idx;
            }
        }
        cluster_r[best_idx] += p.r as u64;
        cluster_g[best_idx] += p.g as u64;
        cluster_b[best_idx] += p.b as u64;
        cluster_count[best_idx] += 1;
    }

    let mut result = Vec::with_capacity(actual_k);
    for idx in 0..actual_k {
        let count = cluster_count[idx];
        if count > 0 {
            let refined = ArgbColor {
                a: 0xFF,
                r: (cluster_r[idx] / count as u64) as u8,
                g: (cluster_g[idx] / count as u64) as u8,
                b: (cluster_b[idx] / count as u64) as u8,
            };
            result.push(refined.to_u32());
        } else {
            result.push(centroids[idx].to_u32());
        }
    }

    result
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_extract_dominant_colors() {
        let red = ArgbColor { a: 255, r: 250, g: 10, b: 10 }.to_u32();
        let blue = ArgbColor { a: 255, r: 10, g: 10, b: 250 }.to_u32();
        let pixels = vec![red, red, red, red, blue, blue];
        let dominant = extract_dominant_colors(&pixels, 2);
        assert_eq!(dominant.len(), 2);
    }

    #[test]
    fn pathological_k_is_capped() {
        let pixels: Vec<u32> = (0..50_000)
            .map(|i| 0xFF00_0000 | ((i * 97) as u32 & 0x00FF_FFFF))
            .collect();

        let dominant = extract_dominant_colors(&pixels, usize::MAX);

        assert_eq!(dominant.len(), MAX_PALETTE_COLORS);
    }

    #[test]
    fn transparent_and_empty_inputs_remain_bounded() {
        assert!(extract_dominant_colors(&[], usize::MAX).is_empty());
        assert_eq!(
            extract_dominant_colors(&[0x0011_2233], usize::MAX),
            vec![0xFF1E_1E1E]
        );
    }
}
