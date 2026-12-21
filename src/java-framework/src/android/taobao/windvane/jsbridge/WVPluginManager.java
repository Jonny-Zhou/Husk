package android.taobao.windvane.jsbridge;

import java.util.HashMap;
import java.util.Map;

/** The windvane plugin registry: name -> plugin class/instance, as apps register at startup. */
public class WVPluginManager {
    private static final Map<String, Class<? extends WVApiPlugin>> sClasses = new HashMap<>();
    private static final Map<String, WVApiPlugin> sInstances = new HashMap<>();

    public static void registerPlugin(String name, Class<? extends WVApiPlugin> cls) {
        if (name != null && cls != null) sClasses.put(name, cls);
    }
    public static void registerPlugin(String name, Class<? extends WVApiPlugin> cls, boolean createNow) {
        registerPlugin(name, cls);
        if (createNow && name != null) getPlugin(name);
    }
    public static void registerPlugin(String name, WVApiPlugin plugin) {
        if (name != null && plugin != null) sInstances.put(name, plugin);
    }
    public static void unregisterPlugin(String name) { sClasses.remove(name); sInstances.remove(name); }
    public static boolean hasPlugin(String name) { return sClasses.containsKey(name) || sInstances.containsKey(name); }

    public static WVApiPlugin getPlugin(String name) {
        WVApiPlugin p = sInstances.get(name);
        if (p != null) return p;
        Class<? extends WVApiPlugin> cls = sClasses.get(name);
        if (cls == null) return null;
        try {
            p = cls.newInstance();
            sInstances.put(name, p);
            return p;
        } catch (Throwable t) {
            android.util.Log.w("WindVane", "plugin " + name + " failed to instantiate: " + t);
            return null;
        }
    }
}
