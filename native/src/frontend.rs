//! Japanese frontend ported from chibi-runtime/js/frontend.js:
//! - Layer 1 -> model input (devoice-v2 + symbol ID lookup)
//! - Sentence splitting (`sentences`, `finished`, `shorter`)
use std::collections::{HashMap, HashSet};

const HIGH: u8 = 2;
const FALL: u8 = 3;

fn is_mora_end(s: &str) -> bool {
    matches!(
        s,
        "a" | "i" | "u" | "e" | "o" | "A" | "I" | "U" | "E" | "O" | "N" | "cl"
    )
}

fn is_voiceless_onset(s: &str) -> bool {
    matches!(
        s,
        "k" | "s"
            | "t"
            | "h"
            | "p"
            | "f"
            | "sh"
            | "ch"
            | "ts"
            | "ky"
            | "hy"
            | "py"
            | "fy"
            | "ty"
            | "kw"
    )
}

fn is_fricative(s: &str) -> bool {
    matches!(s, "s" | "sh" | "h" | "f" | "hy" | "fy")
}

fn is_final(s: &str) -> bool {
    matches!(s, "_" | "?" | "!" | "<eos>")
}

fn is_punct(s: &str) -> bool {
    matches!(s, "_" | "?" | "!")
}

fn devoice(symbols: &[String], stress: &[u8], phones: &HashSet<&str>) -> Vec<String> {
    struct Mora {
        onset: Vec<String>,
        end: usize,
        pitch: u8,
        after: String,
    }
    let mut morae: Vec<Mora> = Vec::new();
    let mut onset: Vec<String> = Vec::new();
    for (i, s) in symbols.iter().enumerate() {
        if s == "<sp>" || s == "<eos>" || is_punct(s) {
            if let Some(last) = morae.last_mut() {
                if last.after.is_empty() || last.after == "<sp>" {
                    last.after = s.clone();
                }
            }
            continue;
        }
        if is_mora_end(s) {
            morae.push(Mora {
                onset: std::mem::take(&mut onset),
                end: i,
                pitch: stress[i],
                after: String::new(),
            });
        } else if phones.contains(s.as_str()) {
            onset.push(s.clone());
        }
    }

    let mut out = symbols.to_vec();
    let mut done = vec![false; morae.len()];

    let candidate = |m: &Mora, out: &[String]| -> bool {
        (out[m.end] == "i" || out[m.end] == "u")
            && m.onset.last().is_some_and(|o| is_voiceless_onset(o))
    };
    let can_go = |k: usize, out: &[String]| -> bool {
        let m = &morae[k];
        if is_final(&m.after) || k + 1 == morae.len() {
            return m.onset.last().map(|s| s.as_str()) == Some("s") && out[m.end] == "u";
        }
        let next = &morae[k + 1];
        m.pitch != FALL
            && symbols[next.end] != "cl"
            && next.onset.first().is_some_and(|o| is_voiceless_onset(o))
    };

    let mut k = 0;
    while k < morae.len() {
        if !candidate(&morae[k], &out) || (k > 0 && done[k - 1]) || !can_go(k, &out) {
            k += 1;
            continue;
        }
        if k + 1 < morae.len() {
            let next = &morae[k + 1];
            if !is_final(&morae[k].after)
                && next.onset.first().is_some_and(|o| is_fricative(o))
                && candidate(next, &out)
                && can_go(k + 1, &out)
            {
                done[k + 1] = true;
                k += 2;
                continue;
            }
        }
        done[k] = true;
        k += 1;
    }

    for (j, m) in morae.iter().enumerate() {
        if done[j] {
            out[m.end] = out[m.end].to_uppercase();
        }
    }
    out
}

