package android.system;

public class ErrnoException extends Exception {
    public final int errno;

    public ErrnoException(String functionName, int errno) {
        super(functionName + " failed: " + Os.strerror(errno) + " (" + errno + ")");
        this.errno = errno;
    }

    public ErrnoException(String functionName, int errno, Throwable cause) {
        super(functionName + " failed: " + Os.strerror(errno) + " (" + errno + ")", cause);
        this.errno = errno;
    }

    public String getFunctionName() {
        String m = getMessage();
        int i = m == null ? -1 : m.indexOf(" failed");
        return i > 0 ? m.substring(0, i) : m;
    }
}
