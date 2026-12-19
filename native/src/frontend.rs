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
