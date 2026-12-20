package android.taobao.util;
/** Alibaba log facade stub: forwards to android.util.Log. */
public class TaoLog {
    public static void Logd(String tag, String msg) { android.util.Log.d(tag, msg); }
    public static void Loge(String tag, String msg) { android.util.Log.e(tag, msg); }
}
