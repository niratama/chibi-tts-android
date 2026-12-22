package jp.poi.chibitts;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import android.media.AudioFormat;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.SynthesisRequest;
import android.speech.tts.TextToSpeech;
import android.speech.tts.TextToSpeechService;
import android.speech.tts.Voice;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public class ChibiTtsService extends TextToSpeechService {
    private static final String TAG = "ChibiTtsService";
    public static final String PREFS_NAME = "chibi_tts_prefs";
    public static final String KEY_DEFAULT_VOICE = "default_voice";
    public static final String KEY_READER = "reader_engine";
    public static final String READER_LEXIBIT = "lexibit";
    public static final String READER_CHIBI = "chibi";
    public static final String KEY_PERF_MODE = "perf_mode";
    public static final String KEY_PITCH_RANGE = "pitch_range";
    public static final String KEY_SENTENCE_PAUSE_MS = "sentence_pause_ms";
    public static final String KEY_COMMA_PAUSE_MS = "comma_pause_ms";
    public static final String KEY_GAIN = "gain";
    public static final String MODE_1T = "1t";
    public static final String MODE_4T = "4t";
    public static final String MODE_4T_COMMA = "4t_comma";
    public static final String VOICE_PREFIX = "ja-jp-chibi-";
    public static final String CUSTOM_DICT_FILE = "custom_words.tsv";

    public static final float DEFAULT_PITCH_RANGE = 1.0f;
    public static final int DEFAULT_SENTENCE_PAUSE_MS = 167;
    public static final int DEFAULT_COMMA_PAUSE_MS = 50;
    public static final float DEFAULT_GAIN = 1.0f;

    private static final String[] MODEL_FILES = {
        "chibi-yomi-int8.gguf",
        "words.tsv",
        "chibi-tts-int8.gguf"
    };
    private static final String LEXIBIT_DICT_ASSET = "models/lexibit/dictionary.lyx";
    private static final String LEXIBIT_MODEL_ASSET = "models/lexibit/lexibit-yomi-fast.lbq";

    private volatile boolean initialized = false;
    private volatile boolean lexibitInitialized = false;
    private volatile long loadedCustomDictMtime = -1L;
    private volatile long catalogStamp = -1L;
    private volatile String currentVoice = VOICE_PREFIX + "mio";
    private String[] builtinVoices = new String[] { "yamato", "mio" };
    private List<VoiceCatalog.VoiceEntry> catalog = Collections.emptyList();
    private int sampleRate = 24000;

    @Override
    public void onCreate() {
        super.onCreate();
        ensureInitialized();
    }

    private synchronized boolean ensureInitialized() {
        if (initialized) {
            refreshCatalogIfChanged();
            return true;
        }
        try {
            cleanupLegacyExtractedModels();
            AssetManager assets = getAssets();
            try (AssetFileDescriptor yomiAfd = assets.openFd("models/" + MODEL_FILES[0]);
                 AssetFileDescriptor wordsAfd = assets.openFd("models/" + MODEL_FILES[1]);
                 AssetFileDescriptor ttsAfd = assets.openFd("models/" + MODEL_FILES[2])) {
                int rc = NativeTts.nativeInitFromFds(
                    yomiAfd.getParcelFileDescriptor().getFd(), yomiAfd.getStartOffset(), yomiAfd.getLength(),
                    wordsAfd.getParcelFileDescriptor().getFd(), wordsAfd.getStartOffset(), wordsAfd.getLength(),
                    ttsAfd.getParcelFileDescriptor().getFd(), ttsAfd.getStartOffset(), ttsAfd.getLength()
                );
                if (rc != 0) {
                    Log.e(TAG, "nativeInitFromFds failed: rc=" + rc);
                    return false;
                }
            }
            String[] voices = NativeTts.nativeVoices();
            if (voices != null && voices.length > 0) {
                builtinVoices = voices;
            }
            sampleRate = NativeTts.nativeSampleRate();
            SharedPreferences prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            currentVoice = prefs.getString(KEY_DEFAULT_VOICE, VOICE_PREFIX + "mio");
            initialized = true;
            reloadCustomDictIfChanged();
            refreshCatalogIfChanged();
            if (READER_LEXIBIT.equals(prefs.getString(KEY_READER, READER_LEXIBIT))) {
                ensureLexibitInitialized();
            }
            Log.i(TAG, "Initialized chibi-tts: sr=" + sampleRate + " totalVoices=" + catalog.size()
                + " lexibit=" + lexibitInitialized);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "Init error", t);
            return false;
        }
    }

    private synchronized boolean ensureLexibitInitialized() {
        if (lexibitInitialized) {
            return true;
        }
        long t0 = System.nanoTime();
        try {
            AssetManager assets = getAssets();
            try (AssetFileDescriptor dictAfd = assets.openFd(LEXIBIT_DICT_ASSET);
                 AssetFileDescriptor modelAfd = assets.openFd(LEXIBIT_MODEL_ASSET)) {
                int rc = NativeTts.nativeInitLexibitFromFds(
                    dictAfd.getParcelFileDescriptor().getFd(), dictAfd.getStartOffset(), dictAfd.getLength(),
                    modelAfd.getParcelFileDescriptor().getFd(), modelAfd.getStartOffset(), modelAfd.getLength()
                );
                if (rc != 0) {
                    Log.e(TAG, "nativeInitLexibitFromFds failed: rc=" + rc);
                    return false;
                }
            }
            lexibitInitialized = true;
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            Log.i(TAG, "Initialized lexibit-yomi (wasm2c) in " + ms + " ms");
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "LexiBit init error", t);
            return false;
        }
    }

    private synchronized void refreshCatalogIfChanged() {
        long stamp = VoiceCatalog.computeModelsStamp(this);
        if (stamp == catalogStamp && !catalog.isEmpty()) {
            return;
        }
        catalog = VoiceCatalog.build(this, builtinVoices);
        catalogStamp = stamp;
        Log.i(TAG, "Voice catalog refreshed: count=" + catalog.size());
    }

    private synchronized boolean ensureModelLoaded(String modelPath) {
        if (modelPath == null) {
            try (AssetFileDescriptor ttsAfd = getAssets().openFd("models/" + MODEL_FILES[2])) {
                int rc = NativeTts.nativeLoadTtsFromFd(
                    ttsAfd.getParcelFileDescriptor().getFd(),
                    ttsAfd.getStartOffset(),
                    ttsAfd.getLength()
                );
                if (rc != 0) {
                    Log.e(TAG, "nativeLoadTtsFromFd failed: rc=" + rc);
                    return false;
                }
                sampleRate = NativeTts.nativeSampleRate();
                return true;
            } catch (IOException e) {
                Log.e(TAG, "Failed to open builtin tts asset", e);
                return false;
            }
        } else {
            int rc = NativeTts.nativeLoadTtsFile(modelPath);
            if (rc != 0) {
                Log.e(TAG, "nativeLoadTtsFile failed: rc=" + rc + " path=" + modelPath);
                return false;
            }
            sampleRate = NativeTts.nativeSampleRate();
            return true;
        }
    }

    private void reloadCustomDictIfChanged() {
        File dictFile = new File(getFilesDir(), CUSTOM_DICT_FILE);
        long mtime = dictFile.isFile() ? dictFile.lastModified() : 0L;
        if (mtime == loadedCustomDictMtime) {
            return;
        }
        String content = "";
        if (dictFile.isFile()) {
            try {
                content = readUtf8File(dictFile);
            } catch (IOException e) {
                Log.w(TAG, "Failed to read custom dict", e);
                return;
            }
        }
        int count = NativeTts.nativeSetCustomDict(content);
        loadedCustomDictMtime = mtime;
        Log.i(TAG, "Loaded custom dict: entries=" + count);
    }

    public static String readUtf8File(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private void cleanupLegacyExtractedModels() {
        File legacyDir = new File(getFilesDir(), "models");
        if (!legacyDir.isDirectory()) return;
        File[] children = legacyDir.listFiles();
        if (children != null) {
            for (File f : children) {
                if (!f.delete()) {
                    Log.w(TAG, "Failed to delete legacy file: " + f.getName());
                }
            }
        }
        if (!legacyDir.delete()) {
            Log.w(TAG, "Failed to delete legacy models dir");
        }
    }

    private static boolean isJapanese(String lang) {
        if (lang == null) return false;
        String l = lang.toLowerCase(Locale.ROOT);
        return l.equals("jpn") || l.equals("ja");
    }

    @Override
    protected int onIsLanguageAvailable(String lang, String country, String variant) {
        if (!isJapanese(lang)) {
            return TextToSpeech.LANG_NOT_SUPPORTED;
        }
        if (country == null || country.isEmpty()) {
            return TextToSpeech.LANG_AVAILABLE;
        }
        String c = country.toUpperCase(Locale.ROOT);
        if (c.equals("JPN") || c.equals("JP")) {
            return TextToSpeech.LANG_COUNTRY_AVAILABLE;
        }
        return TextToSpeech.LANG_AVAILABLE;
    }

    @Override
    protected String[] onGetLanguage() {
        return new String[] { "jpn", "JPN", "" };
    }

    @Override
    protected int onLoadLanguage(String lang, String country, String variant) {
        int avail = onIsLanguageAvailable(lang, country, variant);
        if (avail >= TextToSpeech.LANG_AVAILABLE) {
            ensureInitialized();
        }
        return avail;
    }

    @Override
    public List<Voice> onGetVoices() {
        ensureInitialized();
        List<Voice> list = new ArrayList<>();
        for (VoiceCatalog.VoiceEntry entry : catalog) {
            list.add(new Voice(
                entry.voiceName,
                Locale.JAPAN,
                Voice.QUALITY_HIGH,
                Voice.LATENCY_NORMAL,
                false,
                Collections.emptySet()
            ));
        }
        return list;
    }

    @Override
    public String onGetDefaultVoiceNameFor(String lang, String country, String variant) {
        if (!isJapanese(lang)) {
            return null;
        }
        ensureInitialized();
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String saved = prefs.getString(KEY_DEFAULT_VOICE, VOICE_PREFIX + "mio");
        return findEntry(saved) != null ? saved : (VOICE_PREFIX + "mio");
    }

    @Override
    public int onIsValidVoiceName(String voiceName) {
        if (voiceName == null) return TextToSpeech.ERROR;
        ensureInitialized();
        return findEntry(voiceName) != null ? TextToSpeech.SUCCESS : TextToSpeech.ERROR;
    }

    @Override
    public int onLoadVoice(String voiceName) {
        if (onIsValidVoiceName(voiceName) == TextToSpeech.SUCCESS) {
            currentVoice = voiceName;
            return TextToSpeech.SUCCESS;
        }
        return TextToSpeech.ERROR;
    }

    private VoiceCatalog.VoiceEntry findEntry(String name) {
        if (name == null || name.isEmpty()) return null;
        for (VoiceCatalog.VoiceEntry e : catalog) {
            if (e.voiceName.equals(name) || e.shortName.equals(name)) {
                return e;
            }
        }
        return null;
    }

    private VoiceCatalog.VoiceEntry resolveEntry(String requestedVoice) {
        VoiceCatalog.VoiceEntry e = findEntry(requestedVoice);
        if (e != null) return e;
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        e = findEntry(prefs.getString(KEY_DEFAULT_VOICE, currentVoice));
        if (e != null) return e;
        e = findEntry(VOICE_PREFIX + "mio");
        if (e != null) return e;
        return catalog.isEmpty() ? null : catalog.get(0);
    }

    @Override
    protected void onStop() {
        NativeTts.nativeCancel();
    }

    @Override
    protected void onSynthesizeText(SynthesisRequest request, SynthesisCallback callback) {
        if (!ensureInitialized()) {
            callback.error();
            return;
        }
        CharSequence cs = request.getCharSequenceText();
        String text = cs != null ? cs.toString() : "";
        if (text.trim().isEmpty()) {
            callback.start(sampleRate, AudioFormat.ENCODING_PCM_16BIT, 1);
            callback.done();
            return;
        }

        VoiceCatalog.VoiceEntry entry = resolveEntry(request.getVoiceName());
        if (entry == null || !ensureModelLoaded(entry.modelPath)) {
            callback.error();
            return;
        }

        reloadCustomDictIfChanged();
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String reader = prefs.getString(KEY_READER, READER_LEXIBIT);
        boolean useLexibit = READER_LEXIBIT.equals(reader) && ensureLexibitInitialized();
        String mode = prefs.getString(KEY_PERF_MODE, MODE_4T_COMMA);
        int threads = MODE_1T.equals(mode) ? 1 : 4;
        boolean commaSplit = MODE_4T_COMMA.equals(mode);
        float pitchRange = prefs.getFloat(KEY_PITCH_RANGE, DEFAULT_PITCH_RANGE);
        int sentencePauseMs = prefs.getInt(KEY_SENTENCE_PAUSE_MS, DEFAULT_SENTENCE_PAUSE_MS);
        int commaPauseMs = prefs.getInt(KEY_COMMA_PAUSE_MS, DEFAULT_COMMA_PAUSE_MS);
        float gain = prefs.getFloat(KEY_GAIN, DEFAULT_GAIN);
        NativeTts.nativeSetThreads(threads);

        float speed = Math.max(0.25f, Math.min(4.0f, request.getSpeechRate() / 100.0f));
        float pitchRatio = Math.max(0.5f, Math.min(2.0f, request.getPitch() / 100.0f));
        float pitchShift = (float) Math.log(pitchRatio);

        if (callback.start(sampleRate, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) {
            return;
        }
        final int maxBuf = Math.max(4096, callback.getMaxBufferSize());
        final long startNs = System.nanoTime();
        final long[] firstChunkMs = new long[] { -1L };

        int rc = NativeTts.nativeSynthesize(
            text,
            entry.voiceIndex,
            speed,
            pitchShift,
            pitchRange,
            commaSplit,
            sentencePauseMs,
            commaPauseMs,
            gain,
            useLexibit,
            pcm -> {
                if (firstChunkMs[0] < 0) {
                    firstChunkMs[0] = (System.nanoTime() - startNs) / 1_000_000L;
                }
                int offset = 0;
                while (offset < pcm.length) {
                    int len = Math.min(maxBuf, pcm.length - offset);
                    if (callback.audioAvailable(pcm, offset, len) != TextToSpeech.SUCCESS) {
                        NativeTts.nativeCancel();
                        return;
                    }
                    offset += len;
                }
            }
        );

        long totalMs = (System.nanoTime() - startNs) / 1_000_000L;
        String readerTag = useLexibit ? "lexibit" : "chibi";
        if (rc < 0) {
            Log.w(TAG, "nativeSynthesize failed: rc=" + rc + " voice=" + entry.voiceName
                + " reader=" + readerTag + " mode=" + mode + " len=" + text.length());
            callback.error();
        } else {
            Log.i(TAG, "synth voice=" + entry.voiceName + " reader=" + readerTag + " mode=" + mode
                + " len=" + text.length() + " ttfa=" + firstChunkMs[0] + "ms total=" + totalMs + "ms rc=" + rc);
            callback.done();
        }
    }
}