pub fn from_layer1(
    layer_symbols: &[String],
    pitch: &[u8],
    model_symbols: &[String],
    pitch_values: usize,
) -> Option<(Vec<usize>, Vec<usize>)> {
    let id_map: HashMap<&str, usize> = model_symbols
        .iter()
        .enumerate()
        .map(|(i, s)| (s.as_str(), i))
        .collect();
    let specials: HashSet<&str> = ["<pad>", "<bos>", "<eos>", "<sp>", "<unk>", "_", "?", "!"]
        .into_iter()
        .collect();
    let phones: HashSet<&str> = model_symbols
        .iter()
        .map(|s| s.as_str())
        .filter(|s| !specials.contains(s))
        .collect();

    let named: Vec<String> = layer_symbols
        .iter()
        .map(|s| {
            if id_map.contains_key(s.as_str()) {
                s.clone()
            } else {
                "<unk>".to_string()
            }
        })
        .collect();
    if !named
        .iter()
        .any(|s| phones.contains(s.as_str()) || s == "<unk>")
    {
        return None;
    }

    let devoiced = devoice(&named, pitch, &phones);
    let ids: Vec<usize> = devoiced.iter().map(|s| id_map[s.as_str()]).collect();
    let stress: Vec<usize> = if pitch_values == 4 {
        pitch.iter().map(|&p| p as usize).collect()
    } else {
        pitch
            .iter()
            .map(|&p| if p == FALL { HIGH as usize } else { p as usize })
            .collect()
    };
    Some((ids, stress))
}

const ENDS: &str = "。．！？!?…";
const OPENING: &str = "「『（(【〈《“‘";
const CLOSING: &str = "」』）)】〉》\"'”’";
const COMMA_BREAKS: &str = "、，,；;：:";

fn has_word_char(s: &str) -> bool {
    s.chars().any(|c| c.is_alphanumeric())
}

fn decimal_point(chars: &[char], i: usize) -> bool {
    (chars[i] == '．' || chars[i] == '.')
        && i > 0
        && i + 1 < chars.len()
        && chars[i - 1].is_numeric()
        && chars[i + 1].is_numeric()
}

pub fn sentences(text: &str) -> Vec<String> {
    let mut parts: Vec<String> = Vec::new();
    for line in text.split(['\r', '\n']) {
        let collapsed: String = line.split_whitespace().collect::<Vec<_>>().join(" ");
        let chars: Vec<char> = collapsed.trim().chars().collect();
        let mut current = String::new();
        let mut depth: usize = 0;
        let mut ended = false;
        for (i, &ch) in chars.iter().enumerate() {
            if ended && (CLOSING.contains(ch) || ENDS.contains(ch)) {
                if let Some(last) = parts.last_mut() {
                    last.push(ch);
                }
                continue;
            }
            ended = false;
            current.push(ch);
            if OPENING.contains(ch) {
                depth += 1;
            } else if CLOSING.contains(ch) && depth > 0 {
                depth -= 1;
            } else if ENDS.contains(ch) && depth == 0 && !decimal_point(&chars, i) {
                parts.push(std::mem::take(&mut current));
                ended = true;
            }
        }
        if !current.trim().is_empty() {
            parts.push(current);
        }
    }

    let mut merged: Vec<String> = Vec::new();
    for part in parts {
        if !merged.is_empty() && !has_word_char(&part) {
            if let Some(last) = merged.last_mut() {
                last.push_str(&part);
            }
        } else {
            merged.push(part);
        }
    }
    merged
        .into_iter()
        .filter(|p| has_word_char(p))
        .map(|p| p.trim().to_string())
        .collect()
}

pub fn finished(text: &str) -> String {
    let body = text.trim_end();
    if body.is_empty() {
        return text.to_string();
    }
    let chars: Vec<char> = body.chars().collect();
    let mut end = chars.len();
    while end > 0 && CLOSING.contains(chars[end - 1]) {
        end -= 1;
    }
    if end > 0 {
        let last = chars[end - 1];
        if ENDS.contains(last) || "、，,".contains(last) {
            return body.to_string();
        }
    }
    format!("{body}。")
}

pub fn shorter(text: &str) -> Vec<String> {
    let mut pieces: Vec<String> = Vec::new();
    let mut cur = String::new();
    for ch in text.chars() {
        cur.push(ch);
        if COMMA_BREAKS.contains(ch) {
            pieces.push(std::mem::take(&mut cur));
        }
    }
    if !cur.is_empty() {
        pieces.push(cur);
    }
    if pieces.len() > 1 {
        return pieces;
    }
    let chars: Vec<char> = text.chars().collect();
    if chars.len() < 2 {
        return Vec::new();
    }
    let half = chars.len().div_ceil(2);
    vec![
        chars[..half].iter().collect(),
        chars[half..].iter().collect(),
    ]
}

