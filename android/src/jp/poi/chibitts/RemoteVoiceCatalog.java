package jp.poi.chibitts;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Fetches and downloads chibi-tts models and preview audio from
 * limura/NovelSpeaker-VoiceCatalog GitHub Releases.
 */
public final class RemoteVoiceCatalog {
    public static final String INDEX_URL =
        "https://github.com/limura/NovelSpeaker-VoiceCatalog/releases/latest/download/voice-index.json";
    public static final String DOWNLOAD_BASE_URL =
        "https://github.com/limura/NovelSpeaker-VoiceCatalog/releases/latest/download/";

    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final int MAX_REDIRECTS = 5;

    public interface ProgressCallback {
        void onProgress(long received, long total);
    }

    public static final class RemoteVoice {
        public final String id;
        public final String name;
        public final String file;
        public final long bytes;
        public final String sha256;
        public final String voiceId;
        public final String referenceWav;

        public RemoteVoice(
            String id,
            String name,
            String file,
            long bytes,
            String sha256,
            String voiceId,
            String referenceWav
        ) {
            this.id = id;
            this.name = name;
            this.file = file;
            this.bytes = bytes;
            this.sha256 = sha256;
            this.voiceId = voiceId;
            this.referenceWav = referenceWav;
        }

        public String downloadUrl() {
            return DOWNLOAD_BASE_URL + file;
        }

        public String localFileName() {
            String safe = name == null ? "" : name.trim()
                .replaceAll("\\s+", "_")
                .replaceAll("[/\\\\:*?\"<>|]", "_");
            if (safe.isEmpty()) {
                safe = "catalog-" + id;
            }
            return safe + ".gguf";
        }
    }

    private RemoteVoiceCatalog() {}

