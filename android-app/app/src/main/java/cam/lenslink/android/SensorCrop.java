package cam.lenslink.android;

/** The capture stream takes a centred aspect-ratio crop from SCALER_CROP_REGION. */
final class SensorCrop {
    final int left, top, width, height;
    final double centerX, centerY, magnification;
    private SensorCrop(int left, int top, int width, int height, double x, double y, double scale) {
        this.left = left;
        this.top = top;
        this.width = width;
        this.height = height;
        centerX = x;
        centerY = y;
        magnification = scale;
    }

    static SensorCrop calculate(int sensorWidth, int sensorHeight, int outputWidth, int outputHeight,
                                double lensZoom, double reframeZoom, double x, double y, double maximumZoom) {
        double optics = clamp(lensZoom, 1, maximumZoom);
        double scale = clamp(reframeZoom, 1, Math.min(4, maximumZoom / optics));
        double half = 0.5 / scale;
        double cx = clamp(x, half, 1 - half);
        double cy = clamp(y, half, 1 - half);
        double baseWidth = sensorWidth / optics;
        double baseHeight = sensorHeight / optics;
        double aspect = (double) outputWidth / outputHeight;
        double viewWidth = Math.min(baseWidth, baseHeight * aspect);
        double viewHeight = Math.min(baseHeight, baseWidth / aspect);
        int w = Math.max(1, (int)Math.round(baseWidth / scale));
        int h = Math.max(1, (int)Math.round(baseHeight / scale));
        int left = (int)Math.round((sensorWidth - w) * .5 + (cx - .5) * viewWidth);
        int top = (int)Math.round((sensorHeight - h) * .5 + (cy - .5) * viewHeight);
        return new SensorCrop(left, top, w, h, cx, cy, scale);
    }
    private static double clamp(double n, double low, double high) {
        return Double.isFinite(n) ? Math.max(low, Math.min(high, n)) : low;
    }
}
