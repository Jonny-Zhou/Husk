package android.location.provider;

import android.os.Parcel;
import android.os.Parcelable;

/** The static capabilities of a location provider; plain value object. */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public final class ProviderProperties implements Parcelable {
    public static final int ACCURACY_FINE = 1;
    public static final int ACCURACY_COARSE = 2;
    public static final int POWER_USAGE_LOW = 1;
    public static final int POWER_USAGE_MEDIUM = 2;
    public static final int POWER_USAGE_HIGH = 3;

    private final boolean mHasSatelliteRequirement;
    private final boolean mHasNetworkRequirement;
    private final boolean mHasCellRequirement;
    private final boolean mHasMonetaryCost;
    private final boolean mHasAltitudeSupport;
    private final boolean mHasSpeedSupport;
    private final boolean mHasBearingSupport;
    private final int mPowerUsage;
    private final int mAccuracy;

    private ProviderProperties(boolean satellite, boolean network, boolean cell, boolean cost,
                               boolean altitude, boolean speed, boolean bearing, int powerUsage, int accuracy) {
        mHasSatelliteRequirement = satellite;
        mHasNetworkRequirement = network;
        mHasCellRequirement = cell;
        mHasMonetaryCost = cost;
        mHasAltitudeSupport = altitude;
        mHasSpeedSupport = speed;
        mHasBearingSupport = bearing;
        mPowerUsage = powerUsage;
        mAccuracy = accuracy;
    }

    protected ProviderProperties() {
        this(false, false, false, false, false, false, false, POWER_USAGE_LOW, ACCURACY_COARSE);
    }

    private ProviderProperties(Parcel in) {
        mHasSatelliteRequirement = in.readBoolean();
        mHasNetworkRequirement = in.readBoolean();
        mHasCellRequirement = in.readBoolean();
        mHasMonetaryCost = in.readBoolean();
        mHasAltitudeSupport = in.readBoolean();
        mHasSpeedSupport = in.readBoolean();
        mHasBearingSupport = in.readBoolean();
        mPowerUsage = in.readInt();
        mAccuracy = in.readInt();
    }

    public static final Creator<ProviderProperties> CREATOR = new Creator<ProviderProperties>() {
        @Override public ProviderProperties createFromParcel(Parcel in) { return new ProviderProperties(in); }
        @Override public ProviderProperties[] newArray(int size) { return new ProviderProperties[size]; }
    };

    @Override public int describeContents() { return 0; }

    @Override public void writeToParcel(Parcel dest, int flags) {
        dest.writeBoolean(mHasSatelliteRequirement);
        dest.writeBoolean(mHasNetworkRequirement);
        dest.writeBoolean(mHasCellRequirement);
        dest.writeBoolean(mHasMonetaryCost);
        dest.writeBoolean(mHasAltitudeSupport);
        dest.writeBoolean(mHasSpeedSupport);
        dest.writeBoolean(mHasBearingSupport);
        dest.writeInt(mPowerUsage);
        dest.writeInt(mAccuracy);
    }

    public boolean hasSatelliteRequirement() { return mHasSatelliteRequirement; }
    public boolean hasNetworkRequirement() { return mHasNetworkRequirement; }
    public boolean hasCellRequirement() { return mHasCellRequirement; }
    public boolean hasMonetaryCost() { return mHasMonetaryCost; }
    public boolean hasAltitudeSupport() { return mHasAltitudeSupport; }
    public boolean hasSpeedSupport() { return mHasSpeedSupport; }
    public boolean hasBearingSupport() { return mHasBearingSupport; }
    public int getPowerUsage() { return mPowerUsage; }
    public int getAccuracy() { return mAccuracy; }

    @Override public String toString() {
        return "ProviderProperties[satellite=" + mHasSatelliteRequirement + " network=" + mHasNetworkRequirement
                + " cell=" + mHasCellRequirement + " cost=" + mHasMonetaryCost
                + " altitude=" + mHasAltitudeSupport + " speed=" + mHasSpeedSupport
                + " bearing=" + mHasBearingSupport + " power=" + mPowerUsage + " accuracy=" + mAccuracy + "]";
    }

    public static final class Builder {
        private boolean mSatellite, mNetwork, mCell, mCost, mAltitude, mSpeed, mBearing;
        private int mPowerUsage = POWER_USAGE_LOW;
        private int mAccuracy = ACCURACY_COARSE;

        public Builder() {}

        public Builder(ProviderProperties properties) {
            if (properties == null) return;
            mSatellite = properties.mHasSatelliteRequirement;
            mNetwork = properties.mHasNetworkRequirement;
            mCell = properties.mHasCellRequirement;
            mCost = properties.mHasMonetaryCost;
            mAltitude = properties.mHasAltitudeSupport;
            mSpeed = properties.mHasSpeedSupport;
            mBearing = properties.mHasBearingSupport;
            mPowerUsage = properties.mPowerUsage;
            mAccuracy = properties.mAccuracy;
        }

        public Builder setHasSatelliteRequirement(boolean satellite) { mSatellite = satellite; return this; }
        public Builder setHasNetworkRequirement(boolean network) { mNetwork = network; return this; }
        public Builder setHasCellRequirement(boolean cell) { mCell = cell; return this; }
        public Builder setHasMonetaryCost(boolean cost) { mCost = cost; return this; }
        public Builder setHasAltitudeSupport(boolean altitude) { mAltitude = altitude; return this; }
        public Builder setHasSpeedSupport(boolean speed) { mSpeed = speed; return this; }
        public Builder setHasBearingSupport(boolean bearing) { mBearing = bearing; return this; }
        public Builder setPowerUsage(int powerUsage) { mPowerUsage = powerUsage; return this; }
        public Builder setAccuracy(int accuracy) { mAccuracy = accuracy; return this; }

        public ProviderProperties build() {
            return new ProviderProperties(mSatellite, mNetwork, mCell, mCost,
                    mAltitude, mSpeed, mBearing, mPowerUsage, mAccuracy);
        }
    }
}
