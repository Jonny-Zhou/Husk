package android.hardware.camera2;

import android.graphics.ImageFormat;
import android.util.Range;
import android.util.Rational;
import android.util.Size;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** What a camera can do, from the native device description (husk.CameraNative). */
@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public final class CameraCharacteristics extends CameraMetadata {
    public static final Key AUTOMOTIVE_LENS_FACING = new Key("android.automotiveLensFacing");
    public static final Key AUTOMOTIVE_LOCATION = new Key("android.automotiveLocation");
    public static final Key COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES = new Key("android.colorCorrectionAvailableAberrationModes");
    public static final Key COLOR_CORRECTION_AVAILABLE_MODES = new Key("android.colorCorrectionAvailableModes");
    public static final Key COLOR_CORRECTION_COLOR_TEMPERATURE_RANGE = new Key("android.colorCorrectionColorTemperatureRange");
    public static final Key CONTROL_AE_AVAILABLE_ANTIBANDING_MODES = new Key("android.controlAeAvailableAntibandingModes");
    public static final Key CONTROL_AE_AVAILABLE_MODES = new Key("android.control.aeAvailableModes");
    public static final Key CONTROL_AE_AVAILABLE_PRIORITY_MODES = new Key("android.controlAeAvailablePriorityModes");
    public static final Key CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES = new Key("android.control.aeAvailableTargetFpsRanges");
    public static final Key CONTROL_AE_COMPENSATION_RANGE = new Key("android.control.aeCompensationRange");
    public static final Key CONTROL_AE_COMPENSATION_STEP = new Key("android.control.aeCompensationStep");
    public static final Key CONTROL_AE_LOCK_AVAILABLE = new Key("android.control.aeLockAvailable");
    public static final Key CONTROL_AF_AVAILABLE_MODES = new Key("android.control.afAvailableModes");
    public static final Key CONTROL_AUTOFRAMING_AVAILABLE = new Key("android.controlAutoframingAvailable");
    public static final Key CONTROL_AVAILABLE_EFFECTS = new Key("android.control.availableEffects");
    public static final Key CONTROL_AVAILABLE_EXTENDED_SCENE_MODE_CAPABILITIES = new Key("android.control.availableExtendedSceneModeCapabilities");
    public static final Key CONTROL_AVAILABLE_EXTENDED_SCENE_MODE_MAX_SIZES = new Key("android.controlAvailableExtendedSceneModeMaxSizes");
    public static final Key CONTROL_AVAILABLE_EXTENDED_SCENE_MODE_ZOOM_RATIO_RANGES = new Key("android.controlAvailableExtendedSceneModeZoomRatioRanges");
    public static final Key CONTROL_AVAILABLE_HIGH_SPEED_VIDEO_CONFIGURATIONS = new Key("android.controlAvailableHighSpeedVideoConfigurations");
    public static final Key CONTROL_AVAILABLE_HIGH_SPEED_VIDEO_CONFIGURATIONS_MAXIMUM_RESOLUTION = new Key("android.controlAvailableHighSpeedVideoConfigurationsMaximumResolution");
    public static final Key CONTROL_AVAILABLE_MODES = new Key("android.control.availableModes");
    public static final Key CONTROL_AVAILABLE_SCENE_MODES = new Key("android.control.availableSceneModes");
    public static final Key CONTROL_AVAILABLE_SETTINGS_OVERRIDES = new Key("android.controlAvailableSettingsOverrides");
    public static final Key CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES = new Key("android.control.availableVideoStabilizationModes");
    public static final Key CONTROL_AWB_AVAILABLE_MODES = new Key("android.control.awbAvailableModes");
    public static final Key CONTROL_AWB_LOCK_AVAILABLE = new Key("android.control.awbLockAvailable");
    public static final Key CONTROL_LOW_LIGHT_BOOST_INFO_LUMINANCE_RANGE = new Key("android.controlLowLightBoostInfoLuminanceRange");
    public static final Key CONTROL_MAX_REGIONS = new Key("android.controlMaxRegions");
    public static final Key CONTROL_MAX_REGIONS_AE = new Key("android.control.maxRegionsAe");
    public static final Key CONTROL_MAX_REGIONS_AF = new Key("android.control.maxRegionsAf");
    public static final Key CONTROL_MAX_REGIONS_AWB = new Key("android.control.maxRegionsAwb");
    public static final Key CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE = new Key("android.controlPostRawSensitivityBoostRange");
    public static final Key CONTROL_ZOOM_RATIO_RANGE = new Key("android.controlZoomRatioRange");
    public static final Key DEPTH_AVAILABLE_DEPTH_MIN_FRAME_DURATIONS = new Key("android.depthAvailableDepthMinFrameDurations");
    public static final Key DEPTH_AVAILABLE_DEPTH_MIN_FRAME_DURATIONS_MAXIMUM_RESOLUTION = new Key("android.depthAvailableDepthMinFrameDurationsMaximumResolution");
    public static final Key DEPTH_AVAILABLE_DEPTH_STALL_DURATIONS = new Key("android.depthAvailableDepthStallDurations");
    public static final Key DEPTH_AVAILABLE_DEPTH_STALL_DURATIONS_MAXIMUM_RESOLUTION = new Key("android.depthAvailableDepthStallDurationsMaximumResolution");
    public static final Key DEPTH_AVAILABLE_DEPTH_STREAM_CONFIGURATIONS = new Key("android.depthAvailableDepthStreamConfigurations");
    public static final Key DEPTH_AVAILABLE_DEPTH_STREAM_CONFIGURATIONS_MAXIMUM_RESOLUTION = new Key("android.depthAvailableDepthStreamConfigurationsMaximumResolution");
    public static final Key DEPTH_AVAILABLE_DYNAMIC_DEPTH_MIN_FRAME_DURATIONS = new Key("android.depthAvailableDynamicDepthMinFrameDurations");
    public static final Key DEPTH_AVAILABLE_DYNAMIC_DEPTH_MIN_FRAME_DURATIONS_MAXIMUM_RESOLUTION = new Key("android.depthAvailableDynamicDepthMinFrameDurationsMaximumResolution");
    public static final Key DEPTH_AVAILABLE_DYNAMIC_DEPTH_STALL_DURATIONS = new Key("android.depthAvailableDynamicDepthStallDurations");
    public static final Key DEPTH_AVAILABLE_DYNAMIC_DEPTH_STALL_DURATIONS_MAXIMUM_RESOLUTION = new Key("android.depthAvailableDynamicDepthStallDurationsMaximumResolution");
    public static final Key DEPTH_AVAILABLE_DYNAMIC_DEPTH_STREAM_CONFIGURATIONS = new Key("android.depthAvailableDynamicDepthStreamConfigurations");
    public static final Key DEPTH_AVAILABLE_DYNAMIC_DEPTH_STREAM_CONFIGURATIONS_MAXIMUM_RESOLUTION = new Key("android.depthAvailableDynamicDepthStreamConfigurationsMaximumResolution");
    public static final Key DEPTH_AVAILABLE_RECOMMENDED_DEPTH_STREAM_CONFIGURATIONS = new Key("android.depthAvailableRecommendedDepthStreamConfigurations");
    public static final Key DEPTH_DEPTH_IS_EXCLUSIVE = new Key("android.depthDepthIsExclusive");
    public static final Key DISTORTION_CORRECTION_AVAILABLE_MODES = new Key("android.distortionCorrectionAvailableModes");
    public static final Key EDGE_AVAILABLE_EDGE_MODES = new Key("android.edgeAvailableEdgeModes");
    public static final Key FLASH_INFO_AVAILABLE = new Key("android.flash.info.available");
    public static final Key FLASH_INFO_STRENGTH_DEFAULT_LEVEL = new Key("android.flashInfoStrengthDefaultLevel");
    public static final Key FLASH_INFO_STRENGTH_MAXIMUM_LEVEL = new Key("android.flashInfoStrengthMaximumLevel");
    public static final Key FLASH_SINGLE_STRENGTH_DEFAULT_LEVEL = new Key("android.flashSingleStrengthDefaultLevel");
    public static final Key FLASH_SINGLE_STRENGTH_MAX_LEVEL = new Key("android.flashSingleStrengthMaxLevel");
    public static final Key FLASH_TORCH_STRENGTH_DEFAULT_LEVEL = new Key("android.flashTorchStrengthDefaultLevel");
    public static final Key FLASH_TORCH_STRENGTH_MAX_LEVEL = new Key("android.flashTorchStrengthMaxLevel");
    public static final Key HEIC_AVAILABLE_HEIC_MIN_FRAME_DURATIONS = new Key("android.heicAvailableHeicMinFrameDurations");
    public static final Key HEIC_AVAILABLE_HEIC_MIN_FRAME_DURATIONS_MAXIMUM_RESOLUTION = new Key("android.heicAvailableHeicMinFrameDurationsMaximumResolution");
    public static final Key HEIC_AVAILABLE_HEIC_STALL_DURATIONS = new Key("android.heicAvailableHeicStallDurations");
    public static final Key HEIC_AVAILABLE_HEIC_STALL_DURATIONS_MAXIMUM_RESOLUTION = new Key("android.heicAvailableHeicStallDurationsMaximumResolution");
    public static final Key HEIC_AVAILABLE_HEIC_STREAM_CONFIGURATIONS = new Key("android.heicAvailableHeicStreamConfigurations");
    public static final Key HEIC_AVAILABLE_HEIC_STREAM_CONFIGURATIONS_MAXIMUM_RESOLUTION = new Key("android.heicAvailableHeicStreamConfigurationsMaximumResolution");
    public static final Key HEIC_AVAILABLE_HEIC_ULTRA_HDR_MIN_FRAME_DURATIONS = new Key("android.heicAvailableHeicUltraHdrMinFrameDurations");
    public static final Key HEIC_AVAILABLE_HEIC_ULTRA_HDR_MIN_FRAME_DURATIONS_MAXIMUM_RESOLUTION = new Key("android.heicAvailableHeicUltraHdrMinFrameDurationsMaximumResolution");
    public static final Key HEIC_AVAILABLE_HEIC_ULTRA_HDR_STALL_DURATIONS = new Key("android.heicAvailableHeicUltraHdrStallDurations");
    public static final Key HEIC_AVAILABLE_HEIC_ULTRA_HDR_STALL_DURATIONS_MAXIMUM_RESOLUTION = new Key("android.heicAvailableHeicUltraHdrStallDurationsMaximumResolution");
    public static final Key HEIC_AVAILABLE_HEIC_ULTRA_HDR_STREAM_CONFIGURATIONS = new Key("android.heicAvailableHeicUltraHdrStreamConfigurations");
    public static final Key HEIC_AVAILABLE_HEIC_ULTRA_HDR_STREAM_CONFIGURATIONS_MAXIMUM_RESOLUTION = new Key("android.heicAvailableHeicUltraHdrStreamConfigurationsMaximumResolution");
    public static final Key HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES = new Key("android.hotPixelAvailableHotPixelModes");
    public static final Key INFO_DEVICE_ID = new Key("android.infoDeviceId");
    public static final Key INFO_DEVICE_STATE_ORIENTATIONS = new Key("android.infoDeviceStateOrientations");
    public static final Key INFO_DEVICE_STATE_SENSOR_ORIENTATION_MAP = new Key("android.infoDeviceStateSensorOrientationMap");
    public static final Key INFO_SESSION_CONFIGURATION_QUERY_VERSION = new Key("android.infoSessionConfigurationQueryVersion");
    public static final Key INFO_SUPPORTED_HARDWARE_LEVEL = new Key("android.info.supportedHardwareLevel");
    public static final Key INFO_VERSION = new Key("android.infoVersion");
    public static final Key JPEGR_AVAILABLE_JPEG_R_MIN_FRAME_DURATIONS = new Key("android.jpegrAvailableJpegRMinFrameDurations");
    public static final Key JPEGR_AVAILABLE_JPEG_R_MIN_FRAME_DURATIONS_MAXIMUM_RESOLUTION = new Key("android.jpegrAvailableJpegRMinFrameDurationsMaximumResolution");
    public static final Key JPEGR_AVAILABLE_JPEG_R_STALL_DURATIONS = new Key("android.jpegrAvailableJpegRStallDurations");
    public static final Key JPEGR_AVAILABLE_JPEG_R_STALL_DURATIONS_MAXIMUM_RESOLUTION = new Key("android.jpegrAvailableJpegRStallDurationsMaximumResolution");
    public static final Key JPEGR_AVAILABLE_JPEG_R_STREAM_CONFIGURATIONS = new Key("android.jpegrAvailableJpegRStreamConfigurations");
    public static final Key JPEGR_AVAILABLE_JPEG_R_STREAM_CONFIGURATIONS_MAXIMUM_RESOLUTION = new Key("android.jpegrAvailableJpegRStreamConfigurationsMaximumResolution");
    public static final Key JPEG_AVAILABLE_THUMBNAIL_SIZES = new Key("android.jpeg.availableThumbnailSizes");
    public static final Key LED_AVAILABLE_LEDS = new Key("android.ledAvailableLeds");
    public static final Key LENS_DISTORTION = new Key("android.lensDistortion");
    public static final Key LENS_DISTORTION_MAXIMUM_RESOLUTION = new Key("android.lensDistortionMaximumResolution");
    public static final Key LENS_FACING = new Key("android.lens.facing");
    public static final Key LENS_INFO_AVAILABLE_APERTURES = new Key("android.lens.info.availableApertures");
    public static final Key LENS_INFO_AVAILABLE_FILTER_DENSITIES = new Key("android.lensInfoAvailableFilterDensities");
    public static final Key LENS_INFO_AVAILABLE_FOCAL_LENGTHS = new Key("android.lens.info.availableFocalLengths");
    public static final Key LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION = new Key("android.lens.info.availableOpticalStabilization");
    public static final Key LENS_INFO_FOCUS_DISTANCE_CALIBRATION = new Key("android.lensInfoFocusDistanceCalibration");
    public static final Key LENS_INFO_HYPERFOCAL_DISTANCE = new Key("android.lensInfoHyperfocalDistance");
    public static final Key LENS_INFO_MINIMUM_FOCUS_DISTANCE = new Key("android.lens.info.minimumFocusDistance");
    public static final Key LENS_INFO_SHADING_MAP_SIZE = new Key("android.lensInfoShadingMapSize");
    public static final Key LENS_INTRINSIC_CALIBRATION = new Key("android.lensIntrinsicCalibration");
    public static final Key LENS_INTRINSIC_CALIBRATION_MAXIMUM_RESOLUTION = new Key("android.lensIntrinsicCalibrationMaximumResolution");
    public static final Key LENS_POSE_REFERENCE = new Key("android.lensPoseReference");
    public static final Key LENS_POSE_ROTATION = new Key("android.lensPoseRotation");
    public static final Key LENS_POSE_TRANSLATION = new Key("android.lensPoseTranslation");
    public static final Key LENS_RADIAL_DISTORTION = new Key("android.lensRadialDistortion");
    public static final Key LOGICAL_MULTI_CAMERA_PHYSICAL_IDS = new Key("android.logicalMultiCameraPhysicalIds");
    public static final Key LOGICAL_MULTI_CAMERA_SENSOR_SYNC_TYPE = new Key("android.logicalMultiCameraSensorSyncType");
    public static final Key NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES = new Key("android.noiseReductionAvailableNoiseReductionModes");
    public static final Key QUIRKS_USE_PARTIAL_RESULT = new Key("android.quirksUsePartialResult");
    public static final Key REPROCESS_MAX_CAPTURE_STALL = new Key("android.reprocessMaxCaptureStall");
    public static final Key REQUEST_AVAILABLE_CAPABILITIES = new Key("android.request.availableCapabilities");
    public static final Key REQUEST_AVAILABLE_CHARACTERISTICS_KEYS = new Key("android.requestAvailableCharacteristicsKeys");
    public static final Key REQUEST_AVAILABLE_COLOR_SPACE_PROFILES = new Key("android.requestAvailableColorSpaceProfiles");
    public static final Key REQUEST_AVAILABLE_COLOR_SPACE_PROFILES_MAP = new Key("android.requestAvailableColorSpaceProfilesMap");
    public static final Key REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES = new Key("android.requestAvailableDynamicRangeProfiles");
    public static final Key REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES_MAP = new Key("android.requestAvailableDynamicRangeProfilesMap");
    public static final Key REQUEST_AVAILABLE_PHYSICAL_CAMERA_REQUEST_KEYS = new Key("android.requestAvailablePhysicalCameraRequestKeys");
    public static final Key REQUEST_AVAILABLE_REQUEST_KEYS = new Key("android.requestAvailableRequestKeys");
    public static final Key REQUEST_AVAILABLE_RESULT_KEYS = new Key("android.requestAvailableResultKeys");
    public static final Key REQUEST_AVAILABLE_SESSION_KEYS = new Key("android.requestAvailableSessionKeys");
    public static final Key REQUEST_CHARACTERISTIC_KEYS_NEEDING_PERMISSION = new Key("android.requestCharacteristicKeysNeedingPermission");
    public static final Key REQUEST_MAX_NUM_INPUT_STREAMS = new Key("android.requestMaxNumInputStreams");
    public static final Key REQUEST_MAX_NUM_OUTPUT_PROC = new Key("android.request.maxNumOutputProc");
    public static final Key REQUEST_MAX_NUM_OUTPUT_PROC_STALLING = new Key("android.request.maxNumOutputProcStalling");
    public static final Key REQUEST_MAX_NUM_OUTPUT_RAW = new Key("android.request.maxNumOutputRaw");
    public static final Key REQUEST_MAX_NUM_OUTPUT_STREAMS = new Key("android.requestMaxNumOutputStreams");
    public static final Key REQUEST_PARTIAL_RESULT_COUNT = new Key("android.requestPartialResultCount");
    public static final Key REQUEST_PIPELINE_MAX_DEPTH = new Key("android.request.pipelineMaxDepth");
    public static final Key REQUEST_RECOMMENDED_TEN_BIT_DYNAMIC_RANGE_PROFILE = new Key("android.requestRecommendedTenBitDynamicRangeProfile");
    public static final Key SCALER_AVAILABLE_FORMATS = new Key("android.scalerAvailableFormats");
    public static final Key SCALER_AVAILABLE_INPUT_OUTPUT_FORMATS_MAP = new Key("android.scalerAvailableInputOutputFormatsMap");
    public static final Key SCALER_AVAILABLE_INPUT_OUTPUT_FORMATS_MAP_MAXIMUM_RESOLUTION = new Key("android.scalerAvailableInputOutputFormatsMapMaximumResolution");
    public static final Key SCALER_AVAILABLE_JPEG_MIN_DURATIONS = new Key("android.scalerAvailableJpegMinDurations");
    public static final Key SCALER_AVAILABLE_JPEG_SIZES = new Key("android.scalerAvailableJpegSizes");
    public static final Key SCALER_AVAILABLE_MAX_DIGITAL_ZOOM = new Key("android.scaler.availableMaxDigitalZoom");
    public static final Key SCALER_AVAILABLE_MIN_FRAME_DURATIONS = new Key("android.scalerAvailableMinFrameDurations");
    public static final Key SCALER_AVAILABLE_MIN_FRAME_DURATIONS_MAXIMUM_RESOLUTION = new Key("android.scalerAvailableMinFrameDurationsMaximumResolution");
    public static final Key SCALER_AVAILABLE_PROCESSED_MIN_DURATIONS = new Key("android.scalerAvailableProcessedMinDurations");
    public static final Key SCALER_AVAILABLE_PROCESSED_SIZES = new Key("android.scalerAvailableProcessedSizes");
    public static final Key SCALER_AVAILABLE_RECOMMENDED_INPUT_OUTPUT_FORMATS_MAP = new Key("android.scalerAvailableRecommendedInputOutputFormatsMap");
    public static final Key SCALER_AVAILABLE_RECOMMENDED_STREAM_CONFIGURATIONS = new Key("android.scalerAvailableRecommendedStreamConfigurations");
    public static final Key SCALER_AVAILABLE_ROTATE_AND_CROP_MODES = new Key("android.scalerAvailableRotateAndCropModes");
    public static final Key SCALER_AVAILABLE_STALL_DURATIONS = new Key("android.scalerAvailableStallDurations");
    public static final Key SCALER_AVAILABLE_STALL_DURATIONS_MAXIMUM_RESOLUTION = new Key("android.scalerAvailableStallDurationsMaximumResolution");
    public static final Key SCALER_AVAILABLE_STREAM_CONFIGURATIONS = new Key("android.scalerAvailableStreamConfigurations");
    public static final Key SCALER_AVAILABLE_STREAM_CONFIGURATIONS_MAXIMUM_RESOLUTION = new Key("android.scalerAvailableStreamConfigurationsMaximumResolution");
    public static final Key SCALER_AVAILABLE_STREAM_USE_CASES = new Key("android.scalerAvailableStreamUseCases");
    public static final Key SCALER_CROPPING_TYPE = new Key("android.scaler.croppingType");
    public static final Key SCALER_DEFAULT_SECURE_IMAGE_SIZE = new Key("android.scalerDefaultSecureImageSize");
    public static final Key SCALER_MANDATORY_CONCURRENT_STREAM_COMBINATIONS = new Key("android.scalerMandatoryConcurrentStreamCombinations");
    public static final Key SCALER_MANDATORY_MAXIMUM_RESOLUTION_STREAM_COMBINATIONS = new Key("android.scalerMandatoryMaximumResolutionStreamCombinations");
    public static final Key SCALER_MANDATORY_PREVIEW_STABILIZATION_OUTPUT_STREAM_COMBINATIONS = new Key("android.scalerMandatoryPreviewStabilizationOutputStreamCombinations");
    public static final Key SCALER_MANDATORY_STREAM_COMBINATIONS = new Key("android.scalerMandatoryStreamCombinations");
    public static final Key SCALER_MANDATORY_TEN_BIT_OUTPUT_STREAM_COMBINATIONS = new Key("android.scalerMandatoryTenBitOutputStreamCombinations");
    public static final Key SCALER_MANDATORY_USE_CASE_STREAM_COMBINATIONS = new Key("android.scalerMandatoryUseCaseStreamCombinations");
    public static final Key SCALER_MULTI_RESOLUTION_STREAM_CONFIGURATION_MAP = new Key("android.scalerMultiResolutionStreamConfigurationMap");
    public static final Key SCALER_MULTI_RESOLUTION_STREAM_SUPPORTED = new Key("android.scalerMultiResolutionStreamSupported");
    public static final Key SCALER_PHYSICAL_CAMERA_MULTI_RESOLUTION_STREAM_CONFIGURATIONS = new Key("android.scalerPhysicalCameraMultiResolutionStreamConfigurations");
    public static final Key SCALER_STREAM_CONFIGURATION_MAP = new Key("android.scaler.streamConfigurationMap");
    public static final Key SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION = new Key("android.scalerStreamConfigurationMapMaximumResolution");
    public static final Key SENSOR_AVAILABLE_TEST_PATTERN_MODES = new Key("android.sensorAvailableTestPatternModes");
    public static final Key SENSOR_BLACK_LEVEL_PATTERN = new Key("android.sensorBlackLevelPattern");
    public static final Key SENSOR_CALIBRATION_TRANSFORM1 = new Key("android.sensorCalibrationTransform1");
    public static final Key SENSOR_CALIBRATION_TRANSFORM2 = new Key("android.sensorCalibrationTransform2");
    public static final Key SENSOR_COLOR_TRANSFORM1 = new Key("android.sensorColorTransform1");
    public static final Key SENSOR_COLOR_TRANSFORM2 = new Key("android.sensorColorTransform2");
    public static final Key SENSOR_FORWARD_MATRIX1 = new Key("android.sensorForwardMatrix1");
    public static final Key SENSOR_FORWARD_MATRIX2 = new Key("android.sensorForwardMatrix2");
    public static final Key SENSOR_INFO_ACTIVE_ARRAY_SIZE = new Key("android.sensor.info.activeArraySize");
    public static final Key SENSOR_INFO_ACTIVE_ARRAY_SIZE_MAXIMUM_RESOLUTION = new Key("android.sensorInfoActiveArraySizeMaximumResolution");
    public static final Key SENSOR_INFO_BINNING_FACTOR = new Key("android.sensorInfoBinningFactor");
    public static final Key SENSOR_INFO_COLOR_FILTER_ARRANGEMENT = new Key("android.sensorInfoColorFilterArrangement");
    public static final Key SENSOR_INFO_EXPOSURE_TIME_RANGE = new Key("android.sensor.info.exposureTimeRange");
    public static final Key SENSOR_INFO_LENS_SHADING_APPLIED = new Key("android.sensorInfoLensShadingApplied");
    public static final Key SENSOR_INFO_MAX_FRAME_DURATION = new Key("android.sensorInfoMaxFrameDuration");
    public static final Key SENSOR_INFO_PHYSICAL_SIZE = new Key("android.sensorInfoPhysicalSize");
    public static final Key SENSOR_INFO_PIXEL_ARRAY_SIZE = new Key("android.sensor.info.pixelArraySize");
    public static final Key SENSOR_INFO_PIXEL_ARRAY_SIZE_MAXIMUM_RESOLUTION = new Key("android.sensorInfoPixelArraySizeMaximumResolution");
    public static final Key SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE = new Key("android.sensorInfoPreCorrectionActiveArraySize");
    public static final Key SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE_MAXIMUM_RESOLUTION = new Key("android.sensorInfoPreCorrectionActiveArraySizeMaximumResolution");
    public static final Key SENSOR_INFO_SENSITIVITY_RANGE = new Key("android.sensor.info.sensitivityRange");
    public static final Key SENSOR_INFO_TIMESTAMP_SOURCE = new Key("android.sensor.info.timestampSource");
    public static final Key SENSOR_INFO_WHITE_LEVEL = new Key("android.sensorInfoWhiteLevel");
    public static final Key SENSOR_MAX_ANALOG_SENSITIVITY = new Key("android.sensorMaxAnalogSensitivity");
    public static final Key SENSOR_OPTICAL_BLACK_REGIONS = new Key("android.sensorOpticalBlackRegions");
    public static final Key SENSOR_ORIENTATION = new Key("android.sensor.orientation");
    public static final Key SENSOR_READOUT_TIMESTAMP = new Key("android.sensorReadoutTimestamp");
    public static final Key SENSOR_REFERENCE_ILLUMINANT1 = new Key("android.sensorReferenceIlluminant1");
    public static final Key SENSOR_REFERENCE_ILLUMINANT2 = new Key("android.sensorReferenceIlluminant2");
    public static final Key SHADING_AVAILABLE_MODES = new Key("android.shadingAvailableModes");
    public static final Key SHARED_SESSION_COLOR_SPACE = new Key("android.sharedSessionColorSpace");
    public static final Key SHARED_SESSION_CONFIGURATION = new Key("android.sharedSessionConfiguration");
    public static final Key SHARED_SESSION_OUTPUT_CONFIGURATIONS = new Key("android.sharedSessionOutputConfigurations");
    public static final Key STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES = new Key("android.statistics.info.availableFaceDetectModes");
    public static final Key STATISTICS_INFO_AVAILABLE_HOT_PIXEL_MAP_MODES = new Key("android.statisticsInfoAvailableHotPixelMapModes");
    public static final Key STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES = new Key("android.statisticsInfoAvailableLensShadingMapModes");
    public static final Key STATISTICS_INFO_AVAILABLE_OIS_DATA_MODES = new Key("android.statisticsInfoAvailableOisDataModes");
    public static final Key STATISTICS_INFO_MAX_FACE_COUNT = new Key("android.statistics.info.maxFaceCount");
    public static final Key SYNC_MAX_LATENCY = new Key("android.sync.maxLatency");
    public static final Key TONEMAP_AVAILABLE_TONE_MAP_MODES = new Key("android.tonemapAvailableToneMapModes");
    public static final Key TONEMAP_MAX_CURVE_POINTS = new Key("android.tonemapMaxCurvePoints");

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

    private final Map<String, Object> mValues = new HashMap<>();
    private android.hardware.camera2.params.StreamConfigurationMap mMap;

    CameraCharacteristics(String cameraId) {
        long[] nums = new long[10];
        Object[] objs = new Object[5];
        if (!husk.CameraNative.cameraInfo(cameraId, nums, objs)) return;
        int facing = (int) nums[0], orientation = (int) nums[1];
        boolean flash = nums[2] != 0;
        int maxW = (int) nums[3], maxH = (int) nums[4];
        float focal = Float.intBitsToFloat((int) nums[7]);
        float maxZoom = Float.intBitsToFloat((int) nums[8]);
        float minFocus = Float.intBitsToFloat((int) nums[9]);
        String[] sizeStrs = (String[]) objs[0];
        List<Size> sizes = new ArrayList<>();
        for (String s : sizeStrs) {
            String[] p = s.split("x");
            sizes.add(new Size(Integer.parseInt(p[0]), Integer.parseInt(p[1])));
        }
        int[] fpsFlat = (int[]) objs[2];
        Range<Integer>[] fpsRanges = new Range[fpsFlat.length / 2];
        for (int i = 0; i < fpsRanges.length; i++) fpsRanges[i] = new Range<>(fpsFlat[2 * i], fpsFlat[2 * i + 1]);
        mMap = new android.hardware.camera2.params.StreamConfigurationMap(sizes, fpsRanges, (int) nums[6]);
        put(LENS_FACING, facing);
        put(SENSOR_ORIENTATION, orientation);
        put(FLASH_INFO_AVAILABLE, flash);
        put(SCALER_STREAM_CONFIGURATION_MAP, mMap);
        put(CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES, fpsRanges);
        put(LENS_INFO_AVAILABLE_FOCAL_LENGTHS, objs[3]);
        put(LENS_INFO_AVAILABLE_APERTURES, objs[4]);
        put(LENS_INFO_MINIMUM_FOCUS_DISTANCE, minFocus);
        put(LENS_INFO_HYPERFOCAL_DISTANCE, minFocus / 2);
        put(SCALER_AVAILABLE_MAX_DIGITAL_ZOOM, maxZoom > 0 ? maxZoom : 1f);
        put(SENSOR_INFO_PIXEL_ARRAY_SIZE, new Size(maxW, maxH));
        put(SENSOR_INFO_ACTIVE_ARRAY_SIZE, new android.graphics.Rect(0, 0, maxW, maxH));
        put(SENSOR_INFO_SENSITIVITY_RANGE, new Range<>(50, 3200));
        put(SENSOR_INFO_EXPOSURE_TIME_RANGE, new Range<>(100000L, 100000000L));
        put(SENSOR_INFO_TIMESTAMP_SOURCE, SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME);
        put(INFO_SUPPORTED_HARDWARE_LEVEL, INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED);
        put(REQUEST_AVAILABLE_CAPABILITIES, new int[] { REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE, REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR, REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING });
        put(CONTROL_AF_AVAILABLE_MODES, new int[] { CONTROL_AF_MODE_OFF, CONTROL_AF_MODE_AUTO, CONTROL_AF_MODE_MACRO, CONTROL_AF_MODE_CONTINUOUS_VIDEO, CONTROL_AF_MODE_CONTINUOUS_PICTURE, CONTROL_AF_MODE_EDOF });
        put(CONTROL_AE_AVAILABLE_MODES, new int[] { CONTROL_AE_MODE_OFF, CONTROL_AE_MODE_ON, CONTROL_AE_MODE_ON_AUTO_FLASH, CONTROL_AE_MODE_ON_ALWAYS_FLASH, CONTROL_AE_MODE_ON_AUTO_FLASH_REDEYE });
        put(CONTROL_AWB_AVAILABLE_MODES, new int[] { CONTROL_AWB_MODE_OFF, CONTROL_AWB_MODE_AUTO, CONTROL_AWB_MODE_INCANDESCENT, CONTROL_AWB_MODE_FLUORESCENT, CONTROL_AWB_MODE_WARM_FLUORESCENT, CONTROL_AWB_MODE_DAYLIGHT, CONTROL_AWB_MODE_CLOUDY_DAYLIGHT, CONTROL_AWB_MODE_TWILIGHT, CONTROL_AWB_MODE_SHADE });
        put(CONTROL_AVAILABLE_MODES, new int[] { CONTROL_MODE_OFF, CONTROL_MODE_AUTO, CONTROL_MODE_USE_SCENE_MODE });
        put(CONTROL_AE_COMPENSATION_RANGE, new Range<>(-12, 12));
        put(CONTROL_AE_COMPENSATION_STEP, new Rational(1, 6));
        put(CONTROL_AE_LOCK_AVAILABLE, true);
        put(CONTROL_AWB_LOCK_AVAILABLE, true);
        put(CONTROL_MAX_REGIONS_AF, 1);
        put(CONTROL_MAX_REGIONS_AE, 1);
        put(CONTROL_MAX_REGIONS_AWB, 1);
        put(STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES, new int[] { STATISTICS_FACE_DETECT_MODE_OFF });
        put(STATISTICS_INFO_MAX_FACE_COUNT, 0);
        put(REQUEST_MAX_NUM_OUTPUT_PROC, 3);
        put(REQUEST_MAX_NUM_OUTPUT_PROC_STALLING, 1);
        put(REQUEST_MAX_NUM_OUTPUT_RAW, 0);
        put(REQUEST_PIPELINE_MAX_DEPTH, (byte) 4);
        put(SYNC_MAX_LATENCY, SYNC_MAX_LATENCY_PER_FRAME_CONTROL);
        put(SCALER_CROPPING_TYPE, SCALER_CROPPING_TYPE_CENTER_ONLY);
        put(JPEG_AVAILABLE_THUMBNAIL_SIZES, new Size[] { new Size(0, 0), new Size(160, 120), new Size(320, 240) });
        put(LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION, new int[] { LENS_OPTICAL_STABILIZATION_MODE_OFF });
        put(CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES, new int[] { CONTROL_VIDEO_STABILIZATION_MODE_OFF, CONTROL_VIDEO_STABILIZATION_MODE_ON });
        put(CONTROL_AVAILABLE_EFFECTS, new int[] { CONTROL_EFFECT_MODE_OFF });
        put(CONTROL_AVAILABLE_SCENE_MODES, new int[] { CONTROL_SCENE_MODE_DISABLED });
        put(CONTROL_AVAILABLE_EXTENDED_SCENE_MODE_CAPABILITIES, new int[] { CONTROL_EXTENDED_SCENE_MODE_DISABLED });
        put(CONTROL_AE_AVAILABLE_ANTIBANDING_MODES, new int[] { CONTROL_AE_ANTIBANDING_MODE_OFF, CONTROL_AE_ANTIBANDING_MODE_50HZ, CONTROL_AE_ANTIBANDING_MODE_60HZ, CONTROL_AE_ANTIBANDING_MODE_AUTO });
        put(NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES, new int[] { NOISE_REDUCTION_MODE_OFF, NOISE_REDUCTION_MODE_FAST, NOISE_REDUCTION_MODE_HIGH_QUALITY });
        put(EDGE_AVAILABLE_EDGE_MODES, new int[] { EDGE_MODE_OFF, EDGE_MODE_FAST, EDGE_MODE_HIGH_QUALITY });
        put(TONEMAP_AVAILABLE_TONE_MAP_MODES, new int[] { TONEMAP_MODE_CONTRAST_CURVE, TONEMAP_MODE_FAST, TONEMAP_MODE_HIGH_QUALITY });
        put(COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES, new int[] { COLOR_CORRECTION_ABERRATION_MODE_OFF, COLOR_CORRECTION_ABERRATION_MODE_FAST, COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY });
        put(REQUEST_AVAILABLE_REQUEST_KEYS, null);
    }
    private void put(Key key, Object value) { if (key != null && value != null) mValues.put(key.getName(), value); }

    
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
    public List<CaptureRequest.Key<?>> getAvailableCaptureRequestKeys() {
        List<CaptureRequest.Key<?>> out = new ArrayList<>();
        out.add(CaptureRequest.CONTROL_MODE); out.add(CaptureRequest.CONTROL_AF_MODE); out.add(CaptureRequest.CONTROL_AE_MODE);
        out.add(CaptureRequest.CONTROL_AWB_MODE); out.add(CaptureRequest.CONTROL_AF_TRIGGER); out.add(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER);
        out.add(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE); out.add(CaptureRequest.FLASH_MODE); out.add(CaptureRequest.JPEG_ORIENTATION);
        out.add(CaptureRequest.JPEG_QUALITY); out.add(CaptureRequest.SCALER_CROP_REGION); out.add(CaptureRequest.CONTROL_AF_REGIONS);
        out.add(CaptureRequest.CONTROL_AE_REGIONS); out.add(CaptureRequest.CONTROL_AWB_REGIONS); out.add(CaptureRequest.CONTROL_CAPTURE_INTENT);
        out.add(CaptureRequest.STATISTICS_FACE_DETECT_MODE); out.add(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE);
        out.add(CaptureRequest.CONTROL_AE_LOCK); out.add(CaptureRequest.CONTROL_AWB_LOCK); out.add(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION);
        return out;
    }
    public List<CaptureResult.Key<?>> getAvailableCaptureResultKeys() {
        List<CaptureResult.Key<?>> out = new ArrayList<>();
        out.add(CaptureResult.SENSOR_TIMESTAMP); out.add(CaptureResult.CONTROL_AF_STATE); out.add(CaptureResult.CONTROL_AE_STATE);
        out.add(CaptureResult.CONTROL_AWB_STATE); out.add(CaptureResult.FLASH_STATE); out.add(CaptureResult.SENSOR_EXPOSURE_TIME);
        out.add(CaptureResult.SENSOR_SENSITIVITY); out.add(CaptureResult.LENS_FOCUS_DISTANCE); out.add(CaptureResult.SCALER_CROP_REGION);
        return out;
    }
    public List<CaptureRequest.Key<?>> getAvailablePhysicalCameraRequestKeys() { return getAvailableCaptureRequestKeys(); }
    public List<CaptureRequest.Key<?>> getAvailableSessionKeys() {
        List<CaptureRequest.Key<?>> out = new ArrayList<>();
        out.add(CaptureRequest.CONTROL_MODE); out.add(CaptureRequest.CONTROL_AF_MODE); out.add(CaptureRequest.CONTROL_AE_MODE);
        out.add(CaptureRequest.CONTROL_AWB_MODE); out.add(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE);
        out.add(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE); out.add(CaptureRequest.CONTROL_CAPTURE_INTENT);
        out.add(CaptureRequest.STATISTICS_FACE_DETECT_MODE);
        return out;
    }
    public List<Key<?>> getKeysNeedingPermission() { return new ArrayList<>(); }
    public List<Key<?>> getAvailableSessionCharacteristicsKeys() { return new ArrayList<>(); }
    public java.util.Set<String> getPhysicalCameraIds() { return java.util.Collections.emptySet(); }
    public CameraCharacteristics getPhysicalCameraCharacteristics(String physicalCameraId) { return this; }
}
