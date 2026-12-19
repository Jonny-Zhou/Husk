package android.telephony;
/** Huawei's hidden telephony helper some apps probe reflectively; answers single-SIM defaults. */
public class HwTelephonyManager {
    private static final HwTelephonyManager sInstance = new HwTelephonyManager();
    public static HwTelephonyManager getDefault() { return sInstance; }
    public int getDefault4GSlotId() { return 0; }
    public int getDefaultDataSlotId() { return 0; }
    public boolean isNsaState(int slotId) { return false; }
    public boolean isNrAvailable() { return false; }
}
