package jp.poi.chibitts;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

public class SettingsActivity extends Activity {
    private static final String SHORT_SAMPLE =
        "今日はいい天気ですね。ちびティーティーエスで読み上げています。";
    private static final String LONG_SAMPLE =
        "今日の東京の天気は朝からよく晴れていて、午後からは少し風が強くなる見込みなので、上着を持って出かけると安心です。";

    private TextToSpeech tts;
    private TextView statusView;
    private TextView modeView;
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
        refreshModeLabel();

        Button btnMode1t = new Button(this);
        btnMode1t.setText("A: 1スレッド (現状)");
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

    private void setPerfMode(String mode) {
        SharedPreferences prefs = getSharedPreferences(ChibiTtsService.PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().putString(ChibiTtsService.KEY_PERF_MODE, mode).apply();
        refreshModeLabel();
    }

    private void refreshModeLabel() {
        SharedPreferences prefs = getSharedPreferences(ChibiTtsService.PREFS_NAME, Context.MODE_PRIVATE);
        String mode = prefs.getString(ChibiTtsService.KEY_PERF_MODE, ChibiTtsService.MODE_4T_COMMA);
        String label;
        if (ChibiTtsService.MODE_4T.equals(mode)) {
            label = "B: 4スレッド (句点のみ)";
        } else if (ChibiTtsService.MODE_1T.equals(mode)) {
            label = "A: 1スレッド (句点のみ)";
        } else {
            label = "C: 4スレッド＋長文読点分割";
        }
        modeView.setText("モード: " + label);
    }

    private void speakCurrentVoice(String text, String tag) {
        SharedPreferences prefs = getSharedPreferences(ChibiTtsService.PREFS_NAME, Context.MODE_PRIVATE);
        String fullName = prefs.getString(ChibiTtsService.KEY_DEFAULT_VOICE, ChibiTtsService.VOICE_PREFIX + "mio");
        speakInternal(fullName, text, tag);
    }

    private void speakWith(String voiceShort, String text) {
        String fullName = ChibiTtsService.VOICE_PREFIX + voiceShort;
        SharedPreferences prefs = getSharedPreferences(ChibiTtsService.PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().putString(ChibiTtsService.KEY_DEFAULT_VOICE, fullName).apply();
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
