package org.apache.http;
public class HttpHost {
    public HttpHost(String hostname) {}
    public HttpHost(String hostname, int port) {}
    public HttpHost(String hostname, int port, String scheme) {}
    public String getHostName() { return ""; }
    public int getPort() { return -1; }
    public String getSchemeName() { return "http"; }
}
