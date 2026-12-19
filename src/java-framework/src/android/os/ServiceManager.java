package android.os;

/** No binder service registry on Husk: lookups return null, as a missing service does on Android. */
public final class ServiceManager {
    private ServiceManager() {}

    public static IBinder getService(String name) { return null; }
    public static IBinder checkService(String name) { return null; }
    public static IBinder getServiceOrThrow(String name) throws ServiceNotFoundException {
        throw new ServiceNotFoundException(name);
    }
    public static void addService(String name, IBinder service) {}
    public static void addService(String name, IBinder service, boolean allowIsolated) {}
    public static String[] listServices() { return new String[0]; }
    public static boolean isDeclared(String name) { return false; }
    public static String[] getDeclaredInstances(String iface) { return new String[0]; }
    public static void initServiceCache(java.util.Map<String, IBinder> cache) {}
}
