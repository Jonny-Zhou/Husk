package android.content;

/** A persisted URI grant: which URI, which of read/write it carries, and when it was taken. */
public final class UriPermission implements android.os.Parcelable {
    public static final long INVALID_TIME = -9223372036854775808L;
    public static final android.os.Parcelable.Creator<UriPermission> CREATOR = husk.StubCreator.of(UriPermission.class);

    private final android.net.Uri mUri;
    private final int mModeFlags;
    private final long mPersistedTime;

    public UriPermission(android.net.Uri uri, int modeFlags, long persistedTime) {
        mUri = uri;
        mModeFlags = modeFlags;
        mPersistedTime = persistedTime;
    }
    public UriPermission(android.os.Parcel in) { mUri = null; mModeFlags = 0; mPersistedTime = INVALID_TIME; }
    UriPermission() { this((android.os.Parcel) null); }

    public android.net.Uri getUri() { return mUri; }
    public boolean isReadPermission() { return (mModeFlags & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0; }
    public boolean isWritePermission() { return (mModeFlags & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0; }
    public boolean isPersisted() { return true; }
    public long getPersistedTime() { return mPersistedTime; }
    public int describeContents() { return 0; }
    public void writeToParcel(android.os.Parcel dest, int flags) {}
    @Override public String toString() { return "UriPermission{uri=" + mUri + ", modeFlags=" + mModeFlags + ", persistedTime=" + mPersistedTime + "}"; }
}
