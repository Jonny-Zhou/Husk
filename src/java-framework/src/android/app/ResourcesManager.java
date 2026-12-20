package android.app;

import android.content.res.Resources;
import android.content.res.ResourcesImpl;
import java.lang.ref.WeakReference;

/** AOSP's resources registry (1.0.32): a singleton holding every
 *  live ResourcesImpl by key. Loader shells walk mResourceReferences
 *  during attach to swap asset managers process-wide; a fresh
 *  instance per getInstance() call (the old stub) made that walk
 *  find nothing and throw. */
public class ResourcesManager {
    private static final ResourcesManager sInstance = new ResourcesManager();
    public static ResourcesManager getInstance() { return sInstance; }

    public static final class ResourcesKey {
        public String mResDir;
        public ResourcesKey() {}
        public ResourcesKey(String resDir) { mResDir = resDir; }
        @Override public boolean equals(Object o) { return o instanceof ResourcesKey && java.util.Objects.equals(mResDir, ((ResourcesKey) o).mResDir); }
        @Override public int hashCode() { return java.util.Objects.hashCode(mResDir); }
    }

    final android.util.ArrayMap<ResourcesKey, WeakReference<ResourcesImpl>> mResourceReferences = new android.util.ArrayMap<>();

    /** Called by Resources as it is made: the impl joins the registry. */
    public void register(Resources r) {
        if (r == null || r.getImpl() == null) return;
        synchronized (mResourceReferences) {
            mResourceReferences.put(new ResourcesKey("app"), new WeakReference<>(r.getImpl()));
        }
    }
}
