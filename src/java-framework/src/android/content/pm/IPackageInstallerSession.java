package android.content.pm;
/** One package-install session (hidden API). The local implementation stages files through
 * PackageInstaller and commits them into the Apps/ install folders; commit reports through
 * the status receiver either way. */
public interface IPackageInstallerSession extends android.os.IInterface {
    void setClientProgress(float progress) throws android.os.RemoteException;
    void addProgress(float progress) throws android.os.RemoteException;
    void setStagingProgress(float progress) throws android.os.RemoteException;
    String[] getNames() throws android.os.RemoteException;
    void removeSplit(String splitName) throws android.os.RemoteException;
    android.os.ParcelFileDescriptor openRead(String name) throws android.os.RemoteException;
    android.os.ParcelFileDescriptor openWrite(String name, long offsetBytes, long lengthBytes) throws android.os.RemoteException;
    void write(String name, long offsetBytes, long lengthBytes, android.os.ParcelFileDescriptor fd) throws android.os.RemoteException;
    void close() throws android.os.RemoteException;
    void abandon() throws android.os.RemoteException;
    void commit(android.content.IIntentSender statusReceiver, boolean forTransfer) throws android.os.RemoteException;
    void transfer(String packageName) throws android.os.RemoteException;
    boolean isStaged() throws android.os.RemoteException;
    boolean isMultiPackage() throws android.os.RemoteException;
    int[] getChildSessionIds() throws android.os.RemoteException;
    void addChildSessionId(int sessionId) throws android.os.RemoteException;
    void removeChildSessionId(int sessionId) throws android.os.RemoteException;
    int getParentSessionId() throws android.os.RemoteException;
    java.util.List<String> getPreVerifiedDomains() throws android.os.RemoteException;
    void setPreVerifiedDomains(java.util.List<String> domains) throws android.os.RemoteException;
    boolean isRequestUpdateOwnership() throws android.os.RemoteException;
    boolean isApplicationEnabledSettingPersistent() throws android.os.RemoteException;
    int getInstallFlags() throws android.os.RemoteException;
    android.os.PersistableBundle getAppMetadata() throws android.os.RemoteException;
    void setAppMetadata(android.os.PersistableBundle appMetadata) throws android.os.RemoteException;
    DataLoaderParams getDataLoaderParams() throws android.os.RemoteException;
    void requestUserPreapproval(PackageInstaller.PreapprovalDetails details, android.content.IIntentSender statusReceiver) throws android.os.RemoteException;

