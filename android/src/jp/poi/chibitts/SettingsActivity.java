package jp.poi.chibitts;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public class SettingsActivity extends Activity {
    private static final int REQ_OPEN_DICT = 1001;

    private static final String SHORT_SAMPLE =
        "今日はいい天気ですね。ちびティーティーエスで読み上げています。";
    private static final String LONG_SAMPLE =
        "今日の東京の天気は朝からよく晴れていて、午後からは少し風が強くなる見込みなので、上着を持って出かけると安心です。";

    private static final float[] PITCH_RANGE_PRESETS = { 0.7f, 0.85f, 1.0f, 1.15f, 1.3f };
    private static final int[] SENTENCE_PAUSE_PRESETS = { 80, 120, 167, 250, 350 };
    private static final int[] COMMA_PAUSE_PRESETS = { 0, 30, 50, 80, 120 };
    private static final float[] GAIN_PRESETS = { 0.8f, 1.0f, 1.25f, 1.5f, 1.8f };

    private TextToSpeech tts;
    private TextView statusView;
    private TextView modeView;
    private Button btnPitchRange;
    private Button btnSentencePause;
    private Button btnCommaPause;
    private Button btnGain;
    private TextView dictView;
    private volatile long speakStartNs = 0L;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scroll = new ScrollView(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (10 * getResources().getDisplayMetrics().density);
        layout.setPadding(pad, pad, pad, pad);

        statusView = new TextView(this);
        statusView.setText("chibi-tts: 初期化中...");
        statusView.setTextSize(13f);
        layout.addView(statusView);

        modeView = new TextView(this);
        modeView.setTextSize(13f);
        layout.addView(modeView);

        Button btnMode1t = new Button(this);
        btnMode1t.setText("A: 1スレッド (句点のみ)");
        btnMode1t.setOnClickListener(v -> setPerfMode(ChibiTtsService.MODE_1T));
        layout.addView(btnMode1t);

        Button btnMode4t = new Button(this);
        btnMode4t.setText("B: 4スレッド (句点のみ)");
        btnMode4t.setOnClickListener(v -> setPerfMode(ChibiTtsService.MODE_4T));
        layout.addView(btnMode4t);

        Button btnMode4tComma = new Button(this);
        btnMode4tComma.setText("C: 4スレッド＋長文読点分割");
        btnMode4tComma.setOnClickListener(v -> setPerfMode(ChibiTtsService.MODE_4T_COMMA));
        layout.addView(btnMode4tComma);

        // Tunable synthesis parameters (cycle on tap for small-screen usability)
        btnPitchRange = new Button(this);
        btnPitchRange.setOnClickListener(v -> cyclePitchRange());
        layout.addView(btnPitchRange);

        btnSentencePause = new Button(this);
        btnSentencePause.setOnClickListener(v -> cycleSentencePause());
        layout.addView(btnSentencePause);

        btnCommaPause = new Button(this);
        btnCommaPause.setOnClickListener(v -> cycleCommaPause());
        layout.addView(btnCommaPause);

        btnGain = new Button(this);
        btnGain.setOnClickListener(v -> cycleGain());
        layout.addView(btnGain);

        Button btnResetTuning = new Button(this);
        btnResetTuning.setText("音質パラメータを既定に戻す");
        btnResetTuning.setOnClickListener(v -> resetTuning());
        layout.addView(btnResetTuning);

        // Custom dictionary section (no on-screen keyboard needed)
        dictView = new TextView(this);
        dictView.setTextSize(13f);
        layout.addView(dictView);

        Button btnImportFile = new Button(this);
        btnImportFile.setText("辞書TSVをファイルから取込");
        btnImportFile.setOnClickListener(v -> openDictFilePicker());
        layout.addView(btnImportFile);

        Button btnImportClip = new Button(this);
        btnImportClip.setText("辞書をクリップボードから取込");
        btnImportClip.setOnClickListener(v -> importDictFromClipboard());
        layout.addView(btnImportClip);

        Button btnClearDict = new Button(this);
        btnClearDict.setText("カスタム辞書をクリア");
        btnClearDict.setOnClickListener(v -> saveCustomDict(""));
        layout.addView(btnClearDict);

        // Test & system TTS buttons
        Button btnLong = new Button(this);
        btnLong.setText("長文テスト (TTFA計測)");
        btnLong.setOnClickListener(v -> speakCurrentVoice(LONG_SAMPLE, "long"));
        layout.addView(btnLong);

        Button btnMio = new Button(this);
        btnMio.setText("mio を既定にしてテスト");
        btnMio.setOnClickListener(v -> speakWith("mio", SHORT_SAMPLE));
        layout.addView(btnMio);

        Button btnYamato = new Button(this);
        btnYamato.setText("yamato を既定にしてテスト");
        btnYamato.setOnClickListener(v -> speakWith("yamato", SHORT_SAMPLE));
        layout.addView(btnYamato);

        Button btnSys = new Button(this);
        btnSys.setText("Android TTS 設定を開く");
        btnSys.setOnClickListener(v -> {
            Intent intent = new Intent("com.android.settings.TTS_SETTINGS");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        });
        layout.addView(btnSys);

        scroll.addView(layout);
        setContentView(scroll);

        refreshAllLabels();

        tts = new TextToSpeech(this, status -> runOnUiThread(() -> {
            if (status == TextToSpeech.SUCCESS) {
                tts.setLanguage(Locale.JAPAN);
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override
                    public void onStart(String utteranceId) {
                        long ms = (System.nanoTime() - speakStartNs) / 1_000_000L;
                        runOnUiThread(() -> statusView.setText("発声開始 (" + utteranceId + "): " + ms + " ms"));
                    }

                    @Override
                    public void onDone(String utteranceId) {
                        long ms = (System.nanoTime() - speakStartNs) / 1_000_000L;
                        runOnUiThread(() -> statusView.setText("完了 (" + utteranceId + "): 計 " + ms + " ms"));
                    }

                    @Override
                    public void onError(String utteranceId) {
                        runOnUiThread(() -> statusView.setText("エラー (" + utteranceId + ")"));
                    }
                });
                statusView.setText("chibi-tts: 準備完了 (24 kHz / int8)");
            } else {
                statusView.setText("chibi-tts: 初期化失敗 (" + status + ")");
            }
        }), getPackageName());
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(ChibiTtsService.PREFS_NAME, Context.MODE_PRIVATE);
    }

    private void refreshAllLabels() {
        SharedPreferences p = prefs();
        String mode = p.getString(ChibiTtsService.KEY_PERF_MODE, ChibiTtsService.MODE_4T_COMMA);
        String label;
        if (ChibiTtsService.MODE_4T.equals(mode)) {
            label = "B: 4スレッド (句点のみ)";
        } else if (ChibiTtsService.MODE_1T.equals(mode)) {
            label = "A: 1スレッド (句点のみ)";
        } else {
            label = "C: 4スレッド＋長文読点分割";
        }
        modeView.setText("モード: " + label);

        float pitchRange = p.getFloat(ChibiTtsService.KEY_PITCH_RANGE, ChibiTtsService.DEFAULT_PITCH_RANGE);
        int sentencePause = p.getInt(ChibiTtsService.KEY_SENTENCE_PAUSE_MS, ChibiTtsService.DEFAULT_SENTENCE_PAUSE_MS);
        int commaPause = p.getInt(ChibiTtsService.KEY_COMMA_PAUSE_MS, ChibiTtsService.DEFAULT_COMMA_PAUSE_MS);
        float gain = p.getFloat(ChibiTtsService.KEY_GAIN, ChibiTtsService.DEFAULT_GAIN);

        btnPitchRange.setText(String.format(Locale.US, "抑揚 (pitch_range): %.2f", pitchRange));
        btnSentencePause.setText("文間ポーズ: " + sentencePause + " ms");
        btnCommaPause.setText("読点ポーズ: " + commaPause + " ms");
        btnGain.setText(String.format(Locale.US, "音量ゲイン: %.2fx", gain));

        refreshDictLabel();
    }

    private void refreshDictLabel() {
        File f = new File(getFilesDir(), ChibiTtsService.CUSTOM_DICT_FILE);
        int lines = 0;
        if (f.isFile()) {
            try {
                String content = ChibiTtsService.readUtf8File(f);
                for (String raw : content.split("\n")) {
                    String s = raw.trim();
                    if (!s.isEmpty() && !s.startsWith("#") && (s.contains("\t") || s.contains(","))) {
                        lines++;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        dictView.setText("カスタム辞書: " + lines + " 語 (単語<TAB>読み)");
    }

    private void setPerfMode(String mode) {
        prefs().edit().putString(ChibiTtsService.KEY_PERF_MODE, mode).apply();
        refreshAllLabels();
    }

    private void cyclePitchRange() {
        float cur = prefs().getFloat(ChibiTtsService.KEY_PITCH_RANGE, ChibiTtsService.DEFAULT_PITCH_RANGE);
        float next = PITCH_RANGE_PRESETS[0];
        for (int i = 0; i < PITCH_RANGE_PRESETS.length; i++) {
            if (Math.abs(PITCH_RANGE_PRESETS[i] - cur) < 0.01f) {
                next = PITCH_RANGE_PRESETS[(i + 1) % PITCH_RANGE_PRESETS.length];
                break;
            }
        }
        prefs().edit().putFloat(ChibiTtsService.KEY_PITCH_RANGE, next).apply();
        refreshAllLabels();
    }

    private void cycleSentencePause() {
        int cur = prefs().getInt(ChibiTtsService.KEY_SENTENCE_PAUSE_MS, ChibiTtsService.DEFAULT_SENTENCE_PAUSE_MS);
        int next = SENTENCE_PAUSE_PRESETS[0];
        for (int i = 0; i < SENTENCE_PAUSE_PRESETS.length; i++) {
            if (SENTENCE_PAUSE_PRESETS[i] == cur) {
                next = SENTENCE_PAUSE_PRESETS[(i + 1) % SENTENCE_PAUSE_PRESETS.length];
                break;
            }
        }
        prefs().edit().putInt(ChibiTtsService.KEY_SENTENCE_PAUSE_MS, next).apply();
        refreshAllLabels();
    }

    private void cycleCommaPause() {
        int cur = prefs().getInt(ChibiTtsService.KEY_COMMA_PAUSE_MS, ChibiTtsService.DEFAULT_COMMA_PAUSE_MS);
        int next = COMMA_PAUSE_PRESETS[0];
        for (int i = 0; i < COMMA_PAUSE_PRESETS.length; i++) {
            if (COMMA_PAUSE_PRESETS[i] == cur) {
                next = COMMA_PAUSE_PRESETS[(i + 1) % COMMA_PAUSE_PRESETS.length];
                break;
            }
        }
        prefs().edit().putInt(ChibiTtsService.KEY_COMMA_PAUSE_MS, next).apply();
        refreshAllLabels();
    }

    private void cycleGain() {
        float cur = prefs().getFloat(ChibiTtsService.KEY_GAIN, ChibiTtsService.DEFAULT_GAIN);
        float next = GAIN_PRESETS[0];
        for (int i = 0; i < GAIN_PRESETS.length; i++) {
            if (Math.abs(GAIN_PRESETS[i] - cur) < 0.01f) {
                next = GAIN_PRESETS[(i + 1) % GAIN_PRESETS.length];
                break;
            }
        }
        prefs().edit().putFloat(ChibiTtsService.KEY_GAIN, next).apply();
        refreshAllLabels();
    }

    private void resetTuning() {
        prefs().edit()
            .putFloat(ChibiTtsService.KEY_PITCH_RANGE, ChibiTtsService.DEFAULT_PITCH_RANGE)
            .putInt(ChibiTtsService.KEY_SENTENCE_PAUSE_MS, ChibiTtsService.DEFAULT_SENTENCE_PAUSE_MS)
            .putInt(ChibiTtsService.KEY_COMMA_PAUSE_MS, ChibiTtsService.DEFAULT_COMMA_PAUSE_MS)
            .putFloat(ChibiTtsService.KEY_GAIN, ChibiTtsService.DEFAULT_GAIN)
            .apply();
        refreshAllLabels();
        statusView.setText("音質パラメータを既定に戻しました");
    }

    private void openDictFilePicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQ_OPEN_DICT);
    }

    private void importDictFromClipboard() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) {
            statusView.setText("クリップボードが空です");
            return;
        }
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            statusView.setText("クリップボードが空です");
            return;
        }
        CharSequence cs = clip.getItemAt(0).coerceToText(this);
        saveCustomDict(cs != null ? cs.toString() : "");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_OPEN_DICT && resultCode == RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (uri == null) return;
            try (InputStream in = getContentResolver().openInputStream(uri);
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                if (in == null) return;
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                saveCustomDict(out.toString(StandardCharsets.UTF_8.name()));
            } catch (Exception e) {
                statusView.setText("辞書読込エラー: " + e.getMessage());
            }
        }
    }

    private void saveCustomDict(String tsv) {
        File dst = new File(getFilesDir(), ChibiTtsService.CUSTOM_DICT_FILE);
        try {
            if (tsv == null || tsv.trim().isEmpty()) {
                if (dst.exists()) {
                    dst.delete();
                }
                NativeTts.nativeSetCustomDict("");
                refreshDictLabel();
                statusView.setText("カスタム辞書をクリアしました");
                return;
            }
            try (FileOutputStream out = new FileOutputStream(dst)) {
                out.write(tsv.getBytes(StandardCharsets.UTF_8));
            }
            int count = NativeTts.nativeSetCustomDict(tsv);
            refreshDictLabel();
            statusView.setText("カスタム辞書を更新しました (" + Math.max(count, 0) + " 語)");
        } catch (Exception e) {
            statusView.setText("辞書保存エラー: " + e.getMessage());
        }
    }

    private void speakCurrentVoice(String text, String tag) {
        String fullName = prefs().getString(ChibiTtsService.KEY_DEFAULT_VOICE, ChibiTtsService.VOICE_PREFIX + "mio");
        speakInternal(fullName, text, tag);
    }

    private void speakWith(String voiceShort, String text) {
        String fullName = ChibiTtsService.VOICE_PREFIX + voiceShort;
        prefs().edit().putString(ChibiTtsService.KEY_DEFAULT_VOICE, fullName).apply();
        speakInternal(fullName, text, voiceShort);
    }

    private void speakInternal(String fullName, String text, String tag) {
        if (tts == null) return;
        if (tts.getVoices() != null) {
            for (Voice v : tts.getVoices()) {
                if (fullName.equals(v.getName())) {
                    tts.setVoice(v);
                    break;
                }
            }
        }
        speakStartNs = System.nanoTime();
        statusView.setText("合成中 (" + tag + ")...");
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, tag);
    }

    @Override
    protected void onDestroy() {
        if (tts != null) {
            tts.stop();
            tts.shutdown();
        }
        super.onDestroy();
    }
}
