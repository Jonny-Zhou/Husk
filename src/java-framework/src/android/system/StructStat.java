package android.system;

public final class StructStat {
    public final long st_dev;
    public final long st_ino;
    public final int st_mode;
    public final long st_nlink;
    public final int st_uid;
    public final int st_gid;
    public final long st_rdev;
    public final long st_size;
    public final StructTimespec st_atim;
    public final StructTimespec st_mtim;
    public final StructTimespec st_ctim;
    public final long st_blksize;
    public final long st_blocks;

    public StructStat(long dev, long ino, int mode, long nlink, int uid, int gid, long rdev,
                      long size, StructTimespec atim, StructTimespec mtim, StructTimespec ctim,
                      long blksize, long blocks) {
        st_dev = dev; st_ino = ino; st_mode = mode; st_nlink = nlink; st_uid = uid; st_gid = gid;
        st_rdev = rdev; st_size = size; st_atim = atim; st_mtim = mtim; st_ctim = ctim;
        st_blksize = blksize; st_blocks = blocks;
    }

    @Override public String toString() {
        return "StructStat[st_dev=" + st_dev + ",st_ino=" + st_ino + ",st_mode=" + st_mode
            + ",st_nlink=" + st_nlink + ",st_uid=" + st_uid + ",st_gid=" + st_gid
            + ",st_rdev=" + st_rdev + ",st_size=" + st_size + ",st_atim=" + st_atim
            + ",st_mtim=" + st_mtim + ",st_ctim=" + st_ctim + ",st_blksize=" + st_blksize
            + ",st_blocks=" + st_blocks + "]";
    }
}
