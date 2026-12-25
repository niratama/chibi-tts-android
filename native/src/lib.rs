mod frontend;
mod lexibit;

use std::alloc::{alloc, dealloc, Layout};
use std::fs::File;
use std::mem::ManuallyDrop;
use std::os::unix::fs::FileExt;
use std::os::unix::io::FromRawFd;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{OnceLock, RwLock};

use chibi_tts::model::{Model as TtsModel, Options};
use chibi_yomi::layer1::layer1;
use chibi_yomi::model::Model as YomiModel;
use chibi_yomi::words::Words;
use jni::objects::{JClass, JObject, JObjectArray, JString, JValue};
use jni::sys::{jboolean, jfloat, jint, jlong};
use jni::JNIEnv;
use unicode_normalization::UnicodeNormalization;

/// 32-byte aligned owned buffer so TTS GGUF weights can be hot-swapped without leaking memory.
struct AlignedBuf {
    ptr: *mut u8,
    layout: Layout,
    len: usize,
}

// SAFETY: AlignedBuf exclusively owns its heap allocation and is only read immutably after creation.
unsafe impl Send for AlignedBuf {}
unsafe impl Sync for AlignedBuf {}

impl AlignedBuf {
    fn from_slice(src: &[u8]) -> Result<Self, String> {
        let len = src.len();
        if len == 0 {
            return Err("empty GGUF buffer".into());
        }
        let layout = Layout::from_size_align(len, 32).map_err(|e| format!("layout: {e}"))?;
        let ptr = unsafe { alloc(layout) };
        if ptr.is_null() {
            return Err("allocation failed".into());
        }
        unsafe {
            std::ptr::copy_nonoverlapping(src.as_ptr(), ptr, len);
        }
        Ok(Self { ptr, layout, len })
    }

    fn as_slice(&self) -> &[u8] {
        unsafe { std::slice::from_raw_parts(self.ptr, self.len) }
    }
}

impl Drop for AlignedBuf {
    fn drop(&mut self) {
        unsafe {
            dealloc(self.ptr, self.layout);
        }
    }
}

/// Holds a `TtsModel` alongside its owned 32-byte aligned GGUF buffer.
/// Field order matters: `model` is dropped before `_buf`.
struct LoadedTts {
    model: TtsModel<'static>,
    _buf: AlignedBuf,
    source_key: String,
}

impl LoadedTts {
    fn from_bytes(raw: &[u8], source_key: String) -> Result<Self, String> {
        let buf = AlignedBuf::from_slice(raw)?;
        // SAFETY: `buf` is heap-allocated at a stable address and owned by `Self`,
        // and `model` is declared before `_buf` so `model` is dropped first.
        let static_slice: &'static [u8] =
            unsafe { std::slice::from_raw_parts(buf.as_slice().as_ptr(), buf.as_slice().len()) };
        let gguf = chibi_core::gguf::read(static_slice)?;
        let model = TtsModel::new(&gguf)?;
        Ok(Self {
            model,
            _buf: buf,
            source_key,
        })
    }
}

struct Engine {
    yomi: YomiModel<'static>,
    words: Words,
    tts: RwLock<LoadedTts>,
    custom_dict: RwLock<frontend::CustomDict>,
    cancel_gen: AtomicU64,
}

static ENGINE: OnceLock<Engine> = OnceLock::new();

fn read_fd_slice(fd: jint, offset: jlong, length: jlong) -> Result<Vec<u8>, String> {
    if fd < 0 || offset < 0 || length <= 0 {
        return Err(format!(
            "invalid fd slice: fd={fd} offset={offset} length={length}"
        ));
    }
    let len = usize::try_from(length).map_err(|_| "length overflow".to_string())?;
    let off = u64::try_from(offset).map_err(|_| "offset overflow".to_string())?;
    let mut buf = vec![0u8; len];
    // Borrow fd without closing it (owned by Java AssetFileDescriptor).
    let file = ManuallyDrop::new(unsafe { File::from_raw_fd(fd) });
    file.read_exact_at(&mut buf, off)
        .map_err(|e| format!("read_exact_at(fd={fd}, off={off}, len={len}): {e}"))?;
    Ok(buf)
}