/// Split a long sentence (> `threshold` chars) at commas outside brackets so the
/// first chunk can start playing early. Keeps chunks at least 8 chars so short
/// lead-ins (e.g. "また、") stay attached to the following clause.
pub fn split_long_comma(text: &str, threshold: usize) -> Vec<String> {
    let chars: Vec<char> = text.chars().collect();
    if chars.len() <= threshold {
        return vec![text.to_string()];
    }
    let mut depth: usize = 0;
    let min_side = 8usize;
    for (i, &ch) in chars.iter().enumerate() {
        if OPENING.contains(ch) {
            depth += 1;
        } else if CLOSING.contains(ch) && depth > 0 {
            depth -= 1;
        } else if depth == 0 && "、，,".contains(ch) {
            let left_len = i + 1;
            let right_len = chars.len() - left_len;
            if left_len >= min_side && right_len >= min_side {
                let left: String = chars[..left_len].iter().collect();
                let right: String = chars[left_len..].iter().collect();
                let mut out = vec![left.trim().to_string()];
                out.extend(split_long_comma(right.trim(), threshold));
                return out;
            }
        }
    }
    vec![text.to_string()]
}

fn strip_markdown_line(raw_line: &str) -> String {
    let mut line = raw_line.trim_end_matches('\r').trim_start();
    // Strip Markdown headings (# ## ### ...)
    if line.starts_with('#') {
        let trimmed = line.trim_start_matches('#');
        if trimmed.starts_with(' ') || trimmed.starts_with('\t') {
            line = trimmed.trim_start();
        }
    }
    // Strip Markdown bullet markers at line start (- , * , + , • )
    for prefix in ["- ", "* ", "+ ", "• "] {
        if let Some(rest) = line.strip_prefix(prefix) {
            line = rest.trim_start();
            break;
        }
    }
    strip_inline_markdown(line)
}

/// Strip Markdown decorations only (for engines like LexiBit-Yomi that handle
/// times, dates, ranges, and fractions natively).
pub fn strip_markdown_for_speech(text: &str) -> String {
    text.split('\n')
        .map(strip_markdown_line)
        .collect::<Vec<_>>()
        .join("\n")
}

/// Normalize Markdown decorations, time expressions (`H:MM`), numeric/time ranges (`〜`),
/// and ISO/slash dates (`YYYY/MM/DD`, `YYYY-MM-DD`) into natural Japanese before `chibi-yomi`.
pub fn normalize_for_speech(text: &str) -> String {
    let mut lines_out: Vec<String> = Vec::new();
    for raw_line in text.split('\n') {
        let cleaned = strip_markdown_line(raw_line);
        let dated = normalize_dates(&cleaned);
        let timed = normalize_times(&dated);
        let ranged = normalize_ranges(&timed);
        lines_out.push(ranged);
    }
    lines_out.join("\n")
}

fn strip_inline_markdown(s: &str) -> String {
    // Convert [label](http...) -> label
    let mut out = String::with_capacity(s.len());
    let chars: Vec<char> = s.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        if chars[i] == '[' {
            if let Some(close_bracket) = chars[i + 1..].iter().position(|&c| c == ']') {
                let cb = i + 1 + close_bracket;
                if cb + 1 < chars.len() && chars[cb + 1] == '(' {
                    if let Some(close_paren) = chars[cb + 2..].iter().position(|&c| c == ')') {
                        let url: String = chars[cb + 2..cb + 2 + close_paren].iter().collect();
                        if url.starts_with("http://") || url.starts_with("https://") {
                            for &c in &chars[i + 1..cb] {
                                out.push(c);
                            }
                            i = cb + 2 + close_paren + 1;
                            continue;
                        }
                    }
                }
            }
        }
        // Strip **, __, ~~, `
        if i + 1 < chars.len()
            && ((chars[i] == '*' && chars[i + 1] == '*')
                || (chars[i] == '_' && chars[i + 1] == '_')
                || (chars[i] == '~' && chars[i + 1] == '~'))
        {
            i += 2;
            continue;
        }
        if chars[i] == '`' {
            i += 1;
            continue;
        }
        out.push(chars[i]);
        i += 1;
    }
    out
}

