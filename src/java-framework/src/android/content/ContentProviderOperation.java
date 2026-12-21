package android.content;

import android.net.Uri;
import android.os.Bundle;
import android.os.Parcel;
import android.os.Parcelable;
import java.util.HashMap;
import java.util.Map;

/** One operation of a provider batch: insert, update, delete, assert, or call, with back-references
 *  into earlier results. Built by Builder, applied by ContentProvider.applyBatch. */
public class ContentProviderOperation implements Parcelable {
    public static final int TYPE_INSERT = 1;
    public static final int TYPE_UPDATE = 2;
    public static final int TYPE_DELETE = 3;
    public static final int TYPE_ASSERT = 4;
    public static final int TYPE_CALL = 5;

    private final int mType;
    private final Uri mUri;
    private final ContentValues mValues;
    private final String mSelection;
    private final String[] mSelectionArgs;
    private final Integer mExpectedCount;
    private final boolean mYieldAllowed;
    private final boolean mExceptionAllowed;
    private final Bundle mExtras;
    private final String mArg;
    private final HashMap<String, BackReference> mValuesBackReferences;
    private final HashMap<Integer, BackReference> mSelectionArgsBackReferences;
    private final HashMap<String, BackReference> mExtrasBackReferences;

    private ContentProviderOperation(Builder b) {
        mType = b.mType; mUri = b.mUri; mValues = b.mValues; mSelection = b.mSelection;
        mSelectionArgs = b.mSelectionArgs; mExpectedCount = b.mExpectedCount;
        mYieldAllowed = b.mYieldAllowed; mExceptionAllowed = b.mExceptionAllowed;
        mExtras = b.mExtras; mArg = b.mArg;
        mValuesBackReferences = b.mValuesBackReferences;
        mSelectionArgsBackReferences = b.mSelectionArgsBackReferences;
        mExtrasBackReferences = b.mExtrasBackReferences;
    }
    public ContentProviderOperation() { this(new Builder(TYPE_INSERT, null)); }
    public ContentProviderOperation(ContentProviderOperation from, Uri uri) {
        mType = from.mType; mUri = uri; mValues = from.mValues; mSelection = from.mSelection;
        mSelectionArgs = from.mSelectionArgs; mExpectedCount = from.mExpectedCount;
        mYieldAllowed = from.mYieldAllowed; mExceptionAllowed = from.mExceptionAllowed;
        mExtras = from.mExtras; mArg = from.mArg;
        mValuesBackReferences = from.mValuesBackReferences;
        mSelectionArgsBackReferences = from.mSelectionArgsBackReferences;
        mExtrasBackReferences = from.mExtrasBackReferences;
    }
    private ContentProviderOperation(Parcel in) {
        mType = in.readInt();
        mUri = (Uri) in.readValue(null);
        mValues = (ContentValues) in.readValue(null);
        mSelection = in.readString();
        mSelectionArgs = (String[]) in.readValue(null);
        int expected = in.readInt();
        mExpectedCount = expected < 0 ? null : expected;
        mYieldAllowed = in.readInt() != 0;
        mExceptionAllowed = in.readInt() != 0;
        mExtras = (Bundle) in.readValue(null);
        mArg = in.readString();
        mValuesBackReferences = (HashMap<String, BackReference>) in.readValue(null);
        mSelectionArgsBackReferences = (HashMap<Integer, BackReference>) in.readValue(null);
        mExtrasBackReferences = (HashMap<String, BackReference>) in.readValue(null);
    }

    public static Builder newInsert(Uri uri) { return new Builder(TYPE_INSERT, uri); }
    public static Builder newUpdate(Uri uri) { return new Builder(TYPE_UPDATE, uri); }
    public static Builder newDelete(Uri uri) { return new Builder(TYPE_DELETE, uri); }
    public static Builder newAssertQuery(Uri uri) { return new Builder(TYPE_ASSERT, uri); }
    public static Builder newCall(Uri uri, String method, String arg) {
        Builder b = new Builder(TYPE_CALL, uri);
        b.mSelection = method; b.mArg = arg;
        return b;
    }