fn init_engine_from_buffers(
    yomi_raw: &[u8],
    words_raw: &[u8],
    tts_raw: &[u8],
    tts_key: String,
) -> Result<&'static Engine, String> {
    if let Some(e) = ENGINE.get() {
        return Ok(e);
    }
    let yomi_bytes = chibi_core::memory::leak_aligned(yomi_raw);
    let yomi_file = chibi_core::gguf::read(yomi_bytes)?;
    let yomi = YomiModel::new(&yomi_file)?;

    let tsv = std::str::from_utf8(words_raw).map_err(|e| format!("words utf8: {e}"))?;
    let words = Words::parse(tsv)?;

    let loaded_tts = LoadedTts::from_bytes(tts_raw, tts_key)?;

    let _ = ENGINE.set(Engine {
        yomi,
        words,
        tts: RwLock::new(loaded_tts),
        custom_dict: RwLock::new(frontend::CustomDict::default()),
        cancel_gen: AtomicU64::new(0),
    });
    Ok(ENGINE.get().expect("engine initialized"))
}

fn load_engine(yomi_path: &str, words_path: &str, tts_path: &str) -> Result<&'static Engine, String> {
    if let Some(e) = ENGINE.get() {
        return Ok(e);
    }
    let yomi_raw = std::fs::read(yomi_path).map_err(|e| format!("read yomi: {e}"))?;
    let words_raw = std::fs::read(words_path).map_err(|e| format!("read words: {e}"))?;
    let tts_raw = std::fs::read(tts_path).map_err(|e| format!("read tts: {e}"))?;
    init_engine_from_buffers(&yomi_raw, &words_raw, &tts_raw, tts_path.to_string())
}

#[inline]
fn is_cancelled(engine: &Engine, epoch: u64) -> bool {
    engine.cancel_gen.load(Ordering::SeqCst) != epoch
}

const MAX_SPLIT_DEPTH: usize = 8;

#[allow(clippy::too_many_arguments)]
fn synth_piece(
    engine: &Engine,
    tts: &TtsModel<'_>,
    piece: &str,
    options: &Options,
    use_lexibit: bool,
    yomi_given: &Words,
    epoch: u64,
    depth: usize,
) -> Result<Vec<f32>, String> {
    if is_cancelled(engine, epoch) {
        return Ok(Vec::new());
    }
    let finished_piece = frontend::finished(piece);
    let l1 = if use_lexibit && lexibit::is_initialized() {
        match lexibit::read_to_layer1(&finished_piece) {
            Ok(Some(l)) => l,
            Ok(None) => return Ok(Vec::new()),
            Err(_) if depth < MAX_SPLIT_DEPTH => {
                let sub = frontend::shorter(piece);
                if sub.is_empty() {
                    return Ok(Vec::new());
                }
                let mut out = Vec::new();
                for s in sub {
                    if is_cancelled(engine, epoch) {
                        return Ok(Vec::new());
                    }
                    out.extend_from_slice(&synth_piece(
                        engine,
                        tts,
                        &s,
                        options,
                        use_lexibit,
                        yomi_given,
                        epoch,
                        depth + 1,
                    )?);
                }
                return Ok(out);
            }
            Err(e) => return Err(e),
        }
    } else {
        let (text, spans) = engine.words.find(&finished_piece, yomi_given);
        let yomi_out = match engine.yomi.read(&text, &spans) {
            Ok(o) => o,
            Err(_) if depth < MAX_SPLIT_DEPTH => {
                let sub = frontend::shorter(piece);
                if sub.is_empty() {
                    return Ok(Vec::new());
                }
                let mut out = Vec::new();
                for s in sub {
                    if is_cancelled(engine, epoch) {
                        return Ok(Vec::new());
                    }
                    out.extend_from_slice(&synth_piece(
                        engine,
                        tts,
                        &s,
                        options,
                        use_lexibit,
                        yomi_given,
                        epoch,
                        depth + 1,
                    )?);
                }
                return Ok(out);
            }
            Err(e) => return Err(e),
        };
        if is_cancelled(engine, epoch) {
            return Ok(Vec::new());
        }
        layer1(&text, &yomi_out.tokens, &yomi_out.long)?
    };

    if is_cancelled(engine, epoch) {
        return Ok(Vec::new());
    }

    let Some((ids, stress)) = frontend::from_layer1(
        &l1.symbols,
        &l1.pitch,
        &tts.config.symbols,
        tts.config.pitch_values,
    ) else {
        return Ok(Vec::new());
    };

    if ids.len() > tts.config.max_tokens && depth < MAX_SPLIT_DEPTH {
        let sub = frontend::shorter(piece);
        if !sub.is_empty() {
            let mut out = Vec::new();
            for s in sub {
                if is_cancelled(engine, epoch) {
                    return Ok(Vec::new());
                }
                out.extend_from_slice(&synth_piece(
                    engine,
                    tts,
                    &s,
                    options,
                    use_lexibit,
                    yomi_given,
                    epoch,
                    depth + 1,
                )?);
            }
            return Ok(out);
        }
    }

    if is_cancelled(engine, epoch) {
        return Ok(Vec::new());
    }

    let out = tts.synthesize(&ids, &stress, options, None, None, Ok::<_, String>)?;
    Ok(out.audio)
}

