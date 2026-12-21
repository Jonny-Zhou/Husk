package husk;

/** iOS local notifications behind android.app.NotificationManager (husk-tl-dvm-notify.m).
 *  Taps, action presses and dismissals come back as event strings Java polls in input phase 10. */
public final class NotifyNative {
    private NotifyNative() {}
    /** actionTitles/actionForeground are parallel (may be empty). sound: play the default sound. passive: no banner (progress updates). */
    public static native void post(String id, String title, String text, String subText, boolean sound, boolean passive,
                                   String[] actionTitles, boolean[] actionForeground);
    public static native void cancel(String id);
    public static native void cancelAll();
    /** -1 unknown (not asked yet), 0 denied, 1 granted. Asking happens on first post. */
    public static native int authorization();
    /** Event strings: "tap\t<id>", "action\t<id>\t<index>", "dismiss\t<id>". Null when none waiting. */
    public static native String[] poll();
}