    public int getType() { return mType; }
    public Uri getUri() { return mUri; }
    public boolean isInsert() { return mType == TYPE_INSERT; }
    public boolean isUpdate() { return mType == TYPE_UPDATE; }
    public boolean isDelete() { return mType == TYPE_DELETE; }
    public boolean isAssertQuery() { return mType == TYPE_ASSERT; }
    public boolean isCall() { return mType == TYPE_CALL; }
    public boolean isReadOperation() { return isAssertQuery(); }
    public boolean isWriteOperation() { return !isReadOperation(); }
    public boolean isYieldAllowed() { return mYieldAllowed; }
    public boolean isExceptionAllowed() { return mExceptionAllowed; }
    public static String typeToString(int type) {
        switch (type) {
            case TYPE_INSERT: return "insert";
            case TYPE_UPDATE: return "update";
            case TYPE_DELETE: return "delete";
            case TYPE_ASSERT: return "assert";
            case TYPE_CALL: return "call";
            default: return Integer.toString(type);
        }
    }

    public ContentValues resolveValueBackReferences(ContentProviderResult[] backRefs, int numBackRefs) {
        if (mValues == null && mValuesBackReferences.isEmpty()) return null;
        ContentValues values = mValues != null ? new ContentValues(mValues) : new ContentValues();
        for (Map.Entry<String, BackReference> e : mValuesBackReferences.entrySet()) {
            Object v = e.getValue().resolve(backRefs, numBackRefs);
            if (v == null) values.putNull(e.getKey());
            else if (v instanceof String) values.put(e.getKey(), (String) v);
            else if (v instanceof Number) values.put(e.getKey(), ((Number) v).longValue());
            else if (v instanceof Boolean) values.put(e.getKey(), (Boolean) v);
            else values.put(e.getKey(), v.toString());
        }
        return values;
    }
    public String[] resolveSelectionArgsBackReferences(ContentProviderResult[] backRefs, int numBackRefs) {
        if (mSelectionArgs == null && mSelectionArgsBackReferences.isEmpty()) return null;
        String[] args = mSelectionArgs != null ? mSelectionArgs.clone() : new String[0];
        for (Map.Entry<Integer, BackReference> e : mSelectionArgsBackReferences.entrySet()) {
            Object v = e.getValue().resolve(backRefs, numBackRefs);
            if (e.getKey() < args.length) args[e.getKey()] = v != null ? v.toString() : null;
        }
        return args;
    }
    public Bundle resolveExtrasBackReferences(ContentProviderResult[] backRefs, int numBackRefs) {
        if (mExtras == null && mExtrasBackReferences.isEmpty()) return null;
        Bundle extras = mExtras != null ? new Bundle(mExtras) : new Bundle();
        for (Map.Entry<String, BackReference> e : mExtrasBackReferences.entrySet()) {
            Object v = e.getValue().resolve(backRefs, numBackRefs);
            if (v instanceof String) extras.putString(e.getKey(), (String) v);
            else if (v instanceof Number) extras.putLong(e.getKey(), ((Number) v).longValue());
            else if (v instanceof Boolean) extras.putBoolean(e.getKey(), (Boolean) v);
            else if (v != null) extras.putString(e.getKey(), v.toString());
        }
        return extras;
    }

