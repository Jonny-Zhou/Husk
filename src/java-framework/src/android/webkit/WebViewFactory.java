package android.webkit;
/** Hidden WebView factory; present so reflective probes resolve (the core hosts its own WebView). */
public class WebViewFactory {
    public static WebViewFactoryProvider getProvider() { return null; }
}
