package jp.poi.chibitts;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Unified catalog of voices from the built-in TTS model plus enabled voices from imported
 * external `.gguf` models under `getFilesDir()/tts_models/`.
 */
public final class VoiceCatalog {
    public static final String MODELS_DIR = "tts_models";
    public static final String KEY_CATALOG_REV = "catalog_rev";
    private static final String KEY_ENABLED_PREFIX = "model_voices:";

    public static final class VoiceEntry {
        public final String voiceName;     // Android Voice name, e.g. "ja-jp-chibi-mimi"
        public final String shortName;     // Raw voice name in GGUF, e.g. "mimi"
        public final String displayLabel;  // e.g. "mimi (chibi-tts-mimi-int8)"
        public final String modelPath;     // null for built-in asset, absolute path for external GGUF
        public final int voiceIndex;

        public VoiceEntry(String voiceName, String shortName, String displayLabel, String modelPath, int voiceIndex) {
            this.voiceName = voiceName;
            this.shortName = shortName;
            this.displayLabel = displayLabel;
            this.modelPath = modelPath;
            this.voiceIndex = voiceIndex;
        }
    }

    public static final class ModelInfo {
        public final File file;
        public final String[] voices;

        public ModelInfo(File file, String[] voices) {
            this.file = file;
            this.voices = voices;
        }
    }

