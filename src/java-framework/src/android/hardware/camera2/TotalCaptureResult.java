package android.hardware.camera2;

/** The complete result of one capture. */
public final class TotalCaptureResult extends CaptureResult {
    TotalCaptureResult(CaptureRequest request, long frameNumber, int sequenceId) {
        super(request, frameNumber, sequenceId);
    }
    public java.util.List<CaptureResult> getPartialResults() { return java.util.Collections.emptyList(); }
    public java.util.List<CaptureResult> getPhysicalCameraTotalResults() { return java.util.Collections.emptyList(); }
    public TotalCaptureResult getPhysicalCameraTotalResult(String physicalCameraId) { return this; }
}
