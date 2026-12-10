package m.co.rh.id.a_jarwis.ml_engine.provider.component;

import android.graphics.Bitmap;
import android.graphics.Rect;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;

import java.util.ArrayList;
import java.util.List;

import m.co.rh.id.a_jarwis.ml_engine.model.QRDecodeResult;
import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.aprovider.Provider;
import m.co.rh.id.aprovider.ProviderValue;

/**
 * Mat-free QR engine facade of the module, the provider-registered entry
 * point for all app QR flows (the live scanner and the QR censor editor):
 * it decodes QR codes from camera Y-plane frames or from bitmaps and
 * detects their bounding rects, delegating the detection work to the
 * {@link QRProcessor} owned by {@link MLEngineInstance} (the canonical
 * facade-instance-processor alignment of the engines).
 * <p>
 * No OpenCV type ever crosses the module boundary: app code hands in
 * byte[]/Bitmap and receives QRDecodeResult/Rect, every Mat is created, used
 * and released inside this module and strictly within the decode call.
 * <p>
 * OpenCV init guarantee: the first statement of every public method resolves
 * the engine instance through the held ProviderValue, and resolving it
 * guarantees the MLEngineInstance constructor already ran
 * OpenCVLoader.initLocal() — strictly before this facade makes its first
 * OpenCV call. The native load therefore never lands on the main thread
 * through this facade (issue #19): it happens inside the asynchronously
 * constructed instance, off-main. The very first decode after a cold start
 * may briefly block on that instance construction — bounded, and off the
 * app's critical path because both QR callers (the scanner's analyzer
 * executor, the censor editor's shared executor) are background threads.
 * <p>
 * Stateless and thread-safe: the facade holds no per-decode state, the
 * frame path works on call-local Mats and the processor keeps no state
 * between calls (a fresh detector per call). There is no serialization
 * contract, calls from any thread are safe, and the scanner's analyzer
 * executor may freely overlap with the censor editor's executor. Unlike the
 * other engine facades there is no downloadable model and nothing to
 * release.
 */
public class QREngine {
    private static final String TAG = "QREngine";

    private final ILogger mLogger;
    private final ProviderValue<MLEngineInstance> mEngineInstance;

    public QREngine(Provider provider) {
        mLogger = provider.get(ILogger.class);
        mEngineInstance = provider.lazyGet(MLEngineInstance.class);
    }

    /**
     * Decode the QR codes of a camera luma frame. The plane bytes are copied
     * into a grayscale Mat honouring the given rowStride (frequently wider
     * than the image width, reading width bytes per row would skew the image),
     * rotated upright per the given rotation degrees, then decoded through the
     * engine instance's QR processor.
     *
     * @param yPlane          luma plane bytes in the plane layout
     *                        (rowStride-wide rows), owned by the caller:
     *                        never mutated, only read
     * @param width           frame width in px
     * @param height          frame height in px
     * @param rowStride       byte length of one plane row, must be >= width
     * @param rotationDegrees rotation to apply so the frame is upright
     *                        (ImageProxy.getImageInfo().getRotationDegrees()),
     *                        one of 0/90/180/270
     * @return the decoded QR codes, empty when nothing decoded or the input is
     * invalid (null/empty plane, non-positive dimensions, rowStride < width)
     */
    public List<QRDecodeResult> decodeFrame(byte[] yPlane, int width, int height,
                                            int rowStride, int rotationDegrees) {
        // resolved first: guarantees the instance ctor loaded OpenCV before
        // any OpenCV call below (see the class javadoc)
        MLEngineInstance engineInstance = mEngineInstance.get();
        List<QRDecodeResult> resultList = new ArrayList<>();
        if (yPlane == null || yPlane.length == 0 || width <= 0 || height <= 0
                || rowStride < width) {
            mLogger.d(TAG, "decodeFrame: invalid frame input, returning empty result");
            return resultList;
        }
        Mat luma = new Mat(height, width, CvType.CV_8UC1);
        try {
            for (int row = 0; row < height; row++) {
                int offset = row * rowStride;
                int readLength = Math.min(rowStride, yPlane.length - offset);
                if (readLength < width) {
                    // the plane is truncated, the remaining rows are left with
                    // the Mat's uninitialized data (cv::Mat does not zero on
                    // allocation, they hold no pixel data of the frame)
                    break;
                }
                luma.put(row, 0, yPlane, offset, width);
            }
            Mat upright = rotateUpright(luma, rotationDegrees);
            try {
                resultList.addAll(engineInstance.getQRProcessor()
                        .decodeQrCodes(upright));
            } finally {
                if (upright != luma) {
                    // the rotation destination is call-local, released here on
                    // every path; the no-rotation case returned the luma Mat
                    // itself, whose release stays with the outer finally below
                    upright.release();
                }
            }
        } finally {
            // the luma Mat is a per-decode temporary
            luma.release();
        }
        mLogger.d(TAG, "Decoded frame with " + resultList.size() + " QR code(s)");
        return resultList;
    }

    /**
     * Rotate the given luma Mat so it is upright before the detection, using
     * the rotation degrees reported by the camera for the current display
     * orientation. The rotation destination is CALL-LOCAL: a fresh Mat created
     * and filled within this call, which the decode caller releases right
     * after the decode through the not-the-same-object check (see
     * {@link #decodeFrame}), or the input itself when no rotation is needed.
     * No state is reused between calls.
     */
    private static Mat rotateUpright(Mat luma, int rotationDegrees) {
        Mat rotated = new Mat();
        try {
            switch (rotationDegrees) {
                case 90:
                    Core.rotate(luma, rotated, Core.ROTATE_90_CLOCKWISE);
                    break;
                case 180:
                    Core.rotate(luma, rotated, Core.ROTATE_180);
                    break;
                case 270:
                    Core.rotate(luma, rotated, Core.ROTATE_90_COUNTERCLOCKWISE);
                    break;
                default:
                    // already upright: drop the unused destination and hand
                    // back the input, the caller's not-the-same-object check
                    // then leaves its release to the luma finally
                    rotated.release();
                    return luma;
            }
        } catch (RuntimeException | Error e) {
            // a failed rotate must not leak the destination Mat's native header
            rotated.release();
            throw e;
        }
        return rotated;
    }

    /**
     * Process bitmap using the QR code detector and return a list of rectangle
     * indicating the location of the detected QR codes.
     * Detection is used instead of decoding so the codes that fail to decode
     * are still reported and can be censored (the QR censor editor path).
     */
    public List<Rect> detectQrCodes(Bitmap bitmap) {
        // resolved first: guarantees the instance ctor loaded OpenCV before
        // any OpenCV call below (see the class javadoc)
        return mEngineInstance.get().getQRProcessor().detectQrCodes(bitmap);
    }

    /**
     * Process bitmap using the QR code detector and decoder, return the decoded
     * text and location of each QR code that successfully decoded.
     * Detected codes with a null/empty decoded text are skipped (the
     * scan-from-image fallback of the live scanner path).
     */
    public List<QRDecodeResult> decodeQrCodes(Bitmap bitmap) {
        // resolved first: guarantees the instance ctor loaded OpenCV before
        // any OpenCV call below (see the class javadoc)
        return mEngineInstance.get().getQRProcessor().decodeQrCodes(bitmap);
    }
}
