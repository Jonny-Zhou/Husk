package android.media;

import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcel;
import android.os.Parcelable;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Media metadata as a typed key-value map, built with Builder. Values keep
 * their type: getString/getText read text values, getLong reads longs (0
 * when absent), getBitmap and getRating read their object types. Putting a
 * null value removes the key, as on Android.
 */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public final class MediaMetadata implements Parcelable {
    public static final String METADATA_KEY_TITLE = "android.media.metadata.TITLE";
    public static final String METADATA_KEY_ARTIST = "android.media.metadata.ARTIST";
    public static final String METADATA_KEY_ALBUM = "android.media.metadata.ALBUM";
    public static final String METADATA_KEY_ALBUM_ARTIST = "android.media.metadata.ALBUM_ARTIST";
    public static final String METADATA_KEY_COMPOSER = "android.media.metadata.COMPOSER";
    public static final String METADATA_KEY_AUTHOR = "android.media.metadata.AUTHOR";
    public static final String METADATA_KEY_WRITER = "android.media.metadata.WRITER";
    public static final String METADATA_KEY_GENRE = "android.media.metadata.GENRE";
    public static final String METADATA_KEY_DATE = "android.media.metadata.DATE";
    public static final String METADATA_KEY_YEAR = "android.media.metadata.YEAR";
    public static final String METADATA_KEY_TRACK_NUMBER = "android.media.metadata.TRACK_NUMBER";
    public static final String METADATA_KEY_DISC_NUMBER = "android.media.metadata.DISC_NUMBER";
    public static final String METADATA_KEY_NUM_TRACKS = "android.media.metadata.NUM_TRACKS";
    public static final String METADATA_KEY_COMPILATION = "android.media.metadata.COMPILATION";
    public static final String METADATA_KEY_DURATION = "android.media.metadata.DURATION";
    public static final String METADATA_KEY_MEDIA_ID = "android.media.metadata.MEDIA_ID";
    public static final String METADATA_KEY_MEDIA_URI = "android.media.metadata.MEDIA_URI";
    public static final String METADATA_KEY_BT_FOLDER_TYPE = "android.media.metadata.BT_FOLDER_TYPE";
    public static final String METADATA_KEY_DISPLAY_TITLE = "android.media.metadata.DISPLAY_TITLE";
    public static final String METADATA_KEY_DISPLAY_SUBTITLE = "android.media.metadata.DISPLAY_SUBTITLE";
    public static final String METADATA_KEY_DISPLAY_DESCRIPTION = "android.media.metadata.DISPLAY_DESCRIPTION";
    public static final String METADATA_KEY_DISPLAY_ICON = "android.media.metadata.DISPLAY_ICON";
    public static final String METADATA_KEY_DISPLAY_ICON_URI = "android.media.metadata.DISPLAY_ICON_URI";
    public static final String METADATA_KEY_ART = "android.media.metadata.ART";
    public static final String METADATA_KEY_ART_URI = "android.media.metadata.ART_URI";
    public static final String METADATA_KEY_ALBUM_ART = "android.media.metadata.ALBUM_ART";
    public static final String METADATA_KEY_ALBUM_ART_URI = "android.media.metadata.ALBUM_ART_URI";
    public static final String METADATA_KEY_RATING = "android.media.metadata.RATING";
    public static final String METADATA_KEY_USER_RATING = "android.media.metadata.USER_RATING";

    private static final int TYPE_STRING = 0;
    private static final int TYPE_LONG = 1;
    private static final int TYPE_BITMAP = 2;
    private static final int TYPE_RATING = 3;

    private final HashMap<String, Object> mMap;
    private final int mBitmapDimensionLimit;

    protected MediaMetadata() { this(new HashMap<>(), 0); }

    private MediaMetadata(HashMap<String, Object> map, int bitmapDimensionLimit) {
        mMap = map;
        mBitmapDimensionLimit = bitmapDimensionLimit;
    }

    private MediaMetadata(Parcel in) {
        mMap = new HashMap<>();
        mBitmapDimensionLimit = in.readInt();
        int count = in.readInt();
        for (int i = 0; i < count; i++) {
            String key = in.readString();
            int type = in.readInt();
            Object value;
            switch (type) {
                case TYPE_LONG: value = in.readLong(); break;
                case TYPE_BITMAP: value = in.readParcelable(Bitmap.class.getClassLoader()); break;
                case TYPE_RATING: value = in.readParcelable(Rating.class.getClassLoader()); break;
                default: value = in.readString(); break;
            }
            if (key != null && value != null) mMap.put(key, value);
        }
    }

    public static final Creator<MediaMetadata> CREATOR = new Creator<MediaMetadata>() {
        @Override public MediaMetadata createFromParcel(Parcel in) { return new MediaMetadata(in); }
        @Override public MediaMetadata[] newArray(int size) { return new MediaMetadata[size]; }
    };

    @Override public int describeContents() { return 0; }

    @Override public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(mBitmapDimensionLimit);
        dest.writeInt(mMap.size());
        for (Map.Entry<String, Object> e : mMap.entrySet()) {
            dest.writeString(e.getKey());
            Object v = e.getValue();
            if (v instanceof Long) {
                dest.writeInt(TYPE_LONG);
                dest.writeLong((Long) v);
            } else if (v instanceof Bitmap) {
                dest.writeInt(TYPE_BITMAP);
                dest.writeParcelable((Bitmap) v, flags);
            } else if (v instanceof Rating) {
                dest.writeInt(TYPE_RATING);
                dest.writeParcelable((Rating) v, flags);
            } else {
                dest.writeInt(TYPE_STRING);
                dest.writeString(v != null ? v.toString() : null);
            }
        }
    }

    // ------------------------------------------------------------------ accessors

    public boolean containsKey(String key) { return mMap.containsKey(key); }

    public int size() { return mMap.size(); }

    public Set<String> keySet() { return new HashSet<>(mMap.keySet()); }

    public String getString(String key) {
        Object v = mMap.get(key);
        if (v instanceof String) return (String) v;
        if (v instanceof CharSequence) return v.toString();
        return null;
    }

    public CharSequence getText(String key) {
        Object v = mMap.get(key);
        return v instanceof CharSequence ? (CharSequence) v : null;
    }

    public long getLong(String key) {
        Object v = mMap.get(key);
        return v instanceof Number ? ((Number) v).longValue() : 0L;
    }

    public Bitmap getBitmap(String key) {
        Object v = mMap.get(key);
        return v instanceof Bitmap ? (Bitmap) v : null;
    }

    public Rating getRating(String key) {
        Object v = mMap.get(key);
        return v instanceof Rating ? (Rating) v : null;
    }

    public int getBitmapDimensionLimit() { return mBitmapDimensionLimit; }

    // ------------------------------------------------------------------ description

    private static Uri parseUri(String s) {
        if (s == null) return null;
        try { return Uri.parse(s); } catch (Throwable t) { return null; }
    }

    public MediaDescription getDescription() {
        MediaDescription.Builder builder = new MediaDescription.Builder();
        builder.setMediaId(getString(METADATA_KEY_MEDIA_ID));
        CharSequence title = getText(METADATA_KEY_DISPLAY_TITLE);
        if (title == null) title = getText(METADATA_KEY_TITLE);
        builder.setTitle(title);
        CharSequence subtitle = getText(METADATA_KEY_DISPLAY_SUBTITLE);
        if (subtitle == null) subtitle = getText(METADATA_KEY_ARTIST);
        builder.setSubtitle(subtitle);
        CharSequence description = getText(METADATA_KEY_DISPLAY_DESCRIPTION);
        if (description == null) description = getText(METADATA_KEY_ALBUM);
        builder.setDescription(description);
        Bitmap icon = getBitmap(METADATA_KEY_DISPLAY_ICON);
        if (icon == null) icon = getBitmap(METADATA_KEY_ART);
        if (icon == null) icon = getBitmap(METADATA_KEY_ALBUM_ART);
        builder.setIconBitmap(icon);
        Uri iconUri = parseUri(getString(METADATA_KEY_DISPLAY_ICON_URI));
        if (iconUri == null) iconUri = parseUri(getString(METADATA_KEY_ART_URI));
        if (iconUri == null) iconUri = parseUri(getString(METADATA_KEY_ALBUM_ART_URI));
        builder.setIconUri(iconUri);
        builder.setMediaUri(parseUri(getString(METADATA_KEY_MEDIA_URI)));
        Bundle extras = new Bundle();
        for (Map.Entry<String, Object> e : mMap.entrySet()) {
            Object v = e.getValue();
            if (v instanceof String) extras.putString(e.getKey(), (String) v);
            else if (v instanceof CharSequence) extras.putCharSequence(e.getKey(), (CharSequence) v);
            else if (v instanceof Long) extras.putLong(e.getKey(), (Long) v);
            else if (v instanceof Parcelable) extras.putParcelable(e.getKey(), (Parcelable) v);
        }
        builder.setExtras(extras);
        return builder.build();
    }

    public String getDescriptionString() {
        MediaDescription d = getDescription();
        return d.getTitle() + ", " + d.getSubtitle() + ", " + d.getDescription();
    }

    // ------------------------------------------------------------------ legacy editor keys

    public static String getKeyFromMetadataEditorKey(int key) {
        switch (key) {
            case MediaMetadataEditor.BITMAP_KEY_ARTWORK: return METADATA_KEY_ALBUM_ART;
            case MediaMetadataEditor.RATING_KEY_BY_OTHERS: return METADATA_KEY_RATING;
            case MediaMetadataEditor.RATING_KEY_BY_USER: return METADATA_KEY_USER_RATING;
            case MediaMetadataRetriever.METADATA_KEY_ALBUM: return METADATA_KEY_ALBUM;
            case MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST: return METADATA_KEY_ALBUM_ARTIST;
            case MediaMetadataRetriever.METADATA_KEY_ARTIST: return METADATA_KEY_ARTIST;
            case MediaMetadataRetriever.METADATA_KEY_AUTHOR: return METADATA_KEY_AUTHOR;
            case MediaMetadataRetriever.METADATA_KEY_COMPILATION: return METADATA_KEY_COMPILATION;
            case MediaMetadataRetriever.METADATA_KEY_COMPOSER: return METADATA_KEY_COMPOSER;
            case MediaMetadataRetriever.METADATA_KEY_DATE: return METADATA_KEY_DATE;
            case MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER: return METADATA_KEY_DISC_NUMBER;
            case MediaMetadataRetriever.METADATA_KEY_DURATION: return METADATA_KEY_DURATION;
            case MediaMetadataRetriever.METADATA_KEY_GENRE: return METADATA_KEY_GENRE;
            case MediaMetadataRetriever.METADATA_KEY_NUM_TRACKS: return METADATA_KEY_NUM_TRACKS;
            case MediaMetadataRetriever.METADATA_KEY_TITLE: return METADATA_KEY_TITLE;
            case MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER: return METADATA_KEY_TRACK_NUMBER;
            case MediaMetadataRetriever.METADATA_KEY_WRITER: return METADATA_KEY_WRITER;
            case MediaMetadataRetriever.METADATA_KEY_YEAR: return METADATA_KEY_YEAR;
            default: return null;
        }
    }

    @Override public String toString() {
        StringBuilder sb = new StringBuilder("MediaMetadata[");
        boolean first = true;
        for (Map.Entry<String, Object> e : mMap.entrySet()) {
            if (!first) sb.append(", ");
            first = false;
            sb.append(e.getKey()).append('=');
            Object v = e.getValue();
            sb.append(v instanceof Bitmap ? "bitmap" : v);
        }
        return sb.append(']').toString();
    }

    // ------------------------------------------------------------------ builder

    public static final class Builder {
        private final HashMap<String, Object> mMap = new HashMap<>();
        private int mBitmapDimensionLimit;

        public Builder() {}

        public Builder(MediaMetadata metadata) {
            if (metadata != null) {
                mMap.putAll(metadata.mMap);
                mBitmapDimensionLimit = metadata.mBitmapDimensionLimit;
            }
        }

        public Builder putString(String key, String value) {
            if (key == null) throw new NullPointerException("key is null");
            if (value == null) mMap.remove(key); else mMap.put(key, value);
            return this;
        }

        public Builder putText(String key, CharSequence value) {
            if (key == null) throw new NullPointerException("key is null");
            if (value == null) mMap.remove(key); else mMap.put(key, value);
            return this;
        }

        public Builder putLong(String key, long value) {
            if (key == null) throw new NullPointerException("key is null");
            mMap.put(key, value);
            return this;
        }

        public Builder putRating(String key, Rating value) {
            if (key == null) throw new NullPointerException("key is null");
            if (value == null) mMap.remove(key); else mMap.put(key, value);
            return this;
        }

        public Builder putBitmap(String key, Bitmap bitmap) {
            if (key == null) throw new NullPointerException("key is null");
            if (bitmap == null) { mMap.remove(key); return this; }
            Bitmap value = bitmap;
            if (mBitmapDimensionLimit > 0) {
                int w = bitmap.getWidth(), h = bitmap.getHeight();
                int max = Math.max(w, h);
                if (max > mBitmapDimensionLimit) {
                    double scale = (double) mBitmapDimensionLimit / max;
                    Bitmap scaled = Bitmap.createScaledBitmap(bitmap,
                            Math.max(1, (int) Math.round(w * scale)),
                            Math.max(1, (int) Math.round(h * scale)), true);
                    if (scaled != null) value = scaled;
                }
            }
            mMap.put(key, value);
            return this;
        }

        public Builder setBitmapDimensionLimit(int bitmapDimensionLimit) {
            mBitmapDimensionLimit = bitmapDimensionLimit;
            return this;
        }

        public MediaMetadata build() {
            return new MediaMetadata(new HashMap<>(mMap), mBitmapDimensionLimit);
        }
    }
}
