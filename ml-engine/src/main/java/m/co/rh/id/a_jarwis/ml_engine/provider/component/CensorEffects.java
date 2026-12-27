package m.co.rh.id.a_jarwis.ml_engine.provider.component;

import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

/**
 * Shared censor effect helpers of the detector-based censor engines
 * (FaceEngine face/QR censor, PersonSegEngine portrait background censor),
 * so the pixelate strength means the same effect everywhere
 * {@link MagicEraserEngine} keeps its own CensorConfig-driven censor with
 * the same block scale.
 */
final class CensorEffects {

    private CensorEffects() {
    }

    /**
     * Pixelate block size for a plane of the given min dimension at the given
     * strength: {@link MagicEraserEngine#CENSOR_PIXELATE_BLOCK_SCALE} of the
     * min dimension per strength step (see BlurConfig strength 1..5), clamped
     * to at least 2 px so even the smallest strength produces a visible
     * (subtle) mosaic. The min-2 clamp is resolution-relative by the caller's
     * min dimension: tiny preview crops take the clamp far more often than
     * the full resolution plane, so a small preview can look MORE pixelated
     * than its full resolution save relative to the image content. That
     * asymmetry is accepted on purpose — over-pixelating a preview is the
     * privacy-safe direction (the save can only reveal more structure than
     * the preview the user approved), the same accepted class as
     * FaceEngine's BLUR_KERNEL_SIZE_MIN clamp which makes tiny preview crops
     * blur stronger than the full resolution kernel.
     *
     * @param minDim   min dimension (width or height) of the plane
     * @param strength censor strength, expected within the BlurConfig
     *                 strength range
     * @return the mosaic block size in pixels
     */
    static int pixelateBlockSize(int minDim, int strength) {
        return Math.max(2, Math.round(
                minDim * MagicEraserEngine.CENSOR_PIXELATE_BLOCK_SCALE * strength));
    }

    /**
     * Pixelate the given plane IN PLACE: resize it down to one pixel per
     * block (INTER_AREA averaging) and back up to the original size without
     * interpolation (INTER_NEAREST) so the blocks stay crisp, replicating
     * the MagicEraserEngine censor mosaic step. The plane's original
     * dimensions and content type are preserved.
     *
     * @param plane     the plane to pixelate, modified in place
     * @param blockSize mosaic block size in pixels, at least 1
     */
    static void mosaic(Mat plane, int blockSize) {
        int mosaicWidth = Math.max(1, plane.cols() / blockSize);
        int mosaicHeight = Math.max(1, plane.rows() / blockSize);
        Mat mosaic = new Mat();
        try {
            Imgproc.resize(plane, mosaic,
                    new Size(mosaicWidth, mosaicHeight),
                    0, 0, Imgproc.INTER_AREA);
            Imgproc.resize(mosaic, plane,
                    new Size(plane.cols(), plane.rows()),
                    0, 0, Imgproc.INTER_NEAREST);
        } finally {
            mosaic.release();
        }
    }
}
