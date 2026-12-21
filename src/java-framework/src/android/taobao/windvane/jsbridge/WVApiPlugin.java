package android.taobao.windvane.jsbridge;

import android.content.Context;
import android.taobao.windvane.webview.IWVWebView;

/** Base class of a windvane JS-API plugin: apps subclass it and register with WVPluginManager. */
public abstract class WVApiPlugin {
    protected Context mContext;
    protected IWVWebView mWebView;

    public void initialize(Context context, IWVWebView webView) { mContext = context; mWebView = webView; }
    public abstract boolean execute(String action, String params, WVCallBackContext callback);
    public void onDestroy() {}
}
