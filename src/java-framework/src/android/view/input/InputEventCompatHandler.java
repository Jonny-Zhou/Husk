package android.view.input;
/** Hidden input-compat handler; passes events through unchanged. */
public class InputEventCompatHandler {
    public InputEventCompatHandler(android.view.InputEventCompatProcessor processor, android.os.Handler handler) {}
    public InputEventCompatHandler(android.view.InputEventCompatProcessor processor, InputEventCompatHandler next) {}
    public java.util.List<android.view.InputEvent> processInputEvent(android.view.InputEvent event) { return java.util.Collections.singletonList(event); }
    public android.view.InputEvent processInputEventBeforeFinish(android.view.InputEvent event) { return event; }
    public LetterboxScrollProcessor getLetterboxScrollProcessor() { return new LetterboxScrollProcessor(); }
}
