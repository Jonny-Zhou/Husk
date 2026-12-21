package android.media;

import android.os.Handler;
import android.os.PersistableBundle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;

/**
 * DRM scheme probing. Husk has no DRM plugins: no crypto scheme is
 * supported, constructing a MediaDrm for any scheme throws
 * UnsupportedSchemeException exactly as Android does for an unknown scheme,
 * and the instance surface that remains reachable (through reflection or a
 * future plugin) answers safely -- empty lists, unknown levels, and
 * MediaDrmStateException from the session operations -- instead of crashing.
 */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public final class MediaDrm implements AutoCloseable {
    public static final int EVENT_PROVISION_REQUIRED = 1;
    public static final int EVENT_KEY_REQUIRED = 2;
    public static final int EVENT_KEY_EXPIRED = 3;
    public static final int EVENT_VENDOR_DEFINED = 4;
    public static final int EVENT_SESSION_RECLAIMED = 5;

    public static final int KEY_TYPE_STREAMING = 1;
    public static final int KEY_TYPE_OFFLINE = 2;
    public static final int KEY_TYPE_RELEASE = 3;

    public static final int CERTIFICATE_TYPE_NONE = 0;
    public static final int CERTIFICATE_TYPE_X509 = 1;

    public static final String PROPERTY_VENDOR = "vendor";
    public static final String PROPERTY_VERSION = "version";
    public static final String PROPERTY_DESCRIPTION = "description";
    public static final String PROPERTY_ALGORITHMS = "algorithms";
    public static final String PROPERTY_DEVICE_UNIQUE_ID = "deviceUniqueId";

    public static final int SECURITY_LEVEL_UNKNOWN = 0;
    public static final int SECURITY_LEVEL_SW_SECURE_CRYPTO = 1;
    public static final int SECURITY_LEVEL_SW_SECURE_DECODE = 2;
    public static final int SECURITY_LEVEL_HW_SECURE_CRYPTO = 3;
    public static final int SECURITY_LEVEL_HW_SECURE_DECODE = 4;
    public static final int SECURITY_LEVEL_HW_SECURE_ALL = 5;
    public static final int SECURITY_LEVEL_MAX = 6;

    public static final int HDCP_LEVEL_UNKNOWN = 0;
    public static final int HDCP_NONE = 1;
    public static final int HDCP_V1 = 2;
    public static final int HDCP_V2 = 3;
    public static final int HDCP_V2_1 = 4;
    public static final int HDCP_V2_2 = 5;
    public static final int HDCP_V2_3 = 6;
    public static final int HDCP_NO_DIGITAL_OUTPUT = Integer.MAX_VALUE;

    public static final int OFFLINE_LICENSE_STATE_UNKNOWN = 0;
    public static final int OFFLINE_LICENSE_STATE_USABLE = 1;
    public static final int OFFLINE_LICENSE_STATE_RELEASED = 2;

    private final HashMap<String, String> mStringProps = new HashMap<>();
    private final HashMap<String, byte[]> mByteProps = new HashMap<>();
    private OnEventListener mOnEventListener;
    private OnExpirationUpdateListener mOnExpirationUpdateListener;
    private OnKeyStatusChangeListener mOnKeyStatusChangeListener;
    private OnSessionLostStateListener mOnSessionLostStateListener;
    private boolean mReleased;

    public MediaDrm(UUID uuid) throws UnsupportedSchemeException {
        if (uuid == null) throw new NullPointerException("uuid is null");
        throw new UnsupportedSchemeException("Unsupported DRM scheme: " + uuid);
    }

    /** Inert instance for reflection; the public constructor always throws. */
    MediaDrm() {}

    // ------------------------------------------------------------------ probing

    public static boolean isCryptoSchemeSupported(UUID uuid) { return false; }

    public static boolean isCryptoSchemeSupported(UUID uuid, String mimeType) { return false; }

    public static boolean isCryptoSchemeSupported(UUID uuid, String mimeType, int securityLevel) { return false; }

    public static List<UUID> getSupportedCryptoSchemes() { return new ArrayList<>(); }

    public static int getMaxSecurityLevel() { return SECURITY_LEVEL_UNKNOWN; }

    public boolean requiresSecureDecoder(String mime) { return false; }

    public boolean requiresSecureDecoder(String mime, int securityLevel) { return false; }

    // ------------------------------------------------------------------ properties

    public String getPropertyString(String propertyName) {
        if (propertyName == null) throw new NullPointerException("propertyName is null");
        String set = mStringProps.get(propertyName);
        if (set != null) return set;
        switch (propertyName) {
            case PROPERTY_VENDOR: return "Husk";
            case PROPERTY_VERSION: return "1.0";
            case PROPERTY_DESCRIPTION: return "Husk MediaDrm (no DRM schemes supported)";
            case PROPERTY_ALGORITHMS: return "";
            case PROPERTY_DEVICE_UNIQUE_ID: return "";
            default: throw new IllegalArgumentException("Invalid property name: " + propertyName);
        }
    }

    public void setPropertyString(String propertyName, String value) {
        if (propertyName == null) throw new NullPointerException("propertyName is null");
        if (value == null) mStringProps.remove(propertyName);
        else mStringProps.put(propertyName, value);
    }

    public byte[] getPropertyByteArray(String propertyName) {
        if (propertyName == null) throw new NullPointerException("propertyName is null");
        byte[] set = mByteProps.get(propertyName);
        if (set != null) return set.clone();
        if (PROPERTY_DEVICE_UNIQUE_ID.equals(propertyName)) return deviceUniqueId();
        throw new IllegalArgumentException("Invalid property name: " + propertyName);
    }

    public void setPropertyByteArray(String propertyName, byte[] value) {
        if (propertyName == null) throw new NullPointerException("propertyName is null");
        if (value == null) mByteProps.remove(propertyName);
        else mByteProps.put(propertyName, value.clone());
    }

    private static byte[] deviceUniqueId() {
        // stable per-install stand-in: apps use this only as an opaque id
        byte[] seed = "husk-mediadrm-device-unique-id".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] id = new byte[32];
        for (int i = 0; i < id.length; i++) id[i] = (byte) (seed[i % seed.length] * 31 + i);
        return id;
    }

    // ------------------------------------------------------------------ sessions (unsupported, safely)

    private static MediaDrmStateException unsupported(String what) {
        return new MediaDrmStateException(ErrorCodes.ERROR_UNSUPPORTED_OPERATION,
                what + ": no DRM schemes are supported");
    }

    public byte[] openSession() { throw unsupported("openSession"); }

    public byte[] openSession(int securityLevel) { throw unsupported("openSession"); }

    public void closeSession(byte[] sessionId) {}

    public KeyRequest getKeyRequest(byte[] scope, byte[] init, String mimeType, int keyType,
                                    HashMap<String, String> optionalParameters) {
        throw unsupported("getKeyRequest");
    }

    public byte[] provideKeyResponse(byte[] scope, byte[] response) { throw unsupported("provideKeyResponse"); }

    public void restoreKeys(byte[] sessionId, byte[] keySetId) { throw unsupported("restoreKeys"); }

    public void removeKeys(byte[] sessionId) {}

    public HashMap<String, String> queryKeyStatus(byte[] sessionId) { return new HashMap<>(); }

    public ProvisionRequest getProvisionRequest() {
        ProvisionRequest r = new ProvisionRequest();
        r.mData = new byte[0];
        r.mDefaultUrl = "";
        return r;
    }

    public void provideProvisionResponse(byte[] response) { throw unsupported("provideProvisionResponse"); }

    public CertificateRequest getCertificateRequest(int certType, String certAuthority) {
        CertificateRequest r = new CertificateRequest();
        r.mData = new byte[0];
        r.mDefaultUrl = "";
        return r;
    }

    public Certificate provideCertificateResponse(byte[] response) {
        Certificate c = new Certificate();
        c.mContent = new byte[0];
        c.mWrappedPrivateKey = new byte[0];
        return c;
    }

    public CryptoSession getCryptoSession(byte[] sessionId, String cipherAlgorithm, String macAlgorithm) {
        throw unsupported("getCryptoSession");
    }

    public byte[] signRSA(byte[] sessionId, String algorithm, byte[] message, byte[] wrappedKey) {
        throw unsupported("signRSA");
    }

    public PlaybackComponent getPlaybackComponent(byte[] sessionId) {
        return new PlaybackComponent(this, sessionId);
    }

    public int getSecurityLevel(byte[] sessionId) { return SECURITY_LEVEL_UNKNOWN; }

    public int getMaxSessionCount() { return 0; }
    public int getOpenSessionCount() { return 0; }
    public int getMaxHdcpLevel() { return HDCP_NONE; }
    public int getConnectedHdcpLevel() { return HDCP_NONE; }

    // ------------------------------------------------------------------ offline licenses / secure stops

    public List<byte[]> getOfflineLicenseKeySetIds() { return new ArrayList<>(); }
    public int getOfflineLicenseState(byte[] keySetId) { return OFFLINE_LICENSE_STATE_UNKNOWN; }
    public void removeOfflineLicense(byte[] keySetId) {}

    public List<byte[]> getSecureStopIds() { return new ArrayList<>(); }
    public List<byte[]> getSecureStops() { return new ArrayList<>(); }
    public byte[] getSecureStop(byte[] secureStopId) { return null; }
    public void releaseSecureStops(byte[] ssRelease) {}
    public void releaseAllSecureStops() {}
    public void removeSecureStop(byte[] secureStopId) {}
    public void removeAllSecureStops() {}

    // ------------------------------------------------------------------ metrics / logs

    public PersistableBundle getMetrics() { return new PersistableBundle(); }

    public List<LogMessage> getLogMessages() { return new ArrayList<>(); }

    // ------------------------------------------------------------------ listeners

    public void setOnEventListener(OnEventListener listener) { mOnEventListener = listener; }
    public void setOnEventListener(OnEventListener listener, Handler handler) { mOnEventListener = listener; }
    public void setOnEventListener(Executor executor, OnEventListener listener) { mOnEventListener = listener; }
    public void clearOnEventListener() { mOnEventListener = null; }

    public void setOnExpirationUpdateListener(OnExpirationUpdateListener listener, Handler handler) {
        mOnExpirationUpdateListener = listener;
    }
    public void setOnExpirationUpdateListener(Executor executor, OnExpirationUpdateListener listener) {
        mOnExpirationUpdateListener = listener;
    }
    public void clearOnExpirationUpdateListener() { mOnExpirationUpdateListener = null; }

    public void setOnKeyStatusChangeListener(OnKeyStatusChangeListener listener, Handler handler) {
        mOnKeyStatusChangeListener = listener;
    }
    public void setOnKeyStatusChangeListener(Executor executor, OnKeyStatusChangeListener listener) {
        mOnKeyStatusChangeListener = listener;
    }
    public void clearOnKeyStatusChangeListener() { mOnKeyStatusChangeListener = null; }

    public void setOnSessionLostStateListener(OnSessionLostStateListener listener, Handler handler) {
        mOnSessionLostStateListener = listener;
    }
    public void setOnSessionLostStateListener(Executor executor, OnSessionLostStateListener listener) {
        mOnSessionLostStateListener = listener;
    }
    public void clearOnSessionLostStateListener() { mOnSessionLostStateListener = null; }

    // ------------------------------------------------------------------ lifecycle

    public void release() { mReleased = true; }

    @Override public void close() { release(); }

    public void native_release() { release(); }

    @Override protected void finalize() { release(); }

    // ------------------------------------------------------------------ nested types

    public interface OnEventListener {
        void onEvent(MediaDrm md, byte[] sessionId, int event, int extra, byte[] data);
    }

    public interface OnExpirationUpdateListener {
        void onExpirationUpdate(MediaDrm md, byte[] sessionId, long expiryTime);
    }

    public interface OnKeyStatusChangeListener {
        void onKeyStatusChange(MediaDrm md, byte[] sessionId, List<KeyStatus> keyInformation,
                               boolean hasNewUsableKey);
    }

    public interface OnSessionLostStateListener {
        void onSessionLostState(MediaDrm md, byte[] sessionId);
    }

    public static final class KeyStatus {
        public static final int STATUS_USABLE = 0;
        public static final int STATUS_EXPIRED = 1;
        public static final int STATUS_OUTPUT_NOT_ALLOWED = 2;
        public static final int STATUS_PENDING = 3;
        public static final int STATUS_INTERNAL_ERROR = 4;
        public static final int STATUS_USABLE_IN_FUTURE = 5;

        private byte[] mKeyId;
        private int mStatusCode;

        protected KeyStatus() {}

        KeyStatus(byte[] keyId, int statusCode) { mKeyId = keyId; mStatusCode = statusCode; }

        public byte[] getKeyId() { return mKeyId; }
        public int getStatusCode() { return mStatusCode; }
    }

    public static final class KeyRequest {
        public static final int REQUEST_TYPE_INITIAL = 0;
        public static final int REQUEST_TYPE_RENEWAL = 1;
        public static final int REQUEST_TYPE_RELEASE = 2;
        public static final int REQUEST_TYPE_NONE = 3;
        public static final int REQUEST_TYPE_UPDATE = 4;

        private byte[] mData;
        private String mDefaultUrl;
        private int mRequestType;

        protected KeyRequest() {}

        public byte[] getData() { return mData; }
        public String getDefaultUrl() { return mDefaultUrl; }
        public int getRequestType() { return mRequestType; }
    }

    public static final class ProvisionRequest {
        private byte[] mData;
        private String mDefaultUrl;

        protected ProvisionRequest() {}

        public byte[] getData() { return mData; }
        public String getDefaultUrl() { return mDefaultUrl; }
    }

    public static final class CertificateRequest {
        private byte[] mData;
        private String mDefaultUrl;

        protected CertificateRequest() {}

        public byte[] getData() { return mData; }
        public String getDefaultUrl() { return mDefaultUrl; }
    }

    public static final class Certificate {
        private byte[] mContent;
        private byte[] mWrappedPrivateKey;

        protected Certificate() {}

        public byte[] getContent() { return mContent; }
        public byte[] getWrappedPrivateKey() { return mWrappedPrivateKey; }
    }

    public static final class CryptoSession {
        protected CryptoSession() {}

        public byte[] encrypt(byte[] keyId, byte[] input, byte[] iv) { throw unsupported("CryptoSession.encrypt"); }
        public byte[] decrypt(byte[] keyId, byte[] input, byte[] iv) { throw unsupported("CryptoSession.decrypt"); }
        public byte[] sign(byte[] keyId, byte[] message) { throw unsupported("CryptoSession.sign"); }
        public boolean verify(byte[] keyId, byte[] message, byte[] signature) { return false; }
    }

    public static final class PlaybackComponent {
        private final MediaDrm mDrm;
        private final byte[] mSessionId;
        private android.media.metrics.LogSessionId mLogSessionId;

        public PlaybackComponent(MediaDrm drm, byte[] sessionId) {
            mDrm = drm;
            mSessionId = sessionId;
        }

        PlaybackComponent() { this(null, null); }

        public void setLogSessionId(android.media.metrics.LogSessionId logSessionId) {
            mLogSessionId = logSessionId;
        }

        public android.media.metrics.LogSessionId getLogSessionId() { return mLogSessionId; }
    }

    public static final class LogMessage {
        private int mPriority;
        private String mMessage;
        private long mTimestampMillis;

        protected LogMessage() {}

        LogMessage(int priority, String message, long timestampMillis) {
            mPriority = priority;
            mMessage = message;
            mTimestampMillis = timestampMillis;
        }

        public int getPriority() { return mPriority; }
        public String getMessage() { return mMessage; }
        public long getTimestampMillis() { return mTimestampMillis; }
    }

    public static final class ErrorCodes {
        public static final int ERROR_UNKNOWN = 0;
        public static final int ERROR_NO_KEY = 1;
        public static final int ERROR_KEY_EXPIRED = 2;
        public static final int ERROR_RESOURCE_BUSY = 3;
        public static final int ERROR_INSUFFICIENT_OUTPUT_PROTECTION = 4;
        public static final int ERROR_SESSION_NOT_OPENED = 5;
        public static final int ERROR_UNSUPPORTED_OPERATION = 6;
        public static final int ERROR_INSUFFICIENT_SECURITY = 7;
        public static final int ERROR_FRAME_TOO_LARGE = 8;
        public static final int ERROR_LOST_STATE = 9;
        public static final int ERROR_CERTIFICATE_MALFORMED = 10;
        public static final int ERROR_CERTIFICATE_MISSING = 11;
        public static final int ERROR_CRYPTO_LIBRARY = 12;
        public static final int ERROR_GENERIC_OEM = 13;
        public static final int ERROR_GENERIC_PLUGIN = 14;
        public static final int ERROR_INIT_DATA = 15;
        public static final int ERROR_KEY_NOT_LOADED = 16;
        public static final int ERROR_LICENSE_PARSE = 17;
        public static final int ERROR_LICENSE_POLICY = 18;
        public static final int ERROR_LICENSE_RELEASE = 19;
        public static final int ERROR_LICENSE_REQUEST_REJECTED = 20;
        public static final int ERROR_LICENSE_RESTORE = 21;
        public static final int ERROR_LICENSE_STATE = 22;
        public static final int ERROR_MEDIA_FRAMEWORK = 23;
        public static final int ERROR_PROVISIONING_CERTIFICATE = 24;
        public static final int ERROR_PROVISIONING_CONFIG = 25;
        public static final int ERROR_PROVISIONING_PARSE = 26;
        public static final int ERROR_PROVISIONING_REQUEST_REJECTED = 27;
        public static final int ERROR_PROVISIONING_RETRY = 28;
        public static final int ERROR_RESOURCE_CONTENTION = 29;
        public static final int ERROR_SECURE_STOP_RELEASE = 30;
        public static final int ERROR_STORAGE_READ = 31;
        public static final int ERROR_STORAGE_WRITE = 32;
        public static final int ERROR_ZERO_SUBSAMPLES = 33;

        protected ErrorCodes() {}
    }

    public static final class MediaDrmStateException extends IllegalStateException implements MediaDrmThrowable {
        private final int mErrorCode;
        private final int mOemError;
        private final int mVendorError;
        private final int mErrorContext;

        public MediaDrmStateException(int errorCode, String detailMessage) {
            super(detailMessage);
            mErrorCode = errorCode;
            mOemError = 0;
            mVendorError = 0;
            mErrorContext = 0;
        }

        public MediaDrmStateException(String detailMessage, int errorCode, int oemError,
                                      int vendorError, int errorContext) {
            super(detailMessage);
            mErrorCode = errorCode;
            mOemError = oemError;
            mVendorError = vendorError;
            mErrorContext = errorContext;
        }

        MediaDrmStateException() { this(0, null); }

        public int getErrorCode() { return mErrorCode; }
        public int getOemError() { return mOemError; }
        public int getVendorError() { return mVendorError; }
        public int getErrorContext() { return mErrorContext; }
        public boolean isTransient() { return false; }

        public String getDiagnosticInfo() {
            return "errorCode=" + mErrorCode + " oemError=" + mOemError
                    + " vendorError=" + mVendorError + " errorContext=" + mErrorContext
                    + " detailMessage=" + getMessage();
        }
    }

    public static final class SessionException extends RuntimeException implements MediaDrmThrowable {
        public static final int ERROR_UNKNOWN = 0;
        public static final int ERROR_RESOURCE_CONTENTION = 1;

        private final int mErrorCode;
        private final int mOemError;
        private final int mVendorError;
        private final int mErrorContext;

        public SessionException(int errorCode, String detailMessage) {
            super(detailMessage);
            mErrorCode = errorCode;
            mOemError = 0;
            mVendorError = 0;
            mErrorContext = 0;
        }

        public SessionException(String detailMessage, int errorCode, int oemError,
                                int vendorError, int errorContext) {
            super(detailMessage);
            mErrorCode = errorCode;
            mOemError = oemError;
            mVendorError = vendorError;
            mErrorContext = errorContext;
        }

        SessionException() { this(0, null); }

        public int getErrorCode() { return mErrorCode; }
        public int getOemError() { return mOemError; }
        public int getVendorError() { return mVendorError; }
        public int getErrorContext() { return mErrorContext; }
        public boolean isTransient() { return mErrorCode == ERROR_RESOURCE_CONTENTION; }
    }

    public static final class MetricsConstants {
        public static final String OPEN_SESSION_OK_COUNT = "drm.mediadrm.open_session.ok.count";
        public static final String OPEN_SESSION_ERROR_COUNT = "drm.mediadrm.open_session.error.count";
        public static final String OPEN_SESSION_ERROR_LIST = "drm.mediadrm.open_session.error.list";
        public static final String CLOSE_SESSION_OK_COUNT = "drm.mediadrm.close_session.ok.count";
        public static final String CLOSE_SESSION_ERROR_COUNT = "drm.mediadrm.close_session.error.count";
        public static final String CLOSE_SESSION_ERROR_LIST = "drm.mediadrm.close_session.error.list";
        public static final String GET_KEY_REQUEST_OK_COUNT = "drm.mediadrm.get_key_request.ok.count";
        public static final String GET_KEY_REQUEST_OK_TIME_MICROS = "drm.mediadrm.get_key_request.ok.average_time_micros";
        public static final String GET_KEY_REQUEST_ERROR_COUNT = "drm.mediadrm.get_key_request.error.count";
        public static final String GET_KEY_REQUEST_ERROR_LIST = "drm.mediadrm.get_key_request.error.list";
        public static final String PROVIDE_KEY_RESPONSE_OK_COUNT = "drm.mediadrm.provide_key_response.ok.count";
        public static final String PROVIDE_KEY_RESPONSE_OK_TIME_MICROS = "drm.mediadrm.provide_key_response.ok.average_time_micros";
        public static final String PROVIDE_KEY_RESPONSE_ERROR_COUNT = "drm.mediadrm.provide_key_response.error.count";
        public static final String PROVIDE_KEY_RESPONSE_ERROR_LIST = "drm.mediadrm.provide_key_response.error.list";
        public static final String GET_PROVISION_REQUEST_OK_COUNT = "drm.mediadrm.get_provision_request.ok.count";
        public static final String GET_PROVISION_REQUEST_ERROR_COUNT = "drm.mediadrm.get_provision_request.error.count";
        public static final String GET_PROVISION_REQUEST_ERROR_LIST = "drm.mediadrm.get_provision_request.error.list";
        public static final String PROVIDE_PROVISION_RESPONSE_OK_COUNT = "drm.mediadrm.provide_provision_response.ok.count";
        public static final String PROVIDE_PROVISION_RESPONSE_OK_TIME_MICROS = "drm.mediadrm.provide_provision_response.ok.average_time_micros";
        public static final String PROVIDE_PROVISION_RESPONSE_ERROR_COUNT = "drm.mediadrm.provide_provision_response.error.count";
        public static final String PROVIDE_PROVISION_RESPONSE_ERROR_LIST = "drm.mediadrm.provide_provision_response.error.list";
        public static final String GET_DEVICE_UNIQUE_ID_OK_COUNT = "drm.mediadrm.get_device_unique_id.ok.count";
        public static final String GET_DEVICE_UNIQUE_ID_ERROR_COUNT = "drm.mediadrm.get_device_unique_id.error.count";
        public static final String GET_DEVICE_UNIQUE_ID_ERROR_LIST = "drm.mediadrm.get_device_unique_id.error.list";
        public static final String EVENT_PROVISION_REQUIRED_COUNT = "drm.mediadrm.event.PROVISION_REQUIRED.count";
        public static final String EVENT_KEY_NEEDED_COUNT = "drm.mediadrm.event.KEY_NEEDED.count";
        public static final String EVENT_KEY_EXPIRED_COUNT = "drm.mediadrm.event.KEY_EXPIRED.count";
        public static final String EVENT_VENDOR_DEFINED_COUNT = "drm.mediadrm.event.VENDOR_DEFINED.count";
        public static final String EVENT_SESSION_RECLAIMED_COUNT = "drm.mediadrm.event.SESSION_RECLAIMED.count";
        public static final String KEY_STATUS_USABLE_COUNT = "drm.mediadrm.key_status_change.USABLE.count";
        public static final String KEY_STATUS_EXPIRED_COUNT = "drm.mediadrm.key_status.EXPIRED.count";
        public static final String KEY_STATUS_OUTPUT_NOT_ALLOWED_COUNT = "drm.mediadrm.key_status_change.OUTPUT_NOT_ALLOWED.count";
        public static final String KEY_STATUS_PENDING_COUNT = "drm.mediadrm.key_status_change.PENDING.count";
        public static final String KEY_STATUS_INTERNAL_ERROR_COUNT = "drm.mediadrm.key_status.INTERNAL_ERROR.count";
        public static final String SESSION_START_TIMES_MS = "drm.mediadrm.session_start_times_ms";
        public static final String SESSION_END_TIMES_MS = "drm.mediadrm.session_end_times_ms";

        protected MetricsConstants() {}
    }
}
