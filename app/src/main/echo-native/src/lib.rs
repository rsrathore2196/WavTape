//! WavTape's JNI boundary for on-device recognition. It owns no audio files or network clients.
mod fingerprinting {
    pub mod algorithm;
    mod hanning;
    pub mod signature_format;
}
mod landmarks;
#[allow(dead_code)] // Preserve upstream alignment and normalization helpers together.
mod lyrics {
    pub mod align;
    mod phonetic;
    pub mod text;
}

use std::path::Path;
use std::sync::OnceLock;

use jni::JNIEnv;
use jni::objects::{JClass, JFloatArray, JShortArray, JString};
use jni::sys::{jboolean, jfloat, jfloatArray, jint, jlongArray, jstring};
use mfcore::melody::{
    MelodyIndex, MelodyQuery, Note, PitchTracker, matcher, ngrams, notes, steps,
};

const SAMPLE_RATE: usize = 16_000;
const MIN_SAMPLES: usize = SAMPLE_RATE * 2;
const MAX_SAMPLES: usize = SAMPLE_RATE * 32;
const MAX_CONTOUR: usize = 650;
const MAX_NOTES: usize = 320;

fn fingerprints(samples: &[i16]) -> Vec<i64> {
    let signature = fingerprinting::algorithm::SignatureGenerator::make_signature_from_buffer(samples);
    let mut peaks: Vec<_> = signature
        .frequency_band_to_sound_peaks
        .into_iter()
        .flatten()
        .filter(|p| p.corrected_peak_frequency_bin > 0)
        .map(|p| landmarks::Peak {
            frame: p.fft_pass_number,
            log_hz: (p.corrected_peak_frequency_bin as f32 * (16_000.0 / 2048.0 / 64.0)).ln(),
            magnitude: p.peak_magnitude,
        })
        .collect();
    peaks.sort_unstable_by(|a, b| {
        a.frame.cmp(&b.frame).then_with(|| a.log_hz.total_cmp(&b.log_hz))
    });
    let mut hashes = Vec::new();
    landmarks::landmarks(&peaks, 1.0, 1.0, &mut hashes);
    hashes.into_iter()
        .map(|hash| (i64::from(hash.hash) << 32) | i64::from(hash.t as u32))
        .collect()
}

fn pitch_query(samples: &[i16]) -> Option<MelodyQuery> {
    static TRACKER: OnceLock<Option<PitchTracker>> = OnceLock::new();
    let tracker = TRACKER.get_or_init(|| PitchTracker::with_threads(1).ok()).as_ref()?;
    let peak = samples.iter().map(|sample| f32::from(*sample).abs()).fold(0.0, f32::max);
    let gain = if peak > 0.0 { (6000.0 / peak).clamp(1.0, 6.0) } else { 1.0 };
    let audio: Vec<_> = samples.iter().map(|p| f32::from(*p) * gain / 32768.0).collect();
    let analysis = tracker.analyze_detailed(&audio).ok()?;
    notes::query_from_details(&analysis.frames)
}

// Packed JNI transport: voiced duration, contour count, contour, and pitch/onset/duration triples.
// NaN is upstream's unvoiced value. Arrays never leave app memory except as private contour entries.
fn pack(query: MelodyQuery) -> Vec<f32> {
    let mut out = Vec::with_capacity(2 + query.contour.len() + query.notes.len() * 3);
    out.extend([query.voiced_ms as f32, query.contour.len() as f32]);
    out.extend(query.contour);
    for note in query.notes {
        out.extend([note.pitch, note.onset_ms as f32, note.dur_ms as f32]);
    }
    out
}

fn read_query(values: &[f32]) -> Option<MelodyQuery> {
    let (&[voiced, count], payload) = values.split_first_chunk::<2>()?;
    let count = count as usize;
    if !(1..=MAX_CONTOUR).contains(&count) || payload.len() < count ||
        !(0.0..=32_000.0).contains(&voiced) {
        return None;
    }
    let (contour, notes) = payload.split_at(count);
    if notes.len() % 3 != 0 || notes.len() > MAX_NOTES * 3 ||
        contour.iter().any(|p| !p.is_nan() && !(0.0..=150.0).contains(p)) ||
        notes.chunks_exact(3).any(|n| !(0.0..=150.0).contains(&n[0]) ||
            !(0.0..=32_000.0).contains(&n[1]) || !(1.0..=32_000.0).contains(&n[2])) {
        return None;
    }
    Some(MelodyQuery {
        contour: contour.to_vec(),
        notes: notes.chunks_exact(3).map(|n| Note {
            pitch: n[0], onset_ms: n[1] as u32, dur_ms: n[2] as u32,
        }).collect(),
        voiced_ms: voiced as u32,
    })
}

