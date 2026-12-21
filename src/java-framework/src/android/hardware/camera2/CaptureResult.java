package android.hardware.camera2;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** What one capture did: the settings that took effect and the sensor's report. */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public class CaptureResult extends CameraMetadata {
    public static final Key BLACK_LEVEL_LOCK = new Key("android.blackLevelLock");
    public static final Key COLOR_CORRECTION_ABERRATION_MODE = new Key("android.colorCorrectionAberrationMode");
    public static final Key COLOR_CORRECTION_COLOR_TEMPERATURE = new Key("android.colorCorrectionColorTemperature");
    public static final Key COLOR_CORRECTION_COLOR_TINT = new Key("android.colorCorrectionColorTint");
    public static final Key COLOR_CORRECTION_GAINS = new Key("android.colorCorrectionGains");
    public static final Key COLOR_CORRECTION_MODE = new Key("android.colorCorrection.mode");
    public static final Key COLOR_CORRECTION_TRANSFORM = new Key("android.colorCorrectionTransform");
    public static final Key CONTROL_AE_ANTIBANDING_MODE = new Key("android.control.aeAntibandingMode");
    public static final Key CONTROL_AE_EXPOSURE_COMPENSATION = new Key("android.control.aeExposureCompensation");
    public static final Key CONTROL_AE_LOCK = new Key("android.control.aeLock");
    public static final Key CONTROL_AE_MODE = new Key("android.control.aeMode");
    public static final Key CONTROL_AE_PRECAPTURE_TRIGGER = new Key("android.control.aePrecaptureTrigger");
    public static final Key CONTROL_AE_PRIORITY_MODE = new Key("android.controlAePriorityMode");
    public static final Key CONTROL_AE_REGIONS = new Key("android.control.aeRegions");
    public static final Key CONTROL_AE_STATE = new Key("android.control.aeState");
    public static final Key CONTROL_AE_TARGET_FPS_RANGE = new Key("android.control.aeTargetFpsRange");
    public static final Key CONTROL_AF_MODE = new Key("android.control.afMode");
    public static final Key CONTROL_AF_REGIONS = new Key("android.control.afRegions");
    public static final Key CONTROL_AF_SCENE_CHANGE = new Key("android.controlAfSceneChange");
    public static final Key CONTROL_AF_STATE = new Key("android.control.afState");
    public static final Key CONTROL_AF_TRIGGER = new Key("android.control.afTrigger");
    public static final Key CONTROL_AUTOFRAMING = new Key("android.controlAutoframing");
    public static final Key CONTROL_AUTOFRAMING_STATE = new Key("android.controlAutoframingState");
    public static final Key CONTROL_AWB_LOCK = new Key("android.control.awbLock");
    public static final Key CONTROL_AWB_MODE = new Key("android.control.awbMode");
    public static final Key CONTROL_AWB_REGIONS = new Key("android.control.awbRegions");
    public static final Key CONTROL_AWB_STATE = new Key("android.control.awbState");
    public static final Key CONTROL_CAPTURE_INTENT = new Key("android.control.captureIntent");
    public static final Key CONTROL_EFFECT_MODE = new Key("android.control.effectMode");
    public static final Key CONTROL_ENABLE_ZSL = new Key("android.control.enableZsl");
    public static final Key CONTROL_EXTENDED_SCENE_MODE = new Key("android.controlExtendedSceneMode");
    public static final Key CONTROL_LOW_LIGHT_BOOST_STATE = new Key("android.controlLowLightBoostState");
    public static final Key CONTROL_MODE = new Key("android.control.mode");
    public static final Key CONTROL_POST_RAW_SENSITIVITY_BOOST = new Key("android.controlPostRawSensitivityBoost");
    public static final Key CONTROL_SCENE_MODE = new Key("android.control.sceneMode");
    public static final Key CONTROL_SETTINGS_OVERRIDE = new Key("android.controlSettingsOverride");
    public static final Key CONTROL_VIDEO_STABILIZATION_MODE = new Key("android.control.videoStabilizationMode");
    public static final Key CONTROL_ZOOM_METHOD = new Key("android.controlZoomMethod");
    public static final Key CONTROL_ZOOM_RATIO = new Key("android.controlZoomRatio");
    public static final Key DISTORTION_CORRECTION_MODE = new Key("android.distortionCorrectionMode");
    public static final Key EDGE_MODE = new Key("android.edge.mode");
    public static final Key EXTENSION_CURRENT_TYPE = new Key("android.extensionCurrentType");
    public static final Key EXTENSION_NIGHT_MODE_INDICATOR = new Key("android.extensionNightModeIndicator");
    public static final Key EXTENSION_STRENGTH = new Key("android.extensionStrength");
    public static final Key FLASH_MODE = new Key("android.flash.mode");
    public static final Key FLASH_STATE = new Key("android.flash.state");
    public static final Key FLASH_STRENGTH_LEVEL = new Key("android.flashStrengthLevel");
    public static final Key HOT_PIXEL_MODE = new Key("android.hotPixelMode");
    public static final Key JPEG_GPS_COORDINATES = new Key("android.jpegGpsCoordinates");
    public static final Key JPEG_GPS_LOCATION = new Key("android.jpegGpsLocation");
    public static final Key JPEG_GPS_PROCESSING_METHOD = new Key("android.jpegGpsProcessingMethod");
    public static final Key JPEG_GPS_TIMESTAMP = new Key("android.jpegGpsTimestamp");
    public static final Key JPEG_ORIENTATION = new Key("android.jpeg.orientation");
    public static final Key JPEG_QUALITY = new Key("android.jpeg.quality");
    public static final Key JPEG_THUMBNAIL_QUALITY = new Key("android.jpegThumbnailQuality");
    public static final Key JPEG_THUMBNAIL_SIZE = new Key("android.jpeg.thumbnailSize");
    public static final Key LED_TRANSMIT = new Key("android.ledTransmit");
    public static final Key LENS_APERTURE = new Key("android.lens.aperture");
    public static final Key LENS_DISTORTION = new Key("android.lensDistortion");
    public static final Key LENS_FILTER_DENSITY = new Key("android.lensFilterDensity");
    public static final Key LENS_FOCAL_LENGTH = new Key("android.lensFocalLength");
    public static final Key LENS_FOCUS_DISTANCE = new Key("android.lens.focusDistance");
    public static final Key LENS_FOCUS_RANGE = new Key("android.lensFocusRange");
    public static final Key LENS_INTRINSIC_CALIBRATION = new Key("android.lensIntrinsicCalibration");
    public static final Key LENS_OPTICAL_STABILIZATION_MODE = new Key("android.lensOpticalStabilizationMode");
    public static final Key LENS_POSE_ROTATION = new Key("android.lensPoseRotation");
    public static final Key LENS_POSE_TRANSLATION = new Key("android.lensPoseTranslation");
    public static final Key LENS_RADIAL_DISTORTION = new Key("android.lensRadialDistortion");
    public static final Key LENS_STATE = new Key("android.lens.state");
    public static final Key LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID = new Key("android.logicalMultiCameraActivePhysicalId");
    public static final Key LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_SENSOR_CROP_REGION = new Key("android.logicalMultiCameraActivePhysicalSensorCropRegion");
    public static final Key NOISE_REDUCTION_MODE = new Key("android.noiseReduction.mode");
    public static final Key QUIRKS_PARTIAL_RESULT = new Key("android.quirksPartialResult");
    public static final Key REPROCESS_EFFECTIVE_EXPOSURE_FACTOR = new Key("android.reprocessEffectiveExposureFactor");
    public static final Key REQUEST_FRAME_COUNT = new Key("android.requestFrameCount");
    public static final Key REQUEST_ID = new Key("android.requestId");
    public static final Key REQUEST_PIPELINE_DEPTH = new Key("android.requestPipelineDepth");
    public static final Key SCALER_CROP_REGION = new Key("android.scaler.cropRegion");
    public static final Key SCALER_RAW_CROP_REGION = new Key("android.scalerRawCropRegion");
    public static final Key SCALER_ROTATE_AND_CROP = new Key("android.scaler.rotateAndCrop");
    public static final Key SENSOR_DYNAMIC_BLACK_LEVEL = new Key("android.sensorDynamicBlackLevel");
    public static final Key SENSOR_DYNAMIC_WHITE_LEVEL = new Key("android.sensorDynamicWhiteLevel");
    public static final Key SENSOR_EXPOSURE_TIME = new Key("android.sensor.exposureTime");
    public static final Key SENSOR_FRAME_DURATION = new Key("android.sensor.frameDuration");
    public static final Key SENSOR_GREEN_SPLIT = new Key("android.sensor.greenSplit");
    public static final Key SENSOR_NEUTRAL_COLOR_POINT = new Key("android.sensorNeutralColorPoint");
    public static final Key SENSOR_NOISE_PROFILE = new Key("android.sensor.noiseProfile");
    public static final Key SENSOR_PIXEL_MODE = new Key("android.sensorPixelMode");
    public static final Key SENSOR_RAW_BINNING_FACTOR_USED = new Key("android.sensorRawBinningFactorUsed");
    public static final Key SENSOR_ROLLING_SHUTTER_SKEW = new Key("android.sensor.rollingShutterSkew");
    public static final Key SENSOR_SENSITIVITY = new Key("android.sensor.sensitivity");
    public static final Key SENSOR_TEST_PATTERN_DATA = new Key("android.sensorTestPatternData");
    public static final Key SENSOR_TEST_PATTERN_MODE = new Key("android.sensorTestPatternMode");
    public static final Key SENSOR_TIMESTAMP = new Key("android.sensor.timestamp");
    public static final Key SHADING_MODE = new Key("android.shadingMode");
    public static final Key STATISTICS_FACES = new Key("android.statistics.faces");
    public static final Key STATISTICS_FACE_DETECT_MODE = new Key("android.statistics.faceDetectMode");
    public static final Key STATISTICS_FACE_IDS = new Key("android.statisticsFaceIds");
    public static final Key STATISTICS_FACE_LANDMARKS = new Key("android.statisticsFaceLandmarks");
    public static final Key STATISTICS_FACE_RECTANGLES = new Key("android.statisticsFaceRectangles");
    public static final Key STATISTICS_FACE_SCORES = new Key("android.statisticsFaceScores");
    public static final Key STATISTICS_HOT_PIXEL_MAP = new Key("android.statistics.hotPixelMap");
    public static final Key STATISTICS_HOT_PIXEL_MAP_MODE = new Key("android.statisticsHotPixelMapMode");
    public static final Key STATISTICS_LENS_INTRINSICS_SAMPLES = new Key("android.statisticsLensIntrinsicsSamples");
    public static final Key STATISTICS_LENS_INTRINSIC_SAMPLES = new Key("android.statisticsLensIntrinsicSamples");
    public static final Key STATISTICS_LENS_INTRINSIC_TIMESTAMPS = new Key("android.statisticsLensIntrinsicTimestamps");
    public static final Key STATISTICS_LENS_SHADING_CORRECTION_MAP = new Key("android.statisticsLensShadingCorrectionMap");
    public static final Key STATISTICS_LENS_SHADING_MAP = new Key("android.statisticsLensShadingMap");
    public static final Key STATISTICS_LENS_SHADING_MAP_MODE = new Key("android.statisticsLensShadingMapMode");
    public static final Key STATISTICS_OIS_DATA_MODE = new Key("android.statisticsOisDataMode");
    public static final Key STATISTICS_OIS_SAMPLES = new Key("android.statisticsOisSamples");
    public static final Key STATISTICS_OIS_TIMESTAMPS = new Key("android.statisticsOisTimestamps");
    public static final Key STATISTICS_OIS_X_SHIFTS = new Key("android.statisticsOisXShifts");
    public static final Key STATISTICS_OIS_Y_SHIFTS = new Key("android.statisticsOisYShifts");
    public static final Key STATISTICS_PREDICTED_COLOR_GAINS = new Key("android.statisticsPredictedColorGains");
    public static final Key STATISTICS_PREDICTED_COLOR_TRANSFORM = new Key("android.statisticsPredictedColorTransform");
    public static final Key STATISTICS_SCENE_FLICKER = new Key("android.statistics.sceneFlicker");
    public static final Key SYNC_FRAME_NUMBER = new Key("android.syncFrameNumber");
    public static final Key TONEMAP_CURVE = new Key("android.tonemapCurve");
    public static final Key TONEMAP_CURVE_BLUE = new Key("android.tonemapCurveBlue");
    public static final Key TONEMAP_CURVE_GREEN = new Key("android.tonemapCurveGreen");
    public static final Key TONEMAP_CURVE_RED = new Key("android.tonemapCurveRed");
    public static final Key TONEMAP_GAMMA = new Key("android.tonemapGamma");
    public static final Key TONEMAP_MODE = new Key("android.tonemap.mode");
    public static final Key TONEMAP_PRESET_CURVE = new Key("android.tonemapPresetCurve");

    public static final class Key<T> {
        private final String mName;
        public Key(String name) { mName = name; }
        public Key(String name, Class<T> type) { mName = name; }
        public Key(String name, android.hardware.camera2.utils.TypeReference<T> type) { mName = name; }
        public String getName() { return mName; }
        @Override public boolean equals(Object o) { return o instanceof Key && mName.equals(((Key) o).mName); }
        @Override public int hashCode() { return mName.hashCode(); }
        @Override public String toString() { return "Key(" + mName + ")"; }
    }

    final Map<String, Object> mValues = new HashMap<>();
    private final CaptureRequest mRequest;
    private final long mFrameNumber;
    private final int mSequenceId;

    CaptureResult(CaptureRequest request, long frameNumber, int sequenceId) {
        mRequest = request; mFrameNumber = frameNumber; mSequenceId = sequenceId;
    }
    void put(Key key, Object value) { if (key != null && value != null) mValues.put(key.getName(), value); }

    
    @Override protected Object getProtected(Object key) { return key instanceof Key ? mValues.get(((Key) key).getName()) : null; }
    @Override protected Class getKeyClass() { return Key.class; }
    public <T> T get(Key<T> key) {
        if (key == null) throw new IllegalArgumentException("key was null");
        return (T) mValues.get(key.getName());
    }
    public List<Key<?>> getKeys() {
        List<Key<?>> out = new ArrayList<>();
        for (String n : mValues.keySet()) out.add(new Key<>(n));
        return out;
    }
    public CaptureRequest getRequest() { return mRequest; }
    public long getFrameNumber() { return mFrameNumber; }
    public int getSequenceId() { return mSequenceId; }
}
