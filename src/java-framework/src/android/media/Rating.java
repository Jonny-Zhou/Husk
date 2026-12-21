package android.media;

import android.os.Parcel;
import android.os.Parcelable;

/** A rating value in one of the supported styles; plain value object. */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public final class Rating implements Parcelable {
    public static final int RATING_NONE = 0;
    public static final int RATING_HEART = 1;
    public static final int RATING_THUMB_UP_DOWN = 2;
    public static final int RATING_3_STARS = 3;
    public static final int RATING_4_STARS = 4;
    public static final int RATING_5_STARS = 5;
    public static final int RATING_PERCENTAGE = 6;

    private final int mRatingStyle;
    private final float mRatingValue;

    private Rating(int ratingStyle, float ratingValue) {
        mRatingStyle = ratingStyle;
        mRatingValue = ratingValue;
    }

    protected Rating() { this(RATING_NONE, -1f); }

    private Rating(Parcel in) {
        mRatingStyle = in.readInt();
        mRatingValue = in.readFloat();
    }

    public static final Creator<Rating> CREATOR = new Creator<Rating>() {
        @Override public Rating createFromParcel(Parcel in) { return new Rating(in); }
        @Override public Rating[] newArray(int size) { return new Rating[size]; }
    };

    @Override public int describeContents() { return 0; }

    @Override public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(mRatingStyle);
        dest.writeFloat(mRatingValue);
    }

    public static Rating newUnratedRating(int ratingStyle) {
        if (ratingStyle < RATING_NONE || ratingStyle > RATING_PERCENTAGE)
            throw new IllegalArgumentException("Invalid rating style: " + ratingStyle);
        return new Rating(ratingStyle, -1f);
    }

    public static Rating newHeartRating(boolean hasHeart) {
        return new Rating(RATING_HEART, hasHeart ? 1f : 0f);
    }

    public static Rating newThumbRating(boolean thumbIsUp) {
        return new Rating(RATING_THUMB_UP_DOWN, thumbIsUp ? 1f : 0f);
    }

    public static Rating newStarRating(int ratingStyle, float starRating) {
        if (ratingStyle != RATING_3_STARS && ratingStyle != RATING_4_STARS && ratingStyle != RATING_5_STARS)
            throw new IllegalArgumentException("Invalid rating style: " + ratingStyle);
        int max = ratingStyle == RATING_3_STARS ? 3 : ratingStyle == RATING_4_STARS ? 4 : 5;
        if (starRating < 0f || starRating > max)
            throw new IllegalArgumentException("Invalid star rating: " + starRating);
        return new Rating(ratingStyle, starRating);
    }

    public static Rating newPercentageRating(float percentRating) {
        if (percentRating < 0f || percentRating > 100f)
            throw new IllegalArgumentException("Invalid percentage rating: " + percentRating);
        return new Rating(RATING_PERCENTAGE, percentRating);
    }

    public int getRatingStyle() { return mRatingStyle; }

    public boolean isRated() { return mRatingStyle != RATING_NONE && mRatingValue >= 0f; }

    public boolean hasHeart() {
        if (mRatingStyle != RATING_HEART) throw new IllegalStateException("Rating style is not heart");
        return mRatingValue == 1f;
    }

    public boolean isThumbUp() {
        if (mRatingStyle != RATING_THUMB_UP_DOWN) throw new IllegalStateException("Rating style is not thumb");
        return mRatingValue == 1f;
    }

    public float getStarRating() {
        if (mRatingStyle != RATING_3_STARS && mRatingStyle != RATING_4_STARS && mRatingStyle != RATING_5_STARS)
            throw new IllegalStateException("Rating style is not stars");
        return mRatingValue;
    }

    public float getPercentRating() {
        if (mRatingStyle != RATING_PERCENTAGE) throw new IllegalStateException("Rating style is not percentage");
        return mRatingValue;
    }

    @Override public String toString() {
        return "Rating[style=" + mRatingStyle + " value=" + mRatingValue + "]";
    }
}
