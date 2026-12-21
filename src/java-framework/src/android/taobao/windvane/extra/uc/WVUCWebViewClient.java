package android.taobao.windvane.extra.uc;

import android.content.Context;

/** Windvane's UC WebView client base (apps subclass it for their H5 containers). */
public class WVUCWebViewClient extends com.uc.webview.export.WebViewClient {
    protected final Context mContext;
    public WVUCWebViewClient(Context context) { mContext = context; }
    public WVUCWebViewClient() { mContext = null; }
}
