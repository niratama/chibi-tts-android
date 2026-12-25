use lexibit_runtime::Engine;
use std::time::Instant;

const SENTENCES: &[&str] = &[
    "今日はいい天気ですね。",
    "明日の朝七時にアラームをセットしました。",
    "現在の気温は二十二度、湿度は四十五パーセントです。過ごしやすいですね。",
    "Wi-Fiセッションが復旧しました。いつでも話しかけてください。",
    "2:55〜10:03、総睡眠時間6時間43分",
    "ケーキの1/4を食べた。",
];

fn main() -> Result<(), String> {
    let args: Vec<String> = std::env::args().collect();
    if args.len() < 3 {
        return Err(format!("usage: {} <dictionary.lyx> <model.lbq> [iters]", args[0]));
    }
    let iters: usize = args.get(3).and_then(|s| s.parse().ok()).unwrap_or(20);
    let dict = std::fs::read(&args[1]).map_err(|e| e.to_string())?;
    let model = std::fs::read(&args[2]).map_err(|e| e.to_string())?;

    let t0 = Instant::now();
    let engine = Engine::load(&dict, &model)?;
    let load_ms = t0.elapsed().as_secs_f64() * 1000.0;

    // Warmup + verify readings
    let mut readings = Vec::new();
    for s in SENTENCES {
        let out = engine.read(s)?;
        readings.push(format!("{} {:?}", out.reading, out.accents));
    }

    let mut per_sentence_ms = vec![0.0_f64; SENTENCES.len()];
    for _ in 0..iters {
        for (i, s) in SENTENCES.iter().enumerate() {
            let start = Instant::now();
            let out = engine.read(s)?;
            std::hint::black_box(&out);
            per_sentence_ms[i] += start.elapsed().as_secs_f64() * 1000.0;
        }
    }
    for v in &mut per_sentence_ms {
        *v /= iters as f64;
    }

    let sum4: f64 = per_sentence_ms[..4].iter().sum();
    let avg6: f64 = per_sentence_ms.iter().sum::<f64>() / 6.0;

    println!("load_ms={:.2}", load_ms);
    for (i, ms) in per_sentence_ms.iter().enumerate() {
        println!("[{}] {:.2} ms | {}", i, ms, readings[i]);
    }
    println!("sum4={:.2} ms | avg6={:.2} ms (iters={})", sum4, avg6, iters);
    Ok(())
}