fn emit_pcm16(
    env: &mut JNIEnv,
    callback: &JObject,
    samples: &[f32],
    gain: f32,
) -> Result<bool, String> {
    if samples.is_empty() {
        return Ok(false);
    }
    let use_soft_limit = gain > 1.001;
    let mut pcm = Vec::with_capacity(samples.len() * 2);
    for &s in samples {
        let scaled = s * gain;
        let out = if use_soft_limit {
            scaled.tanh()
        } else {
            scaled.clamp(-1.0, 1.0)
        };
        let v = (out.clamp(-1.0, 1.0) * 32767.0).round() as i16;
        pcm.extend_from_slice(&v.to_le_bytes());
    }
    let arr = env
        .byte_array_from_slice(&pcm)
        .map_err(|e| format!("byte_array_from_slice: {e}"))?;
    let obj = JObject::from(arr);
    env.call_method(callback, "onAudioChunk", "([B)V", &[JValue::Object(&obj)])
        .map_err(|e| format!("onAudioChunk: {e}"))?;
    let _ = env.delete_local_ref(obj);
    Ok(true)
}

fn vec_to_jstring_array<'local>(
    env: &mut JNIEnv<'local>,
    items: &[String],
) -> JObjectArray<'local> {
    let str_class = env.find_class("java/lang/String").expect("String class");
    let arr = env
        .new_object_array(items.len() as i32, str_class, JObject::null())
        .expect("new_object_array");
    for (i, v) in items.iter().enumerate() {
        if let Ok(s) = env.new_string(v) {
            let _ = env.set_object_array_element(&arr, i as i32, s);
        }
    }
    arr
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_jp_poi_chibitts_NativeTts_nativeInit(
    mut env: JNIEnv,
    _class: JClass,
    yomi_path: JString,
    words_path: JString,
    tts_path: JString,
) -> jint {
    let Ok(yp) = env.get_string(&yomi_path) else {
        return -1;
    };
    let Ok(wp) = env.get_string(&words_path) else {
        return -2;
    };
    let Ok(tp) = env.get_string(&tts_path) else {
        return -3;
    };
    match load_engine(
        yp.to_str().unwrap_or(""),
        wp.to_str().unwrap_or(""),
        tp.to_str().unwrap_or(""),
    ) {
        Ok(_) => 0,
        Err(_) => -4,
    }
}

#[unsafe(no_mangle)]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_jp_poi_chibitts_NativeTts_nativeInitFromFds(
    _env: JNIEnv,
    _class: JClass,
    yomi_fd: jint,
    yomi_offset: jlong,
    yomi_len: jlong,
    words_fd: jint,
    words_offset: jlong,
    words_len: jlong,
    tts_fd: jint,
    tts_offset: jlong,
    tts_len: jlong,
) -> jint {
    if ENGINE.get().is_some() {
        return 0;
    }
    let Ok(yomi_raw) = read_fd_slice(yomi_fd, yomi_offset, yomi_len) else {
        return -1;
    };
    let Ok(words_raw) = read_fd_slice(words_fd, words_offset, words_len) else {
        return -2;
    };
    let Ok(tts_raw) = read_fd_slice(tts_fd, tts_offset, tts_len) else {
        return -3;
    };
    match init_engine_from_buffers(&yomi_raw, &words_raw, &tts_raw, "builtin".to_string()) {
        Ok(_) => 0,
        Err(_) => -4,
    }
}

