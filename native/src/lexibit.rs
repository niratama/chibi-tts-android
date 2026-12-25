//! Bridge between native Rust `lexibit-runtime` (`Engine::read`) output and
//! `chibi_yomi::layer1::layer1` (`ja-l1-1`), ported from
//! `sizumita/lexibit-yomi` `bridge.mjs` (Apache-2.0).

use std::collections::HashSet;

use chibi_yomi::layer1::{layer1, Layer1};
use serde_json::Value;

const SMALL_KANA: &str = "ァィゥェォャュョヮ";

fn is_mora_trailing(c: char) -> bool {
    SMALL_KANA.contains(c)
}

fn is_standalone_mora(c: char) -> bool {
    matches!(c, 'ァ' | 'ィ' | 'ゥ' | 'ェ' | 'ォ' | 'ャ' | 'ュ' | 'ョ' | 'ヮ' | 'ン' | 'ッ' | 'ー')
}

pub fn split_moras(kana: &str) -> Vec<String> {
    let chars: Vec<char> = kana.chars().collect();
    let mut out = Vec::new();
    let mut i = 0;
    while i < chars.len() {
        let c = chars[i];
        if is_standalone_mora(c) {
            out.push(c.to_string());
            i += 1;
        } else if i + 1 < chars.len() && is_mora_trailing(chars[i + 1]) {
            let mut s = String::with_capacity(6);
            s.push(c);
            s.push(chars[i + 1]);
            out.push(s);
            i += 2;
        } else {
            out.push(c.to_string());
            i += 1;
        }
    }
    out
}

fn is_o_row(mora: &str) -> bool {
    matches!(
        mora,
        "オ" | "コ" | "ゴ" | "ソ" | "ゾ" | "ト" | "ド" | "ノ" | "ホ" | "ボ" | "ポ" | "モ" | "ヨ"
            | "ロ" | "ヲ" | "キョ" | "ギョ" | "ショ" | "ジョ" | "チョ" | "ニョ" | "ヒョ"
            | "ビョ" | "ピョ" | "ミョ" | "リョ" | "フォ" | "ウォ" | "ヴォ" | "ツォ" | "クォ"
            | "グォ" | "テョ" | "デョ" | "フョ"
    )
}

fn is_e_row(mora: &str) -> bool {
    matches!(
        mora,
        "エ" | "ケ" | "ゲ" | "セ" | "ゼ" | "テ" | "デ" | "ネ" | "ヘ" | "ベ" | "ペ" | "メ" | "レ"
            | "ヱ" | "シェ" | "ジェ" | "チェ" | "フェ" | "ウェ" | "ヴェ" | "ツェ" | "イェ"
            | "クェ" | "グェ" | "キェ" | "ギェ" | "ニェ" | "ヒェ" | "ビェ" | "ピェ" | "ミェ"
            | "リェ"
    )
}

fn is_kana_or_ascii_only(s: &str) -> bool {
    !s.is_empty()
        && s.chars()
            .all(|c| ('\u{30a0}'..='\u{30ff}').contains(&c) || ('\u{0020}'..='\u{007e}').contains(&c))
}

fn is_hiragana_only(s: &str) -> bool {
    !s.is_empty() && s.chars().all(|c| ('\u{3041}'..='\u{3096}').contains(&c))
}

fn is_non_coalesce_prev_particle(s: &str) -> bool {
    matches!(s, "を" | "の" | "と" | "も")
}

const WA_GODAN_OU_SUFFIXES: &[&str] = &[
    "思う", "問う", "追う", "沿う", "襲う", "覆う", "装う", "纏う", "呪う", "揃う", "潤う",
    "誘う", "迷う", "通う", "漂う", "憩う", "集う", "繕う", "負う", "請う", "乞う", "添う",
    "酔う", "雇う", "背負う", "おもう", "まよう", "かよう", "さそう", "そろう", "のろう",
    "おそう", "よそう", "まとう", "うるおう", "ただよう", "つどう", "つくろう", "やとう",
    "せおう",
];

fn ends_with_wa_godan_ou(surface: &str) -> bool {
    surface.ends_with('う') && WA_GODAN_OU_SUFFIXES.iter().any(|s| surface.ends_with(s))
}

