package android.os;

public class ServiceNotFoundException extends Exception {
    public ServiceNotFoundException(String name) { super("service not found: " + name); }
}
