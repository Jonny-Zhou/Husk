package android.view;
/** Hardware-accelerated canvas marker type; draws like a plain Canvas here. */
public abstract class HardwareCanvas extends android.graphics.Canvas {
    protected HardwareCanvas() {}
    public int drawDisplayList(DisplayList displayList, android.graphics.Rect dirty, int flags) { return 0; }
    public void drawRenderNode(RenderNode renderNode) {}
    public int onPreDraw(android.graphics.Rect dirty) { return 0; }
    public void onPostDraw() {}
}
