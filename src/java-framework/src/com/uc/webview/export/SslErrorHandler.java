package com.uc.webview.export;

/** UC's SSL error handler surface (windvane shim). */
public abstract class SslErrorHandler {
    public abstract void proceed();
    public abstract void cancel();
}
