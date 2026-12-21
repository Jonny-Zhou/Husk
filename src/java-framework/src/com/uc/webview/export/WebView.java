package com.uc.webview.export;

import android.content.Context;
import android.util.AttributeSet;

/** UC's WebView surface over the platform WebView (windvane shim): the settings and client
 *  types are UC's, the engine is Husk's WKWebView bridge. */
public class WebView extends android.webkit.WebView implements android.taobao.windvane.webview.IWVWebView {
    private WebSettings mUcSettings;
    private WebViewClient mUcClient;

    public WebView(Context context) { super(context); }
    public WebView(Context context, AttributeSet attrs) { super(context, attrs); }
    public WebView(Context context, AttributeSet attrs, int defStyleAttr) { super(context, attrs, defStyleAttr); }

    @Override public WebSettings getSettings() {
        if (mUcSettings == null) mUcSettings = new WebSettings(super.getSettings());
        return mUcSettings;
    }

    public void setWebViewClient(WebViewClient client) {
        mUcClient = client;
        if (client == null) { super.setWebViewClient(new android.webkit.WebViewClient()); return; }
        super.setWebViewClient(new android.webkit.WebViewClient() {
            @Override public void onPageStarted(android.webkit.WebView view, String url, android.graphics.Bitmap favicon) {
                client.onPageStarted(WebView.this, url, favicon);
            }
            @Override public void onPageFinished(android.webkit.WebView view, String url) {
                client.onPageFinished(WebView.this, url);
            }
            @Override public void onReceivedError(android.webkit.WebView view, int errorCode, String description, String failingUrl) {
                client.onReceivedError(WebView.this, errorCode, description, failingUrl);
            }
            @Override public void onReceivedError(android.webkit.WebView view, android.webkit.WebResourceRequest request, android.webkit.WebResourceError error) {
                client.onReceivedError(WebView.this, error != null ? error.getErrorCode() : -1,
                    error != null && error.getDescription() != null ? error.getDescription().toString() : "",
                    request != null && request.getUrl() != null ? request.getUrl().toString() : "");
            }
            @Override public void onReceivedSslError(android.webkit.WebView view, final android.webkit.SslErrorHandler handler, android.net.http.SslError error) {
                client.onReceivedSslError(WebView.this, new SslErrorHandler() {
                    @Override public void proceed() { handler.proceed(); }
                    @Override public void cancel() { handler.cancel(); }
                }, error);
            }
            @Override public boolean shouldOverrideUrlLoading(android.webkit.WebView view, String url) {
                return client.shouldOverrideUrlLoading(WebView.this, url);
            }
            @Override public boolean shouldOverrideUrlLoading(android.webkit.WebView view, android.webkit.WebResourceRequest request) {
                return client.shouldOverrideUrlLoading(WebView.this, request);
            }
            @Override public void onLoadResource(android.webkit.WebView view, String url) {
                client.onLoadResource(WebView.this, url);
            }
            @Override public void doUpdateVisitedHistory(android.webkit.WebView view, String url, boolean isReload) {
                client.doUpdateVisitedHistory(WebView.this, url, isReload);
            }
        });
    }

    public WebViewClient getUcWebViewClient() { return mUcClient; }

    public void setDownloadListener(final DownloadListener listener) {
        if (listener == null) { super.setDownloadListener(null); return; }
        super.setDownloadListener((url, userAgent, contentDisposition, mimetype, contentLength) ->
            listener.onDownloadStart(url, userAgent, contentDisposition, mimetype, contentLength));
    }

    public void addJsObject(String name, Object object) { addJavascriptInterface(object, name); }
    public void coreDestroy() { destroy(); }
}
