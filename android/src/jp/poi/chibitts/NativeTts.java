package jp.poi.chibitts;

public final class NativeTts {
    static {
        System.loadLibrary("chibitts");
    }

    public interface AudioCallback {
        void onAudioChunk(byte[] pcm16le);
    }

    public static native int nativeInit(String yomiPath, String wordsPath, String ttsPath);
    public static native int nativeSampleRate();
    public static native String[] nativeVoices();
    public static native void nativeCancel();
    public static native int nativeSynthesize(
        String text,
        int voiceIdx,
        float speed,
        float pitchShift,
        float pitchRange,
        AudioCallback callback
    );
}
