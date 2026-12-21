package android.location;

import android.os.Bundle;
import java.util.List;

/**
 * Location callbacks. The defaults match AOSP: the list form of
 * onLocationChanged fans out to the single-location form, so a listener that
 * implements only one of the two still receives every fix, and the provider
 * state callbacks are no-ops unless overridden.
 */
public interface LocationListener {
    void onLocationChanged(Location location);

    default void onLocationChanged(List<Location> locations) {
        for (Location location : locations) onLocationChanged(location);
    }

    default void onFlushComplete(int requestCode) {}

    default void onProviderEnabled(String provider) {}

    default void onProviderDisabled(String provider) {}

    default void onStatusChanged(String provider, int status, Bundle extras) {}
}
