package android.os;

import java.io.*;

public class ParcelFileDescriptor implements Parcelable, Closeable {
    public static final int MODE_READ_ONLY = 0x10000000, MODE_WRITE_ONLY = 0x20000000, MODE_READ_WRITE = 0x30000000, MODE_CREATE = 0x08000000,
        MODE_TRUNCATE = 0x04000000, MODE_APPEND = 0x02000000, MODE_WORLD_READABLE = 1, MODE_WORLD_WRITEABLE = 2;
    private final FileDescriptor mFd;
    private final Closeable mOwner;
    private final File mFile;
    private OnCloseListener mCloseListener;
    private Handler mCloseHandler;
    private boolean mClosed;
    ParcelFileDescriptor(FileDescriptor fd, Closeable owner, File f) { mFd = fd; mOwner = owner; mFile = f; }
    ParcelFileDescriptor(FileDescriptor fd, Closeable owner, File f, Handler h, OnCloseListener l) { mFd = fd; mOwner = owner; mFile = f; mCloseHandler = h; mCloseListener = l; }
    public ParcelFileDescriptor(ParcelFileDescriptor o) { this(o.mFd, o.mOwner, o.mFile); }
    public static int parseMode(String m) {
        int r;
        if ("r".equals(m)) r = MODE_READ_ONLY;
        else if ("w".equals(m) || "wt".equals(m)) r = MODE_WRITE_ONLY | MODE_CREATE | MODE_TRUNCATE;
        else if ("wa".equals(m)) r = MODE_WRITE_ONLY | MODE_CREATE | MODE_APPEND;
        else if ("rw".equals(m)) r = MODE_READ_WRITE | MODE_CREATE;
        else if ("rwt".equals(m)) r = MODE_READ_WRITE | MODE_CREATE | MODE_TRUNCATE;
        else throw new IllegalArgumentException("Bad mode '" + m + "'");
        return r;
    }
    public static ParcelFileDescriptor open(File f, int mode) throws FileNotFoundException {
        try {
            if ((mode & MODE_READ_WRITE) == MODE_READ_ONLY) { FileInputStream in = new FileInputStream(f); return new ParcelFileDescriptor(in.getFD(), in, f); }
            if ((mode & MODE_READ_WRITE) == MODE_WRITE_ONLY) { FileOutputStream out = new FileOutputStream(f, (mode & MODE_APPEND) != 0); return new ParcelFileDescriptor(out.getFD(), out, f); }
            RandomAccessFile raf = new RandomAccessFile(f, "rw");
            if ((mode & MODE_TRUNCATE) != 0) raf.setLength(0);
            return new ParcelFileDescriptor(raf.getFD(), raf, f);
        } catch (FileNotFoundException e) { throw e; } catch (IOException e) { throw new FileNotFoundException(e.toString()); }
    }
    /** a real dup, as on Android: closing (or detaching and closing) the copy leaves the original open (Chromium's ApkAssets closes the APK's) */
    public static ParcelFileDescriptor dup(FileDescriptor fd) throws IOException {
        try { return new ParcelFileDescriptor((FileDescriptor) Class.forName("android.system.Os").getMethod("dup", FileDescriptor.class).invoke(null, fd), null, null); }
        catch (java.lang.reflect.InvocationTargetException e) { throw new IOException(String.valueOf(e.getCause())); }
        catch (ReflectiveOperationException e) { return new ParcelFileDescriptor(fd, null, null); }
    }
    public static ParcelFileDescriptor fromFd(int fd) throws IOException { FileDescriptor f = new FileDescriptor(); try { java.lang.reflect.Field d = FileDescriptor.class.getDeclaredField("descriptor"); d.setAccessible(true); d.setInt(f, fd); } catch (Exception e) {} return dup(f); }
    public static ParcelFileDescriptor adoptFd(int fd) { FileDescriptor f = new FileDescriptor(); try { java.lang.reflect.Field d = FileDescriptor.class.getDeclaredField("descriptor"); d.setAccessible(true); d.setInt(f, fd); } catch (Exception e) {} return new ParcelFileDescriptor(f, null, null); }
    public static ParcelFileDescriptor[] createPipe() throws IOException {
        int[] pair = husk.Native.pipePair();
        if (pair == null || pair.length < 2) throw new IOException("pipe failed");
        return new ParcelFileDescriptor[] { adoptFd(pair[0]), adoptFd(pair[1]) };
    }
    public static ParcelFileDescriptor[] createReliablePipe() throws IOException { return createPipe(); }
    public ParcelFileDescriptor dup() throws IOException { return new ParcelFileDescriptor(mFd, null, mFile); }
    public FileDescriptor getFileDescriptor() { return mFd; }
    public int getFd() { try { java.lang.reflect.Field d = FileDescriptor.class.getDeclaredField("descriptor"); d.setAccessible(true); return d.getInt(mFd); } catch (Exception e) { return -1; } }
    public int detachFd() { return getFd(); }
    public long getStatSize() { return mFile != null ? mFile.length() : -1; }
    public void close() throws IOException {
        IOException failure = null;
        synchronized (this) {
            if (mClosed) return;
            mClosed = true;
        }
        if (mOwner != null) { try { mOwner.close(); } catch (IOException e) { failure = e; } }
        OnCloseListener l = mCloseListener;
        if (l != null) {
            mCloseListener = null;
            final IOException f = failure;
            if (mCloseHandler != null) mCloseHandler.post(() -> l.onClose(f));
            else l.onClose(f);
        }
        if (failure != null) throw failure;
    }
    public void closeWithError(String msg) throws IOException { close(); }
    public void checkError() throws IOException {}
    public int describeContents() { return CONTENTS_FILE_DESCRIPTOR; }
    public static class AutoCloseInputStream extends FileInputStream {
        private final ParcelFileDescriptor mPfd;
        public AutoCloseInputStream(ParcelFileDescriptor p) { super(p.getFileDescriptor()); mPfd = p; }
        @Override public void close() throws IOException { try { super.close(); } finally { mPfd.close(); } }
        @Override public int read(byte[] b) throws IOException { return super.read(b); }
    }
    public static class AutoCloseOutputStream extends FileOutputStream {
        private final ParcelFileDescriptor mPfd;
        public AutoCloseOutputStream(ParcelFileDescriptor p) { super(p.getFileDescriptor()); mPfd = p; }
        @Override public void close() throws IOException { try { super.close(); } finally { mPfd.close(); } }
    }
    // ---- generated by tools/compat/fillmembers.py: the platform's members this class does not write (signatures only)
    public static android.os.Parcelable.Creator CREATOR = husk.StubCreator.of(ParcelFileDescriptor.class);
    public static android.os.ParcelFileDescriptor[] createReliableSocketPair() { return createSocketPair(); }
    public static android.os.ParcelFileDescriptor[] createReliableSocketPair(int p0) { return createSocketPair(); }
    public static android.os.ParcelFileDescriptor[] createSocketPair() {
        int[] pair = husk.Native.socketPair();
        if (pair == null || pair.length < 2) return null;
        return new android.os.ParcelFileDescriptor[] { adoptFd(pair[0]), adoptFd(pair[1]) };
    }
    public static android.os.ParcelFileDescriptor[] createSocketPair(int p0) { return createSocketPair(); }
    public static android.os.ParcelFileDescriptor fromData(byte[] p0, java.lang.String p1) {
        try {
            java.io.File dir = new java.io.File(husk.Native.dataDir(), "cache/proxyfd");
            dir.mkdirs();
            java.io.File f = java.io.File.createTempFile("data-", ".bin", dir);
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) { out.write(p0); }
            return open(f, MODE_READ_ONLY, null, e -> f.delete());
        } catch (java.io.IOException e) { return null; }
    }
    public static android.os.ParcelFileDescriptor fromDatagramSocket(java.net.DatagramSocket p0) { return null; }
    public static android.os.ParcelFileDescriptor fromFd(java.io.FileDescriptor p0, android.os.Handler p1, android.os.ParcelFileDescriptor.OnCloseListener p2) {
        return new ParcelFileDescriptor(p0, null, null, p1, p2);
    }
    public static android.os.ParcelFileDescriptor fromSocket(java.net.Socket p0) { return null; }
    public static java.io.File getFile(java.io.FileDescriptor p0) { return null; }
    public static android.os.ParcelFileDescriptor open(java.io.File p0, int p1, android.os.Handler p2, android.os.ParcelFileDescriptor.OnCloseListener p3) throws java.io.FileNotFoundException {
        ParcelFileDescriptor base = open(p0, p1);
        return new ParcelFileDescriptor(base.mFd, base.mOwner, base.mFile, p2, p3);
    }
    public static android.os.ParcelFileDescriptor wrap(android.os.ParcelFileDescriptor p0, android.os.Handler p1, android.os.ParcelFileDescriptor.OnCloseListener p2) {
        return new ParcelFileDescriptor(p0.mFd, p0.mOwner, p0.mFile, p1, p2);
    }
    public boolean canDetectErrors() { return false; }
    public void releaseResources() {}
    public long seekTo(long p0) { return 0L; }
    // ---- end of generated members
    // ---- generated by tools/compat/genstubs.py: the platform's nested classes this class does not write
    public static class FileDescriptorDetachedException extends java.io.IOException {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public FileDescriptorDetachedException() { super(); }
    }
    public interface OnCloseListener {
        void onClose(java.io.IOException p0);
    }
    // ---- end of generated nested classes
}
