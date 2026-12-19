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

    private static StructStat statOf(File f) {
        long mtime = f.lastModified();
        int mode = (f.isDirectory() ? OsConstants.S_IFDIR : OsConstants.S_IFREG)
            | (f.canRead() ? 0444 : 0) | (f.canWrite() ? 0222 : 0) | (f.canExecute() ? 0111 : 0);
        long size = f.isDirectory() ? 4096 : f.length();
        return new StructStat(1, Math.abs(f.getAbsolutePath().hashCode()) + 1L, mode, 1, 10100, 10100,
            0, size, ts(mtime), ts(mtime), ts(mtime), 4096, (size + 511) / 512);
    }

    public static StructStat stat(String path) throws ErrnoException {
        File f = new File(path);
        if (!f.exists()) throw err("stat", OsConstants.ENOENT);
        return statOf(f);
    }

    public static StructStat lstat(String path) throws ErrnoException { return stat(path); }

    public static StructStat fstat(FileDescriptor fd) throws ErrnoException {
        Entry e = entry("fstat", fd);
        return statOf(e.file);
    }

    public static void access(String path, int mode) throws ErrnoException {
        File f = new File(path);
        if (!f.exists()) throw err("access", OsConstants.ENOENT);
        if ((mode & OsConstants.R_OK) != 0 && !f.canRead()) throw err("access", OsConstants.EACCES);
        if ((mode & OsConstants.W_OK) != 0 && !f.canWrite()) throw err("access", OsConstants.EACCES);
        if ((mode & OsConstants.X_OK) != 0 && !f.canExecute()) throw err("access", OsConstants.EACCES);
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
            }
            Entry e = new Entry();
            e.file = f;
            e.append = append;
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
        synchronized (OPEN) { e = OPEN.remove(fd); }
        if (e == null) throw err("close", OsConstants.EBADF);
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
    public static int poll(StructPollfd[] fds, int timeoutMs) throws ErrnoException { return 0; }
    public static int pread(java.io.FileDescriptor fd, java.nio.ByteBuffer buffer, long offset) throws ErrnoException, java.io.InterruptedIOException { return -1; }
    public static java.io.FileDescriptor memfd_create(String name, int flags) throws ErrnoException { throw new ErrnoException("memfd_create", OsConstants.ENOTSUP); }
    public static int recvfrom(java.io.FileDescriptor fd, byte[] bytes, int byteOffset, int byteCount, int flags, java.net.InetSocketAddress srcAddress) throws ErrnoException, java.net.SocketException { return -1; }
    public static int sendto(java.io.FileDescriptor fd, java.nio.ByteBuffer buffer, int flags, java.net.InetAddress inetAddress, int port) throws ErrnoException, java.net.SocketException { return -1; }
    public static int sendto(java.io.FileDescriptor fd, byte[] bytes, int byteOffset, int byteCount, int flags, java.net.InetAddress inetAddress, int port) throws ErrnoException, java.net.SocketException { return -1; }
    public static void setsockoptInt(java.io.FileDescriptor fd, int level, int option, int value) throws ErrnoException {}
    public static java.net.InetAddress inet_pton(int family, String address) { return null; }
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
    }

    public static void unlink(String path) throws ErrnoException {
        File f = new File(path);
        if (!f.exists()) throw err("unlink", OsConstants.ENOENT);
        if (f.isDirectory()) throw err("unlink", OsConstants.EISDIR);
        if (!f.delete()) throw err("unlink", OsConstants.EIO);
    }

    public static void remove(String path) throws ErrnoException {
        File f = new File(path);
        if (!f.exists()) throw err("remove", OsConstants.ENOENT);
        if (!f.delete()) throw err("remove", OsConstants.EIO);
    }

    public static void rename(String oldPath, String newPath) throws ErrnoException {
        File o = new File(oldPath), n = new File(newPath);
        if (!o.exists()) throw err("rename", OsConstants.ENOENT);
        if (!o.renameTo(n)) throw err("rename", OsConstants.EIO);
    }

    public static String readlink(String path) throws ErrnoException {
        File f = new File(path);
        try {
            String canon = f.getCanonicalPath();
            if (canon.equals(f.getAbsolutePath())) throw err("readlink", OsConstants.EINVAL);
            return canon;
        } catch (IOException ex) {
            throw err("readlink", OsConstants.EIO);
        }
    }

    public static void symlink(String oldPath, String newPath) throws ErrnoException {
        throw err("symlink", OsConstants.EPERM);
    }

    public static void link(String oldPath, String newPath) throws ErrnoException {
        throw err("link", OsConstants.EPERM);
    }

    public static void chmod(String path, int mode) throws ErrnoException {
        File f = new File(path);
        if (!f.exists()) throw err("chmod", OsConstants.ENOENT);
        f.setReadable((mode & 0444) != 0, false);
        f.setWritable((mode & 0222) != 0, false);
        f.setExecutable((mode & 0111) != 0, false);
    }

    public static void fchmod(FileDescriptor fd, int mode) throws ErrnoException {
        chmod(entry("fchmod", fd).file.getPath(), mode);
    }

    public static void chown(String path, int uid, int gid) throws ErrnoException {
        if (!new File(path).exists()) throw err("chown", OsConstants.ENOENT);
    }

    public static void fchown(FileDescriptor fd, int uid, int gid) throws ErrnoException { entry("fchown", fd); }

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

    public static String getcwd() throws ErrnoException {
        return System.getProperty("user.dir", "/");
    }

    public static void chdir(String path) throws ErrnoException {
        File f = new File(path);
        if (!f.isDirectory()) throw err("chdir", OsConstants.ENOENT);
        System.setProperty("user.dir", f.getAbsolutePath());
    }

    public static int getuid() { return 10100; }
    public static int geteuid() { return 10100; }
    public static int getgid() { return 10100; }
    public static int getegid() { return 10100; }
    public static int getpid() { return android.os.Process.myPid(); }
    public static int getppid() { return 1; }

    public static String getenv(String name) { return System.getenv(name); }

    public static void setenv(String name, String value, boolean overwrite) throws ErrnoException {}

    public static void unsetenv(String name) throws ErrnoException {}

    public static String[] environ() { return new String[0]; }

    public static int umask(int mask) { return 0022; }

    public static long sysconf(int name) {
        switch (name) {
            case OsConstants._SC_PAGESIZE: return 16384;
            case OsConstants._SC_NPROCESSORS_ONLN:
            case OsConstants._SC_NPROCESSORS_CONF:
                return Runtime.getRuntime().availableProcessors();
            case OsConstants._SC_PHYS_PAGES: return 500000;
            case OsConstants._SC_AVPHYS_PAGES: return 250000;
            case OsConstants._SC_OPEN_MAX: return 1024;
            case OsConstants._SC_CLK_TCK: return 100;
            case OsConstants._SC_ARG_MAX: return 2097152;
            default: return -1;
        }
    }

    public static StructUtsname uname() { return new StructUtsname("Linux", "localhost", "5.10.0", "#1", "aarch64"); }

    public static int ioctlInt(FileDescriptor fd, int request, int arg) throws ErrnoException {
        throw err("ioctl", OsConstants.ENOTTY);
    }

    public static void ioctlVoid(FileDescriptor fd, int request) throws ErrnoException {
        throw err("ioctl", OsConstants.ENOTTY);
    }

    public static FileDescriptor dup(FileDescriptor oldFd) throws ErrnoException {
        Entry e = entry("dup", oldFd);
        FileDescriptor fd = new FileDescriptor();
        synchronized (OPEN) { OPEN.put(fd, e); }
        return fd;
    }

    public static FileDescriptor dup2(FileDescriptor oldFd, int newFd) throws ErrnoException {
        return dup(oldFd);
    }

    public static void pipe(FileDescriptor[] fds) throws ErrnoException {
        throw err("pipe", OsConstants.ENOSYS);
    }

    public static FileDescriptor socket(int domain, int type, int protocol) throws ErrnoException {
        throw err("socket", OsConstants.EAFNOSUPPORT);
    }

    public static int fcntlInt(FileDescriptor fd, int cmd, int arg) throws ErrnoException {
        entry("fcntl", fd);
        if (cmd == OsConstants.F_GETFL) return OsConstants.O_RDWR;
        if (cmd == OsConstants.F_GETFD) return 0;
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
