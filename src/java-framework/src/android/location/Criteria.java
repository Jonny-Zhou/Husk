package android.location;

import android.os.Parcel;
import android.os.Parcelable;

/** Requirements for choosing a location provider; plain value object. */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public class Criteria implements Parcelable {
    public static final int NO_REQUIREMENT = 0;
    public static final int ACCURACY_LOW = 1;
    public static final int ACCURACY_MEDIUM = 2;
    public static final int ACCURACY_HIGH = 3;
    public static final int ACCURACY_FINE = 1;
    public static final int ACCURACY_COARSE = 2;
    public static final int POWER_LOW = 1;
    public static final int POWER_MEDIUM = 2;
    public static final int POWER_HIGH = 3;

    private int mHorizontalAccuracy = NO_REQUIREMENT;
    private int mVerticalAccuracy = NO_REQUIREMENT;
    private int mSpeedAccuracy = NO_REQUIREMENT;
    private int mBearingAccuracy = NO_REQUIREMENT;
    private int mPowerRequirement = NO_REQUIREMENT;
    private boolean mAltitudeRequired;
    private boolean mSpeedRequired;
    private boolean mBearingRequired;
    private boolean mCostAllowed = true;

    public Criteria() {}

    public Criteria(Criteria criteria) {
        if (criteria == null) return;
        mHorizontalAccuracy = criteria.mHorizontalAccuracy;
        mVerticalAccuracy = criteria.mVerticalAccuracy;
        mSpeedAccuracy = criteria.mSpeedAccuracy;
        mBearingAccuracy = criteria.mBearingAccuracy;
        mPowerRequirement = criteria.mPowerRequirement;
        mAltitudeRequired = criteria.mAltitudeRequired;
        mSpeedRequired = criteria.mSpeedRequired;
        mBearingRequired = criteria.mBearingRequired;
        mCostAllowed = criteria.mCostAllowed;
    }

    private Criteria(Parcel in) {
        mHorizontalAccuracy = in.readInt();
        mVerticalAccuracy = in.readInt();
        mSpeedAccuracy = in.readInt();
        mBearingAccuracy = in.readInt();
        mPowerRequirement = in.readInt();
        mAltitudeRequired = in.readBoolean();
        mSpeedRequired = in.readBoolean();
        mBearingRequired = in.readBoolean();
        mCostAllowed = in.readBoolean();
    }

    public static final Creator<Criteria> CREATOR = new Creator<Criteria>() {
        @Override public Criteria createFromParcel(Parcel in) { return new Criteria(in); }
        @Override public Criteria[] newArray(int size) { return new Criteria[size]; }
    };

    @Override public int describeContents() { return 0; }

    @Override public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(mHorizontalAccuracy);
        dest.writeInt(mVerticalAccuracy);
        dest.writeInt(mSpeedAccuracy);
        dest.writeInt(mBearingAccuracy);
        dest.writeInt(mPowerRequirement);
        dest.writeBoolean(mAltitudeRequired);
        dest.writeBoolean(mSpeedRequired);
        dest.writeBoolean(mBearingRequired);
        dest.writeBoolean(mCostAllowed);
    }

    /** Legacy accuracy values translate to horizontal accuracy, as in AOSP. */
    public void setAccuracy(int accuracy) {
        if (accuracy == ACCURACY_FINE) mHorizontalAccuracy = ACCURACY_HIGH;
        else if (accuracy == ACCURACY_COARSE) mHorizontalAccuracy = ACCURACY_LOW;
        else mHorizontalAccuracy = NO_REQUIREMENT;
    }
    public int getAccuracy() {
        if (mHorizontalAccuracy == ACCURACY_HIGH) return ACCURACY_FINE;
        if (mHorizontalAccuracy == ACCURACY_LOW) return ACCURACY_COARSE;
        return NO_REQUIREMENT;
    }

    public void setHorizontalAccuracy(int accuracy) {
        if (accuracy < NO_REQUIREMENT || accuracy > ACCURACY_HIGH)
            throw new IllegalArgumentException("horizontalAccuracy=" + accuracy);
        mHorizontalAccuracy = accuracy;
    }
    public int getHorizontalAccuracy() { return mHorizontalAccuracy; }

    public void setVerticalAccuracy(int accuracy) {
        if (accuracy < NO_REQUIREMENT || accuracy > ACCURACY_HIGH)
            throw new IllegalArgumentException("verticalAccuracy=" + accuracy);
        mVerticalAccuracy = accuracy;
    }
    public int getVerticalAccuracy() { return mVerticalAccuracy; }

    public void setSpeedAccuracy(int accuracy) {
        if (accuracy < NO_REQUIREMENT || accuracy > ACCURACY_HIGH)
            throw new IllegalArgumentException("speedAccuracy=" + accuracy);
        mSpeedAccuracy = accuracy;
    }
    public int getSpeedAccuracy() { return mSpeedAccuracy; }

    public void setBearingAccuracy(int accuracy) {
        if (accuracy < NO_REQUIREMENT || accuracy > ACCURACY_HIGH)
            throw new IllegalArgumentException("bearingAccuracy=" + accuracy);
        mBearingAccuracy = accuracy;
    }
    public int getBearingAccuracy() { return mBearingAccuracy; }

    public void setPowerRequirement(int level) {
        if (level < NO_REQUIREMENT || level > POWER_HIGH)
            throw new IllegalArgumentException("powerRequirement=" + level);
        mPowerRequirement = level;
    }
    public int getPowerRequirement() { return mPowerRequirement; }

    public void setAltitudeRequired(boolean altitudeRequired) { mAltitudeRequired = altitudeRequired; }
    public boolean isAltitudeRequired() { return mAltitudeRequired; }

    public void setSpeedRequired(boolean speedRequired) { mSpeedRequired = speedRequired; }
    public boolean isSpeedRequired() { return mSpeedRequired; }

    public void setBearingRequired(boolean bearingRequired) { mBearingRequired = bearingRequired; }
    public boolean isBearingRequired() { return mBearingRequired; }

    public void setCostAllowed(boolean costAllowed) { mCostAllowed = costAllowed; }
    public boolean isCostAllowed() { return mCostAllowed; }

    @Override public String toString() {
        return "Criteria[hAcc=" + mHorizontalAccuracy + " vAcc=" + mVerticalAccuracy
                + " sAcc=" + mSpeedAccuracy + " bAcc=" + mBearingAccuracy
                + " power=" + mPowerRequirement + " altReq=" + mAltitudeRequired
                + " speedReq=" + mSpeedRequired + " bearingReq=" + mBearingRequired
                + " cost=" + mCostAllowed + "]";
    }
}
