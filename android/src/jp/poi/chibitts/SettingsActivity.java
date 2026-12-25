package jp.poi.chibitts;

import android.app.ActionBar;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.preference.Preference;
import android.preference.PreferenceCategory;
import android.preference.PreferenceFragment;
import android.preference.PreferenceScreen;
import android.provider.OpenableColumns;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.text.InputType;
import android.view.MenuItem;
import android.widget.EditText;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@SuppressWarnings("deprecation")
public class SettingsActivity extends Activity {
    private static final int REQ_OPEN_DICT = 1001;
    private static final int REQ_OPEN_MODEL = 1002;
    private static final String KEY_TEST_TEXT = "last_test_text";

    private static final String VOICE_PREVIEW_SAMPLE =
        "こんにちは。今日はいい天気ですね。";
    private static final String SHORT_SAMPLE =
        "今日はいい天気ですね。ちびティーティーエスで読み上げています。";
    private static final String LONG_SAMPLE =
        "今日の東京の天気は朝からよく晴れていて、午後からは少し風が強くなる見込みなので、上着を持って出かけると安心です。";

    private static final String[] PITCH_RANGE_LABELS = { "0.70 (抑えめ)", "0.85", "1.00 (既定)", "1.15", "1.30 (強め)" };
    private static final float[] PITCH_RANGE_VALUES = { 0.7f, 0.85f, 1.0f, 1.15f, 1.3f };

    private static final String[] SENTENCE_PAUSE_LABELS = { "80 ms (短め)", "120 ms", "167 ms (既定)", "250 ms", "350 ms (長め)" };
    private static final int[] SENTENCE_PAUSE_VALUES = { 80, 120, 167, 250, 350 };

    private static final String[] COMMA_PAUSE_LABELS = { "0 ms (なし)", "30 ms", "50 ms (既定)", "80 ms", "120 ms (長め)" };
    private static final int[] COMMA_PAUSE_VALUES = { 0, 30, 50, 80, 120 };

    private static final String[] GAIN_LABELS = { "0.80x", "1.00x (既定)", "1.25x", "1.50x", "1.80x" };
    private static final float[] GAIN_VALUES = { 0.8f, 1.0f, 1.25f, 1.5f, 1.8f };

