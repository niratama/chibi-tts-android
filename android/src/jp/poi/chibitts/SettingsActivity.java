package jp.poi.chibitts;

import android.app.ActionBar;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.preference.Preference;
import android.preference.PreferenceCategory;
import android.preference.PreferenceFragment;
import android.preference.PreferenceScreen;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.view.MenuItem;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

@SuppressWarnings("deprecation")
public class SettingsActivity extends Activity {
    private static final int REQ_OPEN_DICT = 1001;

    private static final String SHORT_SAMPLE =
        "今日はいい天気ですね。ちびティーティーエスで読み上げています。";
    private static final String LONG_SAMPLE =
        "今日の東京の天気は朝からよく晴れていて、午後からは少し風が強くなる見込みなので、上着を持って出かけると安心です。";

    private static final String[] VOICE_LABELS = { "mio (女性)", "yamato (男性)" };
    private static final String[] VOICE_VALUES = {
        ChibiTtsService.VOICE_PREFIX + "mio",
        ChibiTtsService.VOICE_PREFIX + "yamato"
    };

    private static final String[] PITCH_RANGE_LABELS = { "0.70 (抑えめ)", "0.85", "1.00 (既定)", "1.15", "1.30 (強め)" };
    private static final float[] PITCH_RANGE_VALUES = { 0.7f, 0.85f, 1.0f, 1.15f, 1.3f };

    private static final String[] SENTENCE_PAUSE_LABELS = { "80 ms (短め)", "120 ms", "167 ms (既定)", "250 ms", "350 ms (長め)" };
    private static final int[] SENTENCE_PAUSE_VALUES = { 80, 120, 167, 250, 350 };

    private static final String[] COMMA_PAUSE_LABELS = { "0 ms (なし)", "30 ms", "50 ms (既定)", "80 ms", "120 ms (長め)" };
    private static final int[] COMMA_PAUSE_VALUES = { 0, 30, 50, 80, 120 };

    private static final String[] GAIN_LABELS = { "0.80x", "1.00x (既定)", "1.25x", "1.50x", "1.80x" };
    private static final float[] GAIN_VALUES = { 0.8f, 1.0f, 1.25f, 1.5f, 1.8f };

    private static final String[] MODE_LABELS = {
        "A: 1スレッド (句点のみ)",
        "B: 4スレッド (句点のみ)",
        "C: 4スレッド＋長文読点分割 (既定)"
    };
    private static final String[] MODE_VALUES = {
        ChibiTtsService.MODE_1T,
        ChibiTtsService.MODE_4T,
        ChibiTtsService.MODE_4T_COMMA
    };

    private TextToSpeech tts;
    private volatile boolean ttsReady = false;
    private volatile long speakStartNs = 0L;
    private volatile String lastStatus = "初期化中...";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (savedInstanceState == null) {
            getFragmentManager()
                .beginTransaction()
                .replace(android.R.id.content, new MainPrefsFragment())
                .commit();
        }

        getFragmentManager().addOnBackStackChangedListener(this::updateActionBar);
        updateActionBar();

