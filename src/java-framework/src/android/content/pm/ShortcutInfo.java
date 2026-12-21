package android.content.pm;

import android.app.Person;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.LocusId;
import android.content.res.Resources;
import android.graphics.drawable.Icon;
import android.os.Parcel;
import android.os.Parcelable;
import android.os.PersistableBundle;
import android.os.UserHandle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A launcher shortcut. The Builder keeps every field it is given -- id,
 * labels, intents, icon, rank, categories, persons, capability bindings --
 * and the getters read them back; flag-derived predicates (isDynamic,
 * isEnabled, isPinned, ...) follow the flag word the way AOSP derives them.
 */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public final class ShortcutInfo implements Parcelable {
    public static final int FLAG_DYNAMIC = 1;
    public static final int FLAG_PINNED = 2;
    public static final int FLAG_HAS_ICON_RES = 4;
    public static final int FLAG_HAS_ICON_FILE = 8;
    public static final int FLAG_KEY_FIELDS_ONLY = 16;
    public static final int FLAG_MANIFEST = 32;
    public static final int FLAG_DISABLED = 64;
    public static final int FLAG_STRINGS_RESOLVED = 128;
    public static final int FLAG_IMMUTABLE = 256;
    public static final int FLAG_ADAPTIVE_BITMAP = 512;
    public static final int FLAG_RETURNED_BY_SERVICE = 1024;
    public static final int FLAG_ICON_FILE_PENDING_SAVE = 2048;
    public static final int FLAG_SHADOW = 4096;
    public static final int FLAG_LONG_LIVED = 8192;
    public static final int FLAG_CACHED_NOTIFICATIONS = 16384;
    public static final int FLAG_HAS_ICON_URI = 32768;
    public static final int FLAG_CACHED_PEOPLE_TILE = 536870912;
    public static final int FLAG_CACHED_BUBBLES = 1073741824;
    public static final int FLAG_CACHED_ALL = 1610629120;

    public static final int RANK_NOT_SET = Integer.MAX_VALUE;
    public static final int RANK_CHANGED_BIT = Integer.MIN_VALUE;
    public static final int MAX_ID_LENGTH = 1000;
    public static final int SURFACE_LAUNCHER = 1;
    public static final int VERSION_CODE_UNKNOWN = -1;

    public static final int DISABLED_REASON_NOT_DISABLED = 0;
    public static final int DISABLED_REASON_BY_APP = 1;
    public static final int DISABLED_REASON_APP_CHANGED = 2;
    public static final int DISABLED_REASON_UNKNOWN = 3;
    public static final int DISABLED_REASON_VERSION_LOWER = 100;
    public static final int DISABLED_REASON_BACKUP_NOT_SUPPORTED = 101;
    public static final int DISABLED_REASON_SIGNATURE_MISMATCH = 102;
    public static final int DISABLED_REASON_OTHER_RESTORE_ISSUE = 103;

    public static final int CLONE_REMOVE_NON_KEY_INFO = 4;
    public static final int CLONE_REMOVE_RES_NAMES = 8;
    public static final int CLONE_REMOVE_FOR_CREATOR = 9;
    public static final int CLONE_REMOVE_FOR_APP_PREDICTION = 9;
    public static final int CLONE_REMOVE_PERSON = 16;
    public static final int CLONE_REMOVE_FOR_LAUNCHER_APPROVAL = 26;
    public static final int CLONE_REMOVE_FOR_LAUNCHER = 27;

    public static final String SHORTCUT_CATEGORY_CONVERSATION = "android.shortcut.conversation";

    private int mUserId;
    private String mPackageName;
    private String mId;
    private ComponentName mActivity;
    private Icon mIcon;
    private CharSequence mShortLabel;
    private int mShortLabelResId;
    private String mShortLabelResName;
    private CharSequence mLongLabel;
    private int mLongLabelResId;
    private String mLongLabelResName;
    private CharSequence mDisabledMessage;
    private int mDisabledMessageResId;
    private String mDisabledMessageResName;
    private Set<String> mCategories;
    private Intent[] mIntents;
    private int mRank = RANK_NOT_SET;
    private int mImplicitRank;
    private PersistableBundle mExtras;
    private long mLastChangedTimestamp;
    private int mFlags;
    private int mIconResId;
    private String mIconResName;
    private String mBitmapPath;
    private String mIconUri;
    private int mDisabledReason = DISABLED_REASON_NOT_DISABLED;
    private Person[] mPersons;
    private LocusId mLocusId;
    private String mStartingThemeResName;
    private int mStartingThemeResId;
    private CharSequence mText;
    private int mTextResId;
    private String mTextResName;
    private CharSequence mTitle;
    private int mTitleResId;
    private String mTitleResName;
    private int mExcludedFromSurfaces;
    private Map<Capability, List<CapabilityParams>> mCapabilityBindings;

    public ShortcutInfo(int userId, String packageName, String id, ComponentName activity, Icon icon,
                        CharSequence shortLabel, int shortLabelResId, String shortLabelResName,
                        CharSequence longLabel, int longLabelResId, String longLabelResName,
                        CharSequence disabledMessage, int disabledMessageResId, String disabledMessageResName,
                        Set<String> categories, Intent[] intents, int rank, PersistableBundle extras,
                        long lastChangedTimestamp, int flags, int iconResId, String iconResName,
                        String bitmapPath, String iconUri, int disabledReason, Person[] persons,
                        LocusId locusId, String startingThemeResName,
                        Map<Capability, List<CapabilityParams>> capabilityBindings) {
        mUserId = userId;
        mPackageName = packageName;
        mId = id;
        mActivity = activity;
        mIcon = icon;
        mShortLabel = shortLabel;
        mShortLabelResId = shortLabelResId;
        mShortLabelResName = shortLabelResName;
        mLongLabel = longLabel;
        mLongLabelResId = longLabelResId;
        mLongLabelResName = longLabelResName;
        mDisabledMessage = disabledMessage;
        mDisabledMessageResId = disabledMessageResId;
        mDisabledMessageResName = disabledMessageResName;
        mCategories = categories;
        mIntents = intents;
        mRank = rank;
        mExtras = extras;
        mLastChangedTimestamp = lastChangedTimestamp;
        mFlags = flags;
        mIconResId = iconResId;
        mIconResName = iconResName;
        mBitmapPath = bitmapPath;
        mIconUri = iconUri;
        mDisabledReason = disabledReason;
        mPersons = persons;
        mLocusId = locusId;
        mStartingThemeResName = startingThemeResName;
        mCapabilityBindings = capabilityBindings;
    }

    ShortcutInfo() {}

    // ------------------------------------------------------------------ parcel

    private ShortcutInfo(Parcel in) {
        mUserId = in.readInt();
        mPackageName = in.readString();
        mId = in.readString();
        mActivity = in.readParcelable(ComponentName.class.getClassLoader());
        mIcon = in.readParcelable(Icon.class.getClassLoader());
        mShortLabel = in.readCharSequence();
        mShortLabelResId = in.readInt();
        mLongLabel = in.readCharSequence();
        mLongLabelResId = in.readInt();
        mDisabledMessage = in.readCharSequence();
        mDisabledMessageResId = in.readInt();
        int ncat = in.readInt();
        if (ncat >= 0) {
            mCategories = new HashSet<>();
            for (int i = 0; i < ncat; i++) mCategories.add(in.readString());
        }
        mIntents = in.createTypedArray(Intent.CREATOR);
        mRank = in.readInt();
        mExtras = in.readParcelable(PersistableBundle.class.getClassLoader());
        mLastChangedTimestamp = in.readLong();
        mFlags = in.readInt();
        mIconResId = in.readInt();
        mIconUri = in.readString();
        mDisabledReason = in.readInt();
        mPersons = (Person[]) in.createTypedArray(Person.CREATOR);
        mLocusId = in.readParcelable(LocusId.class.getClassLoader());
        mText = in.readCharSequence();
        mTitle = in.readCharSequence();
        mExcludedFromSurfaces = in.readInt();
    }

    public static final Creator<ShortcutInfo> CREATOR = new Creator<ShortcutInfo>() {
        @Override public ShortcutInfo createFromParcel(Parcel in) { return new ShortcutInfo(in); }
        @Override public ShortcutInfo[] newArray(int size) { return new ShortcutInfo[size]; }
    };

    @Override public int describeContents() { return 0; }

    @Override public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(mUserId);
        dest.writeString(mPackageName);
        dest.writeString(mId);
        dest.writeParcelable(mActivity, flags);
        dest.writeParcelable(mIcon, flags);
        dest.writeCharSequence(mShortLabel);
        dest.writeInt(mShortLabelResId);
        dest.writeCharSequence(mLongLabel);
        dest.writeInt(mLongLabelResId);
        dest.writeCharSequence(mDisabledMessage);
        dest.writeInt(mDisabledMessageResId);
        if (mCategories == null) dest.writeInt(-1);
        else {
            dest.writeInt(mCategories.size());
            for (String c : mCategories) dest.writeString(c);
        }
        dest.writeTypedArray(mIntents, flags);
        dest.writeInt(mRank);
        dest.writeParcelable(mExtras, flags);
        dest.writeLong(mLastChangedTimestamp);
        dest.writeInt(mFlags);
        dest.writeInt(mIconResId);
        dest.writeString(mIconUri);
        dest.writeInt(mDisabledReason);
        dest.writeTypedArray(mPersons, flags);
        dest.writeParcelable(mLocusId, flags);
        dest.writeCharSequence(mText);
        dest.writeCharSequence(mTitle);
        dest.writeInt(mExcludedFromSurfaces);
    }

    // ------------------------------------------------------------------ getters

    public String getId() { return mId; }
    public String getPackage() { return mPackageName; }
    public int getUserId() { return mUserId; }
    public UserHandle getUserHandle() { return UserHandle.of(mUserId); }
    public ComponentName getActivity() { return mActivity; }
    public Icon getIcon() { return mIcon; }
    public CharSequence getShortLabel() { return mShortLabel; }
    public int getShortLabelResourceId() { return mShortLabelResId; }
    public CharSequence getLongLabel() { return mLongLabel; }
    public int getLongLabelResourceId() { return mLongLabelResId; }
    public CharSequence getLabel() { return mShortLabel != null ? mShortLabel : mLongLabel; }
    public CharSequence getDisabledMessage() { return mDisabledMessage; }
    public int getDisabledMessageResourceId() { return mDisabledMessageResId; }
    public String getDisabledMessageResName() { return mDisabledMessageResName; }
    public int getDisabledReason() { return mDisabledReason; }
    public Set<String> getCategories() { return mCategories != null ? new HashSet<>(mCategories) : new HashSet<>(); }
    public Intent[] getIntents() { return mIntents; }
    public Intent[] getIntentsNoExtras() { return mIntents; }
    public Intent getIntent() {
        return mIntents != null && mIntents.length > 0 ? mIntents[mIntents.length - 1] : null;
    }
    public PersistableBundle[] getIntentPersistableExtrases() {
        if (mIntents == null) return null;
        PersistableBundle[] out = new PersistableBundle[mIntents.length];
        for (int i = 0; i < mIntents.length; i++) {
            if (mIntents[i] != null) {
                try {
                    out[i] = mIntents[i].getParcelableExtra("android.content.pm.extra.SHORTCUT_INTENT_EXTRAS");
                } catch (Throwable ignored) {}
            }
        }
        return out;
    }
    public int getRank() { return mRank & ~RANK_CHANGED_BIT; }
    public int getImplicitRank() { return mImplicitRank; }
    public boolean hasRank() { return mRank != RANK_NOT_SET; }
    public boolean isRankChanged() { return (mRank & RANK_CHANGED_BIT) != 0; }
    public PersistableBundle getExtras() { return mExtras; }
    public long getLastChangedTimestamp() { return mLastChangedTimestamp; }
    public int getFlags() { return mFlags; }
    public int getIconResourceId() { return mIconResId; }
    public String getIconResName() { return mIconResName; }
    public String getBitmapPath() { return mBitmapPath; }
    public String getIconUri() { return mIconUri; }
    public Person[] getPersons() { return mPersons; }
    public LocusId getLocusId() { return mLocusId; }
    public String getStartingThemeResName() { return mStartingThemeResName; }
    public CharSequence getText() { return mText; }
    public int getTextResId() { return mTextResId; }
    public String getTextResName() { return mTextResName; }
    public CharSequence getTitle() { return mTitle; }
    public int getTitleResId() { return mTitleResId; }
    public String getTitleResName() { return mTitleResName; }
    public int getExcludedFromSurfaces() { return mExcludedFromSurfaces; }

    public List<Capability> getCapabilities() {
        return mCapabilityBindings != null
                ? new ArrayList<>(mCapabilityBindings.keySet()) : new ArrayList<>();
    }

    public Map<Capability, List<CapabilityParams>> getCapabilityBindingsInternal() {
        return mCapabilityBindings != null ? mCapabilityBindings : new HashMap<>();
    }

    public List<CapabilityParams> getCapabilityParams(Capability capability) {
        if (mCapabilityBindings == null || capability == null) return new ArrayList<>();
        List<CapabilityParams> list = mCapabilityBindings.get(capability);
        return list != null ? new ArrayList<>(list) : new ArrayList<>();
    }

    // ------------------------------------------------------------------ flag predicates

    public boolean hasFlags(int flags) { return (mFlags & flags) != 0; }
    public boolean isEnabled() { return (mFlags & FLAG_DISABLED) == 0; }
    public boolean isDynamic() { return (mFlags & FLAG_DYNAMIC) != 0; }
    public boolean isPinned() { return (mFlags & FLAG_PINNED) != 0; }
    public boolean isDeclaredInManifest() { return (mFlags & FLAG_MANIFEST) != 0; }
    public boolean isManifestShortcut() { return isDeclaredInManifest(); }
    public boolean isOriginallyFromManifest() { return isDeclaredInManifest(); }
    public boolean isLongLived() { return (mFlags & FLAG_LONG_LIVED) != 0; }
    public boolean isImmutable() { return (mFlags & FLAG_IMMUTABLE) != 0; }
    public boolean isCached() { return (mFlags & FLAG_CACHED_ALL) != 0; }
    public boolean isAlive() { return isDynamic() || isPinned() || isDeclaredInManifest(); }
    public boolean isVisibleToPublisher() { return isAlive() && (mFlags & FLAG_SHADOW) == 0; }
    public boolean isDynamicVisible() { return isDynamic() && isVisibleToPublisher(); }
    public boolean isPinnedVisible() { return isPinned() && isVisibleToPublisher(); }
    public boolean isManifestVisible() { return isDeclaredInManifest() && isVisibleToPublisher(); }
    public boolean isNonManifestVisible() { return isVisibleToPublisher() && !isDeclaredInManifest(); }
    public boolean isFloating() { return isPinned() && !isDynamic() && !isDeclaredInManifest(); }
    public boolean isReturnedByServer() { return (mFlags & FLAG_RETURNED_BY_SERVICE) != 0; }
    public boolean isIconPendingSave() { return (mFlags & FLAG_ICON_FILE_PENDING_SAVE) != 0; }
    public boolean isExcludedFromSurfaces(int surface) { return (mExcludedFromSurfaces & surface) != 0; }
    public boolean hasIconResource() { return mIconResId != 0 || (mFlags & FLAG_HAS_ICON_RES) != 0; }
    public boolean hasIconFile() { return (mFlags & FLAG_HAS_ICON_FILE) != 0; }
    public boolean hasIconUri() { return mIconUri != null || (mFlags & FLAG_HAS_ICON_URI) != 0; }
    public boolean hasAdaptiveBitmap() { return (mFlags & FLAG_ADAPTIVE_BITMAP) != 0; }
    public boolean hasKeyFieldsOnly() { return (mFlags & FLAG_KEY_FIELDS_ONLY) != 0; }
    public boolean hasStringResources() {
        return mShortLabelResId != 0 || mLongLabelResId != 0 || mDisabledMessageResId != 0
                || mShortLabelResName != null || mLongLabelResName != null;
    }
    public boolean hasStringResourcesResolved() { return (mFlags & FLAG_STRINGS_RESOLVED) != 0; }
    public boolean hasAnyResources() {
        return hasStringResources() || hasIconResource() || mStartingThemeResId != 0
                || mStartingThemeResName != null;
    }
    public boolean usesQuota() { return isDynamic() && !isLongLived(); }

    // ------------------------------------------------------------------ mutation (system-side surface)

    public void addFlags(int flags) { mFlags |= flags; }
    public void clearFlags(int flags) { mFlags &= ~flags; }
    public void replaceFlags(int flags) { mFlags = flags; }
    public void setActivity(ComponentName activity) { mActivity = activity; }
    public void setCategories(Set<String> categories) { mCategories = categories; }
    public void setIntents(Intent[] intents) { mIntents = intents; }
    public void setRank(int rank) { mRank = rank; }
    public void setRankChanged() { mRank |= RANK_CHANGED_BIT; }
    public void setImplicitRank(int rank) { mImplicitRank = rank; }
    public void clearImplicitRankAndRankChangedFlag() { mImplicitRank = 0; mRank &= ~RANK_CHANGED_BIT; }
    public void setDisabledMessage(String disabledMessage) { mDisabledMessage = disabledMessage; }
    public void setDisabledMessageResId(int resId) { mDisabledMessageResId = resId; }
    public void setDisabledMessageResName(String resName) { mDisabledMessageResName = resName; }
    public void setDisabledReason(int reason) { mDisabledReason = reason; }
    public void setBitmapPath(String path) { mBitmapPath = path; }
    public void setIconResName(String resName) { mIconResName = resName; }
    public void setIconResourceId(int resId) { mIconResId = resId; }
    public void setIconUri(String uri) { mIconUri = uri; }
    public void setTextResName(String resName) { mTextResName = resName; }
    public void setTitleResName(String resName) { mTitleResName = resName; }
    public void setTimestamp(long timestamp) { mLastChangedTimestamp = timestamp; }
    public void updateTimestamp() { mLastChangedTimestamp = System.currentTimeMillis(); }
    public void setLongLived() { mFlags |= FLAG_LONG_LIVED; }
    public void setReturnedByServer() { mFlags |= FLAG_RETURNED_BY_SERVICE; }
    public void setIconPendingSave() { mFlags |= FLAG_ICON_FILE_PENDING_SAVE; }
    public void clearIconPendingSave() { mFlags &= ~FLAG_ICON_FILE_PENDING_SAVE; }
    public void clearIcon() { mIcon = null; mIconResId = 0; mIconResName = null; mBitmapPath = null; mIconUri = null; }

    public void setCached(int surface) {
        mFlags = (mFlags & ~FLAG_CACHED_ALL) | (surface & FLAG_CACHED_ALL);
        if ((surface & FLAG_CACHED_ALL) == 0 && surface != 0) mFlags |= FLAG_CACHED_NOTIFICATIONS;
    }

    public void copyNonNullFieldsFrom(ShortcutInfo other) {
        if (other == null) return;
        if (other.mActivity != null) mActivity = other.mActivity;
        if (other.mIcon != null) mIcon = other.mIcon;
        if (other.mShortLabel != null) mShortLabel = other.mShortLabel;
        if (other.mShortLabelResId != 0) mShortLabelResId = other.mShortLabelResId;
        if (other.mLongLabel != null) mLongLabel = other.mLongLabel;
        if (other.mLongLabelResId != 0) mLongLabelResId = other.mLongLabelResId;
        if (other.mDisabledMessage != null) mDisabledMessage = other.mDisabledMessage;
        if (other.mDisabledMessageResId != 0) mDisabledMessageResId = other.mDisabledMessageResId;
        if (other.mCategories != null) mCategories = other.mCategories;
        if (other.mIntents != null) mIntents = other.mIntents;
        if (other.mRank != RANK_NOT_SET) mRank = other.mRank;
        if (other.mExtras != null) mExtras = other.mExtras;
        if (other.mPersons != null) mPersons = other.mPersons;
        if (other.mLocusId != null) mLocusId = other.mLocusId;
        if (other.mText != null) mText = other.mText;
        if (other.mTitle != null) mTitle = other.mTitle;
        if (other.mCapabilityBindings != null) mCapabilityBindings = other.mCapabilityBindings;
    }

    public ShortcutInfo clone(int cloneFlags) {
        ShortcutInfo c = new ShortcutInfo(mUserId, mPackageName, mId, mActivity, mIcon,
                mShortLabel, mShortLabelResId, mShortLabelResName, mLongLabel, mLongLabelResId,
                mLongLabelResName, mDisabledMessage, mDisabledMessageResId, mDisabledMessageResName,
                mCategories != null ? new HashSet<>(mCategories) : null, mIntents, mRank, mExtras,
                mLastChangedTimestamp, mFlags, mIconResId, mIconResName, mBitmapPath, mIconUri,
                mDisabledReason, mPersons, mLocusId, mStartingThemeResName, mCapabilityBindings);
        c.mText = mText;
        c.mTextResId = mTextResId;
        c.mTextResName = mTextResName;
        c.mTitle = mTitle;
        c.mTitleResId = mTitleResId;
        c.mTitleResName = mTitleResName;
        c.mExcludedFromSurfaces = mExcludedFromSurfaces;
        c.mStartingThemeResId = mStartingThemeResId;
        if ((cloneFlags & CLONE_REMOVE_NON_KEY_INFO) != 0) {
            c.mIcon = null;
            c.mExtras = null;
            c.mPersons = null;
            c.mCapabilityBindings = null;
            c.mFlags |= FLAG_KEY_FIELDS_ONLY;
        }
        if ((cloneFlags & CLONE_REMOVE_PERSON) != 0) c.mPersons = null;
        if ((cloneFlags & CLONE_REMOVE_RES_NAMES) != 0) {
            c.mShortLabelResName = null;
            c.mLongLabelResName = null;
            c.mDisabledMessageResName = null;
            c.mIconResName = null;
            c.mStartingThemeResName = null;
            c.mTextResName = null;
            c.mTitleResName = null;
        }
        return c;
    }

    public void enforceMandatoryFields(boolean withShortLabel) {
        if (mId == null || mId.isEmpty())
            throw new IllegalArgumentException("Shortcut ID must be provided");
        if (mId.length() > MAX_ID_LENGTH)
            throw new IllegalArgumentException("Shortcut ID is too long: " + mId.length());
        if (withShortLabel && (mShortLabel == null || mShortLabel.length() == 0) && mShortLabelResId == 0)
            throw new IllegalArgumentException("Shortcut short label must be provided");
    }

    public void ensureUpdatableWith(ShortcutInfo other, boolean ignoreImmutable) {
        if (other == null) throw new NullPointerException("other is null");
        if (mId == null || !mId.equals(other.mId))
            throw new IllegalArgumentException("Shortcut IDs do not match: " + mId + " vs " + other.mId);
    }

    // ------------------------------------------------------------------ resources

    private static String resName(Resources res, int resId) {
        if (res == null || resId == 0) return null;
        try { return res.getResourceName(resId); } catch (Throwable t) { return null; }
    }

    private static int resId(Resources res, String name) {
        if (res == null || name == null) return 0;
        try {
            return res.getIdentifier(getResourceEntryName(name), getResourceTypeName(name),
                    getResourcePackageName(name));
        } catch (Throwable t) { return 0; }
    }

    public void lookupAndFillInResourceNames(Resources res) {
        if (mShortLabelResName == null) mShortLabelResName = resName(res, mShortLabelResId);
        if (mLongLabelResName == null) mLongLabelResName = resName(res, mLongLabelResId);
        if (mDisabledMessageResName == null) mDisabledMessageResName = resName(res, mDisabledMessageResId);
        if (mIconResName == null) mIconResName = resName(res, mIconResId);
        if (mTextResName == null) mTextResName = resName(res, mTextResId);
        if (mTitleResName == null) mTitleResName = resName(res, mTitleResId);
    }

    public void lookupAndFillInResourceIds(Resources res) {
        if (mShortLabelResId == 0) mShortLabelResId = resId(res, mShortLabelResName);
        if (mLongLabelResId == 0) mLongLabelResId = resId(res, mLongLabelResName);
        if (mDisabledMessageResId == 0) mDisabledMessageResId = resId(res, mDisabledMessageResName);
        if (mIconResId == 0) mIconResId = resId(res, mIconResName);
        if (mTextResId == 0) mTextResId = resId(res, mTextResName);
        if (mTitleResId == 0) mTitleResId = resId(res, mTitleResName);
    }

    public void resolveResourceStrings(Resources res) {
        if (res == null) return;
        try {
            if (mShortLabelResId != 0) mShortLabel = res.getString(mShortLabelResId);
            if (mLongLabelResId != 0) mLongLabel = res.getString(mLongLabelResId);
            if (mDisabledMessageResId != 0) mDisabledMessage = res.getString(mDisabledMessageResId);
            if (mTextResId != 0) mText = res.getString(mTextResId);
            if (mTitleResId != 0) mTitle = res.getString(mTitleResId);
            mFlags |= FLAG_STRINGS_RESOLVED;
        } catch (Throwable ignored) {}
    }

    // ------------------------------------------------------------------ static helpers

    public static String getResourcePackageName(String resName) {
        if (resName == null) return null;
        int colon = resName.indexOf(':');
        return colon >= 0 ? resName.substring(0, colon) : null;
    }

    public static String getResourceTypeAndEntryName(String resName) {
        if (resName == null) return null;
        int colon = resName.indexOf(':');
        return colon >= 0 ? resName.substring(colon + 1) : resName;
    }

    public static String getResourceTypeName(String resName) {
        String typeAndEntry = getResourceTypeAndEntryName(resName);
        if (typeAndEntry == null) return null;
        int slash = typeAndEntry.indexOf('/');
        return slash >= 0 ? typeAndEntry.substring(0, slash) : null;
    }

    public static String getResourceEntryName(String resName) {
        String typeAndEntry = getResourceTypeAndEntryName(resName);
        if (typeAndEntry == null) return null;
        int slash = typeAndEntry.indexOf('/');
        return slash >= 0 ? typeAndEntry.substring(slash + 1) : typeAndEntry;
    }

    public static int lookUpResourceId(Resources res, String resName, String resPackage, String resType) {
        if (res == null || resName == null) return 0;
        try {
            return res.getIdentifier(getResourceEntryName(resName),
                    resType != null ? resType : getResourceTypeName(resName),
                    resPackage != null ? resPackage : getResourcePackageName(resName));
        } catch (Throwable t) { return 0; }
    }

    public static String lookUpResourceName(Resources res, int resId, boolean withPackage, String resPackage) {
        String name = resName(res, resId);
        if (name == null) return null;
        if (withPackage) return name;
        int colon = name.indexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }

    public static Icon validateIcon(Icon icon) { return icon; }

    public static IllegalArgumentException getInvalidIconException() {
        return new IllegalArgumentException("Invalid shortcut icon");
    }

    public static Intent setIntentExtras(Intent intent, PersistableBundle extras) {
        if (intent == null) return null;
        if (extras != null)
            intent.putExtra("android.content.pm.extra.SHORTCUT_INTENT_EXTRAS", (Parcelable) extras);
        return intent;
    }

    public static String getDisabledReasonDebugString(int reason) {
        switch (reason) {
            case DISABLED_REASON_NOT_DISABLED: return "NOT_DISABLED";
            case DISABLED_REASON_BY_APP: return "BY_APP";
            case DISABLED_REASON_APP_CHANGED: return "APP_CHANGED";
            case DISABLED_REASON_VERSION_LOWER: return "VERSION_LOWER";
            case DISABLED_REASON_BACKUP_NOT_SUPPORTED: return "BACKUP_NOT_SUPPORTED";
            case DISABLED_REASON_SIGNATURE_MISMATCH: return "SIGNATURE_MISMATCH";
            case DISABLED_REASON_OTHER_RESTORE_ISSUE: return "OTHER_RESTORE_ISSUE";
            default: return "UNKNOWN";
        }
    }

    public static boolean isDisabledForRestoreIssue(int reason) {
        return reason == DISABLED_REASON_VERSION_LOWER
                || reason == DISABLED_REASON_BACKUP_NOT_SUPPORTED
                || reason == DISABLED_REASON_SIGNATURE_MISMATCH
                || reason == DISABLED_REASON_OTHER_RESTORE_ISSUE;
    }

    public static String getDisabledReasonForRestoreIssue(Context context, int reason) {
        return getDisabledReasonDebugString(reason);
    }

    public static ShortcutInfo createFromGenericDocument(int userId,
                                                         android.app.appsearch.GenericDocument document) {
        ShortcutInfo info = new ShortcutInfo();
        info.mUserId = userId;
        return info;
    }

    public static ShortcutInfo createFromGenericDocument(Context context,
                                                         android.app.appsearch.GenericDocument document) {
        ShortcutInfo info = new ShortcutInfo();
        if (context != null) {
            try { info.mPackageName = context.getPackageName(); } catch (Throwable ignored) {}
        }
        return info;
    }

    // ------------------------------------------------------------------ strings

    public String toSimpleString() {
        return "ShortcutInfo[id=" + mId + " package=" + mPackageName + " flags=" + mFlags + "]";
    }

    public String toInsecureString() { return toSimpleString(); }

    public String toDumpString(String prefix) {
        return prefix + "ShortcutInfo[id=" + mId + " package=" + mPackageName
                + " activity=" + mActivity + " shortLabel=" + mShortLabel
                + " longLabel=" + mLongLabel + " rank=" + getRank() + " flags=" + mFlags + "]";
    }

    @Override public String toString() { return toSimpleString(); }

    // ------------------------------------------------------------------ builder

    public static class Builder {
        private final Context mContext;
        private String mId;
        private ComponentName mActivity;
        private Icon mIcon;
        private CharSequence mShortLabel;
        private int mShortLabelResId;
        private CharSequence mLongLabel;
        private int mLongLabelResId;
        private CharSequence mDisabledMessage;
        private int mDisabledMessageResId;
        private Set<String> mCategories;
        private Intent[] mIntents;
        private int mRank = RANK_NOT_SET;
        private PersistableBundle mExtras;
        private boolean mLongLived;
        private Person[] mPersons;
        private LocusId mLocusId;
        private int mStartingThemeResId;
        private CharSequence mText;
        private int mTextResId;
        private CharSequence mTitle;
        private int mTitleResId;
        private int mExcludedFromSurfaces;
        private final HashMap<Capability, List<CapabilityParams>> mCapabilityBindings = new HashMap<>();

        public Builder(Context context) {
            mContext = context;
            mActivity = mainActivity(context);
        }

        public Builder(Context context, String id) {
            mContext = context;
            mId = id;
            mActivity = mainActivity(context);
        }

        Builder() { this(null); }

        private static ComponentName mainActivity(Context context) {
            if (context == null) return null;
            try {
                Intent launch = context.getPackageManager()
                        .getLaunchIntentForPackage(context.getPackageName());
                return launch != null ? launch.getComponent() : null;
            } catch (Throwable t) {
                return null;
            }
        }

        public Builder setId(String id) { mId = id; return this; }
        public Builder setActivity(ComponentName activity) { mActivity = activity; return this; }
        public Builder setIcon(Icon icon) { mIcon = icon; return this; }
        public Builder setShortLabel(CharSequence shortLabel) { mShortLabel = shortLabel; return this; }
        public Builder setShortLabelResId(int resId) { mShortLabelResId = resId; return this; }
        public Builder setLongLabel(CharSequence longLabel) { mLongLabel = longLabel; return this; }
        public Builder setLongLabelResId(int resId) { mLongLabelResId = resId; return this; }
        public Builder setDisabledMessage(CharSequence message) { mDisabledMessage = message; return this; }
        public Builder setDisabledMessageResId(int resId) { mDisabledMessageResId = resId; return this; }
        public Builder setCategories(Set<String> categories) { mCategories = categories; return this; }
        public Builder setIntent(Intent intent) {
            mIntents = intent != null ? new Intent[]{intent} : null;
            return this;
        }
        public Builder setIntents(Intent[] intents) { mIntents = intents; return this; }
        public Builder setRank(int rank) { mRank = rank; return this; }
        public Builder setExtras(PersistableBundle extras) { mExtras = extras; return this; }
        public Builder setLongLived(boolean longLived) { mLongLived = longLived; return this; }
        public Builder setPerson(Person person) {
            mPersons = person != null ? new Person[]{person} : null;
            return this;
        }
        public Builder setPersons(Person[] persons) { mPersons = persons; return this; }
        public Builder setLocusId(LocusId locusId) { mLocusId = locusId; return this; }
        public Builder setStartingTheme(int resId) { mStartingThemeResId = resId; return this; }
        public Builder setText(CharSequence text) { mText = text; return this; }
        public Builder setTextResId(int resId) { mTextResId = resId; return this; }
        public Builder setTitle(CharSequence title) { mTitle = title; return this; }
        public Builder setTitleResId(int resId) { mTitleResId = resId; return this; }
        public Builder setExcludedFromSurfaces(int surfaces) { mExcludedFromSurfaces = surfaces; return this; }

        public Builder addCapabilityBinding(Capability capability, CapabilityParams params) {
            if (capability != null) {
                List<CapabilityParams> list = mCapabilityBindings.get(capability);
                if (list == null) {
                    list = new ArrayList<>();
                    mCapabilityBindings.put(capability, list);
                }
                if (params != null) list.add(params);
            }
            return this;
        }

        public ShortcutInfo build() {
            String pkg = null;
            int userId = 0;
            if (mContext != null) {
                try { pkg = mContext.getPackageName(); } catch (Throwable ignored) {}
                try { userId = android.os.Process.myUid() / 100000; } catch (Throwable ignored) {}
            }
            ShortcutInfo info = new ShortcutInfo(userId, pkg, mId, mActivity, mIcon,
                    mShortLabel, mShortLabelResId, null, mLongLabel, mLongLabelResId, null,
                    mDisabledMessage, mDisabledMessageResId, null, mCategories, mIntents, mRank,
                    mExtras, System.currentTimeMillis(), mLongLived ? FLAG_LONG_LIVED : 0,
                    0, null, null, null, DISABLED_REASON_NOT_DISABLED, mPersons, mLocusId, null,
                    mCapabilityBindings.isEmpty() ? null : new HashMap<>(mCapabilityBindings));
            info.mText = mText;
            info.mTextResId = mTextResId;
            info.mTitle = mTitle;
            info.mTitleResId = mTitleResId;
            info.mStartingThemeResId = mStartingThemeResId;
            info.mExcludedFromSurfaces = mExcludedFromSurfaces;
            info.enforceMandatoryFields(true);
            return info;
        }
    }
}
