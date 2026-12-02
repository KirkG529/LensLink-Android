package cam.lenslink.android;

public final class SensorCropTest {
    public static void main(String[] args) {
        SensorCrop centered = SensorCrop.calculate(4000, 3000, 1920, 1080, 2, 1, 0, 1, 8);
        check(centered.left == 1000 && centered.top == 750, "lens zoom stays centred");
        SensorCrop corner = SensorCrop.calculate(4000, 3000, 1920, 1080, 2, 2, 1, 1, 8);
        check(corner.left == 2000 && corner.top == 1406, "pan uses the 16:9 stream coordinates");
        check(corner.width == 1000 && corner.height == 750, "both zoom factors apply");
        for (int w : new int[]{1920, 4033}) {
            for (double optics : new double[]{1, 1.7, 4, 8}) {
                for (double x : new double[]{-1, 0, .5, .8, 1, 4}) {
                    SensorCrop c = SensorCrop.calculate(w, 3025, 1920, 1080, optics, 4, x, x, 8);
                    check(c.left >= 0 && c.top >= 0 && c.left+c.width <= w && c.top+c.height <= 3025,
                            "crop must remain inside sensor");
                    check(c.magnification * optics <= 8, "device zoom ceiling");
                }
            }
        }
    }
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