    public ContentProviderResult apply(ContentProvider provider, ContentProviderResult[] backRefs, int numBackRefs)
            throws OperationApplicationException {
        try {
            switch (mType) {
                case TYPE_INSERT: {
                    Uri uri = provider.insert(mUri, resolveValueBackReferences(backRefs, numBackRefs));
                    return new ContentProviderResult(uri);
                }
                case TYPE_UPDATE: {
                    int count = provider.update(mUri, resolveValueBackReferences(backRefs, numBackRefs),
                            mSelection, resolveSelectionArgsBackReferences(backRefs, numBackRefs));
                    if (mExpectedCount != null && count != mExpectedCount)
                        throw new OperationApplicationException("expected " + mExpectedCount + " rows updated, got " + count);
                    return new ContentProviderResult(count);
                }
                case TYPE_DELETE: {
                    int count = provider.delete(mUri, mSelection, resolveSelectionArgsBackReferences(backRefs, numBackRefs));
                    if (mExpectedCount != null && count != mExpectedCount)
                        throw new OperationApplicationException("expected " + mExpectedCount + " rows deleted, got " + count);
                    return new ContentProviderResult(count);
                }
                case TYPE_ASSERT: {
                    android.database.Cursor c = provider.query(mUri, null, mSelection,
                            resolveSelectionArgsBackReferences(backRefs, numBackRefs), null);
                    int count = 0;
                    ContentValues values = resolveValueBackReferences(backRefs, numBackRefs);
                    if (c != null) {
                        try {
                            count = c.getCount();
                            if (values != null && values.size() > 0) {
                                if (!c.moveToFirst()) throw new OperationApplicationException("assert query found no row");
                                for (String key : values.keySet()) {
                                    int idx = c.getColumnIndex(key);
                                    if (idx < 0) throw new OperationApplicationException("assert query: no column " + key);
                                    String actual = c.getString(idx);
                                    String expected = values.getAsString(key);
                                    if (expected == null ? actual != null : !expected.equals(actual))
                                        throw new OperationApplicationException("assert query: " + key + " expected " + expected + " got " + actual);
                                }
                            }
                        } finally { c.close(); }
                    }
                    if (mExpectedCount != null && count != mExpectedCount)
                        throw new OperationApplicationException("expected " + mExpectedCount + " rows, got " + count);
                    return new ContentProviderResult(count);
                }
                case TYPE_CALL: {
                    Bundle extras = provider.call(mUri != null ? mUri.getAuthority() : null, mSelection, mArg,
                            resolveExtrasBackReferences(backRefs, numBackRefs));
                    return new ContentProviderResult(extras);
                }
                default:
                    throw new OperationApplicationException("unknown operation type " + mType);
            }
        } catch (OperationApplicationException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new OperationApplicationException(e.toString());
        }
    }