fn parse_ascii_uint(bytes: &[u8]) -> Option<u32> {
    if bytes.is_empty() || !bytes.iter().all(|b| b.is_ascii_digit()) {
        return None;
    }
    std::str::from_utf8(bytes).ok()?.parse().ok()
}

/// Convert `YYYY/MM/DD` and `YYYY-MM-DD` into `YYYY年M月D日`.
fn normalize_dates(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out = String::with_capacity(s.len() + 16);
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i].is_ascii_digit()
            && (i == 0 || !bytes[i - 1].is_ascii_digit())
            && i + 8 <= bytes.len()
        {
            if let Some(year) = parse_ascii_uint(&bytes[i..i + 4]) {
                let sep = bytes[i + 4];
                if (1900..=2100).contains(&year) && (sep == b'/' || sep == b'-') {
                    let mut m_end = i + 5;
                    while m_end < bytes.len() && m_end < i + 7 && bytes[m_end].is_ascii_digit() {
                        m_end += 1;
                    }
                    if m_end > i + 5 && m_end < bytes.len() && bytes[m_end] == sep {
                        let mut d_end = m_end + 1;
                        while d_end < bytes.len() && d_end < m_end + 3 && bytes[d_end].is_ascii_digit() {
                            d_end += 1;
                        }
                        let after_ok = d_end == bytes.len() || !bytes[d_end].is_ascii_digit();
                        if d_end > m_end + 1 && after_ok {
                            if let (Some(m), Some(d)) = (
                                parse_ascii_uint(&bytes[i + 5..m_end]),
                                parse_ascii_uint(&bytes[m_end + 1..d_end]),
                            ) {
                                if (1..=12).contains(&m) && (1..=31).contains(&d) {
                                    out.push_str(&format!("{year}年{m}月{d}日"));
                                    i = d_end;
                                    continue;
                                }
                            }
                        }
                    }
                }
            }
        }
        let ch = s[i..].chars().next().unwrap();
        out.push(ch);
        i += ch.len_utf8();
    }
    out
}

/// Convert `H:MM` / `HH:MM` (0..=29 : 00..=59) into `H時` or `H時M分`.
fn normalize_times(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out = String::with_capacity(s.len() + 16);
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i].is_ascii_digit() && (i == 0 || (!bytes[i - 1].is_ascii_digit() && bytes[i - 1] != b':')) {
            let mut h_end = i;
            while h_end < bytes.len() && h_end < i + 2 && bytes[h_end].is_ascii_digit() {
                h_end += 1;
            }
            if h_end > i
                && h_end + 2 < bytes.len()
                && bytes[h_end] == b':'
                && bytes[h_end + 1].is_ascii_digit()
                && bytes[h_end + 2].is_ascii_digit()
            {
                let m_end = h_end + 3;
                let after_ok = m_end == bytes.len()
                    || (!bytes[m_end].is_ascii_digit() && bytes[m_end] != b':');
                if after_ok {
                    if let (Some(h), Some(m)) = (
                        parse_ascii_uint(&bytes[i..h_end]),
                        parse_ascii_uint(&bytes[h_end + 1..m_end]),
                    ) {
                        if h <= 29 && m <= 59 {
                            if m == 0 {
                                out.push_str(&format!("{h}時"));
                            } else {
                                out.push_str(&format!("{h}時{m}分"));
                            }
                            i = m_end;
                            continue;
                        }
                    }
                }
            }
        }
        let ch = s[i..].chars().next().unwrap();
        out.push(ch);
        i += ch.len_utf8();
    }
    out
}

/// Convert range wave dash (`〜` / `~`) between numeric/time expressions into `から`.
fn normalize_ranges(s: &str) -> String {
    let chars: Vec<char> = s.chars().collect();
    let mut out = String::with_capacity(s.len() + 8);
    for (i, &ch) in chars.iter().enumerate() {
        if (ch == '〜' || ch == '~') && i > 0 && i + 1 < chars.len() {
            let prev = chars[i - 1];
            let next = chars[i + 1];
            let prev_ok = prev.is_ascii_digit()
                || matches!(prev, '時' | '分' | '秒' | '日' | '月' | '年' | '度' | '%' | '円');
            let next_ok = next.is_ascii_digit();
            if prev_ok && next_ok {
                out.push_str("から");
                continue;
            }
        }
        out.push(ch);
    }
    out
}

