package cam.lenslink.android;

import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.MediaCodec;
import android.util.Range;
import android.util.Size;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeSet;

/** Camera2 reports ordinary video and constrained high-speed video separately. */
final class CaptureRates {
    private final StreamConfigurationMap map;
    private final Range<Integer>[] regular;
    private final Map<Size, Range<Integer>[]> highSpeed = new LinkedHashMap<>();

    CaptureRates(CameraCharacteristics camera) {
        map = camera.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        regular = camera.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        int[] caps = camera.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
        if (caps != null && Arrays.stream(caps).anyMatch(v ->
                v == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO)) {
            for (Size size : map.getHighSpeedVideoSizes())
                highSpeed.put(size, map.getHighSpeedVideoFpsRangesFor(size));
        }
    }

    TreeSet<Integer> candidates() {
        TreeSet<Integer> result = new TreeSet<>();
        if (regular != null) for (Range<Integer> range : regular) result.add(range.getUpper());
        for (Range<Integer>[] ranges : highSpeed.values())
            for (Range<Integer> range : ranges)
                if (range.getLower().equals(range.getUpper())) result.add(range.getUpper());
        return result;
    }

    Range<Integer> regularRange(Size size, int fps) {
        if (regular == null || !fastEnough(map.getOutputMinFrameDuration(MediaCodec.class, size), fps)) return null;
        Range<Integer> best = null;
        for (Range<Integer> range : regular)
            if (range.getUpper() == fps && (best == null || range.getLower() > best.getLower())) best = range;
        return best;
    }

    boolean highSpeedSupports(Size size, int fps) {
        Range<Integer>[] ranges = highSpeed.get(size);
        if (ranges == null || fps <= 30) return false;
        for (Range<Integer> range : ranges)
            if (range.getLower() == fps && range.getUpper() == fps) return true;
        return false;
    }

    boolean previewSupports(Size size, int fps) {
        return fastEnough(map.getOutputMinFrameDuration(SurfaceTexture.class, size), fps);
    }

    private static boolean fastEnough(long nanos, int fps) {
        return fps > 0 && (nanos <= 0 || nanos * (double) fps <= 1_010_000_000);
    }
}