    public int describeContents() { return 0; }
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(mType);
        dest.writeValue(mUri);
        dest.writeValue(mValues);
        dest.writeString(mSelection);
        dest.writeValue(mSelectionArgs);
        dest.writeInt(mExpectedCount != null ? mExpectedCount : -1);
        dest.writeInt(mYieldAllowed ? 1 : 0);
        dest.writeInt(mExceptionAllowed ? 1 : 0);
        dest.writeValue(mExtras);
        dest.writeString(mArg);
        dest.writeValue(mValuesBackReferences);
        dest.writeValue(mSelectionArgsBackReferences);
        dest.writeValue(mExtrasBackReferences);
    }
    public static final Parcelable.Creator<ContentProviderOperation> CREATOR = new Parcelable.Creator<ContentProviderOperation>() {
        public ContentProviderOperation createFromParcel(Parcel in) { return new ContentProviderOperation(in); }
        public ContentProviderOperation[] newArray(int size) { return new ContentProviderOperation[size]; }
    };

    public static class BackReference implements Parcelable {
        final int mFromIndex;
        final String mFromKey;
        public BackReference(int fromIndex, String fromKey) { mFromIndex = fromIndex; mFromKey = fromKey; }
        public BackReference(Parcel in) { mFromIndex = in.readInt(); mFromKey = in.readString(); }
        BackReference() { this(0, null); }
        public Object resolve(ContentProviderResult[] backRefs, int numBackRefs) {
            if (mFromIndex < 0 || mFromIndex >= numBackRefs)
                throw new IllegalArgumentException("back reference index " + mFromIndex + " out of range");
            ContentProviderResult r = backRefs[mFromIndex];
            if (r == null) return null;
            if (mFromKey == null) {
                if (r.uri != null) {
                    String id = r.uri.getLastPathSegment();
                    try { return Long.valueOf(id); } catch (NumberFormatException e) { return r.uri.toString(); }
                }
                return r.count;
            }
            return r.extras != null ? r.extras.get(mFromKey) : null;
        }
        public int describeContents() { return 0; }
        public void writeToParcel(Parcel dest, int flags) { dest.writeInt(mFromIndex); dest.writeString(mFromKey); }
        public static final Parcelable.Creator<BackReference> CREATOR = new Parcelable.Creator<BackReference>() {
            public BackReference createFromParcel(Parcel in) { return new BackReference(in); }
            public BackReference[] newArray(int size) { return new BackReference[size]; }
        };
    }

    public static class Builder {
        final int mType;
        final Uri mUri;
        ContentValues mValues;
        String mSelection;
        String[] mSelectionArgs;
        Integer mExpectedCount;
        boolean mYieldAllowed;
        boolean mExceptionAllowed;
        Bundle mExtras;
        String mArg;
        final HashMap<String, BackReference> mValuesBackReferences = new HashMap<>();
        final HashMap<Integer, BackReference> mSelectionArgsBackReferences = new HashMap<>();
        final HashMap<String, BackReference> mExtrasBackReferences = new HashMap<>();

        protected Builder() { mType = TYPE_INSERT; mUri = null; }
        Builder(int type, Uri uri) { mType = type; mUri = uri; }

        public ContentProviderOperation build() { return new ContentProviderOperation(this); }
        public Builder withValue(String key, Object value) {
            if (mValues == null) mValues = new ContentValues();
            if (value == null) mValues.putNull(key);
            else if (value instanceof String) mValues.put(key, (String) value);
            else if (value instanceof Long) mValues.put(key, (Long) value);
            else if (value instanceof Integer) mValues.put(key, (Integer) value);
            else if (value instanceof Short) mValues.put(key, (Short) value);
            else if (value instanceof Byte) mValues.put(key, (Byte) value);
            else if (value instanceof Double) mValues.put(key, (Double) value);
            else if (value instanceof Float) mValues.put(key, (Float) value);
            else if (value instanceof Boolean) mValues.put(key, (Boolean) value);
            else if (value instanceof byte[]) mValues.put(key, (byte[]) value);
            else throw new IllegalArgumentException("unsupported value type " + value.getClass());
            return this;
        }
        public Builder withValues(ContentValues values) {
            if (mValues == null) mValues = new ContentValues();
            if (values != null) mValues.putAll(values);
            return this;
        }
        public Builder withValueBackReference(String key, int fromIndex) { return withValueBackReference(key, fromIndex, null); }
        public Builder withValueBackReference(String key, int fromIndex, String fromKey) {
            mValuesBackReferences.put(key, new BackReference(fromIndex, fromKey));
            return this;
        }
        public Builder withValueBackReferences(ContentValues backReferences) {
            if (backReferences != null) {
                for (String key : backReferences.keySet()) {
                    Integer idx = backReferences.getAsInteger(key);
                    if (idx != null) mValuesBackReferences.put(key, new BackReference(idx, null));
                }
            }
            return this;
        }
        public Builder withSelection(String selection, String[] selectionArgs) {
            mSelection = selection; mSelectionArgs = selectionArgs;
            return this;
        }
        public Builder withSelectionBackReference(int selectionArgIndex, int fromIndex) {
            return withSelectionBackReference(selectionArgIndex, fromIndex, null);
        }
        public Builder withSelectionBackReference(int selectionArgIndex, int fromIndex, String fromKey) {
            mSelectionArgsBackReferences.put(selectionArgIndex, new BackReference(fromIndex, fromKey));
            return this;
        }
        public Builder withExpectedCount(int count) { mExpectedCount = count; return this; }
        public Builder withYieldAllowed(boolean yieldAllowed) { mYieldAllowed = yieldAllowed; return this; }
        public Builder withExceptionAllowed(boolean exceptionAllowed) { mExceptionAllowed = exceptionAllowed; return this; }
        public Builder withFailureAllowed(boolean failureAllowed) { mExceptionAllowed = failureAllowed; return this; }
        public Builder withExtras(Bundle extras) { mExtras = extras; return this; }
        public Builder withExtra(String key, Object value) {
            if (mExtras == null) mExtras = new Bundle();
            if (value instanceof String) mExtras.putString(key, (String) value);
            else if (value instanceof Number) mExtras.putLong(key, ((Number) value).longValue());
            else if (value instanceof Boolean) mExtras.putBoolean(key, (Boolean) value);
            else if (value != null) mExtras.putString(key, value.toString());
            return this;
        }
        public Builder withExtraBackReference(String key, int fromIndex) { return withExtraBackReference(key, fromIndex, null); }
        public Builder withExtraBackReference(String key, int fromIndex, String fromKey) {
            mExtrasBackReferences.put(key, new BackReference(fromIndex, fromKey));
            return this;
        }
    }
}
