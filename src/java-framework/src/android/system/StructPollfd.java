package android.system;
/** poll(2) descriptor used by Os.poll. */
public final class StructPollfd {
    public java.io.FileDescriptor fd;
    public short events;
    public short revents;
    public StructPollfd() {}
}
