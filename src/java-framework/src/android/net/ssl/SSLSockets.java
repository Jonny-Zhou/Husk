package android.net.ssl;

import java.net.Socket;

/** Conscrypt socket options stand-in: Husk's TLS stack does not expose these knobs; calls are accepted and ignored. */
public final class SSLSockets {
    private SSLSockets() {}

    public static boolean isSupportedSocket(Socket socket) { return false; }
    public static void setUseSessionTickets(Socket socket, boolean useSessionTickets) {}
    public static void setHostname(Socket socket, String hostname) {}
    public static String getHostname(Socket socket) { return null; }
    public static void setAlpnProtocols(Socket socket, String[] protocols) {}
    public static String[] getAlpnSelectedProtocol(Socket socket) { return new String[0]; }
    public static void setApplicationProtocols(Socket socket, String[] protocols) {}
    public static String getApplicationProtocol(Socket socket) { return null; }
    public static byte[] exportKeyingMaterial(Socket socket, String label, byte[] context, int length) { return new byte[0]; }
    public static void setChannelIdEnabled(Socket socket, boolean enabled) {}
    public static boolean isChannelIdEnabled(Socket socket) { return false; }
    public static byte[] getChannelId(Socket socket) { return new byte[0]; }
    public static void setChannelIdPrivateKey(Socket socket, java.security.PrivateKey privateKey) {}
}
