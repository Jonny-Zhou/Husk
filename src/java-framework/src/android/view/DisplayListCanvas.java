package android.view;

import android.graphics.Canvas;

/** Display-list canvas stand-in: a plain Canvas (Husk draws views directly, no display-list recording). */
public class DisplayListCanvas extends Canvas {
    public DisplayListCanvas() { super(); }

    public static DisplayListCanvas obtain(RenderNode node) { return new DisplayListCanvas(); }
    public static DisplayListCanvas obtain(RenderNode node, int width, int height) { return new DisplayListCanvas(); }

    public void setDensity(int density) {}
    public void drawRenderNode(RenderNode node) {}
    public void drawGLFunctor(long functor, android.graphics.Rect dirty) {}
    public void drawGLFunctor(long functor, int left, int top, int right, int bottom) {}
    public void drawWebViewFunctor(long functor) {}
    public void outputDisplayList(int indent) {}
    public void recycle() {}
    public boolean isHardwareAccelerated() { return false; }
    public boolean isRecordingFor(RenderNode node) { return false; }
}
