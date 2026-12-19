package jp.poi.chibitts;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Locale;

public class SettingsActivity extends Activity {
    private TextToSpeech tts;
    private TextView statusView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scroll = new ScrollView(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        layout.setPadding(pad, pad, pad, pad);

        statusView = new TextView(this);
        statusView.setText("chibi-tts: 初期化中...");
        statusView.setTextSize(14f);
        layout.addView(statusView);

        Button btnMio = new Button(this);
        btnMio.setText("mio を既定にしてテスト");
        btnMio.setOnClickListener(v -> speakWith("mio"));
        layout.addView(btnMio);

        Button btnYamato = new Button(this);
        btnYamato.setText("yamato を既定にしてテスト");
        btnYamato.setOnClickListener(v -> speakWith("yamato"));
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
                statusView.setText("chibi-tts: 準備完了 (24 kHz / int4)");
            } else {
                statusView.setText("chibi-tts: 初期化失敗 (" + status + ")");
            }
        }), getPackageName());
    }

    private void speakWith(String voiceShort) {
        String fullName = ChibiTtsService.VOICE_PREFIX + voiceShort;
        SharedPreferences prefs = getSharedPreferences(ChibiTtsService.PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().putString(ChibiTtsService.KEY_DEFAULT_VOICE, fullName).apply();
        if (tts != null) {
            if (tts.getVoices() != null) {
                for (Voice v : tts.getVoices()) {
                    if (fullName.equals(v.getName())) {
                        tts.setVoice(v);
                        break;
                    }
                }
            }
            tts.speak("今日はいい天気ですね。ちびティーティーエスで読み上げています。",
                TextToSpeech.QUEUE_FLUSH, null, "test-" + voiceShort);
            statusView.setText("既定: " + voiceShort + " / テスト再生中");
        }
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