/// User-defined pronunciation dictionary.
///
/// For LexiBit-Yomi (and non-katakana entries), applies longest-match text replacement before G2P
/// (stripping any accent mark `'` so LexiBit does not receive stray apostrophes).
/// For chibi-yomi, entries accepted by `chibi_yomi::words::check` (katakana with optional accent `'`,
/// e.g. `深津\tフカ'ツ`, `桜\t'サクラ`) are passed natively via `chibi_yomi::words::Words` so both
/// reading and pitch accent are overridden inside the model.
#[derive(Default)]
pub struct CustomDict {
    entries: Vec<(String, String, bool)>,      // (key, plain_reading, ascii_only) for LexiBit / general
    yomi_pre: Vec<(String, String, bool)>,     // fallback text replacement for entries chibi-yomi::words rejects
    yomi_words: chibi_yomi::words::Words,      // native chibi-yomi overrides (katakana + optional accent ')
    count: usize,
}

impl CustomDict {
    /// Parse lines of `word<TAB>reading` (blank lines and `#` comments ignored).
    pub fn from_tsv(tsv: &str) -> Self {
        let mut map: HashMap<String, String> = HashMap::new();
        for raw_line in tsv.lines() {
            let line = raw_line.trim();
            if line.is_empty() || line.starts_with('#') {
                continue;
            }
            let pair = line.split_once('\t').or_else(|| line.split_once(','));
            if let Some((k, v)) = pair {
                let k = k.trim();
                let v = v.trim();
                if !k.is_empty() && !v.is_empty() {
                    map.insert(k.to_string(), v.to_string());
                }
            }
        }
        let count = map.len();
        let mut yomi_words = chibi_yomi::words::Words::default();
        let mut entries: Vec<(String, String, bool)> = Vec::with_capacity(count);
        let mut yomi_pre: Vec<(String, String, bool)> = Vec::new();
        for (k, v) in map {
            let ascii_only = k.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_');
            let plain = if chibi_yomi::words::check(&k, &v).is_ok() {
                let _ = yomi_words.add(&k, &v);
                v.replace('\'', "")
            } else {
                yomi_pre.push((k.clone(), v.clone(), ascii_only));
                v
            };
            entries.push((k, plain, ascii_only));
        }
        // Longest key first so phrases/compounds win over substrings.
        entries.sort_by(|a, b| b.0.len().cmp(&a.0.len()).then_with(|| a.0.cmp(&b.0)));
        yomi_pre.sort_by(|a, b| b.0.len().cmp(&a.0.len()).then_with(|| a.0.cmp(&b.0)));
        Self {
            entries,
            yomi_pre,
            yomi_words,
            count,
        }
    }

    pub fn len(&self) -> usize {
        self.count
    }

    pub fn yomi_words(&self) -> &chibi_yomi::words::Words {
        &self.yomi_words
    }

    fn apply_entries(entries: &[(String, String, bool)], text: &str) -> String {
        if entries.is_empty() || text.is_empty() {
            return text.to_string();
        }
        let mut out = String::with_capacity(text.len());
        let bytes = text.as_bytes();
        let mut i = 0;
        while i < text.len() {
            let mut matched = false;
            for (key, reading, ascii_only) in entries {
                if text[i..].starts_with(key.as_str()) {
                    if *ascii_only {
                        let prev_ok = i == 0 || !bytes[i - 1].is_ascii_alphanumeric();
                        let end = i + key.len();
                        let next_ok = end == text.len() || !bytes[end].is_ascii_alphanumeric();
                        if !prev_ok || !next_ok {
                            continue;
                        }
                    }
                    out.push_str(reading);
                    i += key.len();
                    matched = true;
                    break;
                }
            }
            if !matched {
                let ch = text[i..].chars().next().unwrap();
                out.push(ch);
                i += ch.len_utf8();
            }
        }
        out
    }

    pub fn apply(&self, text: &str) -> String {
        Self::apply_entries(&self.entries, text)
    }

