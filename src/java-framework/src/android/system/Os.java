package android.system;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.util.IdentityHashMap;

/**
 * android.system.Os over java.io: file calls apps make through libcore's Os
 * (OkHttp's cache filesystem, MMKV-adjacent helpers, stat-based checks) run
 * on the same sandboxed files java.io sees. Open descriptors are registered
 * against their streams; socket calls are not provided here (apps use
 * java.net, which the runtime implements).
 */
public final class Os {
    private Os() {}

    private static final class Entry {
        RandomAccessFile raf;
        FileInputStream in;
        FileOutputStream out;
        File file;
        boolean append;
        int flags;          /* the open flags (access mode, O_APPEND, O_NONBLOCK), as F_GETFL reports them */
        int fdFlags;        /* FD_CLOEXEC, as F_GETFD reports it */
        int refs = 1;       /* descriptors sharing this open file (dup): the streams close with the last one */
        boolean memfd;      /* an unlinked temporary file: fstat falls back to the stream's length */
    }

    private static final IdentityHashMap<FileDescriptor, Entry> OPEN = new IdentityHashMap<>();

    private static ErrnoException err(String fn, int errno) { return new ErrnoException(fn, errno); }

    private static Entry entry(String fn, FileDescriptor fd) throws ErrnoException {
        synchronized (OPEN) {
            Entry e = fd == null ? null : OPEN.get(fd);
            if (e == null) throw err(fn, OsConstants.EBADF);
            return e;
        }
    }

    private static StructTimespec ts(long millis) {
        return new StructTimespec(millis / 1000, (millis % 1000) * 1000000L);
    }

    /** The host's real stat (mode bits, inode, link count, times) through the runtime: java.io cannot see symlinks or
        permission bits, and a file manager acting on invented ones corrupts what it touches (a permissions dialog
        writing back a mode it read as 0444/0222/0111). Falls back to java.io only when the runtime has no answer. */
    private static StructStat statNative(String fn, String path, boolean follow) throws ErrnoException {
        long[] s = husk.Native.fileStat(path, follow);
        if (s != null && s.length >= 17) {
            if (s[0] != 0) throw err(fn, (int) s[0]);
            return new StructStat(s[1], s[2], (int) s[3], (int) s[4], (int) s[5], (int) s[6], s[7], s[8],
                new StructTimespec(s[9], s[10]), new StructTimespec(s[11], s[12]), new StructTimespec(s[13], s[14]), s[15], s[16]);
        }
        File f = new File(path);
        if (!f.exists()) throw err(fn, OsConstants.ENOENT);
        return statOf(f);
    }

    private static StructStat statOf(File f) {
        long mtime = f.lastModified();
        int mode = (f.isDirectory() ? OsConstants.S_IFDIR : OsConstants.S_IFREG)
            | (f.canRead() ? 0444 : 0) | (f.canWrite() ? 0222 : 0) | (f.canExecute() ? 0111 : 0);
        long size = f.isDirectory() ? 4096 : f.length();
        int uid = android.os.Process.myUid();
        return new StructStat(1, Math.abs(f.getAbsolutePath().hashCode()) + 1L, mode, 1, uid, uid,
            0, size, ts(mtime), ts(mtime), ts(mtime), 4096, (size + 511) / 512);
    }

    public static StructStat stat(String path) throws ErrnoException { return statNative("stat", path, true); }

    public static StructStat lstat(String path) throws ErrnoException { return statNative("lstat", path, false); }

    public static StructStat fstat(FileDescriptor fd) throws ErrnoException {
        Entry e = entry("fstat", fd);
        if (e.memfd && e.raf != null) {
            try {
                long size = e.raf.length();
                long mtime = System.currentTimeMillis();
                int uid = android.os.Process.myUid();
                return new StructStat(1, 1, OsConstants.S_IFREG | 0600, 0, uid, uid, 0, size, ts(mtime), ts(mtime), ts(mtime), 4096, (size + 511) / 512);
            } catch (IOException ex) { throw err("fstat", OsConstants.EIO); }
        }
        return statNative("fstat", e.file.getPath(), true);
    }

