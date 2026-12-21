package android.taobao.windvane.webview;

/** The webview handle windvane plugins call back through. Kept to the surface apps link
 *  against here; the app's own windvane core drives the rest. */
public interface IWVWebView {
    android.content.Context getContext();
    void loadUrl(String url);
    String getUrl();
    default Object getJsObject(String name) { return null; }
}
