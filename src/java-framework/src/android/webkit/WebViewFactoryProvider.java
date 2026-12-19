package android.webkit;
/** Hidden WebView provider interface; present so reflective probes resolve. */
public interface WebViewFactoryProvider {
    interface Statics {}
    WebViewProvider createWebView(WebView webview, WebView.PrivateAccess privateAccess);
    CookieManager getCookieManager();
    GeolocationPermissions getGeolocationPermissions();
    PacProcessor getPacProcessor();
    ServiceWorkerController getServiceWorkerController();
    WebViewDatabase getWebViewDatabase();
    WebIconDatabase getWebIconDatabase();
    TokenBindingService getTokenBindingService();
    TracingController getTracingController();
    WebViewRenderProcess getWebViewRenderProcess();
    WebViewRenderProcessClient getWebViewRenderProcessClient();
    void setWebViewRenderProcessClient(java.util.concurrent.Executor executor, WebViewRenderProcessClient client);
    Statics getStatics();
}