    public static boolean access(String path, int mode) throws ErrnoException {
        StructStat st = statNative("access", path, true);
        if (mode == OsConstants.F_OK) return true;
        /* the owner bits when the file is ours, the other bits when it is not (the group is never ours to claim) */
        int bits = st.st_uid == android.os.Process.myUid() ? (st.st_mode >> 6) & 7 : st.st_mode & 7;
        if ((mode & OsConstants.R_OK) != 0 && (bits & 4) == 0) throw err("access", OsConstants.EACCES);
        if ((mode & OsConstants.W_OK) != 0 && (bits & 2) == 0) throw err("access", OsConstants.EACCES);
        if ((mode & OsConstants.X_OK) != 0 && (bits & 1) == 0) throw err("access", OsConstants.EACCES);
        return true;
    }

    /** One process in the container: signalling ourselves is the only real case; others report ESRCH. */
    public static void kill(int pid, int signal) throws ErrnoException {
        if (pid == android.os.Process.myPid()) {
            if (signal == OsConstants.SIGKILL || signal == OsConstants.SIGTERM) android.os.Process.killProcess(pid);
            return;
        }
        throw err("kill", OsConstants.ESRCH);
    }

    public static FileDescriptor open(String path, int flags, int mode) throws ErrnoException {
        File f = new File(path);
        boolean write = (flags & OsConstants.O_ACCMODE_MASK) != OsConstants.O_RDONLY;
        boolean create = (flags & OsConstants.O_CREAT) != 0;
        boolean excl = (flags & OsConstants.O_EXCL) != 0;
        boolean trunc = (flags & OsConstants.O_TRUNC) != 0;
        boolean append = (flags & OsConstants.O_APPEND) != 0;
        try {
            if (f.exists()) {
                if (create && excl) throw err("open", OsConstants.EEXIST);
                if (f.isDirectory() && write) throw err("open", OsConstants.EISDIR);
            } else {
                if (!create) throw err("open", OsConstants.ENOENT);
                File parent = f.getParentFile();
                if (parent != null && !parent.exists()) throw err("open", OsConstants.ENOENT);
                if (!f.createNewFile()) throw err("open", OsConstants.EIO);
                husk.Native.fileChmod(path, mode & ~0022);   /* a created file carries the requested mode under the umask */
            }
            Entry e = new Entry();
            e.file = f;
            e.append = append;
            e.flags = flags;
            if (f.isDirectory()) {
                // directory descriptor: fstat/statvfs work, reads fail with EISDIR
            } else if (write) {
                e.raf = new RandomAccessFile(f, "rw");
                if (trunc) e.raf.setLength(0);
                if (append) e.raf.seek(e.raf.length());
            } else {
                e.in = new FileInputStream(f);
            }
            FileDescriptor fd = new FileDescriptor();
            synchronized (OPEN) { OPEN.put(fd, e); }
            return fd;
        } catch (ErrnoException ex) {
            throw ex;
        } catch (FileNotFoundException ex) {
            throw err("open", OsConstants.ENOENT);
        } catch (IOException ex) {
            throw err("open", OsConstants.EIO);
        }
    }

    public static void close(FileDescriptor fd) throws ErrnoException {
        Entry e;
        boolean last;
        synchronized (OPEN) {
            e = OPEN.remove(fd);
            last = e != null && --e.refs <= 0;   /* a dup still holds the file open until the last descriptor closes */
        }
        if (e == null) throw err("close", OsConstants.EBADF);
        if (!last) return;
        try {
            if (e.raf != null) e.raf.close();
            if (e.in != null) e.in.close();
            if (e.out != null) e.out.close();
        } catch (IOException ex) {
            throw err("close", OsConstants.EIO);
        }
    }

    public static int read(FileDescriptor fd, byte[] bytes, int byteOffset, int byteCount) throws ErrnoException {
        Entry e = entry("read", fd);
        if (e.file.isDirectory()) throw err("read", OsConstants.EISDIR);
        try {
            if (e.raf != null) return e.raf.read(bytes, byteOffset, byteCount);
            if (e.in != null) return e.in.read(bytes, byteOffset, byteCount);
            throw err("read", OsConstants.EBADF);
        } catch (IOException ex) {
            throw err("read", OsConstants.EIO);
        }
    }

