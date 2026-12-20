package android.taobao.safemode;
/** Alibaba safe-mode manager stub: safe mode never engages here. */
public class SafeModeManager {
    private static final SafeModeManager INSTANCE = new SafeModeManager();
    public static SafeModeManager getInstance() { return INSTANCE; }
    public StartupContext getStartupContext() { return new StartupContext(); }
}