fn ends_with_wa_godan_stem(surface: &str) -> bool {
    surface.chars().last().is_some_and(|c| {
        matches!(
            c,
            '思' | '問' | '追' | '沿' | '襲' | '覆' | '装' | '纏' | '呪' | '揃' | '潤' | '誘'
                | '迷' | '通' | '漂' | '憩' | '集' | '繕' | '負' | '請' | '乞' | '添' | '酔'
                | '雇'
        )
    })
}

const NON_LONG_OU: &[&str] = &[
    "子牛", "小牛", "子馬", "小馬", "小売り", "小売", "小唄", "小歌", "小宇宙", "小腕",
];

const NON_LONG_EI: &[&str] = &[
    "毛糸", "手入れ", "手痛い", "手一杯", "出入り口", "出入口", "寝息", "寝入り", "目一杯",
    "絵入り", "根入れ", "けいと", "ていれ", "ていたい", "ていっぱい", "でいりぐち", "でいり",
    "ねいき", "ねいり", "めいっぱい",
];

fn contains_any(haystack: &str, needles: &[&str]) -> bool {
    needles.iter().any(|n| haystack.contains(n))
}

fn sanitize_kana(mora: &str) -> String {
    mora.chars()
        .filter_map(|c| match c {
            'ヵ' => Some('カ'),
            'ヶ' => Some('ガ'),
            c if ('\u{30a1}'..='\u{30fa}').contains(&c) || c == 'ー' => Some(c),
            _ => None,
        })
        .collect()
}

fn is_pause_char(c: char) -> bool {
    matches!(
        c,
        '\r' | '\n' | '、' | '。' | '！' | '？' | '!' | '?' | ',' | ';' | ':' | '…' | '—' | '―'
            | '「' | '」' | '『' | '』' | '（' | '）' | '(' | ')' | '[' | ']' | '【' | '】'
    )
}

fn is_space_only(s: &str) -> bool {
    !s.is_empty() && s.chars().all(|c| matches!(c, ' ' | '\t' | '\u{3000}'))
}

struct TokenView<'a> {
    surface: &'a str,
    reading: &'a str,
    kind: &'a str,
    start: usize,
    end: usize,
}

struct PhraseView {
    moras: Vec<String>,
    accent: usize,
    start: usize,
    end: usize,
}