    public static List<RemoteVoice> fetchCatalog() throws Exception {
        byte[] raw = httpGetBytes(INDEX_URL);
        String json = new String(raw, StandardCharsets.UTF_8);
        JSONArray arr = new JSONArray(json);
        List<RemoteVoice> list = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            JSONObject chibi = obj.optJSONObject("chibi-tts");
            if (chibi == null) continue;
            String file = chibi.optString("file", "");
            if (file.isEmpty()) continue;

            String id = obj.optString("id", "");
            String name = obj.optString("name", file);
            long bytes = chibi.optLong("bytes", 0L);
            String sha256 = chibi.optString("sha256", "").toLowerCase(Locale.ROOT);
            String voiceId = chibi.optString("voiceID", "");

            String wavUrl = "";
            JSONObject irodori = obj.optJSONObject("irodori-tts");
            if (irodori != null) {
                wavUrl = irodori.optString("referenceWav", "");
            }

            list.add(new RemoteVoice(id, name, file, bytes, sha256, voiceId, wavUrl));
        }
        Collections.sort(list, (a, b) -> a.name.compareTo(b.name));
        return list;
    }

    public static Set<String> collectInstalledVoiceIds(Context ctx) {
        Set<String> ids = new HashSet<>();
        for (VoiceCatalog.ModelInfo mi : VoiceCatalog.listExternalModels(ctx)) {
            Collections.addAll(ids, mi.voices);
        }
        return ids;
    }

    public static boolean isInstalled(Context ctx, RemoteVoice rv, Set<String> installedVoiceIds) {
        if (rv.voiceId != null && !rv.voiceId.isEmpty() && installedVoiceIds.contains(rv.voiceId)) {
            return true;
        }
        File f = new File(VoiceCatalog.modelsDir(ctx), rv.localFileName());
        return f.isFile() && f.length() > 0;
    }

    public static String downloadAndInstall(Context ctx, RemoteVoice rv, ProgressCallback cb) throws Exception {
        File dir = VoiceCatalog.modelsDir(ctx);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("保存先フォルダを作成できませんでした");
        }
        String fileName = rv.localFileName();
        File dst = new File(dir, fileName);
        File tmp = new File(dir, fileName + ".dl.tmp");

        MessageDigest md = MessageDigest.getInstance("SHA-256");
        HttpURLConnection conn = openFollowingRedirects(rv.downloadUrl());
        try {
            long total = conn.getContentLengthLong();
            if (total <= 0) total = rv.bytes;
            long received = 0L;
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    md.update(buf, 0, n);
                    received += n;
                    if (cb != null) {
                        cb.onProgress(received, total);
                    }
                }
            }
        } catch (Exception e) {
            tmp.delete();
            throw e;
        } finally {
            conn.disconnect();
        }

        if (rv.sha256 != null && !rv.sha256.isEmpty()) {
            String got = toHex(md.digest());
            if (!got.equalsIgnoreCase(rv.sha256)) {
                tmp.delete();
                throw new IOException("SHA-256 検証に失敗しました");
            }
        }

        String[] voices = NativeTts.nativeInspectTtsFile(tmp.getAbsolutePath());
        if (voices == null || voices.length == 0) {
            tmp.delete();
            throw new IOException("有効な chibi-tts GGUF ファイルではありません");
        }

        if (dst.exists()) {
            dst.delete();
        }
        if (!tmp.renameTo(dst)) {
            tmp.delete();
            throw new IOException("モデルファイルの保存に失敗しました");
        }

        Set<String> enabled = VoiceCatalog.defaultEnabledVoices(voices, new String[] { "yamato", "mio" });
        VoiceCatalog.setEnabledVoices(ctx, fileName, enabled);
        return fileName;
    }

    public static File getOrDownloadPreviewWav(Context ctx, RemoteVoice rv) throws Exception {
        if (rv.referenceWav == null || rv.referenceWav.isEmpty()) {
            throw new IOException("試聴用音声 URL がありません");
        }
        File cacheDir = new File(ctx.getCacheDir(), "voice_preview");
        if (!cacheDir.exists() && !cacheDir.mkdirs()) {
            throw new IOException("キャッシュフォルダを作成できませんでした");
        }
        String safeId = (rv.id != null && !rv.id.isEmpty())
            ? rv.id.replaceAll("[^a-zA-Z0-9._-]", "_")
            : String.valueOf(rv.referenceWav.hashCode());
        File dst = new File(cacheDir, safeId + ".wav");
        if (dst.isFile() && dst.length() > 0) {
            return dst;
        }

        File tmp = new File(cacheDir, safeId + ".wav.tmp");
        HttpURLConnection conn = openFollowingRedirects(rv.referenceWav);
        try (InputStream in = conn.getInputStream();
             FileOutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        } catch (Exception e) {
            tmp.delete();
            throw e;
        } finally {
            conn.disconnect();
        }

        if (dst.exists()) {
            dst.delete();
        }
        if (!tmp.renameTo(dst)) {
            tmp.delete();
            throw new IOException("試聴キャッシュの保存に失敗しました");
        }
        return dst;
    }

    private static byte[] httpGetBytes(String urlStr) throws IOException {
        HttpURLConnection conn = openFollowingRedirects(urlStr);
        try (InputStream in = conn.getInputStream();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            conn.disconnect();
        }
    }

    private static HttpURLConnection openFollowingRedirects(String urlStr) throws IOException {
        String current = urlStr;
        for (int i = 0; i <= MAX_REDIRECTS; i++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "chibi-tts-android");
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                || code == HttpURLConnection.HTTP_MOVED_TEMP
                || code == HttpURLConnection.HTTP_SEE_OTHER
                || code == 307
                || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new IOException("リダイレクト先が空です (HTTP " + code + ")");
                }
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            if (code < 200 || code >= 300) {
                conn.disconnect();
                throw new IOException("HTTP " + code);
            }
            return conn;
        }
        throw new IOException("リダイレクト回数が上限を超えました");
    }

    private static String toHex(byte[] bytes) {
        char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xff;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0f];
        }
        return new String(out);
    }
}