    public static int read(FileDescriptor fd, ByteBuffer buffer) throws ErrnoException {
        byte[] tmp = new byte[buffer.remaining()];
        int n = read(fd, tmp, 0, tmp.length);
        if (n > 0) buffer.put(tmp, 0, n);
        return n;
    }

    public static int write(FileDescriptor fd, byte[] bytes, int byteOffset, int byteCount) throws ErrnoException {
        Entry e = entry("write", fd);
        try {
            if (e.raf != null) {
                if (e.append) e.raf.seek(e.raf.length());
                e.raf.write(bytes, byteOffset, byteCount);
                return byteCount;
            }
            throw err("write", OsConstants.EBADF);
        } catch (IOException ex) {
            throw err("write", OsConstants.EIO);
        }
    }

    public static int write(FileDescriptor fd, ByteBuffer buffer) throws ErrnoException {
        byte[] tmp = new byte[buffer.remaining()];
        buffer.get(tmp);
        return write(fd, tmp, 0, tmp.length);
    }

    public static long lseek(FileDescriptor fd, long offset, int whence) throws ErrnoException {
        Entry e = entry("lseek", fd);
        try {
            if (e.raf != null) {
                long pos = whence == OsConstants.SEEK_SET ? offset
                    : whence == OsConstants.SEEK_CUR ? e.raf.getFilePointer() + offset
                    : e.raf.length() + offset;
                if (pos < 0) throw err("lseek", OsConstants.EINVAL);
                e.raf.seek(pos);
                return pos;
            }
            if (e.in != null) {
                if (whence != OsConstants.SEEK_SET) throw err("lseek", OsConstants.EINVAL);
                e.in.close();
                e.in = new FileInputStream(e.file);
                long skipped = e.in.skip(offset);
                return skipped;
            }
            throw err("lseek", OsConstants.EBADF);
        } catch (IOException ex) {
            throw err("lseek", OsConstants.EIO);
        }
    }

    public static int pread(FileDescriptor fd, byte[] bytes, int byteOffset, int byteCount, long offset) throws ErrnoException {
        Entry e = entry("pread", fd);
        try {
            if (e.raf == null) throw err("pread", OsConstants.EBADF);
            long cur = e.raf.getFilePointer();
            e.raf.seek(offset);
            int n = e.raf.read(bytes, byteOffset, byteCount);
            e.raf.seek(cur);
            return n;
        } catch (IOException ex) {
            throw err("pread", OsConstants.EIO);
        }
    }

    public static int pwrite(FileDescriptor fd, byte[] bytes, int byteOffset, int byteCount, long offset) throws ErrnoException {
        Entry e = entry("pwrite", fd);
        try {
            if (e.raf == null) throw err("pwrite", OsConstants.EBADF);
            long cur = e.raf.getFilePointer();
            e.raf.seek(offset);
            e.raf.write(bytes, byteOffset, byteCount);
            e.raf.seek(cur);
            return byteCount;
        } catch (IOException ex) {
            throw err("pwrite", OsConstants.EIO);
        }
    }

    public static void fsync(FileDescriptor fd) throws ErrnoException {
        Entry e = entry("fsync", fd);
        try {
            if (e.raf != null) e.raf.getFD().sync();
        } catch (IOException ex) {
            throw err("fsync", OsConstants.EIO);
        }
    }

    public static void fdatasync(FileDescriptor fd) throws ErrnoException { fsync(fd); }

