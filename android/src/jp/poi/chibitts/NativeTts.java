package jp.poi.chibitts;

public final class NativeTts {
    static {
        System.loadLibrary("chibitts");
    }

    public interface AudioCallback {
        void onAudioChunk(byte[] pcm16le);
    }

    public static native int nativeInit(String yomiPath, String wordsPath, String ttsPath);
    public static native int nativeInitFromFds(
        int yomiFd, long yomiOffset, long yomiLen,
        int wordsFd, long wordsOffset, long wordsLen,
        int ttsFd, long ttsOffset, long ttsLen
    );
    public static native int nativeInitLexibitFromFds(
        int lexFd, long lexOffset, long lexLen,
        int modelFd, long modelOffset, long modelLen
    );
    public static native String[] nativeInspectTtsFile(String path);
    public static native int nativeLoadTtsFile(String path);
    public static native int nativeLoadTtsFromFd(int ttsFd, long ttsOffset, long ttsLen);
    public static native int nativeSampleRate();
    public static native String[] nativeVoices();
    public static native void nativeSetThreads(int threads);
    public static native int nativeSetCustomDict(String tsv);
    public static native void nativeCancel();
    public static native int nativeSynthesize(
        String text,
        int voiceIdx,
        float speed,
        float pitchShift,
        float pitchRange,
        boolean commaSplit,
        int sentencePauseMs,
        int commaPauseMs,
        float gain,
        boolean useLexibit,
        AudioCallback callback
    );
}
