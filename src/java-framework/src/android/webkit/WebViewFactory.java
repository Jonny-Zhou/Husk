package android.webkit;

/** The WebView provider apps reach through WebViewFactory.getProvider(): Husk's own WebView
 *  behind the platform's provider shape, so provider probes answer instead of null. */
public class WebViewFactory {
    private static final WebViewFactoryProvider sProvider = new HuskProvider();

    public static WebViewFactoryProvider getProvider() { return sProvider; }

    private static final class HuskProvider implements WebViewFactoryProvider {
        private WebStorage mWebStorage;
        private WebViewRenderProcessClient mRenderProcessClient;

        @Override public WebViewProvider createWebView(WebView webview, WebView.PrivateAccess privateAccess) {
            return new HuskWebViewProvider(webview);
        }
        @Override public CookieManager getCookieManager() { return CookieManager.getInstance(); }
        @Override public GeolocationPermissions getGeolocationPermissions() { return GeolocationPermissions.getInstance(); }
        @Override public PacProcessor getPacProcessor() { return PacProcessor.getInstance(); }
        @Override public ServiceWorkerController getServiceWorkerController() { return ServiceWorkerController.getInstance(); }
        @Override public WebViewDatabase getWebViewDatabase() { return getWebViewDatabase(husk.ContextImpl.app()); }
        @Override public WebViewDatabase getWebViewDatabase(android.content.Context context) { return WebViewDatabase.getInstance(context); }
        @Override public synchronized WebStorage getWebStorage() {
            if (mWebStorage == null) mWebStorage = WebStorage.getInstance();
            return mWebStorage;
        }
        @Override public ClassLoader getWebViewClassLoader() { return WebView.class.getClassLoader(); }
        @Override public WebIconDatabase getWebIconDatabase() { return WebIconDatabase.getInstance(); }
        @Override public TokenBindingService getTokenBindingService() { return TokenBindingService.getInstance(); }
        @Override public TracingController getTracingController() { return TracingController.getInstance(); }
        @Override public WebViewRenderProcess getWebViewRenderProcess() { return null; }
        @Override public WebViewRenderProcessClient getWebViewRenderProcessClient() { return mRenderProcessClient; }
        @Override public void setWebViewRenderProcessClient(java.util.concurrent.Executor executor, WebViewRenderProcessClient client) {
            mRenderProcessClient = client;
        }
        @Override public Statics getStatics() { return new Statics() {}; }
    }

    private static final class HuskWebViewProvider implements WebViewProvider {
        private final WebView mWebView;
        private WebViewRenderProcessClient mRenderProcessClient;

        HuskWebViewProvider(WebView webview) { mWebView = webview; }

        @Override public ViewDelegate getViewDelegate() {
            return new ViewDelegate() {
                @Override public void onDraw(android.graphics.Canvas canvas) {}
                @Override public void onDetachedFromWindow() {}
                @Override public void onWindowVisibilityChanged(int visibility) {}
            };
        }
        @Override public WebViewRenderProcess getWebViewRenderProcess() { return null; }
        @Override public WebViewRenderProcessClient getWebViewRenderProcessClient() { return mRenderProcessClient; }
        @Override public void setWebViewRenderProcessClient(java.util.concurrent.Executor executor, WebViewRenderProcessClient client) {
            mRenderProcessClient = client;
        }
        @Override public void setWebChromeClient(WebChromeClient client) { if (mWebView != null) mWebView.setWebChromeClient(client); }
        @Override public void setWebViewClient(WebViewClient client) { if (mWebView != null) mWebView.setWebViewClient(client); }
    }
}
