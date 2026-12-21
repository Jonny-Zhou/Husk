package android.location;

import android.os.Bundle;
import android.os.Parcel;
import android.os.Parcelable;
import android.os.SystemClock;
import android.util.Printer;
import java.text.DecimalFormat;

/**
 * A geographic location fix. Field presence is tracked with a mask exactly as
 * AOSP does: setX marks the field present, removeX clears it, hasX reports the
 * mask, and getX returns 0 for an absent field. Distances and bearings use
 * the WGS84 inverse geodesic (the same iteration AOSP's
 * computeDistanceAndBearing runs), so distanceTo/bearingTo/distanceBetween
 * agree with a real device to well under a metre.
 */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public class Location implements Parcelable {
    public static final String EXTRA_NO_GPS_LOCATION = "noGPSLocation";
    public static final int FORMAT_DEGREES = 0;
    public static final int FORMAT_MINUTES = 1;
    public static final int FORMAT_SECONDS = 2;

    private static final int HAS_ALTITUDE = 1 << 0;
    private static final int HAS_SPEED = 1 << 1;
    private static final int HAS_BEARING = 1 << 2;
    private static final int HAS_HORIZONTAL_ACCURACY = 1 << 3;
    private static final int HAS_VERTICAL_ACCURACY = 1 << 4;
    private static final int HAS_SPEED_ACCURACY = 1 << 5;
    private static final int HAS_BEARING_ACCURACY = 1 << 6;
    private static final int HAS_MSL_ALTITUDE = 1 << 7;
    private static final int HAS_MSL_ALTITUDE_ACCURACY = 1 << 8;
    private static final int HAS_ELAPSED_REALTIME_UNCERTAINTY = 1 << 9;

    private String mProvider;
    private long mTime;
    private long mElapsedRealtimeNanos;
    private double mLatitude;
    private double mLongitude;
    private double mAltitude;
    private float mSpeed;
    private float mBearing;
    private float mHorizontalAccuracy;
    private float mVerticalAccuracy;
    private float mSpeedAccuracy;
    private float mBearingAccuracy;
    private double mMslAltitude;
    private float mMslAltitudeAccuracy;
    private double mElapsedRealtimeUncertaintyNanos;
    private int mFieldsMask;
    private Bundle mExtras;
    private boolean mComplete;
    private boolean mMock;

    public Location(String provider) { mProvider = provider; }

    public Location(Location l) { set(l); }

    /** For CREATOR/reflection only; a fix with no provider. */
    Location() {}

    private Location(Parcel in) {
        mProvider = in.readString();
        mTime = in.readLong();
        mElapsedRealtimeNanos = in.readLong();
        mLatitude = in.readDouble();
        mLongitude = in.readDouble();
        mFieldsMask = in.readInt();
        mAltitude = in.readDouble();
        mSpeed = in.readFloat();
        mBearing = in.readFloat();
        mHorizontalAccuracy = in.readFloat();
        mVerticalAccuracy = in.readFloat();
        mSpeedAccuracy = in.readFloat();
        mBearingAccuracy = in.readFloat();
        mMslAltitude = in.readDouble();
        mMslAltitudeAccuracy = in.readFloat();
        mElapsedRealtimeUncertaintyNanos = in.readDouble();
        mExtras = in.readBundle();
        mComplete = in.readBoolean();
        mMock = in.readBoolean();
    }

    public static final Creator<Location> CREATOR = new Creator<Location>() {
        @Override public Location createFromParcel(Parcel in) { return new Location(in); }
        @Override public Location[] newArray(int size) { return new Location[size]; }
    };

    @Override public int describeContents() { return 0; }

    @Override public void writeToParcel(Parcel dest, int flags) {
        dest.writeString(mProvider);
        dest.writeLong(mTime);
        dest.writeLong(mElapsedRealtimeNanos);
        dest.writeDouble(mLatitude);
        dest.writeDouble(mLongitude);
        dest.writeInt(mFieldsMask);
        dest.writeDouble(mAltitude);
        dest.writeFloat(mSpeed);
        dest.writeFloat(mBearing);
        dest.writeFloat(mHorizontalAccuracy);
        dest.writeFloat(mVerticalAccuracy);
        dest.writeFloat(mSpeedAccuracy);
        dest.writeFloat(mBearingAccuracy);
        dest.writeDouble(mMslAltitude);
        dest.writeFloat(mMslAltitudeAccuracy);
        dest.writeDouble(mElapsedRealtimeUncertaintyNanos);
        dest.writeBundle(mExtras);
        dest.writeBoolean(mComplete);
        dest.writeBoolean(mMock);
    }

    // ------------------------------------------------------------------ copy / reset

    public void set(Location l) {
        if (l == null) { reset(); return; }
        mProvider = l.mProvider;
        mTime = l.mTime;
        mElapsedRealtimeNanos = l.mElapsedRealtimeNanos;
        mLatitude = l.mLatitude;
        mLongitude = l.mLongitude;
        mAltitude = l.mAltitude;
        mSpeed = l.mSpeed;
        mBearing = l.mBearing;
        mHorizontalAccuracy = l.mHorizontalAccuracy;
        mVerticalAccuracy = l.mVerticalAccuracy;
        mSpeedAccuracy = l.mSpeedAccuracy;
        mBearingAccuracy = l.mBearingAccuracy;
        mMslAltitude = l.mMslAltitude;
        mMslAltitudeAccuracy = l.mMslAltitudeAccuracy;
        mElapsedRealtimeUncertaintyNanos = l.mElapsedRealtimeUncertaintyNanos;
        mFieldsMask = l.mFieldsMask;
        mExtras = l.mExtras != null ? new Bundle(l.mExtras) : null;
        mComplete = l.mComplete;
        mMock = l.mMock;
    }

    public void reset() {
        mProvider = null;
        mTime = 0;
        mElapsedRealtimeNanos = 0;
        mLatitude = 0;
        mLongitude = 0;
        mAltitude = 0;
        mSpeed = 0;
        mBearing = 0;
        mHorizontalAccuracy = 0;
        mVerticalAccuracy = 0;
        mSpeedAccuracy = 0;
        mBearingAccuracy = 0;
        mMslAltitude = 0;
        mMslAltitudeAccuracy = 0;
        mElapsedRealtimeUncertaintyNanos = 0;
        mFieldsMask = 0;
        mExtras = null;
        mComplete = false;
        mMock = false;
    }

    // ------------------------------------------------------------------ fields

    public String getProvider() { return mProvider; }
    public void setProvider(String provider) { mProvider = provider; }

    public long getTime() { return mTime; }
    public void setTime(long time) { mTime = time; }

    public long getElapsedRealtimeNanos() { return mElapsedRealtimeNanos; }
    public void setElapsedRealtimeNanos(long nanos) { mElapsedRealtimeNanos = nanos; }
    public long getElapsedRealtimeMillis() { return mElapsedRealtimeNanos / 1000000L; }

    public long getElapsedRealtimeAgeMillis() {
        return getElapsedRealtimeAgeMillis(SystemClock.elapsedRealtimeNanos());
    }
    public long getElapsedRealtimeAgeMillis(long referenceRealtimeNanos) {
        return (referenceRealtimeNanos - mElapsedRealtimeNanos) / 1000000L;
    }

    public double getElapsedRealtimeUncertaintyNanos() { return mElapsedRealtimeUncertaintyNanos; }
    public void setElapsedRealtimeUncertaintyNanos(double uncertaintyNanos) {
        mElapsedRealtimeUncertaintyNanos = uncertaintyNanos;
        mFieldsMask |= HAS_ELAPSED_REALTIME_UNCERTAINTY;
    }
    public boolean hasElapsedRealtimeUncertaintyNanos() {
        return (mFieldsMask & HAS_ELAPSED_REALTIME_UNCERTAINTY) != 0;
    }
    public void removeElapsedRealtimeUncertaintyNanos() {
        mFieldsMask &= ~HAS_ELAPSED_REALTIME_UNCERTAINTY;
        mComplete = false;
    }

    public double getLatitude() { return mLatitude; }
    public void setLatitude(double latitude) { mLatitude = latitude; }

    public double getLongitude() { return mLongitude; }
    public void setLongitude(double longitude) { mLongitude = longitude; }

    public double getAltitude() { return mAltitude; }
    public void setAltitude(double altitude) { mAltitude = altitude; mFieldsMask |= HAS_ALTITUDE; }
    public boolean hasAltitude() { return (mFieldsMask & HAS_ALTITUDE) != 0; }
    public void removeAltitude() { mFieldsMask &= ~HAS_ALTITUDE; mComplete = false; }

    public double getMslAltitudeMeters() { return mMslAltitude; }
    public void setMslAltitudeMeters(double altitude) { mMslAltitude = altitude; mFieldsMask |= HAS_MSL_ALTITUDE; }
    public boolean hasMslAltitude() { return (mFieldsMask & HAS_MSL_ALTITUDE) != 0; }
    public void removeMslAltitude() { mFieldsMask &= ~HAS_MSL_ALTITUDE; mComplete = false; }

    public float getSpeed() { return mSpeed; }
    public void setSpeed(float speed) { mSpeed = speed; mFieldsMask |= HAS_SPEED; }
    public boolean hasSpeed() { return (mFieldsMask & HAS_SPEED) != 0; }
    public void removeSpeed() { mFieldsMask &= ~HAS_SPEED; mComplete = false; }

    public float getBearing() { return mBearing; }
    public void setBearing(float bearing) { mBearing = bearing; mFieldsMask |= HAS_BEARING; }
    public boolean hasBearing() { return (mFieldsMask & HAS_BEARING) != 0; }
    public void removeBearing() { mFieldsMask &= ~HAS_BEARING; mComplete = false; }

    public float getAccuracy() { return mHorizontalAccuracy; }
    public void setAccuracy(float accuracy) { mHorizontalAccuracy = accuracy; mFieldsMask |= HAS_HORIZONTAL_ACCURACY; }
    public boolean hasAccuracy() { return (mFieldsMask & HAS_HORIZONTAL_ACCURACY) != 0; }
    public void removeAccuracy() { mFieldsMask &= ~HAS_HORIZONTAL_ACCURACY; mComplete = false; }

    public float getVerticalAccuracyMeters() { return mVerticalAccuracy; }
    public void setVerticalAccuracyMeters(float accuracy) { mVerticalAccuracy = accuracy; mFieldsMask |= HAS_VERTICAL_ACCURACY; }
    public boolean hasVerticalAccuracy() { return (mFieldsMask & HAS_VERTICAL_ACCURACY) != 0; }
    public void removeVerticalAccuracy() { mFieldsMask &= ~HAS_VERTICAL_ACCURACY; mComplete = false; }

    public float getSpeedAccuracyMetersPerSecond() { return mSpeedAccuracy; }
    public void setSpeedAccuracyMetersPerSecond(float accuracy) { mSpeedAccuracy = accuracy; mFieldsMask |= HAS_SPEED_ACCURACY; }
    public boolean hasSpeedAccuracy() { return (mFieldsMask & HAS_SPEED_ACCURACY) != 0; }
    public void removeSpeedAccuracy() { mFieldsMask &= ~HAS_SPEED_ACCURACY; mComplete = false; }

    public float getBearingAccuracyDegrees() { return mBearingAccuracy; }
    public void setBearingAccuracyDegrees(float accuracy) { mBearingAccuracy = accuracy; mFieldsMask |= HAS_BEARING_ACCURACY; }
    public boolean hasBearingAccuracy() { return (mFieldsMask & HAS_BEARING_ACCURACY) != 0; }
    public void removeBearingAccuracy() { mFieldsMask &= ~HAS_BEARING_ACCURACY; mComplete = false; }

    public float getMslAltitudeAccuracyMeters() { return mMslAltitudeAccuracy; }
    public void setMslAltitudeAccuracyMeters(float accuracy) { mMslAltitudeAccuracy = accuracy; mFieldsMask |= HAS_MSL_ALTITUDE_ACCURACY; }
    public boolean hasMslAltitudeAccuracy() { return (mFieldsMask & HAS_MSL_ALTITUDE_ACCURACY) != 0; }
    public void removeMslAltitudeAccuracy() { mFieldsMask &= ~HAS_MSL_ALTITUDE_ACCURACY; mComplete = false; }

    public Bundle getExtras() { return mExtras; }
    public void setExtras(Bundle extras) { mExtras = extras; }

    public boolean isMock() { return mMock; }
    public void setMock(boolean mock) { mMock = mock; }
    public boolean isFromMockProvider() { return mMock; }
    public void setIsFromMockProvider(boolean mock) { mMock = mock; }

    public boolean isComplete() { return mComplete; }

    public void makeComplete() {
        if (!hasAltitude()) setAltitude(0);
        if (!hasSpeed()) setSpeed(0);
        if (!hasBearing()) setBearing(0);
        if (!hasAccuracy()) setAccuracy(0);
        if (!hasVerticalAccuracy()) setVerticalAccuracyMeters(0);
        if (!hasSpeedAccuracy()) setSpeedAccuracyMetersPerSecond(0);
        if (!hasBearingAccuracy()) setBearingAccuracyDegrees(0);
        if (!hasMslAltitude()) setMslAltitudeMeters(0);
        if (!hasMslAltitudeAccuracy()) setMslAltitudeAccuracyMeters(0);
        if (mExtras == null) mExtras = new Bundle();
        mComplete = true;
    }

    // ------------------------------------------------------------------ distance / bearing

    public float distanceTo(Location dest) {
        float[] results = new float[1];
        distanceBetween(mLatitude, mLongitude, dest.mLatitude, dest.mLongitude, results);
        return results[0];
    }

    public float bearingTo(Location dest) {
        float[] results = new float[2];
        distanceBetween(mLatitude, mLongitude, dest.mLatitude, dest.mLongitude, results);
        return results[1];
    }

    /**
     * Distance in metres and initial/final bearings in degrees between two
     * WGS84 points, via the inverse geodesic iteration AOSP uses.
     * results[0] = distance, results[1] = initial bearing, results[2] = final
     * bearing (each filled only when the array is long enough).
     */
    public static void distanceBetween(double startLatitude, double startLongitude,
                                       double endLatitude, double endLongitude, float[] results) {
        if (results == null || results.length < 1)
            throw new IllegalArgumentException("results is null or has length < 1");
        double[] out = computeDistanceAndBearing(startLatitude, startLongitude, endLatitude, endLongitude);
        results[0] = (float) out[0];
        if (results.length > 1) results[1] = (float) out[1];
        if (results.length > 2) results[2] = (float) out[2];
    }

    private static double[] computeDistanceAndBearing(double lat1, double lon1, double lat2, double lon2) {
        // WGS84 ellipsoid
        double a = 6378137.0;
        double b = 6356752.3142;
        double f = 1 / 298.257223563;

        double L = Math.toRadians(lon2 - lon1);
        double U1 = Math.atan((1 - f) * Math.tan(Math.toRadians(lat1)));
        double U2 = Math.atan((1 - f) * Math.tan(Math.toRadians(lat2)));
        double sinU1 = Math.sin(U1), cosU1 = Math.cos(U1);
        double sinU2 = Math.sin(U2), cosU2 = Math.cos(U2);

        double lambda = L;
        double lambdaP;
        double sinSigma, cosSigma, sigma, cosSqAlpha, cos2SigmaM;
        int iterLimit = 20;
        do {
            double sinLambda = Math.sin(lambda), cosLambda = Math.cos(lambda);
            double t1 = cosU2 * sinLambda;
            double t2 = cosU1 * sinU2 - sinU1 * cosU2 * cosLambda;
            sinSigma = Math.sqrt(t1 * t1 + t2 * t2);
            if (sinSigma == 0) return new double[]{0, 0, 0};   // coincident points
            cosSigma = sinU1 * sinU2 + cosU1 * cosU2 * cosLambda;
            sigma = Math.atan2(sinSigma, cosSigma);
            double sinAlpha = cosU1 * cosU2 * sinLambda / sinSigma;
            cosSqAlpha = 1 - sinAlpha * sinAlpha;
            cos2SigmaM = cosSqAlpha == 0 ? 0 : cosSigma - 2 * sinU1 * sinU2 / cosSqAlpha;
            double C = f / 16 * cosSqAlpha * (4 + f * (4 - 3 * cosSqAlpha));
            lambdaP = lambda;
            lambda = L + (1 - C) * f * sinAlpha
                    * (sigma + C * sinSigma * (cos2SigmaM + C * cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM)));
        } while (Math.abs(lambda - lambdaP) > 1e-12 && --iterLimit > 0);

        double uSq = cosSqAlpha * (a * a - b * b) / (b * b);
        double A = 1 + uSq / 16384 * (4096 + uSq * (-768 + uSq * (320 - 175 * uSq)));
        double B = uSq / 1024 * (256 + uSq * (-128 + uSq * (74 - 47 * uSq)));
        double deltaSigma = B * sinSigma * (cos2SigmaM + B / 4 * (cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM)
                - B / 6 * cos2SigmaM * (-3 + 4 * sinSigma * sinSigma) * (-3 + 4 * cos2SigmaM * cos2SigmaM)));
        double distance = b * A * (sigma - deltaSigma);

        double sinLambda = Math.sin(lambda), cosLambda = Math.cos(lambda);
        double initialBearing = Math.toDegrees(Math.atan2(cosU2 * sinLambda,
                cosU1 * sinU2 - sinU1 * cosU2 * cosLambda));
        double finalBearing = Math.toDegrees(Math.atan2(cosU1 * sinLambda,
                -sinU1 * cosU2 + cosU1 * sinU2 * cosLambda));
        return new double[]{distance, normalizeBearing(initialBearing), normalizeBearing(finalBearing)};
    }

    private static double normalizeBearing(double deg) {
        while (deg > 180) deg -= 360;
        while (deg <= -180) deg += 360;
        return deg;
    }

    // ------------------------------------------------------------------ coordinate formatting

    /** "[-]D[:M[:S]]" to degrees, as AOSP parses it. */
    public static double convert(String coordinate) {
        if (coordinate == null) throw new NullPointerException("coordinate");
        boolean neg = coordinate.startsWith("-");
        String[] f = (neg ? coordinate.substring(1) : coordinate).split(":");
        if (f.length == 0 || f.length > 3) throw new IllegalArgumentException("coordinate=" + coordinate);
        double v = 0, scale = 1;
        for (String x : f) { v += Double.parseDouble(x) / scale; scale *= 60; }
        return neg ? -v : v;
    }

    /** Degrees to "[-]D[:M[:S]]" in the given output type, as AOSP formats it. */
    public static String convert(double coordinate, int outputType) {
        if (coordinate < -180.0 || coordinate > 180.0 || Double.isNaN(coordinate))
            throw new IllegalArgumentException("coordinate=" + coordinate);
        if (outputType < FORMAT_DEGREES || outputType > FORMAT_SECONDS)
            throw new IllegalArgumentException("outputType=" + outputType);
        StringBuilder sb = new StringBuilder();
        double c = coordinate;
        if (c < 0) { sb.append('-'); c = -c; }
        DecimalFormat df = new DecimalFormat("###.#####");
        if (outputType == FORMAT_MINUTES || outputType == FORMAT_SECONDS) {
            int deg = (int) Math.floor(c);
            sb.append(deg).append(':');
            c = (c - deg) * 60.0;
            if (outputType == FORMAT_SECONDS) {
                int min = (int) Math.floor(c);
                sb.append(min).append(':');
                c = (c - min) * 60.0;
            }
        }
        sb.append(df.format(c));
        return sb.toString();
    }

    // ------------------------------------------------------------------ misc

    public void dump(Printer pw, String prefix) {
        pw.println(prefix + "mProvider=" + mProvider);
        pw.println(prefix + "mTime=" + mTime);
        pw.println(prefix + "mElapsedRealtimeNanos=" + mElapsedRealtimeNanos);
        pw.println(prefix + "mLatitude=" + mLatitude);
        pw.println(prefix + "mLongitude=" + mLongitude);
        pw.println(prefix + "mHasAltitude=" + hasAltitude() + " mAltitude=" + mAltitude);
        pw.println(prefix + "mHasSpeed=" + hasSpeed() + " mSpeed=" + mSpeed);
        pw.println(prefix + "mHasBearing=" + hasBearing() + " mBearing=" + mBearing);
        pw.println(prefix + "mHasHorizontalAccuracy=" + hasAccuracy() + " mHorizontalAccuracy=" + mHorizontalAccuracy);
        pw.println(prefix + "mExtras=" + mExtras);
    }

    @Override public String toString() {
        StringBuilder sb = new StringBuilder("Location[");
        sb.append(mProvider).append(' ');
        sb.append(String.format("%.6f,%.6f", mLatitude, mLongitude));
        if (hasAccuracy()) sb.append(" hAcc=").append(mHorizontalAccuracy);
        if (mTime != 0) sb.append(" t=").append(mTime);
        if (hasAltitude()) sb.append(" alt=").append(mAltitude);
        if (hasSpeed()) sb.append(" vel=").append(mSpeed);
        if (hasBearing()) sb.append(" bear=").append(mBearing);
        if (mMock) sb.append(" mock");
        sb.append(']');
        return sb.toString();
    }
}
