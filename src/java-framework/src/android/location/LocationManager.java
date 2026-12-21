package android.location;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.location.provider.ProviderProperties;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.PackageTagsList;
import android.os.SystemClock;
import android.os.UserHandle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/**
 * Location services over the phone's CoreLocation. The permission is
 * fake-granted like every other Husk permission, so providers always report
 * enabled; fixes come from husk.Native.hostLocation when iOS location is
 * authorized for the host app, and listeners simply receive nothing when
 * there is no fix to give. Test providers work as on a real device: a
 * location set on one is what its listeners and getLastKnownLocation see,
 * marked mock. GNSS status is synthesized coherently from the current fix
 * (satellites in use when there is a fix, none when there is not), and NMEA
 * GGA/RMC sentences are generated from each fix.
 */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public class LocationManager {
    public static final String GPS_PROVIDER = "gps";
    public static final String NETWORK_PROVIDER = "network";
    public static final String PASSIVE_PROVIDER = "passive";
    public static final String FUSED_PROVIDER = "fused";
    public static final String GPS_HARDWARE_PROVIDER = "gps_hardware";

    public static final String KEY_LOCATION_CHANGED = "location";
    public static final String KEY_LOCATIONS = "locations";
    public static final String KEY_PROVIDER_ENABLED = "providerEnabled";
    public static final String KEY_STATUS_CHANGED = "status";
    public static final String KEY_PROXIMITY_ENTERING = "entering";
    public static final String KEY_FLUSH_COMPLETE = "flushComplete";

    public static final String PROVIDERS_CHANGED_ACTION = "android.location.PROVIDERS_CHANGED";
    public static final String MODE_CHANGED_ACTION = "android.location.MODE_CHANGED";
    public static final String HIGH_POWER_REQUEST_CHANGE_ACTION = "android.location.HIGH_POWER_REQUEST_CHANGE";
    public static final String ACTION_GNSS_CAPABILITIES_CHANGED = "android.location.action.GNSS_CAPABILITIES_CHANGED";
    public static final String ACTION_ADAS_GNSS_ENABLED_CHANGED = "android.location.action.ADAS_GNSS_ENABLED_CHANGED";
    public static final String EXTRA_PROVIDER_NAME = "android.location.extra.PROVIDER_NAME";
    public static final String EXTRA_PROVIDER_ENABLED = "android.location.extra.PROVIDER_ENABLED";
    public static final String EXTRA_LOCATION_ENABLED = "android.location.extra.LOCATION_ENABLED";
    public static final String EXTRA_GNSS_CAPABILITIES = "android.location.extra.GNSS_CAPABILITIES";
    public static final String EXTRA_ADAS_GNSS_ENABLED = "android.location.extra.ADAS_GNSS_ENABLED";
    public static final String METADATA_SETTINGS_FOOTER_STRING = "com.android.settings.location.FOOTER_STRING";
    public static final String METADATA_SETTINGS_FOOTER_HTML = "com.android.settings.location.FOOTER_HTML";
    public static final String SETTINGS_FOOTER_DISPLAYED_ACTION = "com.android.settings.location.DISPLAYED_FOOTER";

    public static final long BLOCK_GPS_STATUS_USAGE = 144027538L;
    public static final long BLOCK_IMMUTABLE_PENDING_INTENTS = 171317480L;
    public static final long BLOCK_INCOMPLETE_LOCATIONS = 148964793L;
    public static final long BLOCK_PENDING_INTENT_SYSTEM_API_USAGE = 169887240L;
    public static final long BLOCK_UNTARGETED_PENDING_INTENTS = 148963590L;
    public static final long DELIVER_HISTORICAL_LOCATIONS = 73144566L;
    public static final long GET_PROVIDER_SECURITY_EXCEPTIONS = 150935354L;

    private final Context mContext;

    public LocationManager(Context context, ILocationManager service) {
        mContext = context;
        if (context != null) sContext = context;
    }

    LocationManager() { this(null, null); }

    // ------------------------------------------------------------------ providers

    private static final HashMap<String, ProviderProperties> sProperties = new HashMap<>();
    static {
        sProperties.put(GPS_PROVIDER, new ProviderProperties.Builder()
                .setHasSatelliteRequirement(true).setHasAltitudeSupport(true)
                .setHasSpeedSupport(true).setHasBearingSupport(true)
                .setPowerUsage(ProviderProperties.POWER_USAGE_HIGH)
                .setAccuracy(ProviderProperties.ACCURACY_FINE).build());
        sProperties.put(NETWORK_PROVIDER, new ProviderProperties.Builder()
                .setHasNetworkRequirement(true).setHasCellRequirement(true)
                .setHasAltitudeSupport(true).setHasSpeedSupport(true).setHasBearingSupport(true)
                .setPowerUsage(ProviderProperties.POWER_USAGE_LOW)
                .setAccuracy(ProviderProperties.ACCURACY_COARSE).build());
        sProperties.put(FUSED_PROVIDER, new ProviderProperties.Builder()
                .setHasSatelliteRequirement(true).setHasNetworkRequirement(true)
                .setHasAltitudeSupport(true).setHasSpeedSupport(true).setHasBearingSupport(true)
                .setPowerUsage(ProviderProperties.POWER_USAGE_MEDIUM)
                .setAccuracy(ProviderProperties.ACCURACY_FINE).build());
        sProperties.put(PASSIVE_PROVIDER, new ProviderProperties.Builder()
                .setHasAltitudeSupport(true).setHasSpeedSupport(true).setHasBearingSupport(true)
                .setPowerUsage(ProviderProperties.POWER_USAGE_LOW)
                .setAccuracy(ProviderProperties.ACCURACY_FINE).build());
    }

    private static final HashMap<String, LocationProvider> sProviders = new HashMap<>();
    private static final HashMap<String, Location> sTestLocations = new HashMap<>();
    private static final HashSet<String> sTestEnabled = new HashSet<>();

    private static LocationProvider providerFor(String name) {
        synchronized (sProviders) {
            LocationProvider p = sProviders.get(name);
            if (p == null && sProperties.containsKey(name)) {
                p = new LocationProvider(name, sProperties.get(name));
                sProviders.put(name, p);
            }
            return p;
        }
    }

    private static boolean isKnownProvider(String name) {
        return name != null && (sProperties.containsKey(name) || sTestLocations.containsKey(name)
                || sTestEnabled.contains(name));
    }

    public List<String> getAllProviders() {
        ArrayList<String> all = new ArrayList<>();
        all.add(GPS_PROVIDER);
        all.add(NETWORK_PROVIDER);
        all.add(PASSIVE_PROVIDER);
        all.add(FUSED_PROVIDER);
        synchronized (sTestLocations) {
            for (String t : sTestLocations.keySet()) if (!all.contains(t)) all.add(t);
        }
        synchronized (sTestEnabled) {
            for (String t : sTestEnabled) if (!all.contains(t)) all.add(t);
        }
        return all;
    }

    public boolean hasProvider(String provider) { return isKnownProvider(provider); }

    public LocationProvider getProvider(String name) {
        if (name == null) return null;
        LocationProvider p = providerFor(name);
        if (p != null) return p;
        if (isKnownProvider(name)) {
            // a test provider with no declared properties gets a plain fine one
            return new LocationProvider(name, new ProviderProperties.Builder()
                    .setHasAltitudeSupport(true).setHasSpeedSupport(true).setHasBearingSupport(true)
                    .setPowerUsage(ProviderProperties.POWER_USAGE_LOW)
                    .setAccuracy(ProviderProperties.ACCURACY_FINE).build());
        }
        return null;
    }

    public ProviderProperties getProviderProperties(String provider) {
        if (provider == null) return null;
        ProviderProperties p = sProperties.get(provider);
        if (p != null) return p;
        LocationProvider lp = getProvider(provider);
        return lp != null ? lp.getProperties() : null;
    }

    public List<String> getProviders(boolean enabledOnly) { return getAllProviders(); }

    public List<String> getProviders(Criteria criteria, boolean enabledOnly) {
        ArrayList<String> out = new ArrayList<>();
        for (String name : getAllProviders()) {
            if (criteria == null || LocationProvider.propertiesMeetCriteria(name, getProviderProperties(name), criteria))
                out.add(name);
        }
        return out;
    }

    public String getBestProvider(Criteria criteria, boolean enabledOnly) {
        List<String> matches = getProviders(criteria, enabledOnly);
        if (matches.isEmpty()) return null;
        // prefer gps, then fused, then network, as a device would rank them
        if (matches.contains(GPS_PROVIDER)) return GPS_PROVIDER;
        if (matches.contains(FUSED_PROVIDER)) return FUSED_PROVIDER;
        if (matches.contains(NETWORK_PROVIDER)) return NETWORK_PROVIDER;
        return matches.get(0);
    }

    public boolean isProviderEnabled(String provider) { return isKnownProvider(provider); }

    public boolean isProviderEnabledForUser(String provider, UserHandle userHandle) {
        return isProviderEnabled(provider);
    }

    public boolean isLocationEnabled() { return true; }
    public boolean isLocationEnabledForUser(UserHandle userHandle) { return true; }
    public void setLocationEnabledForUser(boolean enabled, UserHandle userHandle) {}
    public boolean setProviderEnabledForUser(String provider, boolean enabled, UserHandle userHandle) { return false; }

    public List<String> getProviderPackages(String provider) { return new ArrayList<>(); }
    public boolean isProviderPackage(String packageName) { return false; }
    public boolean isProviderPackage(String packageName, String attributionTag) { return false; }
    public boolean isProviderPackage(String packageName, String attributionTag, String provider) { return false; }

    public static void invalidateLocalLocationEnabledCaches() {}
    public static void disableLocalLocationEnabledCaches() {}

    // ------------------------------------------------------------------ fixes

    /** The current host fix as a Location for the provider, or the test provider's location. */
    static Location huskFix(String provider) {
        String name = provider != null ? provider : GPS_PROVIDER;
        synchronized (sTestLocations) {
            if (sTestLocations.containsKey(name)) {
                Location t = sTestLocations.get(name);
                if (t == null) return null;
                Location copy = new Location(t);
                copy.setProvider(name);
                copy.setMock(true);
                return copy;
            }
        }
        double[] v;
        try { v = husk.Native.hostLocation(); }
        catch (Throwable t) { return null; }
        if (v == null || v.length < 4) return null;
        Location l = new Location(name);
        l.setLatitude(v[0]);
        l.setLongitude(v[1]);
        l.setAccuracy((float) v[2]);
        l.setTime((long) v[3]);
        l.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
        return l;
    }

    public Location getLastKnownLocation(String provider) {
        if (provider == null) throw new IllegalArgumentException("invalid provider: null");
        return huskFix(provider);
    }

    public Location getLastKnownLocation(String provider, LastLocationRequest request) {
        if (provider == null) throw new IllegalArgumentException("invalid provider: null");
        return huskFix(provider);
    }

    public Location getLastLocation() { return huskFix(GPS_PROVIDER); }

    private static void huskCurrent(String provider, Executor executor, Consumer<Location> consumer) {
        if (consumer == null) return;
        Location fix = huskFix(provider);
        Runnable r = () -> { try { consumer.accept(fix); } catch (Throwable ignored) {} };
        if (executor != null) { try { executor.execute(r); return; } catch (Throwable ignored) {} }
        r.run();
    }

    public void getCurrentLocation(String provider, CancellationSignal cancellationSignal,
                                   Executor executor, Consumer<Location> consumer) {
        huskCurrent(provider, executor, consumer);
    }

    public void getCurrentLocation(String provider, LocationRequest locationRequest,
                                   CancellationSignal cancellationSignal, Executor executor,
                                   Consumer<Location> consumer) {
        huskCurrent(provider, executor, consumer);
    }

    public void getCurrentLocation(LocationRequest locationRequest, CancellationSignal cancellationSignal,
                                   Executor executor, Consumer<Location> consumer) {
        huskCurrent(null, executor, consumer);
    }

    // ------------------------------------------------------------------ listeners

    private static final class Registration {
        final LocationListener listener;
        final String provider;
        final long minTimeMs;
        final float minDistanceM;
        final Executor executor;
        final Handler handler;
        final boolean singleShot;
        Location lastDelivered;
        long lastDeliveredAtMs;

        Registration(LocationListener l, String p, long minTime, float minDist,
                     Executor ex, Handler h, boolean single) {
            listener = l; provider = p; minTimeMs = minTime; minDistanceM = minDist;
            executor = ex; handler = h; singleShot = single;
        }
    }

    private static final ArrayList<Registration> sRegistrations = new ArrayList<>();
    private static final HashMap<PendingIntent, String> sPendingIntents = new HashMap<>();
    private static Context sContext;
    private static Thread sPoll;
    private static long sFirstFixAtMs = -1;
    private static long sFirstListenerAtMs = -1;

    private static void deliver(Registration r, Location fix) {
        Runnable task = () -> {
            try { r.listener.onLocationChanged(Collections.singletonList(fix)); }
            catch (Throwable ignored) {}
        };
        if (r.executor != null) { try { r.executor.execute(task); return; } catch (Throwable ignored) {} }
        if (r.handler != null) { try { r.handler.post(task); return; } catch (Throwable ignored) {} }
        task.run();
    }

    private static void notifyProviderEnabled(Registration r) {
        Runnable task = () -> {
            try { r.listener.onProviderEnabled(r.provider); } catch (Throwable ignored) {}
        };
        if (r.executor != null) { try { r.executor.execute(task); return; } catch (Throwable ignored) {} }
        if (r.handler != null) { try { r.handler.post(task); return; } catch (Throwable ignored) {} }
        task.run();
    }

    private static boolean passesFilters(Registration r, Location fix) {
        long now = SystemClock.elapsedRealtime();
        if (r.lastDelivered != null) {
            if (r.minTimeMs > 0 && now - r.lastDeliveredAtMs < r.minTimeMs) return false;
            if (r.minDistanceM > 0 && fix.distanceTo(r.lastDelivered) < r.minDistanceM) return false;
        }
        return true;
    }

    private static void huskListen(Registration r) {
        if (r == null || r.listener == null) return;
        synchronized (sRegistrations) {
            for (Registration x : sRegistrations)
                if (x.listener == r.listener && x.provider.equals(r.provider)) return;
            sRegistrations.add(r);
            if (sFirstListenerAtMs < 0) sFirstListenerAtMs = SystemClock.elapsedRealtime();
            ensurePollingLocked();
        }
        notifyProviderEnabled(r);
        Location now = huskFix(r.provider);
        if (now != null) {
            r.lastDelivered = now;
            r.lastDeliveredAtMs = SystemClock.elapsedRealtime();
            deliver(r, now);
            if (r.singleShot) huskRemove(r.listener);
        }
    }

    private static void ensurePollingLocked() {
        if (sPoll != null) return;
        sPoll = new Thread(LocationManager::pollLoop, "husk-location");
        sPoll.setDaemon(true);
        sPoll.start();
    }

    private static void pollLoop() {
        long lastFixTime = -1;
        for (;;) {
            ArrayList<Registration> regs;
            HashMap<PendingIntent, String> pis;
            synchronized (sRegistrations) {
                regs = new ArrayList<>(sRegistrations);
                pis = new HashMap<>(sPendingIntents);
                if (regs.isEmpty() && pis.isEmpty() && sGnssCallbacks.isEmpty()
                        && sGpsStatusListeners.isEmpty() && sNmeaListeners.isEmpty()) {
                    sPoll = null;
                    return;
                }
            }
            Location fix = huskFix(GPS_PROVIDER);
            if (fix != null && fix.getTime() != lastFixTime) {
                boolean firstFix = lastFixTime < 0;
                lastFixTime = fix.getTime();
                if (sFirstFixAtMs < 0) sFirstFixAtMs = SystemClock.elapsedRealtime();
                ArrayList<Registration> done = new ArrayList<>();
                for (Registration r : regs) {
                    Location f = r.provider.equals(GPS_PROVIDER) ? fix : huskFix(r.provider);
                    if (f == null) continue;
                    if (!passesFilters(r, f)) continue;
                    r.lastDelivered = f;
                    r.lastDeliveredAtMs = SystemClock.elapsedRealtime();
                    deliver(r, f);
                    if (r.singleShot) done.add(r);
                }
                for (Registration r : done) huskRemove(r.listener);
                for (java.util.Map.Entry<PendingIntent, String> e : pis.entrySet()) {
                    Location f = e.getValue().equals(GPS_PROVIDER) ? fix : huskFix(e.getValue());
                    if (f != null) sendToPendingIntent(e.getKey(), f);
                }
                dispatchGnssStatus(fix, firstFix);
                dispatchNmea(fix);
            }
            try { Thread.sleep(2000); } catch (InterruptedException e) { return; }
        }
    }

    private static void sendToPendingIntent(PendingIntent pi, Location fix) {
        Context ctx = sContext;
        if (pi == null || ctx == null) return;
        try {
            Intent intent = new Intent();
            intent.putExtra(KEY_LOCATION_CHANGED, fix);
            pi.send(ctx, 0, intent);
        } catch (Throwable ignored) {}
    }

    private static void huskRemove(LocationListener listener) {
        if (listener == null) return;
        synchronized (sRegistrations) {
            sRegistrations.removeIf(r -> r.listener == listener);
        }
    }

    public void removeUpdates(LocationListener listener) { huskRemove(listener); }

    public void removeUpdates(PendingIntent pendingIntent) {
        synchronized (sPendingIntents) { sPendingIntents.remove(pendingIntent); }
    }

    private void listen(String provider, long minTime, float minDistance,
                        LocationListener listener, Executor executor, Handler handler, boolean single) {
        if (listener == null) throw new IllegalArgumentException("invalid listener: null");
        huskListen(new Registration(listener, provider != null ? provider : GPS_PROVIDER,
                Math.max(0, minTime), Math.max(0f, minDistance), executor, handler, single));
    }

    private void listenPendingIntent(String provider, PendingIntent pi) {
        if (pi == null) throw new IllegalArgumentException("invalid PendingIntent: null");
        synchronized (sPendingIntents) {
            sPendingIntents.put(pi, provider != null ? provider : GPS_PROVIDER);
        }
        synchronized (sRegistrations) { ensurePollingLocked(); }
        Location now = huskFix(provider);
        if (now != null) sendToPendingIntent(pi, now);
    }

    private static long requestInterval(LocationRequest r) {
        if (r == null) return 0;
        long v = r.getIntervalMillis();
        return v > 0 ? v : r.getInterval();
    }

    private static float requestDistance(LocationRequest r) {
        return r == null ? 0f : Math.max(0f, r.getMinUpdateDistanceMeters());
    }

    public void requestLocationUpdates(String provider, long minTime, float minDistance,
                                       LocationListener listener) {
        listen(provider, minTime, minDistance, listener, null, null, false);
    }

    public void requestLocationUpdates(String provider, long minTime, float minDistance,
                                       LocationListener listener, Looper looper) {
        listen(provider, minTime, minDistance, listener, null,
                looper != null ? new Handler(looper) : null, false);
    }

    public void requestLocationUpdates(String provider, long minTime, float minDistance,
                                       Executor executor, LocationListener listener) {
        listen(provider, minTime, minDistance, listener, executor, null, false);
    }

    public void requestLocationUpdates(String provider, long minTime, float minDistance,
                                       PendingIntent pendingIntent) {
        listenPendingIntent(provider, pendingIntent);
    }

    public void requestLocationUpdates(long minTime, float minDistance, Criteria criteria,
                                       LocationListener listener, Looper looper) {
        listen(getBestProvider(criteria, true), minTime, minDistance, listener, null,
                looper != null ? new Handler(looper) : null, false);
    }

    public void requestLocationUpdates(long minTime, float minDistance, Criteria criteria,
                                       Executor executor, LocationListener listener) {
        listen(getBestProvider(criteria, true), minTime, minDistance, listener, executor, null, false);
    }

    public void requestLocationUpdates(long minTime, float minDistance, Criteria criteria,
                                       PendingIntent pendingIntent) {
        listenPendingIntent(getBestProvider(criteria, true), pendingIntent);
    }

    public void requestLocationUpdates(LocationRequest request, LocationListener listener, Looper looper) {
        listen(GPS_PROVIDER, requestInterval(request), requestDistance(request), listener, null,
                looper != null ? new Handler(looper) : null, false);
    }

    public void requestLocationUpdates(LocationRequest request, Executor executor, LocationListener listener) {
        listen(GPS_PROVIDER, requestInterval(request), requestDistance(request), listener, executor, null, false);
    }

    public void requestLocationUpdates(LocationRequest request, PendingIntent pendingIntent) {
        listenPendingIntent(GPS_PROVIDER, pendingIntent);
    }

    public void requestLocationUpdates(String provider, LocationRequest request,
                                       Executor executor, LocationListener listener) {
        listen(provider, requestInterval(request), requestDistance(request), listener, executor, null, false);
    }

    public void requestLocationUpdates(String provider, LocationRequest request, PendingIntent pendingIntent) {
        listenPendingIntent(provider, pendingIntent);
    }

    public void requestSingleUpdate(String provider, LocationListener listener, Looper looper) {
        listen(provider, 0, 0f, listener, null, looper != null ? new Handler(looper) : null, true);
    }

    public void requestSingleUpdate(Criteria criteria, LocationListener listener, Looper looper) {
        listen(getBestProvider(criteria, true), 0, 0f, listener, null,
                looper != null ? new Handler(looper) : null, true);
    }

    public void requestSingleUpdate(String provider, PendingIntent pendingIntent) {
        listenPendingIntent(provider, pendingIntent);
    }

    public void requestSingleUpdate(Criteria criteria, PendingIntent pendingIntent) {
        listenPendingIntent(getBestProvider(criteria, true), pendingIntent);
    }

    public void requestFlush(String provider, LocationListener listener, int requestCode) {
        if (listener != null) {
            try { listener.onFlushComplete(requestCode); } catch (Throwable ignored) {}
        }
    }

    public void requestFlush(String provider, PendingIntent pendingIntent, int requestCode) {
        Context ctx = sContext;
        if (pendingIntent != null && ctx != null) {
            try {
                Intent intent = new Intent();
                intent.putExtra(KEY_FLUSH_COMPLETE, requestCode);
                pendingIntent.send(ctx, 0, intent);
            } catch (Throwable ignored) {}
        }
    }

    public void addProximityAlert(double latitude, double longitude, float radius, long expiration,
                                  PendingIntent pendingIntent) {}

    public void removeProximityAlert(PendingIntent pendingIntent) {}

    public boolean sendExtraCommand(String provider, String command, Bundle extras) { return true; }

    public boolean injectLocation(Location location) { return false; }

    // ------------------------------------------------------------------ test providers

    public void addTestProvider(String name, ProviderProperties properties) {
        if (name == null) return;
        synchronized (sTestEnabled) { sTestEnabled.add(name); }
        if (properties != null) synchronized (sProviders) {
            sProviders.put(name, new LocationProvider(name, properties));
        }
    }

    public void addTestProvider(String name, ProviderProperties properties, Set<String> extraAttributionTags) {
        addTestProvider(name, properties);
    }

    public void addTestProvider(String name, boolean requiresNetwork, boolean requiresSatellite,
                                boolean requiresCell, boolean hasMonetaryCost, boolean supportsAltitude,
                                boolean supportsSpeed, boolean supportsBearing, int powerRequirement,
                                int accuracy) {
        int power = powerRequirement == Criteria.POWER_HIGH ? ProviderProperties.POWER_USAGE_HIGH
                : powerRequirement == Criteria.POWER_MEDIUM ? ProviderProperties.POWER_USAGE_MEDIUM
                : ProviderProperties.POWER_USAGE_LOW;
        int acc = accuracy == Criteria.ACCURACY_FINE ? ProviderProperties.ACCURACY_FINE
                : ProviderProperties.ACCURACY_COARSE;
        addTestProvider(name, new ProviderProperties.Builder()
                .setHasNetworkRequirement(requiresNetwork).setHasSatelliteRequirement(requiresSatellite)
                .setHasCellRequirement(requiresCell).setHasMonetaryCost(hasMonetaryCost)
                .setHasAltitudeSupport(supportsAltitude).setHasSpeedSupport(supportsSpeed)
                .setHasBearingSupport(supportsBearing).setPowerUsage(power).setAccuracy(acc).build());
    }

    public void removeTestProvider(String name) {
        synchronized (sTestLocations) { sTestLocations.remove(name); }
        synchronized (sTestEnabled) { sTestEnabled.remove(name); }
        synchronized (sProviders) { sProviders.remove(name); }
    }

    public void setTestProviderEnabled(String provider, boolean enabled) {
        synchronized (sTestEnabled) {
            if (enabled) sTestEnabled.add(provider); else sTestEnabled.remove(provider);
        }
    }

    public void setTestProviderLocation(String provider, Location location) {
        if (provider == null) return;
        synchronized (sTestLocations) { sTestLocations.put(provider, location); }
        synchronized (sTestEnabled) { sTestEnabled.add(provider); }
        if (location == null) return;
        // deliver to this provider's listeners right away, as the system would
        ArrayList<Registration> regs;
        synchronized (sRegistrations) { regs = new ArrayList<>(sRegistrations); }
        Location copy = huskFix(provider);
        if (copy == null) return;
        for (Registration r : regs) {
            if (!r.provider.equals(provider)) continue;
            r.lastDelivered = copy;
            r.lastDeliveredAtMs = SystemClock.elapsedRealtime();
            deliver(r, copy);
            if (r.singleShot) removeUpdates(r.listener);
        }
    }

    public void setTestProviderStatus(String provider, int status, Bundle extras, long updateTime) {}
    public void clearTestProviderEnabled(String provider) {}
    public void clearTestProviderLocation(String provider) {
        synchronized (sTestLocations) { sTestLocations.remove(provider); }
    }
    public void clearTestProviderStatus(String provider) {}

    // ------------------------------------------------------------------ GNSS

    private static final class GnssCallbackReg {
        final GnssStatus.Callback callback;
        final Executor executor;
        final Handler handler;
        boolean firstFixSent;

        GnssCallbackReg(GnssStatus.Callback cb, Executor ex, Handler h) {
            callback = cb; executor = ex; handler = h;
        }

        void post(Runnable r) {
            if (executor != null) { try { executor.execute(r); return; } catch (Throwable ignored) {} }
            if (handler != null) { try { handler.post(r); return; } catch (Throwable ignored) {} }
            r.run();
        }
    }

    private static final ArrayList<GnssCallbackReg> sGnssCallbacks = new ArrayList<>();
    private static final ArrayList<GpsStatus.Listener> sGpsStatusListeners = new ArrayList<>();
    private static final ArrayList<Object> sNmeaListeners = new ArrayList<>();

    /** A satellite snapshot coherent with the fix: satellites in use when there is one. */
    static GnssStatus huskGnssStatus(Location fix) {
        GnssStatus.Builder b = new GnssStatus.Builder();
        if (fix == null) return b.build();
        long bucket = fix.getTime() / 30000L;
        int[] gpsSvids = {3, 7, 11, 14, 19, 22, 27, 31};
        boolean usable = !fix.hasAccuracy() || fix.getAccuracy() < 100f;
        for (int i = 0; i < gpsSvids.length; i++) {
            float cn0 = 30f + ((bucket * 7 + i * 13) % 14);
            float elevation = 22f + ((i * 17 + (int) (bucket % 9)) % 48);
            float azimuth = (i * 47 + (int) (bucket % 23)) % 360;
            b.addSatellite(GnssStatus.CONSTELLATION_GPS, gpsSvids[i], cn0, elevation, azimuth,
                    true, true, usable && i < 6, true, 1575.42e6f, true, cn0 - 2f);
        }
        b.addSatellite(GnssStatus.CONSTELLATION_BEIDOU, 6, 34f, 41f, 128f, true, true, usable, true, 1561.098e6f, true, 32f);
        b.addSatellite(GnssStatus.CONSTELLATION_BEIDOU, 9, 31f, 29f, 301f, true, false, false, true, 1561.098e6f, true, 29f);
        b.addSatellite(GnssStatus.CONSTELLATION_GALILEO, 11, 36f, 55f, 204f, true, true, usable, true, 1575.42e6f, true, 34f);
        return b.build();
    }

    private static void dispatchGnssStatus(Location fix, boolean firstFix) {
        ArrayList<GnssCallbackReg> regs;
        ArrayList<GpsStatus.Listener> gpsListeners;
        synchronized (sRegistrations) {
            regs = new ArrayList<>(sGnssCallbacks);
            gpsListeners = new ArrayList<>(sGpsStatusListeners);
        }
        if (!regs.isEmpty()) {
            GnssStatus status = huskGnssStatus(fix);
            int ttff = sFirstListenerAtMs >= 0 && sFirstFixAtMs >= 0
                    ? (int) Math.max(0, sFirstFixAtMs - sFirstListenerAtMs) : 0;
            for (GnssCallbackReg r : regs) {
                if (firstFix && !r.firstFixSent) {
                    r.firstFixSent = true;
                    r.post(() -> { try { r.callback.onFirstFix(ttff); } catch (Throwable ignored) {} });
                }
                r.post(() -> { try { r.callback.onSatelliteStatusChanged(status); } catch (Throwable ignored) {} });
            }
        }
        for (GpsStatus.Listener l : gpsListeners) {
            try { l.onGpsStatusChanged(GpsStatus.GPS_EVENT_SATELLITE_STATUS); } catch (Throwable ignored) {}
            if (firstFix) {
                try { l.onGpsStatusChanged(GpsStatus.GPS_EVENT_FIRST_FIX); } catch (Throwable ignored) {}
            }
        }
    }

    private boolean registerGnssStatus(GnssStatus.Callback callback, Executor executor, Handler handler) {
        if (callback == null) return false;
        GnssCallbackReg reg = new GnssCallbackReg(callback, executor, handler);
        synchronized (sRegistrations) {
            for (GnssCallbackReg r : sGnssCallbacks) if (r.callback == callback) return true;
            sGnssCallbacks.add(reg);
            if (sFirstListenerAtMs < 0) sFirstListenerAtMs = SystemClock.elapsedRealtime();
            ensurePollingLocked();
        }
        reg.post(() -> { try { callback.onStarted(); } catch (Throwable ignored) {} });
        GnssStatus status = huskGnssStatus(huskFix(GPS_PROVIDER));
        reg.post(() -> { try { callback.onSatelliteStatusChanged(status); } catch (Throwable ignored) {} });
        return true;
    }

    public boolean registerGnssStatusCallback(GnssStatus.Callback callback) {
        return registerGnssStatus(callback, null, null);
    }

    public boolean registerGnssStatusCallback(GnssStatus.Callback callback, Handler handler) {
        return registerGnssStatus(callback, null, handler);
    }

    public boolean registerGnssStatusCallback(Executor executor, GnssStatus.Callback callback) {
        return registerGnssStatus(callback, executor, null);
    }

    public void unregisterGnssStatusCallback(GnssStatus.Callback callback) {
        ArrayList<GnssCallbackReg> removed = new ArrayList<>();
        synchronized (sRegistrations) {
            sGnssCallbacks.removeIf(r -> {
                if (r.callback == callback) { removed.add(r); return true; }
                return false;
            });
        }
        for (GnssCallbackReg r : removed)
            r.post(() -> { try { r.callback.onStopped(); } catch (Throwable ignored) {} });
    }

    public GnssCapabilities getGnssCapabilities() { return GnssCapabilities.empty(); }
    public String getGnssHardwareModelName() { return ""; }
    public int getGnssYearOfHardware() { return 2020; }
    public int getGnssBatchSize() { return 0; }
    public List<GnssAntennaInfo> getGnssAntennaInfos() { return new ArrayList<>(); }
    public void flushGnssBatch() {}
    public void injectGnssMeasurementCorrections(GnssMeasurementCorrections corrections) {}

    public boolean registerGnssMeasurementsCallback(GnssMeasurementsEvent.Callback callback) { return callback != null; }
    public boolean registerGnssMeasurementsCallback(GnssMeasurementsEvent.Callback callback, Handler handler) { return callback != null; }
    public boolean registerGnssMeasurementsCallback(Executor executor, GnssMeasurementsEvent.Callback callback) { return callback != null; }
    public boolean registerGnssMeasurementsCallback(GnssRequest request, Executor executor, GnssMeasurementsEvent.Callback callback) { return callback != null; }
    public boolean registerGnssMeasurementsCallback(GnssMeasurementRequest request, Executor executor, GnssMeasurementsEvent.Callback callback) { return callback != null; }
    public void unregisterGnssMeasurementsCallback(GnssMeasurementsEvent.Callback callback) {}

    public boolean registerGnssNavigationMessageCallback(GnssNavigationMessage.Callback callback) { return callback != null; }
    public boolean registerGnssNavigationMessageCallback(GnssNavigationMessage.Callback callback, Handler handler) { return callback != null; }
    public boolean registerGnssNavigationMessageCallback(Executor executor, GnssNavigationMessage.Callback callback) { return callback != null; }
    public void unregisterGnssNavigationMessageCallback(GnssNavigationMessage.Callback callback) {}

    public boolean registerGnssBatchedLocationCallback(long batchingPeriodMillis, boolean wakeOnFifoFull,
                                                       BatchedLocationCallback callback, Handler handler) { return false; }
    public boolean unregisterGnssBatchedLocationCallback(BatchedLocationCallback callback) { return false; }

    public boolean registerAntennaInfoListener(Executor executor, GnssAntennaInfo.Listener listener) { return listener != null; }
    public void unregisterAntennaInfoListener(GnssAntennaInfo.Listener listener) {}

    public void addProviderRequestChangedListener(Executor executor,
                                                  android.location.provider.ProviderRequest.ChangedListener listener) {}
    public void removeProviderRequestChangedListener(android.location.provider.ProviderRequest.ChangedListener listener) {}

    // ------------------------------------------------------------------ legacy GPS status / NMEA

    public GpsStatus getGpsStatus(GpsStatus status) {
        return status != null ? status : GpsStatus.create(huskGnssStatus(huskFix(GPS_PROVIDER)), 0);
    }

    public boolean addGpsStatusListener(GpsStatus.Listener listener) {
        if (listener == null) return false;
        synchronized (sRegistrations) {
            if (!sGpsStatusListeners.contains(listener)) sGpsStatusListeners.add(listener);
            if (sFirstListenerAtMs < 0) sFirstListenerAtMs = SystemClock.elapsedRealtime();
            ensurePollingLocked();
        }
        try { listener.onGpsStatusChanged(GpsStatus.GPS_EVENT_STARTED); } catch (Throwable ignored) {}
        try { listener.onGpsStatusChanged(GpsStatus.GPS_EVENT_SATELLITE_STATUS); } catch (Throwable ignored) {}
        return true;
    }

    public void removeGpsStatusListener(GpsStatus.Listener listener) {
        synchronized (sRegistrations) { sGpsStatusListeners.remove(listener); }
    }

    public boolean addGpsMeasurementListener(GpsMeasurementsEvent.Listener listener) { return listener != null; }
    public void removeGpsMeasurementListener(GpsMeasurementsEvent.Listener listener) {}
    public boolean addGpsNavigationMessageListener(GpsNavigationMessageEvent.Listener listener) { return listener != null; }
    public void removeGpsNavigationMessageListener(GpsNavigationMessageEvent.Listener listener) {}

    public boolean addNmeaListener(OnNmeaMessageListener listener) {
        if (listener == null) return false;
        synchronized (sRegistrations) {
            if (!sNmeaListeners.contains(listener)) sNmeaListeners.add(listener);
            ensurePollingLocked();
        }
        return true;
    }

    public boolean addNmeaListener(OnNmeaMessageListener listener, Handler handler) {
        return addNmeaListener(listener);
    }

    public boolean addNmeaListener(Executor executor, OnNmeaMessageListener listener) {
        return addNmeaListener(listener);
    }

    public boolean addNmeaListener(GpsStatus.NmeaListener listener) { return listener != null; }

    public void removeNmeaListener(OnNmeaMessageListener listener) {
        synchronized (sRegistrations) { sNmeaListeners.remove(listener); }
    }

    public void removeNmeaListener(GpsStatus.NmeaListener listener) {}

    private static void dispatchNmea(Location fix) {
        ArrayList<Object> listeners;
        synchronized (sRegistrations) { listeners = new ArrayList<>(sNmeaListeners); }
        if (listeners.isEmpty()) return;
        String[] sentences = nmeaSentences(fix);
        long ts = fix.getTime();
        for (Object o : listeners) {
            if (o instanceof OnNmeaMessageListener) {
                for (String s : sentences) {
                    try { ((OnNmeaMessageListener) o).onNmeaMessage(s, ts); } catch (Throwable ignored) {}
                }
            }
        }
    }

    private static String nmeaChecksum(String body) {
        int cs = 0;
        for (int i = 0; i < body.length(); i++) cs ^= body.charAt(i);
        return String.format(Locale.US, "$%s*%02X\r\n", body, cs);
    }

    private static String nmeaLatLon(double value, boolean lat) {
        double abs = Math.abs(value);
        int deg = (int) abs;
        double min = (abs - deg) * 60.0;
        return String.format(Locale.US, lat ? "%02d%07.4f" : "%03d%07.4f", deg, min);
    }

    private static String[] nmeaSentences(Location fix) {
        java.util.Calendar cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
        cal.setTimeInMillis(fix.getTime());
        String time = String.format(Locale.US, "%02d%02d%02d.00",
                cal.get(java.util.Calendar.HOUR_OF_DAY), cal.get(java.util.Calendar.MINUTE),
                cal.get(java.util.Calendar.SECOND));
        String date = String.format(Locale.US, "%02d%02d%02d",
                cal.get(java.util.Calendar.DAY_OF_MONTH), cal.get(java.util.Calendar.MONTH) + 1,
                cal.get(java.util.Calendar.YEAR) % 100);
        String lat = nmeaLatLon(fix.getLatitude(), true);
        String ns = fix.getLatitude() >= 0 ? "N" : "S";
        String lon = nmeaLatLon(fix.getLongitude(), false);
        String ew = fix.getLongitude() >= 0 ? "E" : "W";
        double alt = fix.hasAltitude() ? fix.getAltitude() : 0;
        double speedKn = fix.hasSpeed() ? fix.getSpeed() * 1.943844 : 0;
        double course = fix.hasBearing() ? fix.getBearing() : 0;
        String gga = nmeaChecksum(String.format(Locale.US,
                "GPGGA,%s,%s,%s,%s,%s,1,08,1.0,%.1f,M,0.0,M,,", time, lat, ns, lon, ew, alt));
        String rmc = nmeaChecksum(String.format(Locale.US,
                "GPRMC,%s,A,%s,%s,%s,%s,%.2f,%.2f,%s,,,A", time, lat, ns, lon, ew, speedKn, course, date));
        return new String[]{gga, rmc};
    }

    // ------------------------------------------------------------------ misc system surface

    public PackageTagsList getAdasAllowlist() { return null; }
    public PackageTagsList getIgnoreSettingsAllowlist() { return null; }
    public String[] getBackgroundThrottlingWhitelist() { return new String[0]; }
    public String[] getIgnoreSettingsWhitelist() { return new String[0]; }
    public String getExtraLocationControllerPackage() { return null; }
    public boolean isExtraLocationControllerPackageEnabled() { return false; }
    public void setExtraLocationControllerPackage(String packageName) {}
    public void setExtraLocationControllerPackageEnabled(boolean enabled) {}
    public void setLocationControllerExtraPackage(String packageName) {}
    public void setLocationControllerExtraPackageEnabled(boolean enabled) {}
    public boolean isAdasGnssLocationEnabled() { return false; }
    public void setAdasGnssLocationEnabled(boolean enabled) {}
    public boolean isAutomotiveGnssSuspended() { return false; }
    public void setAutomotiveGnssSuspended(boolean suspended) {}
}
