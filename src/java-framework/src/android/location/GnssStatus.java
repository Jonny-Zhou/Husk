package android.location;

import android.os.Parcel;
import android.os.Parcelable;
import java.util.ArrayList;

/**
 * A snapshot of GNSS satellite status. Satellite data lives in parallel
 * arrays as in AOSP: each entry packs the svid, a flags byte (ephemeris,
 * almanac, used-in-fix, carrier frequency, baseband Cn0) and the
 * constellation type into one int, which wrap() and Builder.addSatellite
 * both produce and the getters unpack. An empty status (zero satellites) is
 * what LocationManager reports when the host has no fix to describe.
 */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public final class GnssStatus implements Parcelable {
    public static final int CONSTELLATION_UNKNOWN = 0;
    public static final int CONSTELLATION_GPS = 1;
    public static final int CONSTELLATION_SBAS = 2;
    public static final int CONSTELLATION_GLONASS = 3;
    public static final int CONSTELLATION_QZSS = 4;
    public static final int CONSTELLATION_BEIDOU = 5;
    public static final int CONSTELLATION_GALILEO = 6;
    public static final int CONSTELLATION_IRNSS = 7;
    public static final int CONSTELLATION_COUNT = 8;

    private static final int SVID_MASK = 0xFF;
    private static final int HAS_EPHEMERIS_DATA_MASK = 1 << 8;
    private static final int HAS_ALMANAC_DATA_MASK = 1 << 9;
    private static final int USED_IN_FIX_MASK = 1 << 10;
    private static final int HAS_CARRIER_FREQUENCY_MASK = 1 << 11;
    private static final int HAS_BASEBAND_CN0_MASK = 1 << 12;
    private static final int CONSTELLATION_SHIFT = 16;
    private static final int CONSTELLATION_MASK = 0xFF << CONSTELLATION_SHIFT;

    private final int mSatelliteCount;
    private final int[] mSvidWithFlags;
    private final float[] mCn0DbHz;
    private final float[] mElevations;
    private final float[] mAzimuths;
    private final float[] mCarrierFrequencies;
    private final float[] mBasebandCn0DbHz;

    protected GnssStatus() {
        this(0, new int[0], new float[0], new float[0], new float[0], new float[0], new float[0]);
    }

    private GnssStatus(int satelliteCount, int[] svidWithFlags, float[] cn0DbHz, float[] elevations,
                       float[] azimuths, float[] carrierFrequencies, float[] basebandCn0DbHz) {
        mSatelliteCount = satelliteCount;
        mSvidWithFlags = svidWithFlags;
        mCn0DbHz = cn0DbHz;
        mElevations = elevations;
        mAzimuths = azimuths;
        mCarrierFrequencies = carrierFrequencies;
        mBasebandCn0DbHz = basebandCn0DbHz;
    }

    private GnssStatus(Parcel in) {
        mSatelliteCount = in.readInt();
        mSvidWithFlags = in.createIntArray();
        mCn0DbHz = in.createFloatArray();
        mElevations = in.createFloatArray();
        mAzimuths = in.createFloatArray();
        mCarrierFrequencies = in.createFloatArray();
        mBasebandCn0DbHz = in.createFloatArray();
    }

    public static final Creator<GnssStatus> CREATOR = new Creator<GnssStatus>() {
        @Override public GnssStatus createFromParcel(Parcel in) { return new GnssStatus(in); }
        @Override public GnssStatus[] newArray(int size) { return new GnssStatus[size]; }
    };

    @Override public int describeContents() { return 0; }

    @Override public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(mSatelliteCount);
        dest.writeIntArray(mSvidWithFlags);
        dest.writeFloatArray(mCn0DbHz);
        dest.writeFloatArray(mElevations);
        dest.writeFloatArray(mAzimuths);
        dest.writeFloatArray(mCarrierFrequencies);
        dest.writeFloatArray(mBasebandCn0DbHz);
    }

    /** Wraps raw HAL arrays; svidWithFlags packs svid, flags and constellation as the getters expect. */
    public static GnssStatus wrap(int satelliteCount, int[] svidWithFlags, float[] cn0DbHz,
                                  float[] elevations, float[] azimuths, float[] carrierFrequencies,
                                  float[] basebandCn0DbHz) {
        return new GnssStatus(satelliteCount, svidWithFlags, cn0DbHz, elevations,
                azimuths, carrierFrequencies, basebandCn0DbHz);
    }

    public int getSatelliteCount() { return mSatelliteCount; }

    public int getConstellationType(int satelliteIndex) {
        return (mSvidWithFlags[satelliteIndex] & CONSTELLATION_MASK) >> CONSTELLATION_SHIFT;
    }

    public int getSvid(int satelliteIndex) {
        return mSvidWithFlags[satelliteIndex] & SVID_MASK;
    }

    public float getCn0DbHz(int satelliteIndex) { return mCn0DbHz[satelliteIndex]; }

    public float getElevationDegrees(int satelliteIndex) { return mElevations[satelliteIndex]; }

    public float getAzimuthDegrees(int satelliteIndex) { return mAzimuths[satelliteIndex]; }

    public boolean hasEphemerisData(int satelliteIndex) {
        return (mSvidWithFlags[satelliteIndex] & HAS_EPHEMERIS_DATA_MASK) != 0;
    }

    public boolean hasAlmanacData(int satelliteIndex) {
        return (mSvidWithFlags[satelliteIndex] & HAS_ALMANAC_DATA_MASK) != 0;
    }

    public boolean usedInFix(int satelliteIndex) {
        return (mSvidWithFlags[satelliteIndex] & USED_IN_FIX_MASK) != 0;
    }

    public boolean hasCarrierFrequencyHz(int satelliteIndex) {
        return (mSvidWithFlags[satelliteIndex] & HAS_CARRIER_FREQUENCY_MASK) != 0;
    }

    public float getCarrierFrequencyHz(int satelliteIndex) { return mCarrierFrequencies[satelliteIndex]; }

    public boolean hasBasebandCn0DbHz(int satelliteIndex) {
        return (mSvidWithFlags[satelliteIndex] & HAS_BASEBAND_CN0_MASK) != 0;
    }

    public float getBasebandCn0DbHz(int satelliteIndex) { return mBasebandCn0DbHz[satelliteIndex]; }

    public static String constellationTypeToString(int constellationType) {
        switch (constellationType) {
            case CONSTELLATION_GPS: return "GPS";
            case CONSTELLATION_SBAS: return "SBAS";
            case CONSTELLATION_GLONASS: return "GLONASS";
            case CONSTELLATION_QZSS: return "QZSS";
            case CONSTELLATION_BEIDOU: return "BEIDOU";
            case CONSTELLATION_GALILEO: return "GALILEO";
            case CONSTELLATION_IRNSS: return "IRNSS";
            case CONSTELLATION_UNKNOWN: return "UNKNOWN";
            default: return "UNKNOWN";
        }
    }

    @Override public String toString() {
        StringBuilder sb = new StringBuilder("GnssStatus[");
        for (int i = 0; i < mSatelliteCount; i++) {
            if (i > 0) sb.append(", ");
            sb.append(constellationTypeToString(getConstellationType(i))).append(' ').append(getSvid(i));
            sb.append(" cn0=").append(getCn0DbHz(i));
            if (usedInFix(i)) sb.append(" used");
        }
        return sb.append(']').toString();
    }

    public static final class Builder {
        private final ArrayList<Integer> mSvidWithFlags = new ArrayList<>();
        private final ArrayList<Float> mCn0DbHz = new ArrayList<>();
        private final ArrayList<Float> mElevations = new ArrayList<>();
        private final ArrayList<Float> mAzimuths = new ArrayList<>();
        private final ArrayList<Float> mCarrierFrequencies = new ArrayList<>();
        private final ArrayList<Float> mBasebandCn0DbHz = new ArrayList<>();

        public Builder() {}

        public Builder addSatellite(int constellationType, int svid, float cn0DbHz, float elevationDegrees,
                                    float azimuthDegrees, boolean hasEphemerisData, boolean hasAlmanacData,
                                    boolean usedInFix, boolean hasCarrierFrequencyHz, float carrierFrequencyHz,
                                    boolean hasBasebandCn0DbHz, float basebandCn0DbHz) {
            int flags = (svid & SVID_MASK)
                    | (hasEphemerisData ? HAS_EPHEMERIS_DATA_MASK : 0)
                    | (hasAlmanacData ? HAS_ALMANAC_DATA_MASK : 0)
                    | (usedInFix ? USED_IN_FIX_MASK : 0)
                    | (hasCarrierFrequencyHz ? HAS_CARRIER_FREQUENCY_MASK : 0)
                    | (hasBasebandCn0DbHz ? HAS_BASEBAND_CN0_MASK : 0)
                    | ((constellationType << CONSTELLATION_SHIFT) & CONSTELLATION_MASK);
            mSvidWithFlags.add(flags);
            mCn0DbHz.add(cn0DbHz);
            mElevations.add(elevationDegrees);
            mAzimuths.add(azimuthDegrees);
            mCarrierFrequencies.add(carrierFrequencyHz);
            mBasebandCn0DbHz.add(basebandCn0DbHz);
            return this;
        }

        public Builder clearSatellites() {
            mSvidWithFlags.clear();
            mCn0DbHz.clear();
            mElevations.clear();
            mAzimuths.clear();
            mCarrierFrequencies.clear();
            mBasebandCn0DbHz.clear();
            return this;
        }

        public GnssStatus build() {
            int n = mSvidWithFlags.size();
            int[] svids = new int[n];
            float[] cn0 = new float[n], el = new float[n], az = new float[n], cf = new float[n], bb = new float[n];
            for (int i = 0; i < n; i++) {
                svids[i] = mSvidWithFlags.get(i);
                cn0[i] = mCn0DbHz.get(i);
                el[i] = mElevations.get(i);
                az[i] = mAzimuths.get(i);
                cf[i] = mCarrierFrequencies.get(i);
                bb[i] = mBasebandCn0DbHz.get(i);
            }
            return new GnssStatus(n, svids, cn0, el, az, cf, bb);
        }
    }

    /**
     * GNSS status callbacks. The methods are concrete no-ops, as in AOSP, so
     * a subclass that overrides only the callbacks it cares about can be
     * dispatched to safely.
     */
    public static abstract class Callback {
        protected Callback() {}

        public void onStarted() {}
        public void onStopped() {}
        public void onFirstFix(int ttffMillis) {}
        public void onSatelliteStatusChanged(GnssStatus status) {}
    }
}
