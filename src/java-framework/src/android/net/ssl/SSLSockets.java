package android.net.ssl;

import javax.net.ssl.SSLSocket;

/** Conscrypt socket options stand-in: Husk's TLS stack does not expose these knobs; calls are accepted and ignored. */
public final class SSLSockets {
    private SSLSockets() {}

    public static boolean isSupportedSocket(SSLSocket socket) { return false; }
    public static void setUseSessionTickets(SSLSocket socket, boolean useSessionTickets) {}
    public static void setHostname(SSLSocket socket, String hostname) {}
    public static String getHostname(SSLSocket socket) { return null; }
    public static void setAlpnProtocols(SSLSocket socket, String[] protocols) {}
    public static String[] getAlpnSelectedProtocol(SSLSocket socket) { return new String[0]; }
    public static void setApplicationProtocols(SSLSocket socket, String[] protocols) {}
    public static String getApplicationProtocol(SSLSocket socket) { return null; }
    public static byte[] exportKeyingMaterial(SSLSocket socket, String label, byte[] context, int length) { return new byte[0]; }
    public static void setChannelIdEnabled(SSLSocket socket, boolean enabled) {}
    public static boolean isChannelIdEnabled(SSLSocket socket) { return false; }
    public static byte[] getChannelId(SSLSocket socket) { return new byte[0]; }
    public static void setChannelIdPrivateKey(SSLSocket socket, java.security.PrivateKey privateKey) {}
}
