package android.content.res;
/** Hidden resources cache key; present so reflective probes resolve. */
public class ResourcesKey {
    public ResourcesKey() {}
    public ResourcesKey(String resDir, String[] splitResDirs, String[] overlayDirs, String[] libDirs, int displayId, Configuration overrideConfig, CompatibilityInfo compatInfo) {}
}
