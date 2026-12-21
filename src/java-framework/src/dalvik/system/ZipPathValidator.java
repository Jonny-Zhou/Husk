package dalvik.system;

/** The zip entry path check apps on API 34+ reach during startup (Tinker, Quinox and ByteDance's
 *  loaders clear the callback in attachBaseContext): a callback may be registered to hear about
 *  zip path accesses; clearing it is the common case and must simply work. */
public final class ZipPathValidator {
    public interface Callback {
        void onZipPathAccess(String path);
    }

    private static volatile Callback sCallback;

    private ZipPathValidator() {}

    public static void setCallback(Callback callback) { sCallback = callback; }
    public static Callback getCallback() { return sCallback; }
    public static void clearCallback() { sCallback = null; }

    public static void validateZipPath(String path) {
        Callback callback = sCallback;
        if (callback != null && path != null) callback.onZipPathAccess(path);
    }
}
