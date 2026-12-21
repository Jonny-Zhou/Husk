package android.view;

import android.graphics.Canvas;
import android.graphics.Outline;

/** RenderNode stand-in: records transform/state; drawing goes to a plain Canvas (Husk renders views directly). */
public class RenderNode {
    private int left, top, right, bottom;
    private float alpha = 1f, translationX, translationY, translationZ, scaleX = 1f, scaleY = 1f;
    private float rotationX, rotationY, rotationZ, pivotX, pivotY, elevation;
    private boolean hasDisplayList;

    public RenderNode() {}
    private RenderNode(String name) {}

    public static RenderNode create(String name) { return new RenderNode(name); }
    public static RenderNode create(String name, Object listener) { return new RenderNode(name); }

    public boolean setPosition(int left, int top, int right, int bottom) {
        boolean changed = this.left != left || this.top != top || this.right != right || this.bottom != bottom;
        this.left = left; this.top = top; this.right = right; this.bottom = bottom;
        return changed;
    }
    public boolean setLeftTopRightBottom(int left, int top, int right, int bottom) { return setPosition(left, top, right, bottom); }
    public int getLeft() { return left; }
    public int getTop() { return top; }
    public int getRight() { return right; }
    public int getBottom() { return bottom; }
    public int getWidth() { return right - left; }
    public int getHeight() { return bottom - top; }
    public boolean offsetLeftAndRight(int offset) { left += offset; right += offset; return offset != 0; }
    public boolean offsetTopAndBottom(int offset) { top += offset; bottom += offset; return offset != 0; }

    public Canvas beginRecording() { return new Canvas(); }
    public Canvas beginRecording(int width, int height) { return new Canvas(); }
    public void endRecording() { hasDisplayList = true; }
    public boolean hasDisplayList() { return hasDisplayList; }
    public void discardDisplayList() { hasDisplayList = false; }
    public boolean isValid() { return true; }

    public boolean setAlpha(float alpha) { boolean c = this.alpha != alpha; this.alpha = alpha; return c; }
    public float getAlpha() { return alpha; }
    public boolean setTranslationX(float value) { boolean c = translationX != value; translationX = value; return c; }
    public float getTranslationX() { return translationX; }
    public boolean setTranslationY(float value) { boolean c = translationY != value; translationY = value; return c; }
    public float getTranslationY() { return translationY; }
    public boolean setTranslationZ(float value) { boolean c = translationZ != value; translationZ = value; return c; }
    public float getTranslationZ() { return translationZ; }
    public boolean setScaleX(float value) { boolean c = scaleX != value; scaleX = value; return c; }
    public float getScaleX() { return scaleX; }
    public boolean setScaleY(float value) { boolean c = scaleY != value; scaleY = value; return c; }
    public float getScaleY() { return scaleY; }
    public boolean setRotationX(float value) { boolean c = rotationX != value; rotationX = value; return c; }
    public float getRotationX() { return rotationX; }
    public boolean setRotationY(float value) { boolean c = rotationY != value; rotationY = value; return c; }
    public float getRotationY() { return rotationY; }
    public boolean setRotationZ(float value) { boolean c = rotationZ != value; rotationZ = value; return c; }
    public float getRotationZ() { return rotationZ; }
    public boolean setPivotX(float value) { boolean c = pivotX != value; pivotX = value; return c; }
    public float getPivotX() { return pivotX; }
    public boolean setPivotY(float value) { boolean c = pivotY != value; pivotY = value; return c; }
    public float getPivotY() { return pivotY; }
    public boolean setElevation(float value) { boolean c = elevation != value; elevation = value; return c; }
    public float getElevation() { return elevation; }
    public boolean setClipToOutline(boolean clip) { return false; }
    public boolean getClipToOutline() { return false; }
    public boolean setOutline(Outline outline) { return false; }
    public Outline getOutline() { return null; }
    public boolean setHasOverlappingRendering(boolean has) { return false; }
    public boolean hasOverlappingRendering() { return true; }
    public boolean setClipRect(android.graphics.Rect rect) { return false; }
    public boolean setClipToBounds(boolean clip) { return false; }
    public boolean setUseCompositingLayer(boolean useLayer, android.graphics.Paint paint) { return false; }
    public boolean setLayerType(int layerType) { return false; }
    public boolean setStaticMatrix(android.graphics.Matrix matrix) { return true; }
    public boolean hasIdentityMatrix() { return true; }
    public void setAnimationMatrix(android.graphics.Matrix matrix) {}
    public boolean setCameraDistance(float distance) { boolean c = cameraDistance != distance; cameraDistance = distance; return c; }
    public float getCameraDistance() { return cameraDistance; }
    private float cameraDistance;
    public boolean setSpotShadowColor(int color) { boolean c = spotShadowColor != color; spotShadowColor = color; return c; }
    public boolean setAmbientShadowColor(int color) { boolean c = ambientShadowColor != color; ambientShadowColor = color; return c; }
    private int spotShadowColor, ambientShadowColor;
    public boolean setRotation(float value) { return setRotationZ(value); }
    public float getRotation() { return rotationZ; }
    public void getMatrix(android.graphics.Matrix matrix) {
        if (matrix == null) return;
        matrix.reset();
        matrix.setTranslate(pivotX, pivotY);
        matrix.preRotate(rotationZ);
        matrix.preScale(scaleX, scaleY);
        matrix.preTranslate(-pivotX, -pivotY);
        matrix.postTranslate(translationX, translationY);
    }
    public static RenderNode create(String name, android.view.View owningView) { return new RenderNode(name); }
    public DisplayListCanvas start(int width, int height) { return new DisplayListCanvas(); }
    public void end(DisplayListCanvas canvas) { hasDisplayList = true; }
    public void end(HardwareCanvas canvas) { hasDisplayList = true; }
    public void destroyDisplayListData() { hasDisplayList = false; }
    public boolean setLayerPaint(android.graphics.Paint paint) { boolean c = layerPaint != paint; layerPaint = paint; return c; }
    private android.graphics.Paint layerPaint;
    public int getSpotShadowColor() { return 0; }
    public int getAmbientShadowColor() { return 0; }
    public void addAnimation(Object animator) {}
    public void removeAnimation(Object animator) {}
    public void endAllAnimators() {}
    public boolean isAttached() { return true; }
    public void setUniqueId(long id) {}
    public long getUniqueId() { return 0; }
    public void setIsProjectionReceiver(boolean isReceiver) {}
    public boolean isProjectionReceiver() { return false; }
    public void setAllowForceDark(boolean allow) {}
    public boolean getAllowForceDark() { return false; }
}