    /// Pre-G2P replacement for chibi-yomi: only applies entries not handled natively by `yomi_words`.
    pub fn apply_for_yomi(&self, text: &str) -> String {
        Self::apply_entries(&self.yomi_pre, text)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn test_symbols() -> Vec<String> {
        [
            "<pad>", "<bos>", "<eos>", "<sp>", "<unk>", "_", "?", "!", "a", "i", "u", "e", "o",
            "A", "I", "U", "E", "O", "N", "cl", "k", "s", "t", "h", "p", "f", "sh", "ch", "ts",
            "m", "n", "r", "d", "g", "z", "b", "w", "y",
        ]
        .into_iter()
        .map(String::from)
        .collect()
    }

    #[test]
    fn sentences_splits_japanese_and_keeps_decimals_and_brackets() {
        assert_eq!(
            sentences("今日は晴れ。気温は22.5度です！"),
            vec!["今日は晴れ。", "気温は22.5度です！"]
        );
        assert_eq!(
            sentences("「行こう！」と言った。"),
            vec!["「行こう！」と言った。"]
        );
        assert_eq!(
            sentences("１．５キロ歩いた。\n疲れた…"),
            vec!["１．５キロ歩いた。", "疲れた…"]
        );
        assert_eq!(sentences("そう！？本当？"), vec!["そう！？", "本当？"]);
        assert!(sentences("...！？").is_empty());
    }

    #[test]
    fn finished_adds_period_only_when_missing() {
        assert_eq!(finished("こんにちは"), "こんにちは。");
        assert_eq!(finished("こんにちは。"), "こんにちは。");
        assert_eq!(finished("本当？"), "本当？");
        assert_eq!(finished("「行こう！」"), "「行こう！」");
        assert_eq!(finished("「行こう」"), "「行こう」。");
    }

    #[test]
    fn shorter_prefers_commas_then_halves() {
        assert_eq!(
            shorter("気温は22度、湿度は45%です"),
            vec!["気温は22度、", "湿度は45%です"]
        );
        assert_eq!(shorter("あいうえお"), vec!["あいう", "えお"]);
        assert!(shorter("あ").is_empty());
    }

    #[test]
    fn devoice_and_from_layer1_rules() {
        let model_syms = test_symbols();
        // "desu" at utterance end -> 'u' after 's' devoices to 'U'
        let layer: Vec<String> = ["<bos>", "d", "e", "s", "u", "<eos>"]
            .into_iter()
            .map(String::from)
            .collect();
        let pitch = vec![0, 1, 1, 2, 2, 0];
        let (ids, stress) = from_layer1(&layer, &pitch, &model_syms, 4).unwrap();
        let out_syms: Vec<&str> = ids.iter().map(|&i| model_syms[i].as_str()).collect();
        assert_eq!(out_syms, vec!["<bos>", "d", "e", "s", "U", "<eos>"]);
        assert_eq!(stress, vec![0, 1, 1, 2, 2, 0]);

        // "kita" -> 'i' between 'k' and 't' devoices to 'I' when not FALL
        let layer2: Vec<String> = ["<bos>", "k", "i", "t", "a", "<eos>"]
            .into_iter()
            .map(String::from)
            .collect();
        let pitch_no_fall = vec![0, 1, 1, 2, 2, 0];
        let (ids2, _) = from_layer1(&layer2, &pitch_no_fall, &model_syms, 4).unwrap();
        let out2: Vec<&str> = ids2.iter().map(|&i| model_syms[i].as_str()).collect();
        assert_eq!(out2, vec!["<bos>", "k", "I", "t", "a", "<eos>"]);

        // Same "kita" with FALL on "ki" -> must NOT devoice
        let pitch_fall = vec![0, 3, 3, 1, 1, 0];
        let (ids3, stress3) = from_layer1(&layer2, &pitch_fall, &model_syms, 3).unwrap();
        let out3: Vec<&str> = ids3.iter().map(|&i| model_syms[i].as_str()).collect();
        assert_eq!(out3, vec!["<bos>", "k", "i", "t", "a", "<eos>"]);
        // pitch_values=3 maps FALL(3) -> HIGH(2)
        assert_eq!(stress3, vec![0, 2, 2, 1, 1, 0]);

        // Punctuation-only layer returns None
        let empty_layer: Vec<String> = ["<bos>", "_", "<eos>"]
            .into_iter()
            .map(String::from)
            .collect();
        assert!(from_layer1(&empty_layer, &[0, 0, 0], &model_syms, 4).is_none());
    }

    #[test]
    fn split_long_comma_splits_only_long_sentences_at_reasonable_commas() {
        // Short sentence stays intact
        assert_eq!(
            split_long_comma("今日は晴れ、明日は雨です。", 28),
            vec!["今日は晴れ、明日は雨です。"]
        );
        // Long sentence splits at first comma with >= 8 chars on each side
        let long = "今日の東京の天気は朝からよく晴れていて、午後からは少し風が強くなる見込みなので、上着を持って出かけると安心です。";
        let chunks = split_long_comma(long, 28);
        assert_eq!(chunks.len(), 3);
        assert_eq!(chunks[0], "今日の東京の天気は朝からよく晴れていて、");
        assert_eq!(chunks[1], "午後からは少し風が強くなる見込みなので、");
        assert_eq!(chunks[2], "上着を持って出かけると安心です。");
        // Short lead-in comma (<8 chars) is skipped in favor of a later comma
        let lead = "また、午後の会議は予定どおり三時から開始しますので、資料を事前に確認しておいてください。";
        let chunks2 = split_long_comma(lead, 28);
        assert_eq!(chunks2.len(), 2);
        assert!(chunks2[0].starts_with("また、午後の会議"));
    }

    #[test]
    fn custom_dict_replaces_kanji_abbrevs_and_respects_ascii_boundaries() {
        let dict = CustomDict::from_tsv(
            "# comment\n\
             PTT\tピーティーティー\n\
             REON POCKET\tレオンポケット\n\
             REON\tレオン\n\
             小早川\tコバヤカワ\n\
             Muse,ミューズ\n",
        );
        assert_eq!(dict.len(), 5);
        assert_eq!(
            dict.apply("小早川さんのREON POCKETとPTTボタン"),
            "コバヤカワさんのレオンポケットとピーティーティーボタン"
        );
        // ASCII word boundary: "Muse" inside "Museum" must not be replaced
        assert_eq!(dict.apply("MuseとMuseum"), "ミューズとMuseum");
    }

    #[test]
    fn custom_dict_routes_katakana_accent_entries_to_chibi_yomi_words() {
        let dict = CustomDict::from_tsv(
            "深津\tフカ'ツ\n\
             桜\t'サクラ\n\
             小早川\tコバヤカワ\n\
             AI\tえーあい\n",
        );
        assert_eq!(dict.len(), 4);
        // LexiBit / general path strips accent apostrophes and replaces all entries.
        assert_eq!(
            dict.apply("深津さんと桜とAI"),
            "フカツさんとサクラとえーあい"
        );
        // chibi-yomi path only pre-replaces non-katakana entries; katakana(+accent) go to Words.
        assert_eq!(dict.apply_for_yomi("深津さんと桜とAI"), "深津さんと桜とえーあい");
        let base = chibi_yomi::words::Words::default();
        let (text, spans) = base.find("深津さんと桜", dict.yomi_words());
        assert_eq!(text, "深津さんと桜");
        assert_eq!(spans.len(), 2);
        assert_eq!(spans[0].kana, "フカツ");
        assert_eq!(spans[0].accent, Some(2));
        assert_eq!(spans[1].kana, "サクラ");
        assert_eq!(spans[1].accent, Some(0));
    }

    #[test]
    fn normalize_for_speech_handles_markdown_times_ranges_and_dates() {
        let input = "**睡眠**\n- 2:55〜10:03、総睡眠時間6時間43分";
        assert_eq!(
            normalize_for_speech(input),
            "睡眠\n2時55分から10時3分、総睡眠時間6時間43分"
        );
        assert_eq!(
            normalize_for_speech("### 予定\n- 2026/12/21 07:00〜09:30 [詳細](https://example.com)"),
            "予定\n2026年12月21日 7時から9時30分 詳細"
        );
        // Ratios or H:MM:SS should not be mangled into H時M分
        assert_eq!(normalize_for_speech("比率 1:2 と 12:34:56"), "比率 1:2 と 12:34:56");
    }
}
