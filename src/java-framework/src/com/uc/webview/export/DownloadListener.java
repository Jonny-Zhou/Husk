package com.uc.webview.export;

/** UC's download listener surface (windvane shim). */
public interface DownloadListener {
    void onDownloadStart(String url, String userAgent, String contentDisposition, String mimetype, long contentLength);
}
