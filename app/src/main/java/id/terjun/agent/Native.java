package id.terjun.agent;

final class Native {
    static { System.loadLibrary("terjun"); }
    private Native() {}
    static native long create(String base, String key, String model, String backup, String about, String task);
    static native String step(long handle, String observationJson, String jpegBase64);
    static native boolean visual(String app);
    static native boolean blocked(String app);
    static native String describe(String observation);
    static native String liveCheck(String args, String observation);
    static native long liveOpen(String key, String about, String words, boolean decide, String voice, String level);
    static native void liveSend(long live, int kind, String base64);
    static native void liveResult(long live, String id, String name, String result);
    static native String livePoll(long live, int ms);
    static native void liveClose(long live);
    static native void cancel(boolean on);
    static native void free(long handle);
    static native String chatgptStart(String saved, String host);
    static native String chatgptWait();
    static native String hfStart(String saved);
    static native String hfWait();
    static native String hfCode(String saved);
    static native String hfCodeWait();
    static native void loginCancel();
    static native String loginPaste(String url);
    static native String chatgptRefresh(String session);
    static native boolean chatgptRevoke(String session);
    static native String models(String base, String key);
}
