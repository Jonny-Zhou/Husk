package android.view;
/** Hidden window-manager singleton handle; present so reflective probes resolve. */
public final class WindowManagerGlobal {
    private static final WindowManagerGlobal sInstance = new WindowManagerGlobal();
    public static WindowManagerGlobal getInstance() { return sInstance; }
    public android.view.IWindowSession getWindowSession() { return null; }
}
