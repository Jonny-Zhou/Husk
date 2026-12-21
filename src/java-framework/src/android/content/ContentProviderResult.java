package android.content;

import android.net.Uri;
import android.os.Bundle;
import android.os.Parcel;
import android.os.Parcelable;

/** The result of one ContentProviderOperation: an inserted Uri, a row count, call extras, or the
 *  exception the operation failed with when failures were allowed. */
public class ContentProviderResult implements Parcelable {
    public final Uri uri;
    public final Integer count;
    public final Bundle extras;
    public final Throwable exception;

    public ContentProviderResult(Uri uri) { this.uri = uri; this.count = null; this.extras = null; this.exception = null; }
    public ContentProviderResult(int count) { this.uri = null; this.count = count; this.extras = null; this.exception = null; }
    public ContentProviderResult(Bundle extras) { this.uri = null; this.count = null; this.extras = extras; this.exception = null; }
    public ContentProviderResult(Throwable exception) { this.uri = null; this.count = null; this.extras = null; this.exception = exception; }
    public ContentProviderResult(Uri uri, Integer count, Bundle extras, Throwable exception) {
        this.uri = uri; this.count = count; this.extras = extras; this.exception = exception;
    }
    public ContentProviderResult(ContentProviderResult from, int newCount) {
        this.uri = from.uri; this.count = newCount; this.extras = from.extras; this.exception = from.exception;
    }
    public ContentProviderResult() { this.uri = null; this.count = null; this.extras = null; this.exception = null; }
    public ContentProviderResult(Parcel in) {
        uri = (Uri) in.readValue(null);
        int c = in.readInt();
        count = c < 0 ? null : c;
        extras = (Bundle) in.readValue(null);
        String exClass = in.readString();
        String exMsg = in.readString();
        exception = exClass == null ? null : new OperationApplicationException(exMsg != null ? exMsg : exClass);
    }

    @Override public String toString() {
        StringBuilder b = new StringBuilder("ContentProviderResult(");
        if (uri != null) b.append("uri=").append(uri);
        if (count != null) b.append("count=").append(count);
        if (extras != null) b.append("extras=").append(extras);
        if (exception != null) b.append("exception=").append(exception);
        return b.append(')').toString();
    }

    public int describeContents() { return 0; }
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeValue(uri);
        dest.writeInt(count != null ? count : -1);
        dest.writeValue(extras);
        dest.writeString(exception != null ? exception.getClass().getName() : null);
        dest.writeString(exception != null ? exception.getMessage() : null);
    }
    public static final Parcelable.Creator<ContentProviderResult> CREATOR = new Parcelable.Creator<ContentProviderResult>() {
        public ContentProviderResult createFromParcel(Parcel in) { return new ContentProviderResult(in); }
        public ContentProviderResult[] newArray(int size) { return new ContentProviderResult[size]; }
    };
}
