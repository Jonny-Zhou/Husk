package android.taobao.windvane.jsbridge;

import android.taobao.windvane.webview.IWVWebView;

/** A windvane plugin call's callback: success/error deliver the result to the page's JS
 *  bridge (window.WindVane.callBack), as the windvane core does. */
public class WVCallBackContext {
    private final String mCallbackId;
    private final IWVWebView mWebView;
    private boolean mDone;

    public WVCallBackContext(String callbackId, IWVWebView webView) { mCallbackId = callbackId; mWebView = webView; }
    public WVCallBackContext(IWVWebView webView) { this(null, webView); }
    public WVCallBackContext() { this(null, null); }

    public IWVWebView getWebview() { return mWebView; }
    public String getCallbackId() { return mCallbackId; }

    public void success() { deliver(new WVResult()); }
    public void success(String data) { deliver(new WVResult(data)); }
    public void success(WVResult result) { deliver(result != null ? result : new WVResult()); }
    public void error() { WVResult r = new WVResult(); r.setResult(WVResult.FAIL); deliver(r); }
    public void error(String data) { WVResult r = new WVResult(data); r.setResult(WVResult.FAIL); deliver(r); }
    public void error(WVResult result) {
        WVResult r = result != null ? result : new WVResult();
        r.setResult(WVResult.FAIL);
        deliver(r);
    }

    private void deliver(WVResult r) {
        if (mDone) return;
        mDone = true;
        android.util.Log.d("WindVane", "callback " + mCallbackId + " -> " + r.toJson());
        if (mWebView instanceof android.webkit.WebView && mCallbackId != null) {
            String js = "javascript:window.WindVane&&window.WindVane.callBack&&window.WindVane.callBack('"
                + mCallbackId.replace("'", "\\'") + "', '" + r.toJson().replace("\\", "\\\\").replace("'", "\\'") + "')";
            ((android.webkit.WebView) mWebView).evaluateJavascript(js, null);
        }
    }
}