fn samples(env: &JNIEnv<'_>, pcm: &JShortArray<'_>) -> Option<Vec<i16>> {
    let count = env.get_array_length(pcm).ok()? as usize;
    if !(MIN_SAMPLES..=MAX_SAMPLES).contains(&count) {
        return None;
    }
    let mut data = vec![0; count];
    env.get_short_array_region(pcm, 0, &mut data).ok()?;
    Some(data)
}

fn query(env: &JNIEnv<'_>, input: &JFloatArray<'_>) -> Option<MelodyQuery> {
    let count = env.get_array_length(input).ok()? as usize;
    if count > 2 + MAX_CONTOUR + MAX_NOTES * 3 {
        return None;
    }
    let mut packed = vec![0.0; count];
    env.get_float_array_region(input, 0, &mut packed).ok()?;
    read_query(&packed)
}

fn jni_result<T: Default>(work: impl FnOnce() -> Option<T>) -> T {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(work))
        .ok().flatten().unwrap_or_default()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_example_echo_EchoNative_landmarks(
    env: JNIEnv<'_>, _: JClass<'_>, pcm: JShortArray<'_>,
) -> jlongArray {
    jni_result(|| {
        let values = fingerprints(&samples(&env, &pcm)?);
        let out = env.new_long_array(values.len() as i32).ok()?;
        env.set_long_array_region(&out, 0, &values).ok()?;
        Some(out.into_raw())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_example_echo_EchoNative_melody(
    env: JNIEnv<'_>, _: JClass<'_>, pcm: JShortArray<'_>,
) -> jfloatArray {
    jni_result(|| {
        let values = pitch_query(&samples(&env, &pcm)?).map(pack).unwrap_or_default();
        let out = env.new_float_array(values.len() as i32).ok()?;
        env.set_float_array_region(&out, 0, &values).ok()?;
        Some(out.into_raw())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_example_echo_EchoNative_melodyKeys(
    env: JNIEnv<'_>, _: JClass<'_>, input: JFloatArray<'_>, for_query: jboolean,
) -> jlongArray {
    jni_result(|| {
        let input = query(&env, &input)?;
        let mut keys: Vec<i64> = if for_query != 0 {
            ngrams::query_keys(&steps::query_steps(&input.notes)).into_iter()
                .map(|(_, key, weight)| (i64::from(key) << 32) | i64::from(weight.to_bits()))
                .collect()
        } else {
            ngrams::ngram_keys(&steps::frame_steps(&input.contour)).into_iter()
                .map(|(_, key)| i64::from(key) << 32).collect()
        };
        keys.sort_unstable();
        keys.dedup();
        let out = env.new_long_array(keys.len() as i32).ok()?;
        env.set_long_array_region(&out, 0, &keys).ok()?;
        Some(out.into_raw())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_example_echo_EchoNative_melodyError(
    env: JNIEnv<'_>, _: JClass<'_>, input: JFloatArray<'_>, reference: JFloatArray<'_>,
) -> jfloat {
    let work = || {
        let q = query(&env, &input)?;
        let r = query(&env, &reference)?;
        let q = steps::query_steps(&q.notes);
        let r = steps::frame_steps(&r.contour);
        if q.len() < 7 || r.len() < 7 {
            return None;
        }
        steps::align(&steps::shape(&q), &steps::shape(&r), &mut steps::AlignRows::default())
    };
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(work))
        .ok().flatten().unwrap_or(f32::INFINITY)
}

/// The upstream mapped index validates its format header, section bounds and UTF-8 metadata.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_example_echo_EchoNative_databaseVersion(
    mut env: JNIEnv<'_>, _: JClass<'_>, path: JString<'_>,
) -> jstring {
    jni_result(|| {
        let path: String = env.get_string(&path).ok()?.into();
        let library = MelodyIndex::open(Path::new(&path)).ok()?;
        if library.song_count() == 0 {
            return None;
        }
        Some(env.new_string(library.version()).ok()?.into_raw())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_example_echo_EchoNative_matchDatabase(
    mut env: JNIEnv<'_>, _: JClass<'_>, path: JString<'_>, input: JFloatArray<'_>,
) -> jstring {
    jni_result(|| {
        let path: String = env.get_string(&path).ok()?.into();
        let input = query(&env, &input)?;
        let library = MelodyIndex::open(Path::new(&path)).ok()?;
        let matches: Vec<_> = matcher::search(&library, &input, 4).into_iter().map(|m| {
            serde_json::json!({ "title": m.song.title, "artist": m.song.artist,
                "isrc": m.song.isrc, "score": m.score })
        }).collect();
        Some(env.new_string(serde_json::to_string(&matches).ok()?).ok()?.into_raw())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_example_echo_EchoNative_lyricEvidence(
    mut env: JNIEnv<'_>, _: JClass<'_>, phrase: JString<'_>, lines: JString<'_>,
) -> jint {
    jni_result(|| {
        let phrase: String = env.get_string(&phrase).ok()?.into();
        let lines: String = env.get_string(&lines).ok()?.into();
        if phrase.len() > 720 || lines.len() > 128 * 1024 { return None; }
        let tokens = lyrics::text::transcript_tokens(&phrase);
        if tokens.len() < 6 { return None; }
        let query = lyrics::align::Query::new(&tokens);
        let reference = lyrics::align::Lyrics::new(&lines);
        let alignment = lyrics::align::align(&query, &reference);
        if alignment.coverage < 0.85 || alignment.longest_run < 5 ||
            alignment.matched < 5 { return None; }
        Some(alignment.longest_run as jint)
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use mfcore::melody::builder::{self, ContourInput, SongInput};

    fn wav_pcm(audio: &[u8]) -> Vec<i16> {
        assert_eq!(&audio[0..4], b"RIFF");
        let mut offset = 12;
        while offset + 8 <= audio.len() {
            let length = u32::from_le_bytes(audio[offset + 4..offset + 8].try_into().unwrap()) as usize;
            let end = offset + 8 + length;
            if &audio[offset..offset + 4] == b"data" {
                return audio[offset + 8..end].chunks_exact(2).map(|frame|
                    i16::from_le_bytes([frame[0], frame[1]])).collect();
            }
            offset = end + length % 2;
        }
        panic!("WAV fixture has no PCM chunk")
    }

    #[test]
    fn native_fingerprint_runs_on_the_permitted_music_fixture() {
        let pcm = wav_pcm(include_bytes!("../../../test/resources/echo/sneaky-snitch.wav"));
        let signature = fingerprinting::algorithm::SignatureGenerator::make_signature_from_buffer(&pcm);
        assert!(signature.encode_to_uri().unwrap().starts_with("data:audio/vnd.shazam.sig;base64,"));
        let reference = fingerprints(&pcm);
        let noisy: Vec<_> = pcm[3 * SAMPLE_RATE..].iter().enumerate().map(|(i, sample)|
            (f32::from(*sample) * 0.58) as i16 + ((i.wrapping_mul(10391) % 355) as i16 - 177)
        ).collect();
        let excerpt = fingerprints(&noisy);
        let hashes: std::collections::HashSet<_> = reference.iter().map(|p| p >> 32).collect();
        assert!(excerpt.iter().filter(|p| hashes.contains(&(*p >> 32))).count() > 45);
        assert!(fingerprints(&vec![0; SAMPLE_RATE * 3]).is_empty());
    }

    #[test]
    fn upstream_melody_matcher_recovers_an_importable_index_from_whistling() {
        let pcm = wav_pcm(include_bytes!("../../../test/resources/echo/la-donna-whistle.wav"));
        let input = read_query(&pack(pitch_query(&pcm).expect("SwiftF0 pitch contour"))).unwrap();
        let reference: Vec<_> = (0..input.contour.len() * 10 / 9)
            .map(|i| input.contour[i * 9 / 10])
            .map(|p| p.is_finite().then_some(p - 3.0))
            .collect();
        let song = SongInput {
            title: "La donna è mobile".to_string(), artist: "Giuseppe Verdi".to_string(),
            isrc: None, deezer_id: None, year: None, popularity: None,
            phrases: vec![],
            contours: vec![ContourInput { source: Some("audio".to_string()), fps: 20.0,
                pitch: reference }],
        };
        let (mut bytes, _) = builder::build_bytes(&[song], "test").unwrap();
        let library = MelodyIndex::from_bytes(bytes.clone()).unwrap();
        let hits = matcher::search(&library, &input, 2);
        assert_eq!(hits.first().map(|m| m.song.title.as_str()), Some("La donna è mobile"));

        bytes[0] = 0;
        assert!(MelodyIndex::from_bytes(bytes).is_err(), "Damaged format header must be rejected");
    }

    #[test]
    fn upstream_pitch_extractor_detects_singing_but_rejects_silence() {
        let vocal = wav_pcm(include_bytes!("../../../test/resources/echo/la-donna-vocal.wav"));
        let pitched = pitch_query(&vocal).expect("SwiftF0 should detect a vocal contour");
        assert!(pitched.notes.len() >= 7);
        assert!(pitch_query(&vec![0; SAMPLE_RATE * 4]).is_none());
    }
}
