package android.net.sip;
/** SIP profile descriptor; inert (no SIP stack here). */
public class SipProfile {
    private final String mUri;
    private SipProfile(String uri) { mUri = uri; }
    public String getUriString() { return mUri; }

    public static class Builder {
        private final String mUser, mDomain;
        private String mPassword;
        public Builder(String userName, String serverDomain) { mUser = userName; mDomain = serverDomain; }
        public Builder setPassword(String password) { mPassword = password; return this; }
        public SipProfile build() { return new SipProfile("sip:" + mUser + "@" + mDomain); }
    }
}
