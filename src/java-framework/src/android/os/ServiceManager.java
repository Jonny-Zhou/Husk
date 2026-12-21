package android.os;

/** The binder services Husk serves itself, in this process: "package" is the package
 * manager (hidden-API callers such as MT管理器 reach installs through it). Everything
 * else answers as a missing service does on Android. */
public final class ServiceManager {
    private ServiceManager() {}

    private static IBinder sPackage;
    private static synchronized IBinder packageService() {
        if (sPackage == null) sPackage = new android.content.pm.IPackageManager.Local();
        return sPackage;
    }
    public static IBinder getService(String name) { return "package".equals(name) ? packageService() : null; }
    public static IServiceManager getIServiceManager() {
        return new IServiceManager() {
            @Override public IBinder asBinder() { return null; }
        };
    }
    public static IBinder checkService(String name) { return getService(name); }
    public static IBinder getServiceOrThrow(String name) throws ServiceNotFoundException {
        IBinder s = getService(name);
        if (s == null) throw new ServiceNotFoundException(name);
        return s;
    }
    public static void addService(String name, IBinder service) {}
    public static void addService(String name, IBinder service, boolean allowIsolated) {}
    public static String[] listServices() { return new String[] { "package" }; }
    public static boolean isDeclared(String name) { return "package".equals(name); }
    public static String[] getDeclaredInstances(String iface) { return new String[0]; }
    public static void initServiceCache(java.util.Map<String, IBinder> cache) {}
}
