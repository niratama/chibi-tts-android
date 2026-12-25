# chibi-tts-android

Android の標準 `TextToSpeechService` として動作する、完全オフライン・超軽量の日本語音声合成エンジンアプリです。
[simulacra-inc/chibi-runtime](https://github.com/simulacra-inc/chibi-runtime)（`chibi-tts` + `chibi-yomi`）を ARM64 NEON 最適化つきで Android ネイティブ（`libchibitts.so`）化し、Android の「テキスト読み上げの出力」から他のアプリ（`atom-muse-gadget` 等）でもコード変更なしでそのまま使えるようにしています。

## 特徴
* **完全オフライン・APK 約 19 MB**: `chibi-tts`（int8, 5.1 MB）＋ `chibi-yomi`（int8, 11.2 MB）＋ `words.tsv`（194 KB）＋ `LexiBit-Yomi`（辞書 1.3 MB + 量子化モデル 542 KB）＋ `libchibitts.so` を同梱
* **2 系統の読みエンジンを切替可能**: 既定は [sizumita/lexibit-yomi](https://github.com/sizumita/lexibit-yomi)（`lexibit-runtime` Rust ソース）に ARM64 NEON カーネル（4×16 パネル GEMM・`silu4`・LayerNorm）を追加してネイティブ組み込みした超高速・高精度エンジン（Atom 実測で `chibi-yomi` 比 **約 32.6 倍高速**、時刻・分数・助数詞にも対応）。設定画面から従来の `chibi-yomi` にも即時切替可能
* **高速（初代 Unihertz Atom / Cortex-A53 実測）**: ARM64 NEON（`vfmaq_f32` + 4×4 転置）適用・1 スレッドで **RTF 0.39〜0.56（全体平均 0.486 / 2.1× リアルタイム）**、モデルロード約 0.16 秒
* **文分割＋長文読点ストリーミング再生**: 句点 `。` 等に加え、28 文字超の長文は読点 `、` でも先出し分割して `SynthesisCallback.audioAvailable()` へ順次流すため、長文でも発声開始が約 0.8 秒と高速（既定は 4 スレッド＋長文読点分割、設定画面から 1T / 4T / 4T+読点分割を切替可）
* **2 話者・24 kHz**: `ja-jp-chibi-mio` / `ja-jp-chibi-yamato`、Android 標準の速度・ピッチ調整・途中停止（`onStop`）に対応
* **ライセンス**: コード・`chibi-tts` / `chibi-yomi`・`LexiBit-Yomi` ランタイムは **Apache License 2.0**、`LexiBit-Yomi` 辞書・モデルは **CC BY-SA 4.0**（詳細は `LICENSE` / `NOTICE`）

## 対応デバイス
* **想定動作環境**: Android 9（API 28）以降・64-bit ARM（`arm64-v8a`）端末
  * ネイティブコードは ARMv8.0-A 標準 NEON（`vfmaq_f32`）のみでビルドしているため、Cortex-A53 以降の一般的な ARM64 Android 端末全般で動作する構成です。
  * 32-bit のみ（`armeabi-v7a`）の端末および x86_64 エミュレータは非対応です。
* **動作検証済み**:
  * **初代 Unihertz Atom**（Android 9 / API 28 / MediaTek Helio P23 / Cortex-A53 ×8）
  * **Pixel 9 Pro Fold**（Android 17 / API 37 / Google Tensor G4）

## ビルドとインストール
必要なツール:
* Rust（`aarch64-linux-android` ターゲット）
* Android NDK r27（`~/tools/android-ndk-r27`）
* Android SDK platform 34 / build-tools 34.0.0（`~/tools/android-sdk`）
* JDK 17（`javac`, `keytool`）

```sh
./fetch-models.sh
./build.sh
adb install -r chibi-tts-android.apk
```

## 端末側の初期設定（初代 Unihertz Atom / Android 9）
Unihertz 端末の **アプリブロッカー** が有効なままだと、バックグラウンド移行時に `jp.poi.chibitts` が強制停止（`stopped=true`）され、Android のシステム TTS からバインドできずに Google TTS へ戻ってしまいます。以下を設定してください：

1. **アプリブロッカー対象外**: 端末の「設定 ＞ スマートアシスト ＞ アプリブロッカー」で **`chibi-tts` を OFF** にする
2. **電池最適化のホワイトリスト追加**（ADB からも可）:
   ```sh
   adb shell dumpsys deviceidle whitelist +jp.poi.chibitts
   ```
3. **優先エンジンの切替**: `chibi-tts` アプリを一度開いてテスト再生し、「Android TTS 設定を開く」（または「設定 ＞ システム ＞ 言語と入力 ＞ テキスト読み上げの出力」）から優先するエンジンを **chibi-tts** に選択する

これで `atom-muse-gadget` などのアプリから、既存のシステム TTS 経路（声・高さ・速度設定を含む）のまま利用できます。

> **注意**: `adb install -r` で `chibi-tts` を上書き更新した直後は、すでに起動しているクライアントアプリ側が古い `TextToSpeech` の Binder 接続を掴んだまま無音になることがあります。更新後はクライアント側で TTS を再初期化（`atom-muse-gadget` の場合は「設定 ＞ 接続 ＞ サービス停止 → サービス開始」）してください。

## 調整できる項目・カスタマイズポイント

### 呼び出し側アプリ／Android 設定からそのまま変えられるもの
* **話者**: `ja-jp-chibi-mio` / `ja-jp-chibi-yamato`（既定話者は `chibi-tts` アプリ内のテストボタンでも切替可）
* **話速**: Android `TextToSpeech` の `SpeechRate`（`100`＝`1.0×` → `Options.speed`、`0.25〜4.0`）
* **声の高さ**: Android `TextToSpeech` の `Pitch`（`100`＝`1.0×` → `Options.pitch_shift = ln(pitch / 100)`）

### `chibi-tts` アプリの設定画面から変えられるもの（即時反映）
* **音声・試聴**: 既定の話者（内蔵＋追加 `.gguf` の全話者）、**読みエンジン**（`LexiBit-Yomi` 既定 / `chibi-yomi` 従来）、サンプル再生、**任意テキストを再生**（手入力／クリップボード貼付）
* **外部音声モデル（`.gguf`）の追加・管理**:
  * **音声カタログからダウンロード**: [limura/NovelSpeaker-VoiceCatalog](https://github.com/limura/NovelSpeaker-VoiceCatalog)（GitHub Releases の `voice-index.json`）から 59 声を検索・性別フィルタ・WAV 試聴し、選択した int4 GGUF モデルを SHA-256 検証＋GGUF 検証付きで直接ダウンロード・追加できます（カタログ取得・試聴・ダウンロード時のみ `INTERNET` 権限を使用。TTS 推論自体は完全オフライン）。
  * **ファイルから取り込み**: コミュニティ製の `chibi-tts` GGUF モデル（`int8` / `int4` / `F16` / `F32` すべて実行時に自動判別）を SAF ファイルピッカーから複数取り込み可能（取り込み時に GGUF を検証）。
  * 内蔵＋追加モデルの全話者を `TextToSpeechService.onGetVoices()` に統合表示し、発話時に該当モデルをオンデマンド（約 20 ms・リークなし）で自動ロードします。`catalog-<UUID>` 形式の単独話者モデルはファイル名を `Voice.getName()`（例: `ja-jp-chibi-男性_嫌味な男2`）と表示ラベルに使うため、呼び出し側アプリでも判別しやすくなっています。
* **動作モード（デバッグ画面）**: `A: 1スレッド` / `B: 4スレッド` / `C: 4スレッド＋長文読点分割`（既定 C）＋長文 TTFA 計測
* **抑揚の幅（`pitch_range`）**: `0.70` / `0.85` / `1.00`（既定）/ `1.15` / `1.30`
* **文間ポーズ**: `80` / `120` / `167`（既定）/ `250` / `350` ms
* **読点ポーズ**: `0` / `30` / `50`（既定）/ `80` / `120` ms
* **音量ゲイン**: `0.80x` / `1.00x`（既定）/ `1.25x` / `1.50x` / `1.80x`（`1.0x` 超は `tanh` ソフトリミッタ付き）
* **固有名詞・略語のカスタム辞書**（キーボード入力不要）:
  * 1 行 1 語、`単語<TAB>読み`（または `単語,読み`、`#` コメント可）の UTF-8 テキストを用意し、設定画面の **「辞書TSVをファイルから取込」**（SAF ファイルピッカー）または **「辞書をクリップボードから取込」** で読み込みます。
  * 漢字の固有名詞・2〜3 文字の英字略語（`PTT`, `BLE` 等）・英単語に対応（最長一致、英字のみキーは語境界チェック付き）。
  * `chibi-yomi` 選択時は、カタカナ＋アクセント記号 `'` 付き（例：`深津<TAB>フカ'ツ`、`桜<TAB>'サクラ`）の指定で読みとアクセントをモデル内でネイティブに上書きできます（`LexiBit-Yomi` 選択時は `'` を除いたカタカナ置換にフォールバック）。

### ビルド時に変えられるもの
* **量子化（`int8` / `int4`）**: 既定は `int8`（APK 約 17 MB）。容量を優先したい場合は `fetch-models.sh` / `build.sh` / `ChibiTtsService.java` を `int4` に変更することで APK 約 11 MB に縮小可能

## ベンチマーク（初代 Unihertz Atom 実測）

* **実機**: 初代 Unihertz Atom（Android 9 / API 28, MediaTek Helio P23 / ARM Cortex-A53 ×8, RAM 4 GB）
* **条件**: `aarch64-linux-android` リリースビルド、1 スレッド、24 kHz 出力、4 発話（合計音声長 14.46〜14.47 秒）
  * `[0]` 「今日はいい天気ですね。」（1.67〜1.69 s）
  * `[1]` 「明日の朝七時にアラームをセットしました。」（2.71〜2.72 s）
  * `[2]` 「現在の気温は二十二度、湿度は四十五パーセントです。過ごしやすいですね。」（5.94〜5.96 s、2 文一括）
  * `[3]` 「Wi-Fiセッションが復旧しました。いつでも話しかけてください。」（4.12〜4.13 s、2 文一括）

### 1. ARM64 NEON 最適化の効果（`int4` + `int4`）

`third_party/chibi-runtime/crates/core/src/linear.rs` に `aarch64` NEON（`vfmaq_f32` + 4×4 転置）と `-C target-cpu=cortex-a53` を適用した比較です（スカラー版との出力差は SNR 70.4 dB・サンプル数完全一致）。

| 発話 | 無改造 (RTF 全体) | NEON 適用後 (RTF 全体) | NEON 適用後 (tts 単体) | 合計時間 / 音声長 |
|---|---:|---:|---:|---:|
| `[0]` 短文 | 0.822 | **0.407** | 0.280 | 686 ms / 1.69 s |
| `[1]` 中文 | 0.904 | **0.423** | 0.320 | 1,151 ms / 2.72 s |
| `[2]` 2 文一括（長） | 1.097 | **0.556** | 0.473 | 3,303 ms / 5.94 s |
| `[3]` 2 文一括（中） | 1.005 | **0.484** | 0.382 | 2,000 ms / 4.13 s |
| **合計（14.47 s）** | **1.002 (1.0×)** | **0.493 (2.0×)** | **0.396 (2.5×)** | **7,140 ms / 14.47 s** |

### 2. 量子化比較（`int4` vs `int8`、NEON 適用後・1 スレッド）

| 構成 | モデル合計 | ロード時間 | yomi 合計 | tts 合計 | 総合時間 | RTF (全体) |
|---|---:|---:|---:|---:|---:|---:|
| `yomi int4` + `tts int4` | 9.6 MB | 120 ms | 1,408 ms | 5,731 ms | 7,140 ms | **0.493 (2.0×)** |
| `yomi int4` + `tts int8` | 11.6 MB | 124 ms | 1,403 ms | 5,687 ms | 7,090 ms | **0.490 (2.0×)** |
| `yomi int8` + `tts int8` | 16.5 MB | 160 ms | 1,316 ms | 5,719 ms | 7,036 ms | **0.486 (2.1×)** |

`int8`（Q8_0）は展開処理が `i8 * scale` のみで済む（`int4` のビットシフト・マスク・オフセット加算が不要）ため、Cortex-A53 実機ではモデルサイズ増と引き換えにわずかに高速に動作します。

### 3. 長文の発声開始（TTFA）比較（`int8` + `int8`・56 文字の 1 文）

対象文: 「今日の東京の天気は朝からよく晴れていて、午後からは少し風が強くなる見込みなので、上着を持って出かけると安心です。」（56 文字・読点 2 つ）

| モード | 発声開始（TTFA） | 再生完了まで（total※） | A との比較（TTFA） |
|---|---:|---:|---:|
| A: 1 スレッド（句点のみ） | 5,239 ms | 13,171 ms | 基準 |
| B: 4 スレッド（句点のみ） | 4,263 ms | 12,178 ms | -19% |
| **C: 4 スレッド＋長文読点分割（既定）** | **783 ms** | **8,311 ms** | **6.7 倍高速** |

※ `total` は `SynthesisCallback.audioAvailable()` の再生待機時間を含みます。読点分割により発声開始が早まることに加え、長文一括での Transformer $O(N^2)$ 計算が分割で抑えられるため完了までの総時間も大幅に短縮されます。

### 4. Pixel 9 Pro Fold（Android 17 / Tensor G4）実測（`int8` + `int8`・1 スレッド・0.2.0 ボコーダ適用後）

同じ APK / ARMv8.0 NEON バイナリを Pixel 9 Pro Fold で計測した結果（モデルロード `yomi` 98.7 ms / `tts` 15.0 ms）：

| 発話 | yomi | tts | 合計 | 音声長 | RTF (全体) | Atom 比 |
|---|---:|---:|---:|---:|---:|---:|
| `[0]` 短文 | 33.1 ms | 52.5 ms | 85.6 ms | 1.67 s | **0.051** | 7.2× |
| `[1]` 中文 | 28.0 ms | 62.8 ms | 90.9 ms | 2.71 s | **0.034** | 11.6× |
| `[2]` 2 文一括（長） | 37.8 ms | 146.9 ms | 184.7 ms | 5.96 s | **0.031** | 17.6× |
| `[3]` 2 文一括（中） | 29.8 ms | 91.6 ms | 121.4 ms | 4.12 s | **0.029** | 17.6× |
| **合計（14.46 s）** | **128.7 ms** | **353.8 ms** | **482.5 ms** | **14.46 s** | **0.033 (30.0×)** | **14.6×** |

### 5. 読みエンジン比較（`chibi-yomi` vs `LexiBit-Yomi`: `wasmi` / `wasm2c` / ネイティブ Rust スカラー・NEON）

`sizumita/lexibit-yomi`（`dictionary.lyx` + `lexibit-yomi-fast.lbq`）について、従来の Wasm 経由（`wasmi` / `wasm2c` + SIMDe）と、公開 Rust ソース（`lexibit-runtime`）のネイティブビルド（スカラー vs 自作 ARM64 NEON カーネル `simd_neon.rs`）を同一 4 文（`[0]`〜`[3]`）および追加 2 文（`[4]` 「2:55〜10:03、総睡眠時間6時間43分」、`[5]` 「ケーキの1/4を食べた。」）で比較した実測結果です（いずれも 1 スレッド）。

#### 初代 Unihertz Atom（Cortex-A53）

| エンジン | ロード時間 | `[0]` | `[1]` | `[2]` | `[3]` | 4 文合計 | `chibi-yomi` 比 | `[4]` | `[5]` | 6 文平均 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `chibi-yomi` (int8 NEON) | 140.0 ms | 187.0 ms | 257.0 ms | 470.0 ms | 402.0 ms | 1,316.0 ms | 1.0× | — | — | — |
| `LexiBit-Yomi` (`wasmi`) | 8,522.0 ms | 96.3 ms | 147.3 ms | 245.9 ms | 231.9 ms | 721.4 ms | 1.8× | 150.7 ms | 139.1 ms | 168.5 ms |
| `LexiBit-Yomi` (Rust スカラー) | 867.9 ms | 24.23 ms | 42.73 ms | 73.41 ms | 67.87 ms | 208.24 ms | 6.3× | 48.58 ms | 26.29 ms | 47.19 ms |
| `LexiBit-Yomi` (`wasm2c` NEON) | 866.6 ms | 9.34 ms | 14.18 ms | 21.99 ms | 21.27 ms | 66.78 ms | 19.7× | 14.93 ms | 12.93 ms | 15.77 ms |
| **`LexiBit-Yomi` (Rust NEON)** | **1,009.0 ms** | **5.90 ms** | **8.43 ms** | **13.73 ms** | **12.36 ms** | **40.41 ms** | **32.6×** | **9.45 ms** | **5.72 ms** | **9.26 ms** |

#### Pixel 9 Pro Fold（Tensor G4）

| エンジン | ロード時間 | `[0]` | `[1]` | `[2]` | `[3]` | 4 文合計 | `chibi-yomi` 比 | `[4]` | `[5]` | 6 文平均 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `chibi-yomi` (int8 NEON) | 98.7 ms | 33.1 ms | 28.0 ms | 37.8 ms | 29.8 ms | 128.7 ms | 1.0× | — | — | — |
| `LexiBit-Yomi` (`wasmi`) | 1,134.6 ms | 10.0 ms | 14.6 ms | 25.3 ms | 23.2 ms | 73.1 ms | 1.8× | 15.6 ms | 14.9 ms | 17.3 ms |
| `LexiBit-Yomi` (`wasm2c` NEON) | 230.1 ms | 1.05 ms | 1.54 ms | 2.04 ms | 1.79 ms | 6.42 ms | 20.0× | 1.16 ms | 1.50 ms | 1.51 ms |
| **`LexiBit-Yomi` (Rust NEON)** | **245.8 ms** | **0.31 ms** | **0.51 ms** | **0.89 ms** | **0.81 ms** | **2.53 ms** | **50.9×** | **0.57 ms** | **0.30 ms** | **0.56 ms** |

ネイティブ Rust 化＋`aarch64` NEON カーネル（`third_party/lexibit-runtime/src/network/simd_neon.rs`）により、スカラー Rust 比で **5.2 倍**（Atom 実測）、従来の `wasm2c` + SIMDe 比でも Atom で **1.65 倍**・Pixel 9 Pro Fold で **2.54 倍** の高速化を達成しました（1 文あたり Atom 約 9.3 ms、Pixel 約 0.56 ms、`ChibiTtsService` 実測ロード時間は Atom 794 ms / Pixel 138 ms）。Wasm 境界チェック・JSON 変換・WABT/SIMDe のビルド依存も不要になり、読み・アクセント出力はスカラー版と完全一致します。

## 関連リポジトリ・クレジット

本アプリは以下のオープンソースプロジェクト・モデル・ツールを利用・参考にしています（詳細な帰属表記は [NOTICE](NOTICE) および APK 内の `assets/models/lexibit/NOTICE.txt` を参照）。

| プロジェクト / リソース | 用途 | ライセンス |
|---|---|---|
| [simulacra-inc/chibi-runtime](https://github.com/simulacra-inc/chibi-runtime) | TTS・読み上げ推論ランタイム本体（v0.6.0 相当追従＋ARM64 NEON 最適化・マルチスレッド対応を追加） | Apache-2.0 |
| [simulacra-inc/chibi-tts](https://huggingface.co/simulacra-inc/chibi-tts) | 内蔵音声合成モデル（`chibi-tts-int8.gguf`、`yamato` / `mio`） | Apache-2.0 |
| [simulacra-inc/chibi-yomi](https://huggingface.co/simulacra-inc/chibi-yomi) | 従来読みエンジン用モデル・辞書（`chibi-yomi-int8.gguf`, `words.tsv`） | Apache-2.0 |
| [sizumita/lexibit-yomi](https://github.com/sizumita/lexibit-yomi) | 既定読みエンジン（`lexibit-runtime` に ARM64 NEON カーネル追加、`bridge.mjs` を Rust 移植、`dictionary.lyx`, `lexibit-yomi-fast.lbq`） | ランタイム: Apache-2.0 / 辞書・モデル: CC BY-SA 4.0 |
| [limura/NovelSpeaker-VoiceCatalog](https://github.com/limura/NovelSpeaker-VoiceCatalog) | アプリ内「音声カタログからダウンロード」の取得元（59 声の `chibi-tts` int4 GGUF・試聴 WAV） | Apache-2.0（モデル重み） |
| [chibi-tts / chibi-yomi 解説記事](https://nyosegawa.com/posts/chibi-tts-and-chibi-yomi/) | アーキテクチャ・量子化・設計の参考資料 | — |

### 動作確認済みの外部音声モデル（`.gguf` 取り込み）

本アプリの「音声モデルを追加 (`.gguf`)」または「音声カタログからダウンロード」機能で動作確認したコミュニティ製 `chibi-tts` モデル（各モデルのライセンス・利用規約は配布元ページに従ってください）：

* [limura/NovelSpeaker-VoiceCatalog](https://github.com/limura/NovelSpeaker-VoiceCatalog)（59 声の単独話者 int4 GGUF。アプリ内の「音声カタログからダウンロード」から検索・試聴・直接追加に対応）

* [imaminet/chibi-tts-mimi](https://github.com/imaminet/chibi-tts-mimi)（GitHub 内に Hugging Face へのリンクあり）
* [BOOTH: chibi-tts 用モデル（oneesan / sasayaki 等）](https://booth.pm/ja/items/9443157)
* [pipolll/chibi-tts-shitora](https://huggingface.co/pipolll/chibi-tts-shitora)
* [tlano/chibi-tts-torano](https://huggingface.co/tlano/chibi-tts-torano)（配布元は `safetensors` 形式のため、GGUF へ変換して読み込み確認）
* [AILogDev/chibi-tts-ailog](https://huggingface.co/AILogDev/chibi-tts-ailog)（配布元は `safetensors` 形式のため、GGUF へ変換して読み込み確認）

