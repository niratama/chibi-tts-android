# chibi-tts-android

Android の標準 `TextToSpeechService` として動作する、完全オフライン・超軽量の日本語音声合成エンジンアプリです。
[simulacra-inc/chibi-runtime](https://github.com/simulacra-inc/chibi-runtime)（`chibi-tts` + `chibi-yomi`）を ARM64 NEON 最適化つきで Android ネイティブ（`libchibitts.so`）化し、Android の「テキスト読み上げの出力」から他のアプリ（`atom-muse-gadget` 等）でもコード変更なしでそのまま使えるようにしています。

## 特徴
* **完全オフライン・APK 約 11 MB**: `chibi-tts`（int4, 3.1 MB）＋ `chibi-yomi`（int4, 6.8 MB）＋ `words.tsv`（194 KB）＋ `libchibitts.so`（732 KB）を同梱
* **高速（初代 Unihertz Atom / Cortex-A53 実測）**: ARM64 NEON（`vfmaq_f32` + 4×4 転置）適用・1 スレッドで **RTF 0.41〜0.56（全体平均 0.49 / 2.0× リアルタイム）**、モデルロード約 0.12 秒
* **文分割ストリーミング再生**: 句点 `。` 等ごとに合成して `SynthesisCallback.audioAvailable()` へ順次流すため、長文でも発声開始が早い
* **2 話者・24 kHz**: `ja-jp-chibi-mio` / `ja-jp-chibi-yamato`、Android 標準の速度・ピッチ調整・途中停止（`onStop`）に対応
* **ライセンス**: コード・モデル重み・辞書すべて **Apache License 2.0**（詳細は `LICENSE` / `NOTICE`）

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
