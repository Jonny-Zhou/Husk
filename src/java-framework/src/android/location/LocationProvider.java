package android.location;

import android.location.provider.ProviderProperties;

/**
 * A named location provider and its static properties. Instances come from
 * LocationManager.getProvider; the properties drive meetsCriteria the same
 * way AOSP's LocationProvider.propertiesMeetCriteria does.
 */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public class LocationProvider {
    public static final int OUT_OF_SERVICE = 0;
    public static final int TEMPORARILY_UNAVAILABLE = 1;
    public static final int AVAILABLE = 2;

    private final String mName;
    private final ProviderProperties mProperties;

    LocationProvider(String name, ProviderProperties properties) {
        mName = name;
        mProperties = properties;
    }

    protected LocationProvider() { this(null, null); }

    public String getName() { return mName; }

    /** The provider's properties; package-private, as in AOSP. */
    ProviderProperties getProperties() { return mProperties; }

    public boolean requiresNetwork() { return mProperties != null && mProperties.hasNetworkRequirement(); }
    public boolean requiresSatellite() { return mProperties != null && mProperties.hasSatelliteRequirement(); }
    public boolean requiresCell() { return mProperties != null && mProperties.hasCellRequirement(); }
    public boolean hasMonetaryCost() { return mProperties != null && mProperties.hasMonetaryCost(); }
    public boolean supportsAltitude() { return mProperties != null && mProperties.hasAltitudeSupport(); }
    public boolean supportsSpeed() { return mProperties != null && mProperties.hasSpeedSupport(); }
    public boolean supportsBearing() { return mProperties != null && mProperties.hasBearingSupport(); }

    public int getPowerRequirement() {
        if (mProperties == null) return Criteria.NO_REQUIREMENT;
        switch (mProperties.getPowerUsage()) {
            case ProviderProperties.POWER_USAGE_LOW: return Criteria.POWER_LOW;
            case ProviderProperties.POWER_USAGE_MEDIUM: return Criteria.POWER_MEDIUM;
            case ProviderProperties.POWER_USAGE_HIGH: return Criteria.POWER_HIGH;
            default: return Criteria.NO_REQUIREMENT;
        }
    }

    public int getAccuracy() {
        if (mProperties == null) return Criteria.NO_REQUIREMENT;
        switch (mProperties.getAccuracy()) {
            case ProviderProperties.ACCURACY_FINE: return Criteria.ACCURACY_FINE;
            case ProviderProperties.ACCURACY_COARSE: return Criteria.ACCURACY_COARSE;
            default: return Criteria.NO_REQUIREMENT;
        }
    }

    public boolean meetsCriteria(Criteria criteria) {
        return propertiesMeetCriteria(mName, mProperties, criteria);
    }

    public static boolean propertiesMeetCriteria(String name, ProviderProperties properties, Criteria criteria) {
        if (criteria == null) return true;
        if (properties == null) return false;
        // accuracy: high-accuracy criteria need a fine provider
        if (criteria.getHorizontalAccuracy() == Criteria.ACCURACY_HIGH
                && properties.getAccuracy() != ProviderProperties.ACCURACY_FINE) return false;
        // power: provider must not draw more than allowed
        if (criteria.getPowerRequirement() != Criteria.NO_REQUIREMENT
                && properties.getPowerUsage() > criteria.getPowerRequirement()) return false;
        if (criteria.isAltitudeRequired() && !properties.hasAltitudeSupport()) return false;
        if (criteria.isSpeedRequired() && !properties.hasSpeedSupport()) return false;
        if (criteria.isBearingRequired() && !properties.hasBearingSupport()) return false;
        if (!criteria.isCostAllowed() && properties.hasMonetaryCost()) return false;
        return true;
    }

    @Override public String toString() {
        return "LocationProvider[" + mName + " " + mProperties + "]";
    }
}
