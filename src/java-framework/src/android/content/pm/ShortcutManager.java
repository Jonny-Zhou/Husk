package android.content.pm;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.IntentSender;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/**
 * App shortcuts. Husk has no launcher to publish to, so dynamic shortcuts
 * are kept in-process: what an app sets, adds, updates, disables or removes
 * is exactly what its later queries return, with ranks and disabled state
 * applied. Manifest shortcuts are not parsed (the list reads empty), pin
 * requests report unsupported, and every list getter returns a real list.
 */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public class ShortcutManager {
    public static final int FLAG_MATCH_MANIFEST = 1;
    public static final int FLAG_MATCH_DYNAMIC = 2;
    public static final int FLAG_MATCH_PINNED = 4;
    public static final int FLAG_MATCH_CACHED = 8;

    private static final int MAX_SHORTCUTS_PER_ACTIVITY = 15;
    private static final int ICON_MAX_SIZE = 192;
    private static final int RATE_LIMIT_CALLS = 100;

    private final Context mContext;

    // One store per package, shared by every ShortcutManager for that package.
    private static final HashMap<String, LinkedHashMap<String, ShortcutInfo>> sDynamicByPackage = new HashMap<>();
    private static final HashMap<String, HashSet<String>> sDisabledByPackage = new HashMap<>();

    public ShortcutManager(Context context) {
        mContext = context;
    }

    public ShortcutManager(Context context, IShortcutService service) {
        mContext = context;
    }

    ShortcutManager() { this(null); }

    protected int injectMyUserId() { return 0; }

    // ------------------------------------------------------------------ store

    private String packageKey() {
        try {
            String pkg = mContext != null ? mContext.getPackageName() : null;
            return pkg != null ? pkg : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private LinkedHashMap<String, ShortcutInfo> dynamicStore() {
        synchronized (sDynamicByPackage) {
            LinkedHashMap<String, ShortcutInfo> store = sDynamicByPackage.get(packageKey());
            if (store == null) {
                store = new LinkedHashMap<>();
                sDynamicByPackage.put(packageKey(), store);
            }
            return store;
        }
    }

    private HashSet<String> disabledStore() {
        synchronized (sDisabledByPackage) {
            HashSet<String> store = sDisabledByPackage.get(packageKey());
            if (store == null) {
                store = new HashSet<>();
                sDisabledByPackage.put(packageKey(), store);
            }
            return store;
        }
    }

    private static void validate(ShortcutInfo info) {
        if (info == null) throw new NullPointerException("ShortcutInfo cannot be null");
        info.enforceMandatoryFields(true);
    }

    private static void validateList(List<ShortcutInfo> list) {
        if (list == null) throw new NullPointerException("ShortcutInfo list cannot be null");
        for (ShortcutInfo info : list) validate(info);
    }

    /** Applies the disabled set and implicit ranks to a stored shortcut copy. */
    private ShortcutInfo present(ShortcutInfo stored, int implicitRank) {
        ShortcutInfo copy = stored.clone(0);
        copy.setImplicitRank(implicitRank);
        copy.clearFlags(ShortcutInfo.FLAG_MANIFEST | ShortcutInfo.FLAG_PINNED);
        copy.addFlags(ShortcutInfo.FLAG_DYNAMIC);
        boolean disabled;
        synchronized (sDisabledByPackage) { disabled = disabledStore().contains(stored.getId()); }
        if (disabled) copy.addFlags(ShortcutInfo.FLAG_DISABLED);
        else copy.clearFlags(ShortcutInfo.FLAG_DISABLED);
        return copy;
    }

    private List<ShortcutInfo> dynamicList() {
        ArrayList<ShortcutInfo> out = new ArrayList<>();
        synchronized (sDynamicByPackage) {
            int rank = 0;
            for (ShortcutInfo stored : dynamicStore().values()) out.add(present(stored, rank++));
        }
        return out;
    }

    // ------------------------------------------------------------------ queries

    public List<ShortcutInfo> getDynamicShortcuts() { return dynamicList(); }

    public List<ShortcutInfo> getManifestShortcuts() { return new ArrayList<>(); }

    public List<ShortcutInfo> getPinnedShortcuts() { return new ArrayList<>(); }

    public List<ShortcutInfo> getShortcuts(int matchFlags) {
        ArrayList<ShortcutInfo> out = new ArrayList<>();
        if ((matchFlags & FLAG_MATCH_DYNAMIC) != 0) out.addAll(dynamicList());
        // manifest and pinned shortcuts do not exist in Husk; cached ones are
        // the dynamic shortcuts the app marked long-lived
        if ((matchFlags & FLAG_MATCH_CACHED) != 0) {
            for (ShortcutInfo info : dynamicList())
                if (info.isLongLived() && !out.contains(info)) out.add(info);
        }
        return out;
    }

    public List<ShareShortcutInfo> getShareTargets(IntentFilter filter) { return new ArrayList<>(); }

    public boolean hasShareTargets(String category) { return false; }

    public int getMaxShortcutCountPerActivity() { return MAX_SHORTCUTS_PER_ACTIVITY; }

    public int getMaxShortcutCountForActivity() { return MAX_SHORTCUTS_PER_ACTIVITY; }

    public int getIconMaxWidth() { return ICON_MAX_SIZE; }
    public int getIconMaxHeight() { return ICON_MAX_SIZE; }

    public boolean isRateLimitingActive() { return false; }
    public int getRemainingCallCount() { return RATE_LIMIT_CALLS; }
    public long getRateLimitResetTime() { return 0L; }

    public boolean isRequestPinShortcutSupported() { return false; }

    // ------------------------------------------------------------------ mutation

    public boolean setDynamicShortcuts(List<ShortcutInfo> shortcutInfoList) {
        validateList(shortcutInfoList);
        synchronized (sDynamicByPackage) {
            LinkedHashMap<String, ShortcutInfo> store = dynamicStore();
            store.clear();
            for (ShortcutInfo info : shortcutInfoList) {
                ShortcutInfo copy = info.clone(0);
                copy.updateTimestamp();
                store.put(info.getId(), copy);
            }
        }
        return true;
    }

    public boolean addDynamicShortcuts(List<ShortcutInfo> shortcutInfoList) {
        validateList(shortcutInfoList);
        synchronized (sDynamicByPackage) {
            LinkedHashMap<String, ShortcutInfo> store = dynamicStore();
            for (ShortcutInfo info : shortcutInfoList) {
                ShortcutInfo copy = info.clone(0);
                copy.updateTimestamp();
                store.put(info.getId(), copy);
            }
        }
        return true;
    }

    public void pushDynamicShortcut(ShortcutInfo shortcut) {
        validate(shortcut);
        synchronized (sDynamicByPackage) {
            ShortcutInfo copy = shortcut.clone(0);
            copy.updateTimestamp();
            dynamicStore().put(shortcut.getId(), copy);
        }
    }

    public boolean updateShortcuts(List<ShortcutInfo> shortcutInfoList) {
        validateList(shortcutInfoList);
        synchronized (sDynamicByPackage) {
            LinkedHashMap<String, ShortcutInfo> store = dynamicStore();
            for (ShortcutInfo info : shortcutInfoList) {
                ShortcutInfo existing = store.get(info.getId());
                if (existing == null) continue;
                ShortcutInfo merged = existing.clone(0);
                merged.copyNonNullFieldsFrom(info);
                merged.updateTimestamp();
                store.put(info.getId(), merged);
            }
        }
        return true;
    }

    public void removeDynamicShortcuts(List<String> shortcutIds) {
        if (shortcutIds == null) return;
        synchronized (sDynamicByPackage) {
            LinkedHashMap<String, ShortcutInfo> store = dynamicStore();
            for (String id : shortcutIds) store.remove(id);
        }
    }

    public void removeAllDynamicShortcuts() {
        synchronized (sDynamicByPackage) { dynamicStore().clear(); }
    }

    public void removeLongLivedShortcuts(List<String> shortcutIds) {
        if (shortcutIds == null) return;
        synchronized (sDynamicByPackage) {
            LinkedHashMap<String, ShortcutInfo> store = dynamicStore();
            for (String id : shortcutIds) {
                ShortcutInfo info = store.get(id);
                if (info != null && info.isLongLived()) store.remove(id);
            }
        }
    }

    public void disableShortcuts(List<String> shortcutIds) {
        disableShortcuts(shortcutIds, (CharSequence) null);
    }

    public void disableShortcuts(List<String> shortcutIds, CharSequence disabledMessage) {
        if (shortcutIds == null) return;
        synchronized (sDisabledByPackage) { disabledStore().addAll(shortcutIds); }
        if (disabledMessage != null) {
            synchronized (sDynamicByPackage) {
                LinkedHashMap<String, ShortcutInfo> store = dynamicStore();
                for (String id : shortcutIds) {
                    ShortcutInfo info = store.get(id);
                    if (info != null) info.setDisabledMessage(disabledMessage.toString());
                }
            }
        }
    }

    public void disableShortcuts(List<String> shortcutIds, String disabledMessage) {
        disableShortcuts(shortcutIds, (CharSequence) disabledMessage);
    }

    public void disableShortcuts(List<String> shortcutIds, int disabledReason) {
        if (shortcutIds == null) return;
        synchronized (sDisabledByPackage) { disabledStore().addAll(shortcutIds); }
        synchronized (sDynamicByPackage) {
            LinkedHashMap<String, ShortcutInfo> store = dynamicStore();
            for (String id : shortcutIds) {
                ShortcutInfo info = store.get(id);
                if (info != null) info.setDisabledReason(disabledReason);
            }
        }
    }

    public void enableShortcuts(List<String> shortcutIds) {
        if (shortcutIds == null) return;
        synchronized (sDisabledByPackage) { disabledStore().removeAll(shortcutIds); }
        synchronized (sDynamicByPackage) {
            LinkedHashMap<String, ShortcutInfo> store = dynamicStore();
            for (String id : shortcutIds) {
                ShortcutInfo info = store.get(id);
                if (info != null) info.setDisabledReason(ShortcutInfo.DISABLED_REASON_NOT_DISABLED);
            }
        }
    }

    public void reportShortcutUsed(String shortcutId) {}

    public void onApplicationActive(String packageName, int userId) {}

    // ------------------------------------------------------------------ pinning

    public boolean requestPinShortcut(ShortcutInfo shortcut, IntentSender resultIntent) {
        return false;
    }

    public Intent createShortcutResultIntent(ShortcutInfo shortcut) {
        Intent intent = new Intent(Intent.ACTION_CREATE_SHORTCUT);
        if (shortcut != null) {
            intent.putExtra(Intent.EXTRA_SHORTCUT_NAME, shortcut.getShortLabel());
            intent.putExtra(Intent.EXTRA_SHORTCUT_INTENT, shortcut.getIntent());
        }
        return intent;
    }

    // ------------------------------------------------------------------ nested

    public static final class ShareShortcutInfo implements android.os.Parcelable {
        private final ShortcutInfo mShortcutInfo;
        private final android.content.ComponentName mTargetComponent;

        public ShareShortcutInfo(ShortcutInfo shortcutInfo, android.content.ComponentName targetComponent) {
            mShortcutInfo = shortcutInfo;
            mTargetComponent = targetComponent;
        }

        ShareShortcutInfo() { this(null, null); }

        private ShareShortcutInfo(android.os.Parcel in) {
            mShortcutInfo = in.readParcelable(ShortcutInfo.class.getClassLoader());
            mTargetComponent = in.readParcelable(android.content.ComponentName.class.getClassLoader());
        }

        public static final android.os.Parcelable.Creator<ShareShortcutInfo> CREATOR =
                new android.os.Parcelable.Creator<ShareShortcutInfo>() {
                    @Override public ShareShortcutInfo createFromParcel(android.os.Parcel in) {
                        return new ShareShortcutInfo(in);
                    }
                    @Override public ShareShortcutInfo[] newArray(int size) {
                        return new ShareShortcutInfo[size];
                    }
                };

        @Override public int describeContents() { return 0; }

        @Override public void writeToParcel(android.os.Parcel dest, int flags) {
            dest.writeParcelable(mShortcutInfo, flags);
            dest.writeParcelable(mTargetComponent, flags);
        }

        public ShortcutInfo getShortcutInfo() { return mShortcutInfo; }
        public android.content.ComponentName getTargetComponent() { return mTargetComponent; }
    }
}
