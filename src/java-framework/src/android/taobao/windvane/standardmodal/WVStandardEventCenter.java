package android.taobao.windvane.standardmodal;

import java.util.HashMap;
import java.util.Map;

/** Windvane's standard-event bus (minimal surface: register/fire by event name). */
public class WVStandardEventCenter {
    public interface WVStandardEventListener { void onEvent(String event, Object data); }

    private static final Map<String, java.util.List<WVStandardEventListener>> sListeners = new HashMap<>();

    public static void registerEvent(String event, WVStandardEventListener listener) {
        if (event == null || listener == null) return;
        synchronized (sListeners) {
            sListeners.computeIfAbsent(event, k -> new java.util.ArrayList<>()).add(listener);
        }
    }
    public static void unregisterEvent(String event, WVStandardEventListener listener) {
        synchronized (sListeners) {
            java.util.List<WVStandardEventListener> l = sListeners.get(event);
            if (l != null) l.remove(listener);
        }
    }
    public static void postNotificationToJS(String event, String data) { fireEvent(event, data); }
    public static void postNotificationToJS(android.taobao.windvane.webview.IWVWebView webView, String event, String data) { fireEvent(event, data); }
    public static void fireEvent(String event, Object data) {
        java.util.List<WVStandardEventListener> l;
        synchronized (sListeners) { l = sListeners.get(event); l = l != null ? new java.util.ArrayList<>(l) : null; }
        if (l != null) for (WVStandardEventListener x : l) x.onEvent(event, data);
    }
}
