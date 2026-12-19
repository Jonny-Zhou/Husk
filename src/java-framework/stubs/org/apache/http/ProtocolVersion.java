package org.apache.http;
public class ProtocolVersion {
    public ProtocolVersion(String protocol, int major, int minor) {}
    public String getProtocol() { return "HTTP"; }
    public int getMajor() { return 1; }
    public int getMinor() { return 1; }
}
