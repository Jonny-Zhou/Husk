package android.view;
/** Hidden display-list handle; present so reflective probes resolve. */
public class DisplayList {
    public DisplayList() {}
    public HardwareCanvas start() { return null; }
    public HardwareCanvas start(int width, int height) { return null; }
    public void end() {}
    public boolean isValid() { return true; }
    public void setCaching(boolean caching) {}
    public void setLeftTopRightBottom(int left, int top, int right, int bottom) {}
}
