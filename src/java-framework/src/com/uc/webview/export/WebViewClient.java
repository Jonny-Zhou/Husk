package com.uc.webview.export;

/** UC's WebViewClient surface (windvane shim); events arrive from the platform client adapter. */
public class WebViewClient {
    public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {}
    public void onPageFinished(WebView view, String url) {}
    public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {}
    public void onReceivedSslError(WebView view, SslErrorHandler handler, android.net.http.SslError error) { handler.cancel(); }
    public boolean shouldOverrideUrlLoading(WebView view, String url) { return false; }
    public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) {
        return request != null && request.getUrl() != null && shouldOverrideUrlLoading(view, request.getUrl().toString());
    }
    public void onLoadResource(WebView view, String url) {}
    public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {}
    public void onReceivedHttpAuthRequest(WebView view, android.webkit.HttpAuthHandler handler, String host, String realm) { handler.cancel(); }
    public void onFormResubmission(WebView view, android.os.Message dontResend, android.os.Message resend) { dontResend.sendToTarget(); }
    public void onUnhandledKeyEvent(WebView view, android.view.KeyEvent event) {}
    public boolean shouldOverrideKeyEvent(WebView view, android.view.KeyEvent event) { return false; }
    public void onScaleChanged(WebView view, float oldScale, float newScale) {}
    public void onReceivedLoginRequest(WebView view, String realm, String account, String args) {}
}