    public static File modelsDir(Context ctx) {
        return new File(ctx.getFilesDir(), MODELS_DIR);
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(ChibiTtsService.PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static void bumpRevision(Context ctx) {
        SharedPreferences p = prefs(ctx);
        p.edit().putLong(KEY_CATALOG_REV, p.getLong(KEY_CATALOG_REV, 0L) + 1L).apply();
    }

    public static Set<String> defaultEnabledVoices(String[] modelVoices, String[] builtinVoices) {
        Set<String> builtin = new HashSet<>();
        if (builtinVoices != null) {
            builtin.addAll(Arrays.asList(builtinVoices));
        } else {
            builtin.add("yamato");
            builtin.add("mio");
        }
        Set<String> novel = new HashSet<>();
        for (String v : modelVoices) {
            if (!builtin.contains(v)) {
                novel.add(v);
            }
        }
        if (!novel.isEmpty()) {
            return novel;
        }
        // If every voice in the model collides with builtin names (e.g. a fine-tuned replacement),
        // enable all of them by default so the model is still usable out of the box.
        return new HashSet<>(Arrays.asList(modelVoices));
    }

    public static Set<String> getEnabledVoices(Context ctx, String fileName, String[] modelVoices, String[] builtinVoices) {
        SharedPreferences p = prefs(ctx);
        String key = KEY_ENABLED_PREFIX + fileName;
        if (p.contains(key)) {
            Set<String> saved = p.getStringSet(key, null);
            return saved != null ? new HashSet<>(saved) : new HashSet<>();
        }
        return defaultEnabledVoices(modelVoices, builtinVoices);
    }

    public static void setEnabledVoices(Context ctx, String fileName, Set<String> enabled) {
        SharedPreferences p = prefs(ctx);
        p.edit()
            .putStringSet(KEY_ENABLED_PREFIX + fileName, new HashSet<>(enabled))
            .putLong(KEY_CATALOG_REV, p.getLong(KEY_CATALOG_REV, 0L) + 1L)
            .apply();
    }

    public static void clearModelPrefs(Context ctx, String fileName) {
        SharedPreferences p = prefs(ctx);
        p.edit()
            .remove(KEY_ENABLED_PREFIX + fileName)
            .putLong(KEY_CATALOG_REV, p.getLong(KEY_CATALOG_REV, 0L) + 1L)
            .apply();
    }

    public static String slugify(String filename) {
        String stem = filename;
        if (stem.toLowerCase(Locale.ROOT).endsWith(".gguf")) {
            stem = stem.substring(0, stem.length() - 5);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < stem.length(); i++) {
            char c = Character.toLowerCase(stem.charAt(i));
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_') {
                sb.append(c);
            } else {
                sb.append('-');
            }
        }
        String s = sb.toString().replaceAll("-+", "-").replaceAll("^-|-$", "");
        return s.isEmpty() ? "custom" : s;
    }

    public static List<ModelInfo> listExternalModels(Context ctx) {
        List<ModelInfo> out = new ArrayList<>();
        File dir = modelsDir(ctx);
        if (!dir.isDirectory()) return out;
        File[] files = dir.listFiles((d, name) -> name.toLowerCase(Locale.ROOT).endsWith(".gguf"));
        if (files == null) return out;
        Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
        for (File f : files) {
            if (!f.isFile() || f.length() == 0) continue;
            String[] voices = NativeTts.nativeInspectTtsFile(f.getAbsolutePath());
            if (voices != null && voices.length > 0) {
                out.add(new ModelInfo(f, voices));
            }
        }
        return out;
    }

    private static boolean isOpaqueVoiceId(String raw) {
        return raw != null && raw.startsWith("catalog-") && raw.length() >= 36;
    }

    public static List<VoiceEntry> build(Context ctx, String[] builtinVoices) {
        List<VoiceEntry> entries = new ArrayList<>();
        Set<String> usedNames = new HashSet<>();

        String[] base = (builtinVoices != null && builtinVoices.length > 0)
            ? builtinVoices
            : new String[] { "yamato", "mio" };
        for (int i = 0; i < base.length; i++) {
            String raw = base[i];
            String vname = ChibiTtsService.VOICE_PREFIX + raw;
            usedNames.add(vname);
            entries.add(new VoiceEntry(vname, raw, raw + " (内蔵)", null, i));
        }

        for (ModelInfo mi : listExternalModels(ctx)) {
            String fname = mi.file.getName();
            Set<String> enabled = getEnabledVoices(ctx, fname, mi.voices, base);
            if (enabled.isEmpty()) continue;

            String stem = fname.toLowerCase(Locale.ROOT).endsWith(".gguf")
                ? fname.substring(0, fname.length() - 5)
                : fname;
            String slug = slugify(fname);
            for (int i = 0; i < mi.voices.length; i++) {
                String raw = mi.voices[i];
                if (!enabled.contains(raw)) continue;

                boolean useStemName = isOpaqueVoiceId(raw) && !stem.isEmpty();
                String baseToken = useStemName
                    ? (mi.voices.length == 1 ? stem : (stem + "-" + (i + 1)))
                    : raw;
                String candidate = ChibiTtsService.VOICE_PREFIX + baseToken;
                String vname = usedNames.contains(candidate)
                    ? (useStemName ? (candidate + "-2") : (ChibiTtsService.VOICE_PREFIX + slug + "-" + raw))
                    : candidate;
                int suffix = useStemName ? 3 : 2;
                while (usedNames.contains(vname)) {
                    vname = useStemName
                        ? (candidate + "-" + suffix++)
                        : (ChibiTtsService.VOICE_PREFIX + slug + "-" + raw + "-" + suffix++);
                }
                usedNames.add(vname);
                String displayLabel = useStemName ? baseToken : (raw + " (" + stem + ")");
                entries.add(new VoiceEntry(
                    vname,
                    raw,
                    displayLabel,
                    mi.file.getAbsolutePath(),
                    i
                ));
            }
        }
        return entries;
    }

    public static long computeModelsStamp(Context ctx) {
        long h = 17L * 31L + prefs(ctx).getLong(KEY_CATALOG_REV, 0L);
        File dir = modelsDir(ctx);
        if (!dir.isDirectory()) return h;
        File[] files = dir.listFiles((d, name) -> name.toLowerCase(Locale.ROOT).endsWith(".gguf"));
        if (files == null || files.length == 0) return h;
        Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
        for (File f : files) {
            h = 31L * h + f.getName().hashCode();
            h = 31L * h + f.length();
            h = 31L * h + f.lastModified();
        }
        return h;
    }
}