    /** The session in this process, backed by PackageInstaller's staging state. */
    class Local extends Stub {
        private final int mId;
        public Local(int id) { mId = id; }
        public int sessionId() { return mId; }
        private PackageInstaller.HuskSession state() { return PackageInstaller.huskSession(mId); }
        @Override public void setClientProgress(float progress) { PackageInstaller.HuskSession s = state(); if (s != null) { s.progress = Math.max(0f, Math.min(1f, progress)); PackageInstaller.notifyProgress(mId, s.progress); } }
        @Override public void addProgress(float progress) { PackageInstaller.HuskSession s = state(); if (s != null) setClientProgress(s.progress + progress); }
        @Override public void setStagingProgress(float progress) { setClientProgress(progress); }
        @Override public String[] getNames() {
            PackageInstaller.HuskSession s = state();
            if (s == null) return new String[0];
            synchronized (s) { return s.files.keySet().toArray(new String[0]); }
        }
        @Override public void removeSplit(String splitName) {
            PackageInstaller.HuskSession s = state();
            if (s != null) synchronized (s) { java.io.File f = s.files.remove(splitName); if (f != null) f.delete(); }
        }
        @Override public android.os.ParcelFileDescriptor openRead(String name) throws android.os.RemoteException {
            PackageInstaller.HuskSession s = state();
            java.io.File f = null;
            if (s != null) synchronized (s) { f = s.files.get(name); }
            if (f == null || !f.isFile()) throw new android.os.RemoteException("No file " + name + " in session " + mId);
            try { return android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY); }
            catch (java.io.FileNotFoundException e) { throw new android.os.RemoteException(e.getMessage()); }
        }
        @Override public android.os.ParcelFileDescriptor openWrite(String name, long offsetBytes, long lengthBytes) throws android.os.RemoteException {
            PackageInstaller.HuskSession s = state();
            if (s == null) throw new android.os.RemoteException("Session " + mId + " does not exist");
            java.io.File f = PackageInstaller.huskSessionFile(s, name);
            try {
                if (offsetBytes > 0) {
                    /* writing starts at the offset: size the file to it (padding or cutting), then append */
                    try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "rw")) { raf.setLength(offsetBytes); }
                    return android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_WRITE_ONLY
                        | android.os.ParcelFileDescriptor.MODE_CREATE | android.os.ParcelFileDescriptor.MODE_APPEND);
                }
                if (offsetBytes < 0)
                    return android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_WRITE_ONLY
                        | android.os.ParcelFileDescriptor.MODE_CREATE | android.os.ParcelFileDescriptor.MODE_APPEND);
                return android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_WRITE_ONLY
                    | android.os.ParcelFileDescriptor.MODE_CREATE);
            } catch (Exception e) { throw new android.os.RemoteException(e.getMessage()); }
        }
        @Override public void write(String name, long offsetBytes, long lengthBytes, android.os.ParcelFileDescriptor fd) throws android.os.RemoteException {
            PackageInstaller.HuskSession s = state();
            if (s == null) throw new android.os.RemoteException("Session " + mId + " does not exist");
            java.io.File f = PackageInstaller.huskSessionFile(s, name);
            try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "rw");
                 java.io.FileInputStream in = new java.io.FileInputStream(fd.getFileDescriptor())) {
                if (offsetBytes > 0) raf.seek(offsetBytes);
                byte[] buf = new byte[65536];
                long left = lengthBytes;
                int r;
                while ((r = in.read(buf, 0, left > 0 ? (int) Math.min(buf.length, left) : buf.length)) > 0) {
                    raf.write(buf, 0, r);
                    if (left > 0) { left -= r; if (left == 0) break; }
                }
                raf.getFD().sync();
            } catch (Exception e) { throw new android.os.RemoteException(e.getMessage()); }
        }
        @Override public void close() {}
        @Override public void abandon() { PackageInstaller.huskAbandon(mId); }
        @Override public void commit(android.content.IIntentSender statusReceiver, boolean forTransfer) {
            android.content.IntentSender sender = statusReceiver != null ? new android.content.IntentSender(statusReceiver.asBinder()) : null;
            PackageInstaller.huskCommit(mId, sender);
        }
        @Override public void transfer(String packageName) {}
        @Override public boolean isStaged() { PackageInstaller.HuskSession s = state(); return s != null && s.params != null && s.params.isStaged; }
        @Override public boolean isMultiPackage() { PackageInstaller.HuskSession s = state(); return s != null && s.params != null && s.params.isMultiPackage; }
        @Override public int[] getChildSessionIds() { return new int[0]; }
        @Override public void addChildSessionId(int sessionId) {}
        @Override public void removeChildSessionId(int sessionId) {}
        @Override public int getParentSessionId() { return PackageInstaller.SessionInfo.INVALID_ID; }
        @Override public java.util.List<String> getPreVerifiedDomains() { return new java.util.ArrayList<>(); }
        @Override public void setPreVerifiedDomains(java.util.List<String> domains) {}
        @Override public boolean isRequestUpdateOwnership() { return false; }
        @Override public boolean isApplicationEnabledSettingPersistent() { PackageInstaller.HuskSession s = state(); return s != null && s.params != null && s.params.applicationEnabledSettingPersistent; }
        @Override public int getInstallFlags() { PackageInstaller.HuskSession s = state(); return s != null && s.params != null ? s.params.installFlags : 0; }
        @Override public android.os.PersistableBundle getAppMetadata() { return null; }
        @Override public void setAppMetadata(android.os.PersistableBundle appMetadata) {}
        @Override public DataLoaderParams getDataLoaderParams() { PackageInstaller.HuskSession s = state(); return s != null && s.params != null ? s.params.dataLoaderParams : null; }
        @Override public void requestUserPreapproval(PackageInstaller.PreapprovalDetails details, android.content.IIntentSender statusReceiver) {
            android.content.IntentSender sender = statusReceiver != null ? new android.content.IntentSender(statusReceiver.asBinder()) : null;
            PackageInstaller.deliverStatus(sender, PackageInstaller.STATUS_SUCCESS, details != null ? details.getPackageName() : null, null, mId);
        }
    }

    abstract class Stub extends android.os.Binder implements IPackageInstallerSession {
        public Stub() {}
        public static IPackageInstallerSession asInterface(android.os.IBinder obj) {
            if (obj == null) return null;
            if (obj instanceof IPackageInstallerSession) return (IPackageInstallerSession) obj;
            return new Local(-1) { @Override public android.os.IBinder asBinder() { return obj; } };
        }
        public android.os.IBinder asBinder() { return this; }
        public void setClientProgress(float progress) {}
        public void addProgress(float progress) {}
        public void setStagingProgress(float progress) {}
        public String[] getNames() { return new String[0]; }
        public void removeSplit(String splitName) {}
        public android.os.ParcelFileDescriptor openRead(String name) throws android.os.RemoteException { return null; }
        public android.os.ParcelFileDescriptor openWrite(String name, long offsetBytes, long lengthBytes) throws android.os.RemoteException { return null; }
        public void write(String name, long offsetBytes, long lengthBytes, android.os.ParcelFileDescriptor fd) throws android.os.RemoteException {}
        public void close() {}
        public void abandon() {}
        public void commit(android.content.IIntentSender statusReceiver, boolean forTransfer) {}
        public void transfer(String packageName) {}
        public boolean isStaged() { return false; }
        public boolean isMultiPackage() { return false; }
        public int[] getChildSessionIds() { return new int[0]; }
        public void addChildSessionId(int sessionId) {}
        public void removeChildSessionId(int sessionId) {}
        public int getParentSessionId() { return PackageInstaller.SessionInfo.INVALID_ID; }
        public java.util.List<String> getPreVerifiedDomains() { return new java.util.ArrayList<>(); }
        public void setPreVerifiedDomains(java.util.List<String> domains) {}
        public boolean isRequestUpdateOwnership() { return false; }
        public boolean isApplicationEnabledSettingPersistent() { return false; }
        public int getInstallFlags() { return 0; }
        public android.os.PersistableBundle getAppMetadata() { return null; }
        public void setAppMetadata(android.os.PersistableBundle appMetadata) {}
        public DataLoaderParams getDataLoaderParams() { return null; }
        public void requestUserPreapproval(PackageInstaller.PreapprovalDetails details, android.content.IIntentSender statusReceiver) {}
    }
}
