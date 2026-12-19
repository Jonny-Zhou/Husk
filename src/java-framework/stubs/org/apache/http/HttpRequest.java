package org.apache.http;
public interface HttpRequest {
    RequestLine getRequestLine();
    void addHeader(Header header);
    void addHeader(String name, String value);
    void setHeader(Header header);
    void setHeader(String name, String value);
    void setHeaders(Header[] headers);
    void removeHeader(Header header);
    void removeHeaders(String name);
    Header getFirstHeader(String name);
    Header getLastHeader(String name);
    Header[] getHeaders(String name);
    Header[] getAllHeaders();
    boolean containsHeader(String name);
    org.apache.http.params.HttpParams getParams();
    void setParams(org.apache.http.params.HttpParams params);
}