fn infer_long_flags(tokens: &[TokenView<'_>], phrases: &[PhraseView]) -> Vec<bool> {
    let phrase_ends: HashSet<usize> = phrases.iter().map(|p| p.end).collect();
    let mut flags = Vec::new();
    let mut prev_tok: Option<(usize, &str)> = None; // (end, surface)
    let mut prev_last_mora = String::new();

    for tok in tokens {
        if tok.reading.is_empty() {
            prev_tok = None;
            prev_last_mora.clear();
            continue;
        }
        let moras = split_moras(tok.reading);
        let surface = tok.surface;
        let is_foreign = is_kana_or_ascii_only(surface);
        let is_wa_godan_ou = ends_with_wa_godan_ou(surface);
        let is_non_long_ou = contains_any(surface, NON_LONG_OU);
        let is_non_long_ei = contains_any(surface, NON_LONG_EI);
        let same_phrase_as_prev = prev_tok
            .map(|(pend, _)| pend == tok.start && !phrase_ends.contains(&pend))
            .unwrap_or(false);

        for (i, cur) in moras.iter().enumerate() {
            let mut is_long = false;
            if i == 0 {
                let prev_surf = prev_tok.map(|(_, s)| s).unwrap_or("");
                let cross_volitional = surface == "う";
                let cross_hiragana_ou = surface.starts_with('う')
                    && is_hiragana_only(surface)
                    && is_hiragana_only(prev_surf)
                    && !is_non_coalesce_prev_particle(prev_surf);
                if same_phrase_as_prev
                    && cur == "ウ"
                    && is_o_row(&prev_last_mora)
                    && (cross_volitional || cross_hiragana_ou)
                    && !ends_with_wa_godan_stem(prev_surf)
                {
                    is_long = true;
                }
            } else {
                let prev = &moras[i - 1];
                let is_last = i + 1 == moras.len();
                if !is_foreign {
                    if cur == "ウ" && is_o_row(prev) {
                        if !(is_last && is_wa_godan_ou) && !is_non_long_ou {
                            is_long = true;
                        }
                    } else if cur == "イ" && is_e_row(prev) && !is_non_long_ei {
                        is_long = true;
                    }
                }
            }
            flags.push(is_long);
        }

        prev_tok = Some((tok.end, surface));
        prev_last_mora = moras.last().cloned().unwrap_or_default();
    }
    flags
}

fn views_to_layer1(
    out_text: &str,
    tokens: &[TokenView<'_>],
    phrases: &[PhraseView],
    sentence: &str,
) -> Result<Option<Layer1>, String> {
    if phrases.is_empty() {
        return Ok(None);
    }

    let chars: Vec<char> = out_text.chars().collect();
    let mut pause_positions: HashSet<usize> = HashSet::new();
    for tok in tokens {
        if tok.kind == "pause" {
            if is_space_only(tok.surface) {
                continue;
            }
            if tok.surface == "."
                && tok.start > 0
                && tok.end < chars.len()
                && chars[tok.start - 1].is_ascii_alphanumeric()
                && chars[tok.end].is_ascii_alphanumeric()
            {
                continue;
            }
            for pos in tok.start..tok.end {
                pause_positions.insert(pos);
            }
        }
    }

    let long_flags = infer_long_flags(tokens, phrases);
    let raw_phrase_total: usize = phrases
        .iter()
        .map(|p| {
            p.moras
                .iter()
                .map(|m| sanitize_kana(m))
                .filter(|m| !m.is_empty())
                .count()
        })
        .sum();
    let has_long_flags = long_flags.len() == raw_phrase_total;
    let mut long_cursor = 0usize;

    struct CleanedPhrase {
        raw_idx: usize,
        moras: Vec<String>,
        longs: Vec<bool>,
        accent: usize,
        has_pause_before: bool,
    }

    let mut cleaned: Vec<CleanedPhrase> = Vec::with_capacity(phrases.len());
    for (idx, p) in phrases.iter().enumerate() {
        let mut clean_moras: Vec<String> = p
            .moras
            .iter()
            .map(|m| sanitize_kana(m))
            .filter(|m| !m.is_empty())
            .collect();
        if clean_moras.is_empty() {
            continue;
        }
        let mut clean_longs: Vec<bool> = (0..clean_moras.len())
            .map(|_| {
                if has_long_flags {
                    let f = long_flags[long_cursor];
                    long_cursor += 1;
                    f
                } else {
                    false
                }
            })
            .collect();

        let has_pause_before = if let Some(prev_clean) = cleaned.last() {
            let prev_raw = &phrases[prev_clean.raw_idx];
            (prev_raw.end..p.start).any(|pos| {
                pause_positions.contains(&pos)
                    || chars.get(pos).copied().is_some_and(is_pause_char)
            })
        } else {
            false
        };

        let mut accent = p.accent.min(clean_moras.len());

        // layer1 parses each phrase independently and rejects 'ー' with no preceding vowel/ン.
        while clean_moras.first().is_some_and(|m| m == "ー") {
            let m = clean_moras.remove(0);
            let l = clean_longs.remove(0);
            accent = accent.saturating_sub(1);
            if !has_pause_before {
                if let Some(prev) = cleaned.last_mut() {
                    if prev.moras.iter().any(|x| x != "ッ" && x != "ー") {
                        prev.moras.push(m);
                        prev.longs.push(l);
                    }
                }
            }
        }

        let mut seen_anchor = false;
        let mut filtered_moras = Vec::with_capacity(clean_moras.len());
        let mut filtered_longs = Vec::with_capacity(clean_longs.len());
        for (m, l) in clean_moras.into_iter().zip(clean_longs) {
            if m == "ー" && !seen_anchor {
                if accent > filtered_moras.len() {
                    accent = accent.saturating_sub(1);
                }
                continue;
            }
            if m != "ッ" && m != "ー" {
                seen_anchor = true;
            }
            filtered_moras.push(m);
            filtered_longs.push(l);
        }
        if filtered_moras.is_empty() {
            continue;
        }
        accent = accent.min(filtered_moras.len());
        cleaned.push(CleanedPhrase {
            raw_idx: idx,
            moras: filtered_moras,
            longs: filtered_longs,
            accent,
            has_pause_before,
        });
    }

    if cleaned.is_empty() {
        return Ok(None);
    }

    let mut parts: Vec<String> = Vec::with_capacity(cleaned.len() * 2);
    let mut final_longs: Vec<bool> = Vec::new();
    for (i, cur) in cleaned.iter().enumerate() {
        if !parts.is_empty() {
            parts.push(if cur.has_pause_before { "_" } else { "/" }.to_string());
        }
        let next_is_boundary =
            i + 1 == cleaned.len() || cleaned[i + 1].has_pause_before;
        let accent = cur.accent;
        if accent > 0 && !(accent == cur.moras.len() && cur.moras.len() > 1 && next_is_boundary) {
            let mut s = String::new();
            for m in &cur.moras[..accent] {
                s.push_str(m);
            }
            s.push('\'');
            for m in &cur.moras[accent..] {
                s.push_str(m);
            }
            parts.push(s);
        } else {
            parts.push(cur.moras.concat());
        }
        final_longs.extend_from_slice(&cur.longs);
    }

    let marked = parts.concat();
    if marked.is_empty() {
        return Ok(None);
    }

    let use_long: &[bool] = if has_long_flags { &final_longs } else { &[] };
    let l1 = layer1(sentence, &marked, use_long)?;
    Ok(Some(l1))
}

#[cfg(feature = "lexibit")]
pub fn lexibit_output_to_layer1(
    out: &lexibit_runtime::Output,
    sentence: &str,
) -> Result<Option<Layer1>, String> {
    if out.phrases.is_empty() {
        return Ok(None);
    }
    let phrases: Vec<PhraseView> = out
        .phrases
        .iter()
        .map(|p| PhraseView {
            moras: p.moras.clone(),
            accent: p.accent,
            start: p.start,
            end: p.end,
        })
        .collect();
    let tokens: Vec<TokenView<'_>> = out
        .tokens
        .iter()
        .map(|t| TokenView {
            surface: t.entry.surface.as_str(),
            reading: t.entry.reading.as_str(),
            kind: t.kind,
            start: t.start,
            end: t.end,
        })
        .collect();
    let out_text = if out.text.is_empty() {
        sentence
    } else {
        out.text.as_str()
    };
    views_to_layer1(out_text, &tokens, &phrases, sentence)
}

/// Parse LexiBit-Yomi JSON output and convert it to `chibi_yomi::layer1::Layer1`.
/// Returns `Ok(None)` when there is no readable kana content.
#[allow(dead_code)]
pub fn lexibit_json_to_layer1(json_str: &str, sentence: &str) -> Result<Option<Layer1>, String> {
    let val: Value =
        serde_json::from_str(json_str).map_err(|e| format!("lexibit json parse: {e}"))?;
    let Some(phrases_arr) = val.get("phrases").and_then(|v| v.as_array()) else {
        return Ok(None);
    };
    if phrases_arr.is_empty() {
        return Ok(None);
    }

    let mut phrases = Vec::with_capacity(phrases_arr.len());
    for p in phrases_arr {
        let moras: Vec<String> = p
            .get("moras")
            .and_then(|m| m.as_array())
            .map(|arr| {
                arr.iter()
                    .filter_map(|x| x.as_str().map(String::from))
                    .collect()
            })
            .unwrap_or_default();
        let accent = p.get("accent").and_then(|v| v.as_u64()).unwrap_or(0) as usize;
        let start = p.get("start").and_then(|v| v.as_u64()).unwrap_or(0) as usize;
        let end = p.get("end").and_then(|v| v.as_u64()).unwrap_or(0) as usize;
        phrases.push(PhraseView {
            moras,
            accent,
            start,
            end,
        });
    }

    let tokens_arr = val
        .get("tokens")
        .and_then(|v| v.as_array())
        .map(|a| a.as_slice())
        .unwrap_or(&[]);
    let mut tokens = Vec::with_capacity(tokens_arr.len());
    for t in tokens_arr {
        tokens.push(TokenView {
            surface: t.get("surface").and_then(|v| v.as_str()).unwrap_or(""),
            reading: t.get("reading").and_then(|v| v.as_str()).unwrap_or(""),
            kind: t.get("kind").and_then(|v| v.as_str()).unwrap_or(""),
            start: t.get("start").and_then(|v| v.as_u64()).unwrap_or(0) as usize,
            end: t.get("end").and_then(|v| v.as_u64()).unwrap_or(0) as usize,
        });
    }

    let out_text = val.get("text").and_then(|v| v.as_str()).unwrap_or(sentence);
    views_to_layer1(out_text, &tokens, &phrases, sentence)
}

#[cfg(feature = "lexibit")]
mod native_engine {
    use std::sync::OnceLock;

    use chibi_yomi::layer1::Layer1;
    use lexibit_runtime::Engine;

    use super::lexibit_output_to_layer1;

    static ENGINE: OnceLock<Engine> = OnceLock::new();

    pub fn init(lex: &[u8], model: &[u8]) -> Result<(), String> {
        if ENGINE.get().is_some() {
            return Ok(());
        }
        let engine = Engine::load(lex, model)?;
        let _ = ENGINE.set(engine);
        Ok(())
    }

    pub fn is_initialized() -> bool {
        ENGINE.get().is_some()
    }

    pub fn read_to_layer1(sentence: &str) -> Result<Option<Layer1>, String> {
        let engine = ENGINE
            .get()
            .ok_or_else(|| "lexibit not initialized".to_string())?;
        let out = engine.read(sentence)?;
        lexibit_output_to_layer1(&out, sentence)
    }
}

#[cfg(not(feature = "lexibit"))]
mod native_engine {
    use chibi_yomi::layer1::Layer1;

    pub fn init(_lex: &[u8], _model: &[u8]) -> Result<(), String> {
        Err("lexibit feature not enabled".into())
    }

    pub fn is_initialized() -> bool {
        false
    }

    pub fn read_to_layer1(_sentence: &str) -> Result<Option<Layer1>, String> {
        Err("lexibit feature not enabled".into())
    }
}

pub use native_engine::{init, is_initialized, read_to_layer1};

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn split_moras_handles_small_kana_and_long_marks() {
        assert_eq!(split_moras("キョウ"), vec!["キョ", "ウ"]);
        assert_eq!(split_moras("パーティー"), vec!["パ", "ー", "ティ", "ー"]);
        assert_eq!(split_moras("ニッポン"), vec!["ニ", "ッ", "ポ", "ン"]);
    }

    #[test]
    fn long_vowel_inference_distinguishes_godan_and_compounds() {
        // ありがとう -> ト+ウ is long; 思う -> モ+ウ is NOT long (wa-row godan)
        let json = r#"{
            "text": "ありがとう、思う。",
            "tokens": [
                {"surface": "ありがとう", "reading": "アリガトウ", "kind": "word", "start": 0, "end": 5},
                {"surface": "、", "reading": "", "kind": "pause", "start": 5, "end": 6},
                {"surface": "思う", "reading": "オモウ", "kind": "word", "start": 6, "end": 8},
                {"surface": "。", "reading": "", "kind": "pause", "start": 8, "end": 9}
            ],
            "phrases": [
                {"moras": ["ア", "リ", "ガ", "ト", "ウ"], "accent": 2, "start": 0, "end": 5},
                {"moras": ["オ", "モ", "ウ"], "accent": 2, "start": 6, "end": 8}
            ]
        }"#;
        let l1 = lexibit_json_to_layer1(json, "ありがとう、思う。")
            .unwrap()
            .unwrap();
        // ありがとう -> t o o (long), pause "_", 思う -> m o u (not long)
        let joined = l1.symbols.join(" ");
        assert!(joined.contains("t o o _"), "got: {joined}");
        assert!(joined.contains("m o u _ <eos>"), "got: {joined}");
    }

    #[test]
    fn long_vowel_inference_handles_ei_and_non_long_ei() {
        // 先生 -> センセエ (long), 毛糸 -> ケイト (non-long compound)
        let json = r#"{
            "text": "先生と毛糸。",
            "tokens": [
                {"surface": "先生", "reading": "センセイ", "kind": "word", "start": 0, "end": 2},
                {"surface": "と", "reading": "ト", "kind": "word", "start": 2, "end": 3},
                {"surface": "毛糸", "reading": "ケイト", "kind": "word", "start": 3, "end": 5},
                {"surface": "。", "reading": "", "kind": "pause", "start": 5, "end": 6}
            ],
            "phrases": [
                {"moras": ["セ", "ン", "セ", "イ", "ト"], "accent": 3, "start": 0, "end": 3},
                {"moras": ["ケ", "イ", "ト"], "accent": 0, "start": 3, "end": 5}
            ]
        }"#;
        let l1 = lexibit_json_to_layer1(json, "先生と毛糸。")
            .unwrap()
            .unwrap();
        let joined = l1.symbols.join(" ");
        assert!(joined.contains("s e N s e e t o <sp>"), "got: {joined}");
        assert!(joined.contains("k e i t o _ <eos>"), "got: {joined}");
    }

    #[test]
    fn empty_phrases_returns_none() {
        let json = r#"{"text": "…", "tokens": [], "phrases": []}"#;
        assert!(lexibit_json_to_layer1(json, "…").unwrap().is_none());
    }
}
