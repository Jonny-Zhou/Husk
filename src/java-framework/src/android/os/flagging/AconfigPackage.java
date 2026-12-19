package android.os.flagging;

/** No aconfig storage on Husk: loads fail, flag reads return the caller's default. */
public final class AconfigPackage {
    private AconfigPackage() {}

    public static AconfigPackage load(String container) throws AconfigStorageReadException {
        throw new AconfigStorageReadException("aconfig storage is not available");
    }

    public boolean getBooleanFlagValue(String packageName, String flagName, boolean defaultValue) { return defaultValue; }
    public String getStringFlagValue(String packageName, String flagName, String defaultValue) { return defaultValue; }
    public int getIntFlagValue(String packageName, String flagName, int defaultValue) { return defaultValue; }
    public long getLongFlagValue(String packageName, String flagName, long defaultValue) { return defaultValue; }
    public float getFloatFlagValue(String packageName, String flagName, float defaultValue) { return defaultValue; }
}