    private static final String[] READER_LABELS = {
        "LexiBit-Yomi (高速・高精度・既定)",
        "chibi-yomi (従来)"
    };
    private static final String[] READER_VALUES = {
        ChibiTtsService.READER_LEXIBIT,
        ChibiTtsService.READER_CHIBI
    };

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
        int count = getFragmentManager().getBackStackEntryCount();
        boolean inSub = count > 0;
        ab.setDisplayHomeAsUpEnabled(inSub);
        if (!inSub) {
            ab.setTitle(getString(R.string.app_name));
        } else {
            String tag = getFragmentManager().getBackStackEntryAt(count - 1).getName();
            if ("models".equals(tag)) {
                ab.setTitle("追加済みモデル");
            } else if ("remote_catalog".equals(tag)) {
                ab.setTitle("音声カタログ (GitHub)");
            } else {
                ab.setTitle("デバッグ");
            }
        }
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
            } else if (f instanceof ModelsPrefsFragment) {
                ((ModelsPrefsFragment) f).refresh();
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

    void openModelsScreen() {
        getFragmentManager()
            .beginTransaction()
            .replace(android.R.id.content, new ModelsPrefsFragment())
            .addToBackStack("models")
            .commit();
    }

    void openRemoteCatalogScreen() {
        getFragmentManager()
            .beginTransaction()
            .replace(android.R.id.content, new RemoteCatalogFragment())
            .addToBackStack("remote_catalog")
            .commit();
    }

    List<VoiceCatalog.VoiceEntry> currentCatalog() {
        return VoiceCatalog.build(this, new String[] { "yamato", "mio" });
    }

    void speakText(String text, String tag) {
        String fullName = prefs().getString(ChibiTtsService.KEY_DEFAULT_VOICE, ChibiTtsService.VOICE_PREFIX + "mio");
        speakTextWithVoice(text, tag, fullName);
    }

    void speakTextWithVoice(String text, String tag, String voiceName) {
        if (!ttsReady || tts == null) {
            Toast.makeText(this, "エンジン初期化中です", Toast.LENGTH_SHORT).show();
            return;
        }
        if (text == null || text.trim().isEmpty()) {
            Toast.makeText(this, "テキストが空です", Toast.LENGTH_SHORT).show();
            return;
        }
        if (voiceName != null && tts.getVoices() != null) {
            for (Voice v : tts.getVoices()) {
                if (voiceName.equals(v.getName())) {
                    tts.setVoice(v);
                    break;
                }
            }
        }
        speakStartNs = System.nanoTime();
        updateStatus("合成中 (" + tag + ")...");
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, tag);
    }

    void stopSpeaking() {
        if (tts != null) {
            tts.stop();
        }
    }

    void speakSample(boolean longText) {
        speakText(longText ? LONG_SAMPLE : SHORT_SAMPLE, longText ? "long" : "sample");
    }

    void showCustomTextDialog() {
        EditText edit = new EditText(this);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        edit.setMinLines(3);
        edit.setMaxLines(6);
        edit.setHint("読み上げたいテキストを入力または貼付");
        String prev = prefs().getString(KEY_TEST_TEXT, SHORT_SAMPLE);
        edit.setText(prev);
        edit.setSelection(edit.getText().length());

        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle("任意テキストを再生")
            .setView(edit)
            .setPositiveButton("再生", (d, which) -> {
                String txt = edit.getText().toString();
                prefs().edit().putString(KEY_TEST_TEXT, txt).apply();
                speakText(txt, "custom");
            })
            .setNeutralButton("貼付", null)
            .setNegativeButton("閉じる", null)
            .create();

        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            String clip = readClipboardText();
            if (clip == null || clip.isEmpty()) {
                Toast.makeText(this, "クリップボードが空です", Toast.LENGTH_SHORT).show();
            } else {
                edit.setText(clip);
                edit.setSelection(edit.getText().length());
            }
        }));
        dialog.show();
    }

    private String readClipboardText() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) return null;
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return null;
        CharSequence cs = clip.getItemAt(0).coerceToText(this);
        return cs != null ? cs.toString() : null;
    }

    void openModelFilePicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQ_OPEN_MODEL);
    }

    void openDictFilePicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQ_OPEN_DICT);
    }

    void importDictFromClipboard() {
        String text = readClipboardText();
        if (text == null || text.isEmpty()) {
            Toast.makeText(this, "クリップボードが空です", Toast.LENGTH_SHORT).show();
            return;
        }
        saveCustomDict(text);
    }

    void showModelVoicesDialog(VoiceCatalog.ModelInfo target, String[] builtin) {
        String fname = target.file.getName();
        Set<String> current = VoiceCatalog.getEnabledVoices(this, fname, target.voices, builtin);
        boolean[] checked = new boolean[target.voices.length];
        for (int i = 0; i < target.voices.length; i++) {
            checked[i] = current.contains(target.voices[i]);
        }
        new AlertDialog.Builder(this)
            .setTitle(fname + " の使用話者")
            .setMultiChoiceItems(target.voices, checked, (dialog, which, isChecked) -> checked[which] = isChecked)
            .setPositiveButton("保存", (d, w) -> {
                Set<String> next = new HashSet<>();
                for (int i = 0; i < target.voices.length; i++) {
                    if (checked[i]) next.add(target.voices[i]);
                }
                VoiceCatalog.setEnabledVoices(this, fname, next);
                Toast.makeText(this, fname + ": " + next.size() + " 話者を有効化", Toast.LENGTH_SHORT).show();
                updateStatus(lastStatus);
            })
            .setNeutralButton("モデル削除", (d, w) -> new AlertDialog.Builder(this)
                .setTitle("モデルを削除")
                .setMessage(fname + " を削除しますか？")
                .setPositiveButton("削除", (d2, w2) -> {
                    if (target.file.delete()) {
                        VoiceCatalog.clearModelPrefs(this, fname);
                        Toast.makeText(this, "削除しました: " + fname, Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(this, "削除に失敗しました", Toast.LENGTH_SHORT).show();
                    }
                    updateStatus(lastStatus);
                })
                .setNegativeButton("キャンセル", null)
                .show())
            .setNegativeButton("キャンセル", null)
            .show();
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                if (name != null && !name.trim().isEmpty()) {
                    return name.trim();
                }
            }
        } catch (Exception ignored) {
        }
        String last = uri.getLastPathSegment();
        return (last != null && !last.isEmpty()) ? last : "custom-model.gguf";
    }

    private void importModelFromUri(Uri uri) {
        File dir = VoiceCatalog.modelsDir(this);
        if (!dir.exists() && !dir.mkdirs()) {
            Toast.makeText(this, "保存先フォルダを作成できませんでした", Toast.LENGTH_LONG).show();
            return;
        }
        String rawName = queryDisplayName(uri).replaceAll("[/\\\\]", "_");
        if (!rawName.toLowerCase(Locale.ROOT).endsWith(".gguf")) {
            rawName = rawName + ".gguf";
        }
        File dst = new File(dir, rawName);
        File tmp = new File(dir, rawName + ".tmp");
        try (InputStream in = getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(tmp)) {
            if (in == null) {
                Toast.makeText(this, "ファイルを開けませんでした", Toast.LENGTH_LONG).show();
                return;
            }
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        } catch (Exception e) {
            tmp.delete();
            Toast.makeText(this, "モデル読込エラー: " + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }

        String[] voices = NativeTts.nativeInspectTtsFile(tmp.getAbsolutePath());
        if (voices == null || voices.length == 0) {
            tmp.delete();
            Toast.makeText(this, "有効な chibi-tts GGUF ファイルではありません", Toast.LENGTH_LONG).show();
            return;
        }
        if (dst.exists()) {
            dst.delete();
        }
        if (!tmp.renameTo(dst)) {
            tmp.delete();
            Toast.makeText(this, "モデルの保存に失敗しました", Toast.LENGTH_LONG).show();
            return;
        }
        Set<String> defEnabled = VoiceCatalog.defaultEnabledVoices(voices, new String[] { "yamato", "mio" });
        VoiceCatalog.setEnabledVoices(this, rawName, defEnabled);
        Toast.makeText(this,
            "追加しました: " + rawName + " (有効: " + String.join(", ", defEnabled) + ")",
            Toast.LENGTH_LONG).show();
        updateStatus(lastStatus);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri == null) return;

        if (requestCode == REQ_OPEN_MODEL) {
            importModelFromUri(uri);
        } else if (requestCode == REQ_OPEN_DICT) {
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
        private Preference pReader;
        private Preference pManageModels;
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
                List<VoiceCatalog.VoiceEntry> entries = act.currentCatalog();
                String cur = act.prefs().getString(ChibiTtsService.KEY_DEFAULT_VOICE, ChibiTtsService.VOICE_PREFIX + "mio");
                String[] labels = new String[entries.size()];
                int checked = 0;
                for (int i = 0; i < entries.size(); i++) {
                    labels[i] = entries.get(i).displayLabel;
                    if (entries.get(i).voiceName.equals(cur)) {
                        checked = i;
                    }
                }
                final int[] selected = new int[] { checked };
                AlertDialog dialog = new AlertDialog.Builder(act)
                    .setTitle("既定の話者（タップで試聴）")
                    .setSingleChoiceItems(labels, checked, (d, which) -> {
                        selected[0] = which;
                        act.speakTextWithVoice(VOICE_PREVIEW_SAMPLE, "preview", entries.get(which).voiceName);
                    })
                    .setPositiveButton("決定", (d, w) -> {
                        act.prefs().edit().putString(ChibiTtsService.KEY_DEFAULT_VOICE, entries.get(selected[0]).voiceName).apply();
                        refresh();
                    })
                    .setNeutralButton("試聴", null)
                    .setNegativeButton("キャンセル", (d, w) -> act.stopSpeaking())
                    .setOnCancelListener(d -> act.stopSpeaking())
                    .create();
                dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v ->
                    act.speakTextWithVoice(VOICE_PREVIEW_SAMPLE, "preview", entries.get(selected[0]).voiceName)
                ));
                dialog.show();
                return true;
            });
            catVoice.addPreference(pVoice);

            pReader = new Preference(act);
            pReader.setTitle("読みエンジン");
            pReader.setOnPreferenceClickListener(p -> {
                String cur = act.prefs().getString(ChibiTtsService.KEY_READER, ChibiTtsService.READER_LEXIBIT);
                int checked = ChibiTtsService.READER_CHIBI.equals(cur) ? 1 : 0;
                new AlertDialog.Builder(act)
                    .setTitle("読みエンジン")
                    .setSingleChoiceItems(READER_LABELS, checked, (d, which) -> {
                        act.prefs().edit().putString(ChibiTtsService.KEY_READER, READER_VALUES[which]).apply();
                        refresh();
                        d.dismiss();
                    })
                    .setNegativeButton("キャンセル", null)
                    .show();
                return true;
            });
            catVoice.addPreference(pReader);

            Preference pSample = new Preference(act);
            pSample.setTitle("サンプルを再生");
            pSample.setSummary("現在の話者・音質設定で試聴します");
            pSample.setOnPreferenceClickListener(p -> {
                act.speakSample(false);
                return true;
            });
            catVoice.addPreference(pSample);

            Preference pCustomText = new Preference(act);
            pCustomText.setTitle("任意テキストを再生");
            pCustomText.setSummary("入力・貼付した文章をテスト再生します");
            pCustomText.setOnPreferenceClickListener(p -> {
                act.showCustomTextDialog();
                return true;
            });
            catVoice.addPreference(pCustomText);

            // --- 音声モデル (.gguf) ---
            PreferenceCategory catModels = new PreferenceCategory(act);
            catModels.setTitle("音声モデル (.gguf)");
            root.addPreference(catModels);

            Preference pRemoteCatalog = new Preference(act);
            pRemoteCatalog.setTitle("音声カタログからダウンロード");
            pRemoteCatalog.setSummary("NovelSpeaker-VoiceCatalog (GitHub) から試聴・追加");
            pRemoteCatalog.setOnPreferenceClickListener(p -> {
                act.openRemoteCatalogScreen();
                return true;
            });
            catModels.addPreference(pRemoteCatalog);

            Preference pAddModel = new Preference(act);
            pAddModel.setTitle("音声モデルを追加 (.gguf)");
            pAddModel.setSummary("外部の chibi-tts GGUF を取り込みます");
            pAddModel.setOnPreferenceClickListener(p -> {
                act.openModelFilePicker();
                return true;
            });
            catModels.addPreference(pAddModel);

            pManageModels = new Preference(act);
            pManageModels.setTitle("追加済みモデルの管理");
            pManageModels.setOnPreferenceClickListener(p -> {
                act.openModelsScreen();
                return true;
            });
            catModels.addPreference(pManageModels);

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

            List<VoiceCatalog.VoiceEntry> entries = act.currentCatalog();
            String savedVoice = p.getString(ChibiTtsService.KEY_DEFAULT_VOICE, ChibiTtsService.VOICE_PREFIX + "mio");
            String voiceLabel = savedVoice;
            for (VoiceCatalog.VoiceEntry e : entries) {
                if (e.voiceName.equals(savedVoice)) {
                    voiceLabel = e.displayLabel;
                    break;
                }
            }
            pVoice.setSummary(voiceLabel);

            String reader = p.getString(ChibiTtsService.KEY_READER, ChibiTtsService.READER_LEXIBIT);
            pReader.setSummary(ChibiTtsService.READER_CHIBI.equals(reader) ? READER_LABELS[1] : READER_LABELS[0]);

            List<VoiceCatalog.ModelInfo> extModels = VoiceCatalog.listExternalModels(act);
            pManageModels.setSummary("現在 " + extModels.size() + " 個の外部モデル（全 " + entries.size() + " 話者）");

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

    public static class ModelsPrefsFragment extends PreferenceFragment {
        @Override
        public void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            refresh();
        }

        @Override
        public void onResume() {
            super.onResume();
            refresh();
        }

        void refresh() {
            SettingsActivity act = (SettingsActivity) getActivity();
            if (act == null) return;
            PreferenceScreen root = getPreferenceManager().createPreferenceScreen(act);

            PreferenceCategory catAdd = new PreferenceCategory(act);
            catAdd.setTitle("追加");
            root.addPreference(catAdd);

            Preference pRemote = new Preference(act);
            pRemote.setTitle("音声カタログからダウンロード");
            pRemote.setSummary("NovelSpeaker-VoiceCatalog (GitHub) から試聴・追加");
            pRemote.setOnPreferenceClickListener(p -> {
                act.openRemoteCatalogScreen();
                return true;
            });
            catAdd.addPreference(pRemote);

            Preference pAdd = new Preference(act);
            pAdd.setTitle("音声モデルを追加 (.gguf)");
            pAdd.setSummary("ファイルから取り込みます");
            pAdd.setOnPreferenceClickListener(p -> {
                act.openModelFilePicker();
                return true;
            });
            catAdd.addPreference(pAdd);

            PreferenceCategory catList = new PreferenceCategory(act);
            catList.setTitle("取り込み済みモデル");
            root.addPreference(catList);

            List<VoiceCatalog.ModelInfo> models = VoiceCatalog.listExternalModels(act);
            String[] builtin = new String[] { "yamato", "mio" };
            if (models.isEmpty()) {
                Preference pEmpty = new Preference(act);
                pEmpty.setTitle("外部モデルはありません");
                pEmpty.setSummary("上の項目から .gguf を追加してください");
                pEmpty.setSelectable(false);
                catList.addPreference(pEmpty);
            } else {
                for (VoiceCatalog.ModelInfo mi : models) {
                    String fname = mi.file.getName();
                    double mb = mi.file.length() / (1024.0 * 1024.0);
                    Set<String> enabled = VoiceCatalog.getEnabledVoices(act, fname, mi.voices, builtin);
                    List<String> enabledOrdered = new java.util.ArrayList<>();
                    for (String v : mi.voices) {
                        if (enabled.contains(v)) enabledOrdered.add(v);
                    }
                    String enabledText = enabledOrdered.isEmpty() ? "(なし)" : String.join(", ", enabledOrdered);

                    Preference row = new Preference(act);
                    row.setTitle(fname);
                    row.setSummary(String.format(Locale.US, "%.1f MB ・ 有効: %s (%d/%d)",
                        mb, enabledText, enabledOrdered.size(), mi.voices.length));
                    row.setOnPreferenceClickListener(p -> {
                        act.showModelVoicesDialog(mi, builtin);
                        return true;
                    });
                    catList.addPreference(row);
                }
            }
            setPreferenceScreen(root);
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