#[unsafe(no_mangle)]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_jp_poi_chibitts_NativeTts_nativeInitLexibitFromFds(
    _env: JNIEnv,
    _class: JClass,
    lex_fd: jint,
    lex_offset: jlong,
    lex_len: jlong,
    model_fd: jint,
    model_offset: jlong,
    model_len: jlong,
) -> jint {
    if lexibit::is_initialized() {
        return 0;
    }
    let Ok(lex_raw) = read_fd_slice(lex_fd, lex_offset, lex_len) else {
        return -1;
    };
    let Ok(model_raw) = read_fd_slice(model_fd, model_offset, model_len) else {
        return -2;
    };
    match lexibit::init(&lex_raw, &model_raw) {
        Ok(()) => 0,
        Err(_) => -3,
    }
}

/// Validates a `chibi-tts` GGUF file and returns its voice names (or empty array if invalid).
#[unsafe(no_mangle)]
pub extern "system" fn Java_jp_poi_chibitts_NativeTts_nativeInspectTtsFile<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
) -> JObjectArray<'local> {
    let voices: Vec<String> = (|| -> Result<Vec<String>, String> {
        let p = env.get_string(&path).map_err(|e| format!("{e}"))?;
        let raw = std::fs::read(p.to_str().unwrap_or("")).map_err(|e| format!("{e}"))?;
        let loaded = LoadedTts::from_bytes(&raw, String::new())?;
        Ok(loaded.model.config.voices.clone())
    })()
    .unwrap_or_default();
    vec_to_jstring_array(&mut env, &voices)
}

/// Hot-swaps the active TTS model to an external GGUF file (no-op if already loaded).
#[unsafe(no_mangle)]
pub extern "system" fn Java_jp_poi_chibitts_NativeTts_nativeLoadTtsFile(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
) -> jint {
    let Some(engine) = ENGINE.get() else {
        return -1;
    };
    let Ok(jp) = env.get_string(&path) else {
        return -2;
    };
    let path_str = jp.to_str().unwrap_or("");
    if let Ok(guard) = engine.tts.read() {
        if guard.source_key == path_str {
            return 0;
        }
    }
    let Ok(raw) = std::fs::read(path_str) else {
        return -3;
    };
    let Ok(loaded) = LoadedTts::from_bytes(&raw, path_str.to_string()) else {
        return -4;
    };
    if let Ok(mut guard) = engine.tts.write() {
        *guard = loaded;
        0
    } else {
        -5
    }
}

