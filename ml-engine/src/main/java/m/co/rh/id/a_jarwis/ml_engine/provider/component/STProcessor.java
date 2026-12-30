package m.co.rh.id.a_jarwis.ml_engine.provider.component;

import android.graphics.Bitmap;

import org.opencv.android.Utils;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.dnn.Dnn;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.List;

import m.co.rh.id.a_jarwis.ml_engine.model.CancelledCheck;
import m.co.rh.id.a_jarwis.ml_engine.model.PipelineCancelledException;
import m.co.rh.id.alogger.ILogger;

/**
 * Processor of the neural style transfer models (the themes defined in
 * {@link STEngine}), restyles the given bitmap with the theme's model.
 * <p>
 * A processor instance must never have its
 * {@link #process(Bitmap, CancelledCheck)} invoked concurrently, callers are
 * expected to serialize their calls on one
 * instance (e.g. through a single-thread executor). Once
 * {@link #release()} is invoked the instance is dead: it must be discarded
 * and never used again, the {@link MLEngineInstance} cache evicts instances
 * only through dispose(), the next getSTProcessor call then creates a fresh
 * processor.
 */
class STProcessor extends NetProcessor {
    private static final String TAG = "STProcessor";

    public STProcessor(String modelPath, ILogger logger) {
        super(modelPath, logger);
    }

    /**
     * Restyle the given bitmap with this processor's model.
     *
     * @param input bitmap to be styled, never recycled by this method
     * @param cancelled abort hook, checked immediately before the single
     * native forward so a dead consumer can stop the pipeline (throws
     * PipelineCancelledException — the finally below releases every Mat,
     * the cached net is never released here)
     * @return the stylized bitmap, the caller owns it
     */
    public synchronized Bitmap process(Bitmap input,
                                       CancelledCheck cancelled) {
        checkNotReleased();
        Mat rgba = null;
        Mat blob = null;
        Mat output = null;
        Bitmap result;
        try {
            rgba = new Mat();
            Utils.bitmapToMat(input, rgba);
            int width = rgba.cols();
            int height = rgba.rows();
            double scale = 540.0 / Math.max(width, height);
            blob = preProcess(rgba, scale);
            mLogger.d(mTag, "preProcess_mat:" + blob);
            // the cancel checkpoint fires immediately before the single
            // native forward (the finally below releases every Mat)
            if (cancelled.isCancelled()) {
                throw new PipelineCancelledException(
                        "Style transfer aborted: the consumer is"
                                + " cancelled");
            }
            mModelNet.setInput(blob);
            output = mModelNet.forward();
            result = postProcess(output, scale);
        } finally {
            // every Mat is released on every path: an inference failing with a
            // native "Insufficient memory" CvException must not leak the input
            // image, the input blob or the forward output
            if (rgba != null) {
                rgba.release();
            }
            if (blob != null) {
                blob.release();
            }
            if (output != null) {
                output.release();
            }
        }
        return result;
    }

    /**
     * Build the model input blob from the RGBA image: convert to RGB, resize
     * by the given scale and wrap into a blob (the full-resolution RGBA image
     * stays owned by {@link #process(Bitmap, CancelledCheck)} and is released
     * by its finally).
     * The RGB intermediate is dead once the blob exists, it is released on
     * every path.
     */
    private Mat preProcess(Mat image, double scale) {
        Mat mat = new Mat();
        try {
            Imgproc.cvtColor(image, mat, Imgproc.COLOR_RGBA2RGB);
            Imgproc.resize(mat, mat, new Size(mat.cols() * scale, mat.rows() * scale));
            return Dnn.blobFromImage(mat);
        } finally {
            mat.release();
        }
    }

    /**
     * Convert the (1,C,H,W) channel-first output blob back to a channel-last
     * bitmap: imagesFromBlob unpacks the batch blob into per-image mats, the
     * per-image mat is converted to CV_8U with a saturating convertTo and
     * resized back towards the input resolution. The unpacked mats are
     * released on every path, the blob itself must outlive the unpacking
     * (the per-image mats share its memory before the conversion) and is
     * released by the {@link #process(Bitmap, CancelledCheck)} finally after
     * this returns.
     */
    private Bitmap postProcess(Mat image, double scale) {
        int height = (int) (image.size(2) / scale);
        int width = (int) (image.size(3) / scale);
        List<Mat> images = new ArrayList<>();
        try {
            Dnn.imagesFromBlob(image, images);
            Mat mat = images.get(0);
            mat.convertTo(mat, CvType.CV_8U);
            Imgproc.resize(mat, mat, new Size(width, height));
            Bitmap bitmap = Bitmap.createBitmap(width,
                    height, Bitmap.Config.ARGB_8888);
            mLogger.d(mTag, "postProcess_mat:" + mat);
            Utils.matToBitmap(mat, bitmap);
            return bitmap;
        } finally {
            for (Mat mat : images) {
                mat.release();
            }
            images.clear();
        }
    }
}
