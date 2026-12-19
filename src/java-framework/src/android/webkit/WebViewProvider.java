package android.webkit;
/** Hidden WebView provider interface; present so reflective probes resolve. */
public interface WebViewProvider {
    interface ViewDelegate {
        void onDraw(android.graphics.Canvas canvas);
        void onDetachedFromWindow();
        void onWindowVisibilityChanged(int visibility);
    }
    ViewDelegate getViewDelegate();
    WebViewRenderProcess getWebViewRenderProcess();
    WebViewRenderProcessClient getWebViewRenderProcessClient();
    void setWebViewRenderProcessClient(java.util.concurrent.Executor executor, WebViewRenderProcessClient client);
    void setWebChromeClient(WebChromeClient client);
    void setWebViewClient(WebViewClient client);
}
