package android.system;

public final class StructStatVfs {
    public final long f_bsize;
    public final long f_frsize;
    public final long f_blocks;
    public final long f_bfree;
    public final long f_bavail;
    public final long f_files;
    public final long f_ffree;
    public final long f_favail;
    public final long f_fsid;
    public final long f_flag;
    public final long f_namemax;

    public StructStatVfs(long bsize, long frsize, long blocks, long bfree, long bavail,
                         long files, long ffree, long favail, long fsid, long flag, long namemax) {
        f_bsize = bsize; f_frsize = frsize; f_blocks = blocks; f_bfree = bfree; f_bavail = bavail;
        f_files = files; f_ffree = ffree; f_favail = favail; f_fsid = fsid; f_flag = flag;
        f_namemax = namemax;
    }

    @Override public String toString() {
        return "StructStatVfs[f_bsize=" + f_bsize + ",f_frsize=" + f_frsize + ",f_blocks=" + f_blocks
            + ",f_bfree=" + f_bfree + ",f_bavail=" + f_bavail + ",f_files=" + f_files
            + ",f_ffree=" + f_ffree + ",f_favail=" + f_favail + ",f_fsid=" + f_fsid
            + ",f_flag=" + f_flag + ",f_namemax=" + f_namemax + "]";
    }
}
