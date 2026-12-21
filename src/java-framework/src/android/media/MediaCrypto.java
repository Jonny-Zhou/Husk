package android.media;

import java.util.UUID;

/**
 * Decryption session handle for MediaCodec. Husk has no DRM plugins, so no
 * scheme is supported and construction fails with MediaCryptoException --
 * the same answer Android gives for an unsupported scheme -- rather than
 * handing back a session that can never decrypt.
 */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public final class MediaCrypto {
    private byte[] mSessionId;
    private boolean mReleased;

    public MediaCrypto(UUID uuid, byte[] sessionId) throws MediaCryptoException {
        if (uuid == null) throw new NullPointerException("uuid is null");
        throw new MediaCryptoException("Unsupported DRM scheme: " + uuid);
    }

    /** Inert instance for reflection; the public constructor always throws. */
    MediaCrypto() {}

    public static boolean isCryptoSchemeSupported(UUID uuid) { return false; }

    public boolean requiresSecureDecoderComponent(String mime) { return false; }

    public void setMediaDrmSession(byte[] sessionId) { mSessionId = sessionId; }

    public void release() { mReleased = true; }

    @Override protected void finalize() { release(); }
}