    public static void ftruncate(FileDescriptor fd, long length) throws ErrnoException {
        Entry e = entry("ftruncate", fd);
        try {
            if (e.raf == null) throw err("ftruncate", OsConstants.EBADF);
            e.raf.setLength(length);
        } catch (IOException ex) {
            throw err("ftruncate", OsConstants.EIO);
        }
    }
    public static byte[] getxattr(String path, String name) throws ErrnoException { throw new ErrnoException("getxattr", OsConstants.ENOTSUP); }
    public static void connect(java.io.FileDescriptor fd, java.net.SocketAddress address) throws ErrnoException, java.net.SocketException { throw new ErrnoException("connect", OsConstants.ENOTSUP); }
    public static long mmap(long address, long byteCount, int prot, int flags, java.io.FileDescriptor fd, long offset) throws ErrnoException { throw new ErrnoException("mmap", OsConstants.ENOTSUP); }
    public static void munmap(long address, long byteCount) throws ErrnoException {}
    public static int poll(StructPollfd[] fds, int timeoutMs) throws ErrnoException {
        int ready = pollOnce(fds);
        if (ready == 0 && timeoutMs > 0) {
            try { Thread.sleep(Math.min(timeoutMs, 1000)); } catch (InterruptedException e) { throw err("poll", OsConstants.EINTR); }
            ready = pollOnce(fds);
        }
        return ready;
    }

    private static int pollOnce(StructPollfd[] fds) {
        int ready = 0;
        for (StructPollfd p : fds) {
            p.revents = 0;
            Entry e;
            synchronized (OPEN) { e = p.fd == null ? null : OPEN.get(p.fd); }
            if (e == null) { p.revents = (short) OsConstants.POLLNVAL; ready++; continue; }
            try {
                if ((p.events & OsConstants.POLLOUT) != 0 && e.raf != null) p.revents |= (short) OsConstants.POLLOUT;
                if ((p.events & OsConstants.POLLIN) != 0) {
                    boolean readable = e.raf != null ? e.raf.getFilePointer() < e.raf.length()
                        : e.in != null && e.in.available() > 0;
                    if (readable) p.revents |= (short) OsConstants.POLLIN;
                }
            } catch (IOException ex) { p.revents |= (short) OsConstants.POLLERR; }
            if (p.revents != 0) ready++;
        }
        return ready;
    }

    public static int pread(java.io.FileDescriptor fd, java.nio.ByteBuffer buffer, long offset) throws ErrnoException, java.io.InterruptedIOException {
        byte[] tmp = new byte[buffer.remaining()];
        int n = pread(fd, tmp, 0, tmp.length, offset);
        if (n > 0) buffer.put(tmp, 0, n);
        return n;
    }

    public static int pwrite(java.io.FileDescriptor fd, java.nio.ByteBuffer buffer, long offset) throws ErrnoException, java.io.InterruptedIOException {
        byte[] tmp = new byte[buffer.remaining()];
        buffer.get(tmp);
        return pwrite(fd, tmp, 0, tmp.length, offset);
    }

    /** memfd_create over an unlinked temporary file in the cache directory: the stream keeps it alive, fstat reports its length. */
    public static java.io.FileDescriptor memfd_create(String name, int flags) throws ErrnoException {
        try {
            File dir = new File(husk.Native.dataDir(), "cache");
            dir.mkdirs();
            File f = File.createTempFile("memfd-", "-" + (name == null ? "anon" : name.replaceAll("[^A-Za-z0-9_.-]", "_")), dir);
            Entry e = new Entry();
            e.file = f;
            e.memfd = true;
            e.flags = OsConstants.O_RDWR;
            e.fdFlags = (flags & 1 /* MFD_CLOEXEC */) != 0 ? OsConstants.FD_CLOEXEC : 0;
            e.raf = new RandomAccessFile(f, "rw");
            f.delete();   /* unlinked at once, as a memfd is: only the descriptor names it */
            FileDescriptor fd = new FileDescriptor();
            synchronized (OPEN) { OPEN.put(fd, e); }
            return fd;
        } catch (IOException ex) {
            throw err("memfd_create", OsConstants.EIO);
        }
    }

