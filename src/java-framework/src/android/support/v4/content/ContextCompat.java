package android.support.v4.content;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.os.Bundle;

/** The support library's ContextCompat surface some SDKs link against (apps that use the
 *  support library heavily bundle it; this covers the link surface). */
public class ContextCompat {
    public static int getColor(Context context, int id) { return context.getResources().getColor(id); }
    public static ColorStateList getColorStateList(Context context, int id) { return context.getResources().getColorStateList(id); }
    public static Drawable getDrawable(Context context, int id) { return context.getResources().getDrawable(id); }
    public static int checkSelfPermission(Context context, String permission) { return context.checkSelfPermission(permission); }
    public static void startActivity(Context context, Intent intent, Bundle options) { context.startActivity(intent, options); }
    public static void startActivities(Context context, Intent[] intents, Bundle options) {
        for (Intent i : intents) context.startActivity(i, options);
    }
    public static boolean startForegroundService(Context context, Intent intent) {
        return context.startForegroundService(intent) != null;
    }
    public static Context createDeviceProtectedStorageContext(Context context) { return context; }
    public static boolean isDeviceProtectedStorage(Context context) { return false; }
    public static java.io.File getDataDir(Context context) { return context.getDataDir(); }
    public static java.io.File[] getExternalFilesDirs(Context context, String type) {
        java.io.File f = context.getExternalFilesDir(type);
        return f != null ? new java.io.File[] { f } : new java.io.File[0];
    }
    public static java.io.File[] getExternalCacheDirs(Context context) {
        java.io.File f = context.getExternalCacheDir();
        return f != null ? new java.io.File[] { f } : new java.io.File[0];
    }
    public static java.io.File getNoBackupFilesDir(Context context) { return context.getNoBackupFilesDir(); }
    public static java.io.File getCodeCacheDir(Context context) { return context.getCodeCacheDir(); }
    public static int getColor(Context context, int id, android.content.res.Resources.Theme theme) {
        return context.getResources().getColor(id, theme);
    }
    public static void registerReceiver(Context context, android.content.BroadcastReceiver receiver, android.content.IntentFilter filter, int flags) {
        context.registerReceiver(receiver, filter, flags);
    }
    public static void unregisterReceiver(Context context, android.content.BroadcastReceiver receiver) {
        context.unregisterReceiver(receiver);
    }
    public static int checkPermission(Context context, String permission, int pid, int uid) {
        return context.checkPermission(permission, pid, uid);
    }
    public static String[] getSystemServiceName(Class<?> serviceClass) { return null; }
    public static <T> T getSystemService(Context context, Class<T> serviceClass) { return context.getSystemService(serviceClass); }
    public static java.util.concurrent.Executor getMainExecutor(Context context) { return context.getMainExecutor(); }
}