        tts = new TextToSpeech(this, status -> runOnUiThread(() -> {
            if (status == TextToSpeech.SUCCESS) {
                tts.setLanguage(Locale.JAPAN);
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override
                    public void onStart(String utteranceId) {
                        long ms = (System.nanoTime() - speakStartNs) / 1_000_000L;
                        updateStatus("発声開始 (" + utteranceId + "): " + ms + " ms");
                    }

                    @Override
                    public void onDone(String utteranceId) {
                        long ms = (System.nanoTime() - speakStartNs) / 1_000_000L;
                        updateStatus("完了 (" + utteranceId + "): 計 " + ms + " ms");
                    }

                    @Override
                    public void onError(String utteranceId) {
                        updateStatus("エラー (" + utteranceId + ")");
                    }
                });
                ttsReady = true;
                updateStatus("準備完了 (24 kHz / int8)");
            } else {
                updateStatus("初期化失敗 (" + status + ")");
            }
        }), getPackageName());
    }

    private void updateActionBar() {
        ActionBar ab = getActionBar();
        if (ab == null) return;
        boolean inSub = getFragmentManager().getBackStackEntryCount() > 0;
        ab.setDisplayHomeAsUpEnabled(inSub);
        ab.setTitle(inSub ? "デバッグ" : getString(R.string.app_name));
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home && getFragmentManager().getBackStackEntryCount() > 0) {
            getFragmentManager().popBackStack();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    SharedPreferences prefs() {
        return getSharedPreferences(ChibiTtsService.PREFS_NAME, Context.MODE_PRIVATE);
    }

    void updateStatus(String msg) {
        lastStatus = msg;
        runOnUiThread(() -> {
            android.app.Fragment f = getFragmentManager().findFragmentById(android.R.id.content);
            if (f instanceof DebugPrefsFragment) {
                ((DebugPrefsFragment) f).refresh();
            } else if (f instanceof MainPrefsFragment) {
                ((MainPrefsFragment) f).refresh();
            }
        });
    }

    String getLastStatus() {
        return lastStatus;
    }

    void openDebugScreen() {
        getFragmentManager()
            .beginTransaction()
            .replace(android.R.id.content, new DebugPrefsFragment())
            .addToBackStack("debug")
            .commit();
    }

    void speakSample(boolean longText) {
        if (!ttsReady || tts == null) {
            Toast.makeText(this, "エンジン初期化中です", Toast.LENGTH_SHORT).show();
            return;
        }
        String fullName = prefs().getString(ChibiTtsService.KEY_DEFAULT_VOICE, VOICE_VALUES[0]);
        if (tts.getVoices() != null) {
            for (Voice v : tts.getVoices()) {
                if (fullName.equals(v.getName())) {
                    tts.setVoice(v);
                    break;
                }
            }
        }
        String tag = longText ? "long" : "sample";
        speakStartNs = System.nanoTime();
        updateStatus("合成中 (" + tag + ")...");
        tts.speak(longText ? LONG_SAMPLE : SHORT_SAMPLE, TextToSpeech.QUEUE_FLUSH, null, tag);
    }

    void openDictFilePicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQ_OPEN_DICT);
    }

    void importDictFromClipboard() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) {
            Toast.makeText(this, "クリップボードが空です", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) {
            Toast.makeText(this, "クリップボードが空です", Toast.LENGTH_SHORT).show();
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
                Toast.makeText(this, "辞書読込エラー: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        }
    }

    void saveCustomDict(String tsv) {
        File dst = new File(getFilesDir(), ChibiTtsService.CUSTOM_DICT_FILE);
        try {
            if (tsv == null || tsv.trim().isEmpty()) {
                if (dst.exists()) {
                    dst.delete();
                }
                NativeTts.nativeSetCustomDict("");
                Toast.makeText(this, "カスタム辞書をクリアしました", Toast.LENGTH_SHORT).show();
            } else {
                try (FileOutputStream out = new FileOutputStream(dst)) {
                    out.write(tsv.getBytes(StandardCharsets.UTF_8));
                }
                int count = NativeTts.nativeSetCustomDict(tsv);
                Toast.makeText(this, "カスタム辞書を更新 (" + Math.max(count, 0) + " 語)", Toast.LENGTH_SHORT).show();
            }
            updateStatus(lastStatus);
        } catch (Exception e) {
            Toast.makeText(this, "辞書保存エラー: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    int countCustomDictEntries() {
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
        return lines;
    }

    @Override
    protected void onDestroy() {
        if (tts != null) {
            tts.stop();
            tts.shutdown();
        }
        super.onDestroy();
    }

    public static class MainPrefsFragment extends PreferenceFragment {
        private Preference pVoice;
        private Preference pPitchRange;
        private Preference pSentencePause;
        private Preference pCommaPause;
        private Preference pGain;
        private Preference pImportFile;
        private Preference pDebug;

        @Override
        public void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            SettingsActivity act = (SettingsActivity) getActivity();
            PreferenceScreen root = getPreferenceManager().createPreferenceScreen(act);

            // --- 音声 ---
            PreferenceCategory catVoice = new PreferenceCategory(act);
            catVoice.setTitle("音声");
            root.addPreference(catVoice);

            pVoice = new Preference(act);
            pVoice.setTitle("既定の話者");
            pVoice.setOnPreferenceClickListener(p -> {
                String cur = act.prefs().getString(ChibiTtsService.KEY_DEFAULT_VOICE, VOICE_VALUES[0]);
                int checked = VOICE_VALUES[1].equals(cur) ? 1 : 0;
                new AlertDialog.Builder(act)
                    .setTitle("既定の話者")
                    .setSingleChoiceItems(VOICE_LABELS, checked, (d, which) -> {
                        act.prefs().edit().putString(ChibiTtsService.KEY_DEFAULT_VOICE, VOICE_VALUES[which]).apply();
                        refresh();
                        d.dismiss();
                    })
                    .setNegativeButton("キャンセル", null)
                    .show();
                return true;
            });
            catVoice.addPreference(pVoice);

            Preference pSample = new Preference(act);
            pSample.setTitle("サンプルを再生");
            pSample.setSummary("現在の話者・音質設定で試聴します");
            pSample.setOnPreferenceClickListener(p -> {
                act.speakSample(false);
                return true;
            });
            catVoice.addPreference(pSample);

            // --- 音質・間 ---
            PreferenceCategory catTuning = new PreferenceCategory(act);
            catTuning.setTitle("音質・間");
            root.addPreference(catTuning);

            pPitchRange = new Preference(act);
            pPitchRange.setTitle("抑揚 (pitch_range)");
            pPitchRange.setOnPreferenceClickListener(p -> {
                float cur = act.prefs().getFloat(ChibiTtsService.KEY_PITCH_RANGE, ChibiTtsService.DEFAULT_PITCH_RANGE);
                int checked = findFloatIndex(PITCH_RANGE_VALUES, cur, 2);
                new AlertDialog.Builder(act)
                    .setTitle("抑揚 (pitch_range)")
                    .setSingleChoiceItems(PITCH_RANGE_LABELS, checked, (d, which) -> {
                        act.prefs().edit().putFloat(ChibiTtsService.KEY_PITCH_RANGE, PITCH_RANGE_VALUES[which]).apply();
                        refresh();
                        d.dismiss();
                    })
                    .setNegativeButton("キャンセル", null)
                    .show();
                return true;
            });
            catTuning.addPreference(pPitchRange);

            pSentencePause = new Preference(act);
            pSentencePause.setTitle("文間ポーズ");
            pSentencePause.setOnPreferenceClickListener(p -> {
                int cur = act.prefs().getInt(ChibiTtsService.KEY_SENTENCE_PAUSE_MS, ChibiTtsService.DEFAULT_SENTENCE_PAUSE_MS);
                int checked = findIntIndex(SENTENCE_PAUSE_VALUES, cur, 2);
                new AlertDialog.Builder(act)
                    .setTitle("文間ポーズ")
                    .setSingleChoiceItems(SENTENCE_PAUSE_LABELS, checked, (d, which) -> {
                        act.prefs().edit().putInt(ChibiTtsService.KEY_SENTENCE_PAUSE_MS, SENTENCE_PAUSE_VALUES[which]).apply();
                        refresh();
                        d.dismiss();
                    })
                    .setNegativeButton("キャンセル", null)
                    .show();
                return true;
            });
            catTuning.addPreference(pSentencePause);

            pCommaPause = new Preference(act);
            pCommaPause.setTitle("読点ポーズ");
            pCommaPause.setOnPreferenceClickListener(p -> {
                int cur = act.prefs().getInt(ChibiTtsService.KEY_COMMA_PAUSE_MS, ChibiTtsService.DEFAULT_COMMA_PAUSE_MS);
                int checked = findIntIndex(COMMA_PAUSE_VALUES, cur, 2);
                new AlertDialog.Builder(act)
                    .setTitle("読点ポーズ")
                    .setSingleChoiceItems(COMMA_PAUSE_LABELS, checked, (d, which) -> {
                        act.prefs().edit().putInt(ChibiTtsService.KEY_COMMA_PAUSE_MS, COMMA_PAUSE_VALUES[which]).apply();
                        refresh();
                        d.dismiss();
                    })
                    .setNegativeButton("キャンセル", null)
                    .show();
                return true;
            });
            catTuning.addPreference(pCommaPause);

            pGain = new Preference(act);
            pGain.setTitle("音量ゲイン");
            pGain.setOnPreferenceClickListener(p -> {
                float cur = act.prefs().getFloat(ChibiTtsService.KEY_GAIN, ChibiTtsService.DEFAULT_GAIN);
                int checked = findFloatIndex(GAIN_VALUES, cur, 1);
                new AlertDialog.Builder(act)
                    .setTitle("音量ゲイン")
                    .setSingleChoiceItems(GAIN_LABELS, checked, (d, which) -> {
                        act.prefs().edit().putFloat(ChibiTtsService.KEY_GAIN, GAIN_VALUES[which]).apply();
                        refresh();
                        d.dismiss();
                    })
                    .setNegativeButton("キャンセル", null)
                    .show();
                return true;
            });
            catTuning.addPreference(pGain);

            Preference pReset = new Preference(act);
            pReset.setTitle("音質パラメータを既定に戻す");
            pReset.setOnPreferenceClickListener(p -> {
                act.prefs().edit()
                    .putFloat(ChibiTtsService.KEY_PITCH_RANGE, ChibiTtsService.DEFAULT_PITCH_RANGE)
                    .putInt(ChibiTtsService.KEY_SENTENCE_PAUSE_MS, ChibiTtsService.DEFAULT_SENTENCE_PAUSE_MS)
                    .putInt(ChibiTtsService.KEY_COMMA_PAUSE_MS, ChibiTtsService.DEFAULT_COMMA_PAUSE_MS)
                    .putFloat(ChibiTtsService.KEY_GAIN, ChibiTtsService.DEFAULT_GAIN)
                    .apply();
                refresh();
                Toast.makeText(act, "音質パラメータを既定に戻しました", Toast.LENGTH_SHORT).show();
                return true;
            });
            catTuning.addPreference(pReset);

            // --- カスタム辞書 ---
            PreferenceCategory catDict = new PreferenceCategory(act);
            catDict.setTitle("カスタム辞書");
            root.addPreference(catDict);

            pImportFile = new Preference(act);
            pImportFile.setTitle("ファイルから取り込み (TSV)");
            pImportFile.setOnPreferenceClickListener(p -> {
                act.openDictFilePicker();
                return true;
            });
            catDict.addPreference(pImportFile);

            Preference pImportClip = new Preference(act);
            pImportClip.setTitle("クリップボードから取り込み");
            pImportClip.setSummary("1行1語: 単語<TAB>読み");
            pImportClip.setOnPreferenceClickListener(p -> {
                act.importDictFromClipboard();
                return true;
            });
            catDict.addPreference(pImportClip);

            Preference pClearDict = new Preference(act);
            pClearDict.setTitle("カスタム辞書をクリア");
            pClearDict.setOnPreferenceClickListener(p -> {
                act.saveCustomDict("");
                return true;
            });
            catDict.addPreference(pClearDict);

            // --- その他 ---
            PreferenceCategory catOther = new PreferenceCategory(act);
            catOther.setTitle("その他");
            root.addPreference(catOther);

            Preference pSysTts = new Preference(act);
            pSysTts.setTitle("Android の TTS 設定");
            pSysTts.setSummary("優先エンジンの切替");
            pSysTts.setOnPreferenceClickListener(p -> {
                Intent intent = new Intent("com.android.settings.TTS_SETTINGS");
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
                return true;
            });
            catOther.addPreference(pSysTts);

            pDebug = new Preference(act);
            pDebug.setTitle("デバッグ");
            pDebug.setOnPreferenceClickListener(p -> {
                act.openDebugScreen();
                return true;
            });
            catOther.addPreference(pDebug);

            setPreferenceScreen(root);
            refresh();
        }

        @Override
        public void onResume() {
            super.onResume();
            refresh();
        }

        void refresh() {
            SettingsActivity act = (SettingsActivity) getActivity();
            if (act == null || pVoice == null) return;
            SharedPreferences p = act.prefs();

            String voice = p.getString(ChibiTtsService.KEY_DEFAULT_VOICE, VOICE_VALUES[0]);
            pVoice.setSummary(VOICE_VALUES[1].equals(voice) ? VOICE_LABELS[1] : VOICE_LABELS[0]);

            float pitchRange = p.getFloat(ChibiTtsService.KEY_PITCH_RANGE, ChibiTtsService.DEFAULT_PITCH_RANGE);
            int sentencePause = p.getInt(ChibiTtsService.KEY_SENTENCE_PAUSE_MS, ChibiTtsService.DEFAULT_SENTENCE_PAUSE_MS);
            int commaPause = p.getInt(ChibiTtsService.KEY_COMMA_PAUSE_MS, ChibiTtsService.DEFAULT_COMMA_PAUSE_MS);
            float gain = p.getFloat(ChibiTtsService.KEY_GAIN, ChibiTtsService.DEFAULT_GAIN);

            pPitchRange.setSummary(String.format(Locale.US, "%.2f", pitchRange));
            pSentencePause.setSummary(sentencePause + " ms");
            pCommaPause.setSummary(commaPause + " ms");
            pGain.setSummary(String.format(Locale.US, "%.2fx", gain));

            int dictCount = act.countCustomDictEntries();
            pImportFile.setSummary("現在 " + dictCount + " 語 (単語<TAB>読み)");

            String mode = p.getString(ChibiTtsService.KEY_PERF_MODE, ChibiTtsService.MODE_4T_COMMA);
            int modeIdx = findModeIndex(mode);
            pDebug.setSummary(MODE_LABELS[modeIdx]);
        }
    }

    public static class DebugPrefsFragment extends PreferenceFragment {
        private Preference pStatus;
        private Preference pMode;

        @Override
        public void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            SettingsActivity act = (SettingsActivity) getActivity();
            PreferenceScreen root = getPreferenceManager().createPreferenceScreen(act);

            PreferenceCategory catDiag = new PreferenceCategory(act);
            catDiag.setTitle("動作・ベンチマーク");
            root.addPreference(catDiag);

            pStatus = new Preference(act);
            pStatus.setTitle("状態 / 計測結果");
            pStatus.setSelectable(false);
            catDiag.addPreference(pStatus);

            pMode = new Preference(act);
            pMode.setTitle("動作モード");
            pMode.setOnPreferenceClickListener(p -> {
                String cur = act.prefs().getString(ChibiTtsService.KEY_PERF_MODE, ChibiTtsService.MODE_4T_COMMA);
                int checked = findModeIndex(cur);
                new AlertDialog.Builder(act)
                    .setTitle("動作モード")
                    .setSingleChoiceItems(MODE_LABELS, checked, (d, which) -> {
                        act.prefs().edit().putString(ChibiTtsService.KEY_PERF_MODE, MODE_VALUES[which]).apply();
                        refresh();
                        d.dismiss();
                    })
                    .setNegativeButton("キャンセル", null)
                    .show();
                return true;
            });
            catDiag.addPreference(pMode);

            Preference pLong = new Preference(act);
            pLong.setTitle("長文テスト (TTFA 計測)");
            pLong.setSummary("56文字の長文で発声開始時間を計測");
            pLong.setOnPreferenceClickListener(p -> {
                act.speakSample(true);
                return true;
            });
            catDiag.addPreference(pLong);

            setPreferenceScreen(root);
            refresh();
        }

        @Override
        public void onResume() {
            super.onResume();
            refresh();
        }

        void refresh() {
            SettingsActivity act = (SettingsActivity) getActivity();
            if (act == null || pStatus == null) return;
            pStatus.setSummary(act.getLastStatus());
            String mode = act.prefs().getString(ChibiTtsService.KEY_PERF_MODE, ChibiTtsService.MODE_4T_COMMA);
            pMode.setSummary(MODE_LABELS[findModeIndex(mode)]);
        }
    }

    private static int findFloatIndex(float[] arr, float val, int fallback) {
        for (int i = 0; i < arr.length; i++) {
            if (Math.abs(arr[i] - val) < 0.01f) return i;
        }
        return fallback;
    }

    private static int findIntIndex(int[] arr, int val, int fallback) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == val) return i;
        }
        return fallback;
    }

    private static int findModeIndex(String mode) {
        for (int i = 0; i < MODE_VALUES.length; i++) {
            if (MODE_VALUES[i].equals(mode)) return i;
        }
        return 2;
    }
}
