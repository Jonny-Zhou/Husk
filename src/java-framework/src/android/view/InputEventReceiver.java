package android.view;
/** Hidden input receiver base; present so reflective probes resolve. */
public abstract class InputEventReceiver {
    public InputEventReceiver(android.os.Looper looper) {}
    public abstract void onInputEvent(InputEvent event);
    public void dispose() {}
}