/// Hot-swaps the active TTS model back to the built-in APK asset (no-op if already loaded).
#[unsafe(no_mangle)]
pub extern "system" fn Java_jp_poi_chibitts_NativeTts_nativeLoadTtsFromFd(
    _env: JNIEnv,
    _class: JClass,
    tts_fd: jint,
    tts_offset: jlong,
    tts_len: jlong,
) -> jint {
    let Some(engine) = ENGINE.get() else {
        return -1;
    };
    if let Ok(guard) = engine.tts.read() {
        if guard.source_key == "builtin" {
            return 0;
        }
    }
    let Ok(raw) = read_fd_slice(tts_fd, tts_offset, tts_len) else {
        return -2;
    };
    let Ok(loaded) = LoadedTts::from_bytes(&raw, "builtin".to_string()) else {
        return -3;
    };
    if let Ok(mut guard) = engine.tts.write() {
        *guard = loaded;
        0
    } else {
        -4
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_jp_poi_chibitts_NativeTts_nativeSampleRate(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    ENGINE
        .get()
        .and_then(|e| e.tts.read().ok())
        .map(|t| t.model.config.sample_rate as jint)
        .unwrap_or(24000)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_jp_poi_chibitts_NativeTts_nativeVoices<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> JObjectArray<'local> {
    let voices: Vec<String> = ENGINE
        .get()
        .and_then(|e| e.tts.read().ok())
        .map(|t| t.model.config.voices.clone())
        .unwrap_or_default();
    vec_to_jstring_array(&mut env, &voices)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_jp_poi_chibitts_NativeTts_nativeSetThreads(
    _env: JNIEnv,
    _class: JClass,
    threads: jint,
) {
    chibi_core::linear::set_threads(threads.max(1) as usize);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_jp_poi_chibitts_NativeTts_nativeSetCustomDict(
    mut env: JNIEnv,
    _class: JClass,
    tsv: JString,
) -> jint {
    let Some(engine) = ENGINE.get() else {
        return -1;
    };
    let Ok(jtsv) = env.get_string(&tsv) else {
        return -2;
    };
    let dict = frontend::CustomDict::from_tsv(jtsv.to_str().unwrap_or(""));
    let count = dict.len() as jint;
    if let Ok(mut guard) = engine.custom_dict.write() {
        *guard = dict;
    }
    count
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_jp_poi_chibitts_NativeTts_nativeCancel(
    _env: JNIEnv,
    _class: JClass,
) {
    if let Some(e) = ENGINE.get() {
        e.cancel_gen.fetch_add(1, Ordering::SeqCst);
    }
}

#[unsafe(no_mangle)]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_jp_poi_chibitts_NativeTts_nativeSynthesize(
    mut env: JNIEnv,
    _class: JClass,
    text: JString,
    voice_idx: jint,
    speed: jfloat,
    pitch_shift: jfloat,
    pitch_range: jfloat,
    comma_split: jboolean,
    sentence_pause_ms: jint,
    comma_pause_ms: jint,
    gain: jfloat,
    use_lexibit: jboolean,
    callback: JObject,
) -> jint {
    let Some(engine) = ENGINE.get() else {
        return -1;
    };
    let epoch = engine.cancel_gen.load(Ordering::SeqCst);

    let Ok(jtext) = env.get_string(&text) else {
        return -2;
    };
    let raw = jtext.to_str().unwrap_or("");
    let normalized: String = raw.nfkc().collect();
    let want_lexibit = use_lexibit != 0 && lexibit::is_initialized();
    let (replaced, yomi_given) = match engine.custom_dict.read() {
        Ok(dict) => {
            if want_lexibit {
                (dict.apply(&normalized), Words::default())
            } else {
                (dict.apply_for_yomi(&normalized), dict.yomi_words().clone())
            }
        }
        Err(_) => (normalized, Words::default()),
    };
    let speech_text = if want_lexibit {
        frontend::strip_markdown_for_speech(&replaced)
    } else {
        frontend::normalize_for_speech(&replaced)
    };
    let parts = frontend::sentences(&speech_text);
    if parts.is_empty() {
        return 0;
    }

    let Ok(tts_guard) = engine.tts.read() else {
        return -1;
    };
    let tts = &tts_guard.model;

    let voice = (voice_idx.max(0) as usize).min(tts.config.voices.len().saturating_sub(1));
    let options = Options {
        voice,
        speed: speed.clamp(0.25, 4.0),
        pitch_shift: pitch_shift.clamp(-1.0, 1.0),
        pitch_range: pitch_range.clamp(0.0, 3.0),
        seed: 42,
    };

    let sr = tts.config.sample_rate as usize;
    let sentence_pause = vec![0.0f32; sr * (sentence_pause_ms.clamp(0, 1000) as usize) / 1000];
    let comma_pause = vec![0.0f32; sr * (comma_pause_ms.clamp(0, 500) as usize) / 1000];
    let gain = gain.clamp(0.2, 3.0);
    let use_comma_split = comma_split != 0;
    let mut emitted_any = false;
    let mut had_error = false;

    for (idx, part) in parts.iter().enumerate() {
        let sub_parts: Vec<String> = if use_comma_split {
            frontend::split_long_comma(part, 28)
        } else {
            vec![part.clone()]
        };

        for (sub_idx, sub) in sub_parts.iter().enumerate() {
            if is_cancelled(engine, epoch) {
                return 1;
            }
            let audio = match synth_piece(
                engine,
                tts,
                sub,
                &options,
                want_lexibit,
                &yomi_given,
                epoch,
                0,
            ) {
                Ok(a) => a,
                Err(_) => {
                    had_error = true;
                    continue;
                }
            };
            if is_cancelled(engine, epoch) {
                return 1;
            }
            match emit_pcm16(&mut env, &callback, &audio, gain) {
                Ok(true) => emitted_any = true,
                Ok(false) => {}
                Err(_) => return -3,
            }
            if sub_idx + 1 < sub_parts.len() && emitted_any && !comma_pause.is_empty() {
                if is_cancelled(engine, epoch) {
                    return 1;
                }
                if emit_pcm16(&mut env, &callback, &comma_pause, 1.0).is_err() {
                    return -3;
                }
            }
        }

        if idx + 1 < parts.len() && emitted_any && !sentence_pause.is_empty() {
            if is_cancelled(engine, epoch) {
                return 1;
            }
            if emit_pcm16(&mut env, &callback, &sentence_pause, 1.0).is_err() {
                return -3;
            }
        }
    }

    if !emitted_any && had_error {
        return -4;
    }
    if !emitted_any {
        return -5;
    }
    0
}
