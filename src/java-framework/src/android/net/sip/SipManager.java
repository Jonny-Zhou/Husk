package android.net.sip;
/** SIP service handle; no SIP stack here, answers unsupported. */
public class SipManager {
    public static SipManager newInstance(android.content.Context context) { return null; }
    public static boolean isApiSupported(android.content.Context context) { return false; }
    public static boolean isVoipSupported(android.content.Context context) { return false; }
    public void open(SipProfile localProfile) {}
    public void open(SipProfile localProfile, android.app.PendingIntent incomingCallPendingIntent, SipRegistrationListener listener) {}
    public void close(String localProfileUri) {}
}
