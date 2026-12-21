package android.taobao.windvane.extra.uc;

import android.content.Context;
import android.util.AttributeSet;

/** Windvane's UC-kernel WebView, over Husk's WKWebView bridge: the class Taobao-family apps
 *  instantiate for their H5 containers. The UC kernel is not present; the platform engine
 *  answers the same surface. */
public class WVUCWebView extends com.uc.webview.export.WebView {
    public WVUCWebView(Context context) { super(context); }
    public WVUCWebView(Context context, AttributeSet attrs) { super(context, attrs); }
    public WVUCWebView(Context context, AttributeSet attrs, int defStyleAttr) { super(context, attrs, defStyleAttr); }

    public void clearCache() { clearCache(true); }
    public void evaluateJavascript(String script) { evaluateJavascript(script, null); }
    public void onPause() { super.onPause(); }
    public void onResume() { super.onResume(); }
}
