package org.apache.http;

import java.util.Locale;

/** Compile-time stand-in for the legacy Apache HttpClient API (runtime classes come from org.apache.http.legacy). */
public interface HttpResponse {
    StatusLine getStatusLine();
    void setStatusLine(StatusLine statusLine);
    void setStatusLine(ProtocolVersion ver, int code);
    void setStatusLine(ProtocolVersion ver, int code, String reason);
    void setStatusCode(int code) throws IllegalStateException;
    void setReasonPhrase(String reason) throws IllegalStateException;
    HttpEntity getEntity();
    void setEntity(HttpEntity entity);
    Locale getLocale();
    void setLocale(Locale loc);
}
