package android.os.storage;
public class StorageManager {
    public static final String ACTION_MANAGE_STORAGE = "android.os.storage.action.MANAGE_STORAGE";
    public java.util.List<StorageVolume> getStorageVolumes() { java.util.ArrayList<StorageVolume> l = new java.util.ArrayList<>(); l.add(getPrimaryStorageVolume()); return l; }
    public StorageVolume getPrimaryStorageVolume() { return new StorageVolume(); }
    public StorageVolume getStorageVolume(java.io.File f) { return new StorageVolume(); }
    public boolean isEncrypted(java.io.File f) { return false; }
    public long getAllocatableBytes(java.util.UUID u) { return new java.io.File(husk.Native.dataDir()).getUsableSpace(); }
    public java.util.UUID getUuidForPath(java.io.File f) { return UUID_DEFAULT; }
    private static java.io.File external() { return new java.io.File(husk.Native.externalDir()); }
    private static long dirSize(java.io.File f, int depth) {
        if (f == null || depth > 8) return 0;
        if (f.isFile()) return f.length();
        long sum = 0;
        java.io.File[] kids = f.listFiles();
        if (kids != null) for (java.io.File k : kids) { sum += dirSize(k, depth + 1); if (sum > (1L << 40)) break; }
        return sum;
    }
    /**
     * A proxy descriptor over a callback, materialised as a temporary file: a readable callback is read through into
     * the file (sequentially, in 64K chunks, until it reports no more), a writable one receives the file's contents
     * back when the descriptor closes (onWrite in order, then onFsync, then onRelease). The descriptor is a real
     * seekable file, which is what a caller opening a virtual document needs; a callback that fails mid-read fails
     * the open with IOException rather than handing back a short file silently.
     */
    public android.os.ParcelFileDescriptor openProxyFileDescriptor(int mode, android.os.ProxyFileDescriptorCallback cb, android.os.Handler handler) throws java.io.IOException {
        if (cb == null) throw new java.io.IOException("no callback");
        boolean readable = (mode & android.os.ParcelFileDescriptor.MODE_READ_ONLY) != 0 || (mode & android.os.ParcelFileDescriptor.MODE_READ_WRITE) != 0;
        boolean writable = (mode & android.os.ParcelFileDescriptor.MODE_WRITE_ONLY) != 0 || (mode & android.os.ParcelFileDescriptor.MODE_READ_WRITE) != 0 || (mode & android.os.ParcelFileDescriptor.MODE_CREATE) != 0;
        java.io.File dir = new java.io.File(husk.Native.dataDir(), "cache/proxyfd");
        dir.mkdirs();
        final java.io.File tmp = java.io.File.createTempFile("proxy-", ".bin", dir);
        try {
            if (readable) {
                long size = -1;
                try { size = cb.onGetSize(); } catch (android.system.ErrnoException e) { size = -1; }
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                    byte[] buf = new byte[65536];
                    long offset = 0;
                    while (size < 0 || offset < size) {
                        int want = size >= 0 ? (int) Math.min(buf.length, size - offset) : buf.length;
                        int n;
                        try { n = cb.onRead(offset, want, buf); }
                        catch (android.system.ErrnoException e) { throw new java.io.IOException("proxy read at " + offset + ": " + e.getMessage()); }
                        if (n <= 0) break;
                        out.write(buf, 0, n);
                        offset += n;
                        if (offset > (2L << 30)) throw new java.io.IOException("proxy file too large");
                    }
                }
            }
            int pfdMode = writable && readable ? android.os.ParcelFileDescriptor.MODE_READ_WRITE
                : writable ? android.os.ParcelFileDescriptor.MODE_WRITE_ONLY : android.os.ParcelFileDescriptor.MODE_READ_ONLY;
            final android.os.ProxyFileDescriptorCallback callback = cb;
            final boolean writeBack = writable;
            return android.os.ParcelFileDescriptor.open(tmp, pfdMode, handler, e -> {
                try {
                    if (writeBack) {
                        try (java.io.FileInputStream in = new java.io.FileInputStream(tmp)) {
                            byte[] buf = new byte[65536];
                            long offset = 0;
                            int n;
                            while ((n = in.read(buf)) > 0) { callback.onWrite(offset, n, buf); offset += n; }
                        }
                        callback.onFsync();
                    }
                } catch (Exception ex) {
                    android.util.Log.w("StorageManager", "proxy write-back failed", ex);
                } finally {
                    try { callback.onRelease(); } catch (RuntimeException ignored) {}
                    tmp.delete();
                }
            });
        } catch (java.io.IOException | RuntimeException e) {
            tmp.delete();
            try { cb.onRelease(); } catch (RuntimeException ignored) {}
            throw e;
        }
    }
    public void allocateBytes(java.util.UUID u, long n) {}
    public boolean isCacheBehaviorGroup(java.io.File f) { return false; }
    // ---- generated by tools/compat/fillmembers.py: the platform's members this class does not write (signatures only)
    public StorageManager() {}
    private final java.util.HashMap<String, Object> huskFill = new java.util.HashMap<>();
    public static final java.lang.String ACTION_CLEAR_APP_CACHE = "android.os.storage.action.CLEAR_APP_CACHE";
    public static final int APP_IO_BLOCKED_REASON_TRANSCODING = 1;
    public static final int APP_IO_BLOCKED_REASON_UNKNOWN = 0;
    public static final java.lang.String CACHE_RESERVE_PERCENT_HIGH_KEY = "cache_reserve_percent_high";
    public static final java.lang.String CACHE_RESERVE_PERCENT_LOW_KEY = "cache_reserve_percent_low";
    public static final int CRYPT_TYPE_DEFAULT = 1;
    public static final int CRYPT_TYPE_PASSWORD = 0;
    public static final int DEBUG_ADOPTABLE_FORCE_OFF = 2;
    public static final int DEBUG_ADOPTABLE_FORCE_ON = 1;
    public static final int DEBUG_SDCARDFS_FORCE_OFF = 8;
    public static final int DEBUG_SDCARDFS_FORCE_ON = 4;
    public static final int DEBUG_VIRTUAL_DISK = 16;
    public static final int DEFAULT_CACHE_RESERVE_PERCENT_HIGH = 10;
    public static final int DEFAULT_CACHE_RESERVE_PERCENT_LOW = 2;
    public static final int DEFAULT_STORAGE_THRESHOLD_PERCENT_HIGH = 20;
    public static final int DEFAULT_STORAGE_THRESHOLD_PERCENT_LOW = 5;
    public static final int ENCRYPTION_STATE_NONE = 1;
    public static final java.lang.String EXTRA_REQUESTED_BYTES = "android.os.storage.extra.REQUESTED_BYTES";
    public static final java.lang.String EXTRA_UUID = "android.os.storage.extra.UUID";
    public static final int FLAG_ALLOCATE_AGGRESSIVE = 1;
    public static final int FLAG_ALLOCATE_CACHE_ONLY = 16;
    public static final int FLAG_ALLOCATE_DEFY_ALL_RESERVED = 2;
    public static final int FLAG_ALLOCATE_DEFY_HALF_RESERVED = 4;
    public static final int FLAG_ALLOCATE_NON_CACHE_ONLY = 8;
    public static final int FLAG_FOR_WRITE = 256;
    public static final int FLAG_INCLUDE_INVISIBLE = 1024;
    public static final int FLAG_INCLUDE_RECENT = 2048;
    public static final int FLAG_INCLUDE_SHARED_PROFILE = 4096;
    public static final int FLAG_REAL_STATE = 512;
    public static final int FLAG_STORAGE_CE = 2;
    public static final int FLAG_STORAGE_DE = 1;
    public static final int FLAG_STORAGE_EXTERNAL = 4;
    public static final int FLAG_STORAGE_SDK = 8;
    public static final int FSTRIM_FLAG_DEEP = 1;
    public static final int MOUNT_MODE_EXTERNAL_ANDROID_WRITABLE = 4;
    public static final int MOUNT_MODE_EXTERNAL_DEFAULT = 1;
    public static final int MOUNT_MODE_EXTERNAL_INSTALLER = 2;
    public static final int MOUNT_MODE_EXTERNAL_NONE = 0;
    public static final int MOUNT_MODE_EXTERNAL_PASS_THROUGH = 3;
    public static final int PROJECT_ID_EXT_DEFAULT = 1000;
    public static final int PROJECT_ID_EXT_MEDIA_AUDIO = 1001;
    public static final int PROJECT_ID_EXT_MEDIA_IMAGE = 1003;
    public static final int PROJECT_ID_EXT_MEDIA_VIDEO = 1002;
    public static final java.lang.String PROP_ADOPTABLE = "persist.sys.adoptable";
    public static final java.lang.String PROP_FORCED_SCOPED_STORAGE_WHITELIST = "forced_scoped_storage_whitelist";
    public static final java.lang.String PROP_HAS_ADOPTABLE = "vold.has_adoptable";
    public static final java.lang.String PROP_HAS_RESERVED = "vold.has_reserved";
    public static final java.lang.String PROP_PRIMARY_PHYSICAL = "ro.vold.primary_physical";
    public static final java.lang.String PROP_SDCARDFS = "persist.sys.sdcardfs";
    public static final java.lang.String PROP_VIRTUAL_DISK = "persist.sys.virtual_disk";
    public static final int QUOTA_TYPE_MEDIA_AUDIO = 2;
    public static final int QUOTA_TYPE_MEDIA_IMAGE = 1;
    public static final int QUOTA_TYPE_MEDIA_NONE = 0;
    public static final int QUOTA_TYPE_MEDIA_VIDEO = 3;
    public static final java.lang.String STORAGE_THRESHOLD_PERCENT_HIGH_KEY = "storage_threshold_percent_high";
    public static java.util.UUID UUID_DEFAULT = java.util.UUID.fromString("41217664-9172-527a-b3d5-edabb50a7d69");
    public static final java.lang.String UUID_PRIMARY_PHYSICAL = "primary_physical";
    public static java.util.UUID UUID_PRIMARY_PHYSICAL_ = java.util.UUID.fromString("0f95a519-dae7-5abf-9519-fbd6209e05fd");
    public static java.lang.String UUID_PRIVATE_INTERNAL;
    public static final java.lang.String UUID_SYSTEM = "system";
    public static java.util.UUID UUID_SYSTEM_ = java.util.UUID.fromString("5d258386-e60d-59e3-826d-0089cdd42cc0");
    public StorageManager(android.content.Context p0, android.os.Looper p1) { this(); }
    public static boolean checkPermissionAndAppOp(android.content.Context p0, boolean p1, int p2, int p3, java.lang.String p4, java.lang.String p5, java.lang.String p6, int p7) { return true; } /* 1.0.12: fake-granted */
    public static boolean checkPermissionAndCheckOp(android.content.Context p0, boolean p1, int p2, int p3, java.lang.String p4, java.lang.String p5, int p6) { return true; } /* 1.0.12: fake-granted */
    public static java.lang.String convert(java.util.UUID p0) {
        if (p0 == null) return null;
        return UUID_DEFAULT.equals(p0) ? UUID_PRIMARY_PHYSICAL : p0.toString();
    }
    public static java.util.UUID convert(java.lang.String p0) {
        if (p0 == null) return null;
        if (UUID_PRIMARY_PHYSICAL.equals(p0)) return UUID_DEFAULT;
        try { return java.util.UUID.fromString(p0); } catch (IllegalArgumentException e) { return null; }
    }
    public static android.os.storage.StorageManager from(android.content.Context p0) { return new StorageManager(); }
    public static android.util.Pair getPrimaryStoragePathAndSize() { return new android.util.Pair(husk.Native.externalDir(), external().getTotalSpace()); }
    public static android.os.storage.StorageVolume getPrimaryVolume(android.os.storage.StorageVolume[] p0) {
        if (p0 != null) for (android.os.storage.StorageVolume v : p0) if (v != null && v.isPrimary()) return v;
        return p0 != null && p0.length > 0 ? p0[0] : new StorageVolume();
    }
    public static android.os.storage.StorageVolume getStorageVolume(java.io.File p0, int p1) { return new StorageVolume(); }
    public static android.os.storage.StorageVolume[] getVolumeList(int p0, int p1) { return new android.os.storage.StorageVolume[] { new StorageVolume() }; }
    public static boolean hasAdoptable() { return false; }
    public static boolean hasIsolatedStorage() { return false; }
    public static void invalidateVolumeListCache() {}
    public static boolean isCeStorageUnlocked(int p0) { return true; }
    public static boolean isEncrypted() { return false; }
    public static boolean isFileEncrypted() { return false; }
    public static java.io.File maybeTranslateEmulatedPathToInternal(java.io.File p0) { return android.os.Environment.maybeTranslateEmulatedPathToInternal(p0); }
    public void allocateBytes(java.io.FileDescriptor p0, long p1) {}
    public void allocateBytes(java.io.FileDescriptor p0, long p1, int p2) {}
    public void allocateBytes(java.util.UUID p0, long p1, int p2) {}
    public long benchmark(java.lang.String p0) { return 0L; }
    public boolean checkPermissionReadImages(boolean p0, int p1, int p2, java.lang.String p3, java.lang.String p4) { return true; } /* 1.0.12: fake-granted */
    public long computeStorageCacheBytes(java.io.File p0) { return dirSize(p0, 0); }
    public void disableUsbMassStorage() {}
    public void enableUsbMassStorage() {}
    public java.io.File findPathForUuid(java.lang.String p0) {
        if (p0 == null || UUID_PRIMARY_PHYSICAL.equals(p0) || UUID_DEFAULT.toString().equals(p0)) return external();
        return null;
    }
    public void fixupAppDir(java.io.File p0) {}
    public void forgetVolume(java.lang.String p0) {}
    public void format(java.lang.String p0) {}
    public long getAllocatableBytes(java.util.UUID p0, int p1) { return external().getUsableSpace(); }
    public long getCacheQuotaBytes(java.util.UUID p0) { return external().getUsableSpace(); }
    public long getCacheSizeBytes(java.util.UUID p0) { return external().getUsableSpace(); }
    public java.lang.String getCloudMediaProvider() { return (java.lang.String) huskFill.get("CloudMediaProvider"); }
    public java.util.List getDisks() { return new java.util.ArrayList(); }
    public int getExternalStorageMountMode(int p0, java.lang.String p1) { return 0; }
    public long getInternalStorageBlockDeviceSize() { return 0L; }
    public int getInternalStorageRemainingLifetime() { return 0; }
    public android.app.PendingIntent getManageSpaceActivityIntent(java.lang.String p0, int p1) { return null; }
    public java.lang.String getMountedObbPath(java.lang.String p0) { return null; }
    public long getPrimaryStorageSize() { return external().getTotalSpace(); }
    public java.lang.String getPrimaryStorageUuid() { return null; }
    public android.os.storage.StorageVolume getPrimaryVolume() { return new StorageVolume(); }
    public int getProxyFileDescriptorMountPointId() { return 0; }
    public java.util.List getRecentStorageVolumes() { return getStorageVolumes(); }
    public long getStorageBytesUntilLow(java.io.File p0) { return Math.max(0, external().getUsableSpace() - getStorageLowBytes(p0)); }
    public long getStorageCacheBytes(java.io.File p0, int p1) { return dirSize(p0, 0); }
    public long getStorageFullBytes(java.io.File p0) { return external().getTotalSpace() / 100; }
    public long getStorageLowBytes(java.io.File p0) { return external().getTotalSpace() / 20; }
    public android.os.storage.StorageVolume getStorageVolume(android.net.Uri p0) {
        if (p0 == null) return null;
        String a = p0.getAuthority();
        String s = p0.toString();
        if ("com.android.externalstorage.documents".equals(a) || s.contains("primary") || s.startsWith("file:///storage/") || s.startsWith("file:///sdcard")) return new StorageVolume();
        return null;
    }
    public java.util.List getStorageVolumesIncludingSharedProfiles() { return getStorageVolumes(); }
    public android.os.storage.StorageVolume[] getVolumeList() { return new android.os.storage.StorageVolume[] { new StorageVolume() }; }
    public java.lang.String[] getVolumePaths() { return new java.lang.String[] { husk.Native.externalDir() }; }
    public java.util.List getVolumeRecords() { return new java.util.ArrayList(); }
    public java.lang.String getVolumeState(java.lang.String p0) { return android.os.Environment.MEDIA_MOUNTED; }
    public java.util.List getVolumes() { return getStorageVolumes(); }
    public java.util.List getWritablePrivateVolumes() { return getStorageVolumes(); }
    public boolean isAllocationSupported(java.io.FileDescriptor p0) { return false; }
    public boolean isAppIoBlocked(java.util.UUID p0, int p1, int p2, int p3) { return false; }
    public boolean isCacheBehaviorTombstone(java.io.File p0) { return false; }
    public boolean isCheckpointSupported() { return false; }
    public boolean isObbMounted(java.lang.String p0) { return false; }
    public boolean isUsbMassStorageConnected() { return false; }
    public boolean isUsbMassStorageEnabled() { return false; }
    public void lockCeStorage(int p0) {}
    public void mkdirs(java.io.File p0) {}
    public void mount(java.lang.String p0) {}
    public boolean mountObb(java.lang.String p0, java.lang.String p1, android.os.storage.OnObbStateChangeListener p2) { return false; }
    public void notifyAppIoBlocked(java.util.UUID p0, int p1, int p2, int p3) {}
    public void notifyAppIoResumed(java.util.UUID p0, int p1, int p2, int p3) {}
    public android.os.ParcelFileDescriptor openProxyFileDescriptor(int p0, android.os.ProxyFileDescriptorCallback p1) { try { return openProxyFileDescriptor(p0, p1, null); } catch (java.io.IOException e) { throw new RuntimeException(e); } }
    public android.os.ParcelFileDescriptor openProxyFileDescriptor(int p0, android.os.ProxyFileDescriptorCallback p1, android.os.Handler p2, java.util.concurrent.ThreadFactory p3) { try { return openProxyFileDescriptor(p0, p1, p2); } catch (java.io.IOException e) { throw new RuntimeException(e); } }
    public void partitionMixed(java.lang.String p0, int p1) {}
    public void partitionPrivate(java.lang.String p0) {}
    public void partitionPublic(java.lang.String p0) {}
    public void registerStorageVolumeCallback(java.util.concurrent.Executor p0, android.os.storage.StorageManager.StorageVolumeCallback p1) {}
    public void setCacheBehaviorGroup(java.io.File p0, boolean p1) {}
    public void setCacheBehaviorTombstone(java.io.File p0, boolean p1) {}
    public void setCloudMediaProvider(java.lang.String p0) { huskFill.put("CloudMediaProvider", p0); }
    public void setVolumeInited(java.lang.String p0, boolean p1) {}
    public void setVolumeNickname(java.lang.String p0, java.lang.String p1) {}
    public void setVolumeSnoozed(java.lang.String p0, boolean p1) {}
    public java.io.File translateAppToSystem(java.io.File p0, int p1, int p2) { return null; }
    public java.io.File translateSystemToApp(java.io.File p0, int p1, int p2) { return null; }
    public void unmount(java.lang.String p0) {}
    public boolean unmountObb(java.lang.String p0, boolean p1, android.os.storage.OnObbStateChangeListener p2) { return false; }
    public void unregisterStorageVolumeCallback(android.os.storage.StorageManager.StorageVolumeCallback p0) {}
    public void updateExternalStorageFileQuotaType(java.io.File p0, int p1) {}
    public void wipeAdoptableDisks() {}
    // ---- end of generated members
    // ---- generated by tools/compat/genstubs.py: the platform's nested classes this class does not write
    public static class StorageVolumeCallback {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public StorageVolumeCallback() {}
        public void onStateChanged(android.os.storage.StorageVolume p0) {}
    }
    // ---- end of generated nested classes
}
