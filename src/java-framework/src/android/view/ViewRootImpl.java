package android.view;
/** Hidden view-root handle; present so reflective probes resolve (the core's real root is husk-side). */
public final class ViewRootImpl {
    public ViewRootImpl() {}
    public View getView() { return null; }
    public static final class ActivityConfigCallback {
        public void onConfigurationChanged(android.content.res.Configuration overrideConfig, int newDisplayId) {}
        public void onContextAvailable(android.content.Context context) {}
    }
}