    public static int recvfrom(java.io.FileDescriptor fd, byte[] bytes, int byteOffset, int byteCount, int flags, java.net.InetSocketAddress srcAddress) throws ErrnoException, java.net.SocketException { return -1; }
    public static int sendto(java.io.FileDescriptor fd, java.nio.ByteBuffer buffer, int flags, java.net.InetAddress inetAddress, int port) throws ErrnoException, java.net.SocketException { return -1; }
    public static int sendto(java.io.FileDescriptor fd, byte[] bytes, int byteOffset, int byteCount, int flags, java.net.InetAddress inetAddress, int port) throws ErrnoException, java.net.SocketException { return -1; }
    public static void setsockoptInt(java.io.FileDescriptor fd, int level, int option, int value) throws ErrnoException {}
    public static java.net.InetAddress inet_pton(int family, String address) {
        if (address == null) return null;
        /* numeric forms only: inet_pton never resolves names, and a name must fail rather than reach DNS */
        boolean v6 = address.indexOf(':') >= 0;
        if (!v6) {
            String[] parts = address.split("\\.", -1);
            if (parts.length != 4) return null;
            for (String p : parts) {
                if (p.isEmpty() || p.length() > 3) return null;
                for (int i = 0; i < p.length(); i++) if (!Character.isDigit(p.charAt(i))) return null;
                if (Integer.parseInt(p) > 255) return null;
            }
        } else {
            for (int i = 0; i < address.length(); i++) {
                char c = address.charAt(i);
                if (!(Character.isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F') || c == ':' || c == '.' || c == '%')) return null;
            }
        }
        try { return java.net.InetAddress.getByName(address); } catch (java.net.UnknownHostException e) { return null; }
    }
    public static void posix_fallocate(FileDescriptor fd, long offset, long len) throws ErrnoException {
        Entry e = entry("posix_fallocate", fd);
        try {
            if (e.raf == null) throw err("posix_fallocate", OsConstants.EBADF);
            long end = offset + len;
            if (end > e.raf.length()) e.raf.setLength(end);
        } catch (IOException ex) {
            throw err("posix_fallocate", OsConstants.EIO);
        }
    }

    public static void truncate(String path, long length) throws ErrnoException {
        try (RandomAccessFile raf = new RandomAccessFile(path, "rw")) {
            raf.setLength(length);
        } catch (FileNotFoundException ex) {
            throw err("truncate", OsConstants.ENOENT);
        } catch (IOException ex) {
            throw err("truncate", OsConstants.EIO);
        }
    }

    public static void mkdir(String path, int mode) throws ErrnoException {
        File f = new File(path);
        if (f.exists()) throw err("mkdir", OsConstants.EEXIST);
        if (!f.mkdir()) throw err("mkdir", OsConstants.EIO);
        husk.Native.fileChmod(path, mode & ~0022);
    }

    /** Existence by lstat, so a dangling symlink is still there to unlink/rename (File.exists follows the link and reports it gone). */
    private static boolean lexists(String path) {
        long[] s = husk.Native.fileStat(path, false);
        return s != null && s.length >= 1 && s[0] == 0;
    }

    public static void unlink(String path) throws ErrnoException {
        if (!lexists(path)) throw err("unlink", OsConstants.ENOENT);
        File f = new File(path);
        if (f.isDirectory()) throw err("unlink", OsConstants.EISDIR);
        if (!f.delete()) throw err("unlink", OsConstants.EIO);
    }

    public static void remove(String path) throws ErrnoException {
        if (!lexists(path)) throw err("remove", OsConstants.ENOENT);
        if (!new File(path).delete()) throw err("remove", OsConstants.EIO);
    }

    public static void rename(String oldPath, String newPath) throws ErrnoException {
        if (!lexists(oldPath)) throw err("rename", OsConstants.ENOENT);
        File o = new File(oldPath), n = new File(newPath);
        if (o.renameTo(n)) return;
        /* across filesystems (the shared storage and the app's own are different mounts): copy, keep the mode, then unlink */
        try {
            if (o.isDirectory()) throw err("rename", OsConstants.EXDEV);
            long[] st = husk.Native.fileStat(oldPath, true);
            try (FileInputStream in = new FileInputStream(o); FileOutputStream out = new FileOutputStream(n)) {
                byte[] buf = new byte[65536];
                int r;
                while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            }
            if (st != null && st.length >= 4 && st[0] == 0) husk.Native.fileChmod(newPath, (int) st[3] & 07777);
            if (!o.delete()) throw err("rename", OsConstants.EIO);
        } catch (IOException ex) {
            throw err("rename", OsConstants.EIO);
        }
    }

    public static String readlink(String path) throws ErrnoException {
        String target = husk.Native.fileReadlink(path);
        if (target != null) return target;
        StructStat st = statNative("readlink", path, false);   /* ENOENT and friends come from lstat */
        if ((st.st_mode & OsConstants.S_IFMT) != OsConstants.S_IFLNK) throw err("readlink", OsConstants.EINVAL);
        throw err("readlink", OsConstants.EIO);
    }

    public static void symlink(String oldPath, String newPath) throws ErrnoException {
        int e = husk.Native.fileSymlink(oldPath, newPath);
        if (e != 0) throw err("symlink", e);
    }

    public static void link(String oldPath, String newPath) throws ErrnoException {
        int e = husk.Native.fileLink(oldPath, newPath);
        if (e != 0) throw err("link", e);
    }

    public static void chmod(String path, int mode) throws ErrnoException {
        int e = husk.Native.fileChmod(path, mode);
        if (e != 0) throw err("chmod", e);
    }

    public static void fchmod(FileDescriptor fd, int mode) throws ErrnoException {
        chmod(entry("fchmod", fd).file.getPath(), mode);
    }

    public static void chown(String path, int uid, int gid) throws ErrnoException {
        if (!lexists(path)) throw err("chown", OsConstants.ENOENT);
        int mine = android.os.Process.myUid();
        if ((uid != -1 && uid != mine) || (gid != -1 && gid != mine)) throw err("chown", OsConstants.EPERM);
    }

    public static void fchown(FileDescriptor fd, int uid, int gid) throws ErrnoException {
        entry("fchown", fd);
        int mine = android.os.Process.myUid();
        if ((uid != -1 && uid != mine) || (gid != -1 && gid != mine)) throw err("fchown", OsConstants.EPERM);
    }

    public static void lchown(String path, int uid, int gid) throws ErrnoException { chown(path, uid, gid); }

    public static StructStatVfs statvfs(String path) throws ErrnoException {
        File f = new File(path);
        if (!f.exists()) throw err("statvfs", OsConstants.ENOENT);
        long total = f.getTotalSpace(), free = f.getFreeSpace(), usable = f.getUsableSpace();
        long bs = 4096;
        return new StructStatVfs(bs, bs, total / bs, free / bs, usable / bs, 0, 0, 0, 1, 0, 255);
    }

    public static StructStatVfs fstatvfs(FileDescriptor fd) throws ErrnoException {
        return statvfs(entry("fstatvfs", fd).file.getPath());
    }

    /** The working directory as the guest names it: the runtime keeps user.dir as a host path, which no guest path test accepts. */
    public static String getcwd() throws ErrnoException {
        String dir = System.getProperty("user.dir", "/");
        String data = husk.Native.dataDir(), ext = husk.Native.externalDir();
        if (data != null && (dir.equals(data) || dir.startsWith(data + "/"))) {
            String rest = dir.substring(data.length());
            if (ext != null && (rest.equals("/sdcard") || rest.startsWith("/sdcard/"))) return "/storage/emulated/0" + rest.substring(7);
            return "/data/data/" + husk.Native.packageName() + rest;
        }
        if (ext != null && (dir.equals(ext) || dir.startsWith(ext + "/"))) return "/storage/emulated/0" + dir.substring(ext.length());
        return dir.startsWith("/data/") || dir.startsWith("/storage/") || dir.startsWith("/sdcard") ? dir : "/";
    }

    public static void chdir(String path) throws ErrnoException {
        File f = new File(path);
        if (!f.isDirectory()) throw err("chdir", f.exists() ? OsConstants.ENOTDIR : OsConstants.ENOENT);
        System.setProperty("user.dir", f.getAbsolutePath());
    }

    public static int getuid() { return android.os.Process.myUid(); }
    public static int geteuid() { return android.os.Process.myUid(); }
    public static int getgid() { return android.os.Process.myUid(); }
    public static int getegid() { return android.os.Process.myUid(); }
    public static int getpid() { return android.os.Process.myPid(); }
    public static int getppid() { return 1; }

    /* setenv/unsetenv land in an overlay over the process environment (the runtime's own map is read-only from here):
       getenv and environ see the overlay first, so a value an app sets is the value it reads back */
    private static final java.util.HashMap<String, String> ENV_OVERLAY = new java.util.HashMap<>();
    private static final java.util.HashSet<String> ENV_UNSET = new java.util.HashSet<>();

    public static String getenv(String name) {
        synchronized (ENV_OVERLAY) {
            if (ENV_UNSET.contains(name)) return null;
            String v = ENV_OVERLAY.get(name);
            return v != null ? v : System.getenv(name);
        }
    }

    public static void setenv(String name, String value, boolean overwrite) throws ErrnoException {
        synchronized (ENV_OVERLAY) {
            if (!overwrite && getenv(name) != null) return;
            ENV_OVERLAY.put(name, value);
            ENV_UNSET.remove(name);
        }
    }

    public static void unsetenv(String name) throws ErrnoException {
        synchronized (ENV_OVERLAY) {
            ENV_OVERLAY.remove(name);
            ENV_UNSET.add(name);
        }
    }

    public static String[] environ() {
        synchronized (ENV_OVERLAY) {
            java.util.TreeMap<String, String> all = new java.util.TreeMap<>(System.getenv());
            for (String k : ENV_UNSET) all.remove(k);
            all.putAll(ENV_OVERLAY);
            String[] out = new String[all.size()];
            int i = 0;
            for (java.util.Map.Entry<String, String> e : all.entrySet()) out[i++] = e.getKey() + "=" + e.getValue();
            return out;
        }
    }

    public static int umask(int mask) { return 0022; }

    public static long sysconf(int name) {
        switch (name) {
            case OsConstants._SC_PAGESIZE: return 16384;
            case OsConstants._SC_NPROCESSORS_ONLN:
            case OsConstants._SC_NPROCESSORS_CONF:
                return Runtime.getRuntime().availableProcessors();
            case OsConstants._SC_PHYS_PAGES: return 482480;   /* the profile's MemTotal (7719688 KB) in 16K pages, as the native side reports */
            case OsConstants._SC_AVPHYS_PAGES: return 241240;
            case OsConstants._SC_OPEN_MAX: return 1024;
            case OsConstants._SC_CLK_TCK: return 100;
            case OsConstants._SC_ARG_MAX: return 2097152;
            default: return -1;
        }
    }

    public static StructUtsname uname() { return new StructUtsname("Linux", "localhost", "5.15.119-android14-11-g1", "#1 SMP PREEMPT Fri Nov 03 00:00:00 UTC 2023", "aarch64"); }

    public static int ioctlInt(FileDescriptor fd, int request, int arg) throws ErrnoException {
        throw err("ioctl", OsConstants.ENOTTY);
    }

    public static void ioctlVoid(FileDescriptor fd, int request) throws ErrnoException {
        throw err("ioctl", OsConstants.ENOTTY);
    }

    public static FileDescriptor dup(FileDescriptor oldFd) throws ErrnoException {
        Entry e = entry("dup", oldFd);
        FileDescriptor fd = new FileDescriptor();
        synchronized (OPEN) { e.refs++; OPEN.put(fd, e); }
        return fd;
    }

    public static FileDescriptor dup2(FileDescriptor oldFd, int newFd) throws ErrnoException {
        /* the guest's descriptor numbers are the runtime's to assign here (a FileDescriptor carries no number a guest can
           name), so dup2 is dup: the returned descriptor is the one to use, as with dup */
        return dup(oldFd);
    }

    public static void pipe(FileDescriptor[] fds) throws ErrnoException {
        throw err("pipe", OsConstants.ENOSYS);
    }

    public static FileDescriptor socket(int domain, int type, int protocol) throws ErrnoException {
        throw err("socket", OsConstants.EAFNOSUPPORT);
    }

    public static int fcntlInt(FileDescriptor fd, int cmd, int arg) throws ErrnoException {
        Entry e = entry("fcntl", fd);
        if (cmd == OsConstants.F_GETFL) return e.flags;
        if (cmd == OsConstants.F_SETFL) {
            e.flags = (e.flags & ~(OsConstants.O_APPEND | OsConstants.O_NONBLOCK)) | (arg & (OsConstants.O_APPEND | OsConstants.O_NONBLOCK));
            e.append = (e.flags & OsConstants.O_APPEND) != 0;
            return 0;
        }
        if (cmd == OsConstants.F_GETFD) return e.fdFlags;
        if (cmd == OsConstants.F_SETFD) { e.fdFlags = arg & OsConstants.FD_CLOEXEC; return 0; }
        if (cmd == OsConstants.F_DUPFD || cmd == 1030 /* F_DUPFD_CLOEXEC */) {
            FileDescriptor nfd = new FileDescriptor();
            synchronized (OPEN) { e.refs++; OPEN.put(nfd, e); }
            return 0;   /* the new descriptor is registered; its number is not the guest's to name here */
        }
        return 0;
    }

    public static void fcntlVoid(FileDescriptor fd, int cmd) throws ErrnoException { entry("fcntl", fd); }

    public static String strerror(int errno) {
        switch (errno) {
            case OsConstants.EPERM: return "Operation not permitted";
            case OsConstants.ENOENT: return "No such file or directory";
            case OsConstants.EINTR: return "Interrupted system call";
            case OsConstants.EIO: return "Input/output error";
            case OsConstants.EBADF: return "Bad file descriptor";
            case OsConstants.EAGAIN: return "Resource temporarily unavailable";
            case OsConstants.ENOMEM: return "Cannot allocate memory";
            case OsConstants.EACCES: return "Permission denied";
            case OsConstants.EFAULT: return "Bad address";
            case OsConstants.EBUSY: return "Device or resource busy";
            case OsConstants.EEXIST: return "File exists";
            case OsConstants.EXDEV: return "Invalid cross-device link";
            case OsConstants.ENOTDIR: return "Not a directory";
            case OsConstants.EISDIR: return "Is a directory";
            case OsConstants.EINVAL: return "Invalid argument";
            case OsConstants.ENFILE: return "Too many open files in system";
            case OsConstants.EMFILE: return "Too many open files";
            case OsConstants.ENOSPC: return "No space left on device";
            case OsConstants.ESPIPE: return "Illegal seek";
            case OsConstants.EROFS: return "Read-only file system";
            case OsConstants.EPIPE: return "Broken pipe";
            case OsConstants.ENAMETOOLONG: return "File name too long";
            case OsConstants.ENOSYS: return "Function not implemented";
            case OsConstants.ENOTEMPTY: return "Directory not empty";
            case OsConstants.ELOOP: return "Too many levels of symbolic links";
            case OsConstants.ENOTSOCK: return "Socket operation on non-socket";
            case OsConstants.EOPNOTSUPP: return "Operation not supported";
            case OsConstants.EAFNOSUPPORT: return "Address family not supported by protocol";
            case OsConstants.EADDRINUSE: return "Address already in use";
            case OsConstants.EADDRNOTAVAIL: return "Cannot assign requested address";
            case OsConstants.ENETUNREACH: return "Network is unreachable";
            case OsConstants.ECONNRESET: return "Connection reset by peer";
            case OsConstants.ENOTCONN: return "Transport endpoint is not connected";
            case OsConstants.ETIMEDOUT: return "Connection timed out";
            case OsConstants.ECONNREFUSED: return "Connection refused";
            case OsConstants.EHOSTUNREACH: return "No route to host";
            case OsConstants.EINPROGRESS: return "Operation now in progress";
            case OsConstants.ENOTTY: return "Inappropriate ioctl for device";
            default: return "Unknown error " + errno;
        }
    }
}
