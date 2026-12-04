// Adapted from Music Fetch, Copyright (c) 2026 x1f4r, MIT.
// Upstream mfcore/src/fingerprint/hash.rs at 3300314aec7706702339fee81baf99294b2fe152.
// WavTape supplies Audile/SongRec spectral peaks and stores the resulting postings on device.
/// Smallest anchor–target distance in frames (0.08 s).
const DT_MIN: f32 = 10.0;
/// Largest anchor–target distance in frames (1.5 s).
const DT_MAX: f32 = 187.0;
/// Targets paired with each anchor.
const FANOUT: usize = 6;
/// Log-frequency bucket: 1.25 % (about a fifth of a semitone).
const LOG_STEP: f32 = 0.012_422;
/// ln(200 Hz): bucket 0.
const LOG_BASE: f32 = 5.298_317;
/// Largest anchor–target frequency difference in buckets (about ±2.2×).
const DF_MAX: i32 = 63;
/// Time-difference bucket in frames (16 ms).
const DT_STEP: f32 = 2.0;

/// A spectral peak.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Peak {
    /// Frame index (8 ms) from the start of the analysed audio.
    pub frame: u32,
    /// Natural log of the frequency in Hz.
    pub log_hz: f32,
    pub magnitude: u16,
}

/// A hash with the anchor's time in reference frames.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct Landmark {
    pub hash: u32,
    pub t: f32,
}

/// Landmarks of `peaks` mapped into reference coordinates: times are
/// multiplied by `time_factor`, frequencies divided by `freq_factor`.
pub(crate) fn landmarks(peaks: &[Peak], time_factor: f32, freq_factor: f32, out: &mut Vec<Landmark>) {
    out.clear();
    let log_shift = freq_factor.ln();
    let bucket = |log_hz: f32| ((log_hz - log_shift - LOG_BASE) / LOG_STEP).round() as i32;
    let buckets: Vec<i32> = peaks.iter().map(|p| bucket(p.log_hz)).collect();
    for (i, anchor) in peaks.iter().enumerate() {
        let f1 = buckets[i];
        if !(0..512).contains(&f1) {
            continue;
        }
        let t1 = anchor.frame as f32 * time_factor;
        let mut taken = 0;
        for (j, target) in peaks.iter().enumerate().skip(i + 1) {
            let dt = (target.frame as f32 - anchor.frame as f32) * time_factor;
            if dt < DT_MIN {
                continue;
            }
            if dt > DT_MAX {
                break;
            }
            let df = buckets[j] - f1;
            if df.abs() > DF_MAX {
                continue;
            }
            let dtq = (dt / DT_STEP).round() as u32;
            let hash = (f1 as u32) << 14 | ((df + 64) as u32) << 7 | (dtq & 0x7F);
            out.push(Landmark { hash, t: t1 });
            taken += 1;
            if taken == FANOUT {
                break;
            }
        }
    }
}
