package android.os;

import android.system.ErrnoException;
import android.system.OsConstants;

/**
 * The callback behind a proxy file descriptor (StorageManager.openProxyFileDescriptor): the file's bytes are
 * produced and consumed through these calls rather than living in a real file.
 */
public abstract class ProxyFileDescriptorCallback {
    public abstract int onRead(long offset, int size, byte[] data) throws ErrnoException;
    public abstract int onWrite(long offset, int size, byte[] data) throws ErrnoException;
    public abstract void onFsync() throws ErrnoException;
    public abstract void onRelease();
    /** The file's size, when the callback knows it; the default says it does not, and the reader reads to the end. */
    public long onGetSize() throws ErrnoException { throw new ErrnoException("onGetSize", OsConstants.ENOSYS); }
}
