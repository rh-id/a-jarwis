package m.co.rh.id.a_jarwis.ml_engine.provider.component;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Shader;
import android.net.Uri;

import org.opencv.android.Utils;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import m.co.rh.id.a_jarwis.base.provider.component.helper.ImageHelper;
import m.co.rh.id.a_jarwis.ml_engine.model.BackgroundSpec;
import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.aprovider.Provider;
import m.co.rh.id.aprovider.ProviderValue;

/**
 * Composes the fused background base layer of the background replace
 * feature (issue #36) and composites the segmented subject over it: given
 * a {@link BackgroundSpec} it builds the base the subject sits on (solid
 * colour, vertical gradient, custom photo or nothing) with the optional
 * soft subject shadow drawn onto it, so the z-order beneath the subject is
 * structural — the engines then draw the masked subject on top in one
 * shared step ({@link #compositeSubject(Bitmap, Mat, Bitmap)}).
 * <p>
 * Only this :ml-engine module touches OpenCV: the public API of the
 * composer (and of the engine facades above it) names a native type only
 * in the read-only mask parameter, exactly like the existing engine
 * methods (:app has no OpenCV on its classpath).
 * <p>
 * OWNERSHIP CONTRACTS: the caller owns and recycles the fused base in a
 * finally block (the PersonSegEngine blurBackground precedent) —
 * {@link #buildBase(int, int, Mat, BackgroundSpec)} never caches and
 * always hands out a fresh bitmap. The mask Mat is engine/caller-owned,
 * read-only here, never released. Every intermediate Mat is released in a
 * finally block and every bitmap that fails delivery is recycled
 * immediately.
 */
public class BackgroundComposer {
    private static final String TAG = "BackgroundComposer";
    /**
     * Longest side of the reduced-scale working Mat the subject shadow is
     * blurred at: blurring and merging at the full resolution would
     * allocate several full-size Mats for a purely cosmetic layer, the
     * soft shadow carries no high-frequency detail so it is computed at a
     * reduced scale then upsampled (the SegMaskPostprocess feather +
     * upsample memory pattern)
     */
    private static final int SHADOW_DOWNSCALE_MAX_DIM = 256;
    /**
     * Gaussian sigma of the subject shadow blur, relative to the reduced
     * working Mat's min dimension (a zero kernel size lets the sigma
     * define the kernel, the SegMaskPostprocess comment convention)
     */
    private static final float SHADOW_BLUR_SIGMA_RATIO = 0.1f;
    /**
     * Shadow offset (down and to the right) relative to the base min
     * dimension, a shadow cast from an upper-left light
     */
    private static final float SHADOW_OFFSET_RATIO = 0.02f;

    private final ILogger mLogger;
    private final ProviderValue<ImageHelper> mImageHelper;

    public BackgroundComposer(Provider provider) {
        mLogger = provider.get(ILogger.class);
        mImageHelper = provider.lazyGet(ImageHelper.class);
    }

    /**
     * Build the fused background base layer of the given spec at the given
     * dimensions: the background layer itself (solid colour, vertical
     * gradient or the cover-fit centre crop of the custom photo) with the
     * optional subject shadow — a Gaussian-blurred, down-right offset copy
     * of the given mask drawn as premultiplied-safe black — already
     * composited onto it, so the subject drawn later sits ABOVE its shadow
     * structurally.
     * <p>
     * A TYPE_NONE spec returns null (no base at all, not even the shadow —
     * there is nothing to cast onto): the null return is RESERVED for
     * TYPE_NONE, every other spec type always delivers a base bitmap or
     * throws, because a null base under an opaque spec would silently
     * export a black image (JPEG drops the alpha channel, the premultiplied
     * transparent pixels read as RGB 0). The photo base is decoded with the
     * EXIF orientation applied and cover-fit centre-cropped to exactly
     * width x height.
     * <p>
     * The caller owns the returned bitmap and must recycle it in a finally
     * block (the blurBackground precedent), this method never caches. A
     * failure AFTER the base exists (the shadow pipeline's bitmap
     * allocations, an OOM) recycles the base here before rethrowing — the
     * engine callers assign the buildBase result BEFORE their try/finally,
     * so the recycle-on-failed-delivery contract holds end to end. The
     * spec is never mutated; its normalize fallback (an unknown type, a
     * photo spec without a usable uri) is applied to the resolved type so
     * a programmatically corrupted in-memory spec degrades to TYPE_NONE
     * instead of reaching the PHOTO branch.
     *
     * @param width    base width, must match the mask width
     * @param height   base height, must match the mask height
     * @param mask     read-only CV_8U alpha mask matching the given
     *                 dimensions (engine/caller-owned, never released
     *                 here), required because the shadow derives from it
     * @param spec     the background specification, never mutated
     * @return the fused base layer (ARGB_8888) owned by the caller, or
     * null exactly when the effective spec type is TYPE_NONE
     * @throws IOException   when the TYPE_PHOTO spec's photo file cannot be
     *                       read or decoded (never swallowed into a null
     *                       return, see above)
     * @throws IllegalArgumentException when the mask dimensions do not
     *         match the given base dimensions
     */
    public Bitmap buildBase(int width, int height, Mat mask,
                            BackgroundSpec spec) throws IOException {
        BackgroundSpec effectiveSpec = spec == null
                ? new BackgroundSpec() : spec;
        int type = effectiveSpec.getType();
        if (type == BackgroundSpec.TYPE_PHOTO
                && (effectiveSpec.getPhotoUri() == null
                || effectiveSpec.getPhotoUri().trim().isEmpty())) {
            // the same degrade-to-NONE fallback as the BackgroundSpec
            // normalize: a corrupted photo spec must not reach the PHOTO
            // branch (Uri.parse(null) would NPE)
            type = BackgroundSpec.TYPE_NONE;
        }
        if (type != BackgroundSpec.TYPE_COLOR
                && type != BackgroundSpec.TYPE_GRADIENT
                && type != BackgroundSpec.TYPE_PHOTO) {
            // TYPE_NONE (or an unknown type) builds no base at all
            return null;
        }
        checkMask(mask, width, height);
        Bitmap base = null;
        boolean delivered = false;
        try {
            if (type == BackgroundSpec.TYPE_COLOR) {
                base = Bitmap.createBitmap(width, height,
                        Bitmap.Config.ARGB_8888);
                base.eraseColor(effectiveSpec.getColorTop());
            } else if (type == BackgroundSpec.TYPE_GRADIENT) {
                base = Bitmap.createBitmap(width, height,
                        Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(base);
                Paint paint = new Paint();
                paint.setShader(new LinearGradient(0, 0, 0, height,
                        effectiveSpec.getColorTop(),
                        effectiveSpec.getColorBottom(), Shader.TileMode.CLAMP));
                canvas.drawRect(0, 0, width, height, paint);
            } else {
                base = decodePhotoBase(
                        Uri.parse(effectiveSpec.getPhotoUri()), width, height);
                mLogger.d(TAG, "Photo background decoded for a "
                        + width + "x" + height + " base");
            }
            if (effectiveSpec.isShadow()) {
                drawShadow(base, mask);
            }
            delivered = true;
            return base;
        } finally {
            // a base that threw hands nothing to the caller
            if (!delivered && base != null) {
                base.recycle();
            }
        }
    }

    /**
     * Composite the segmented subject of the originalBitmap over the given
     * fused base layer, the shared "base then masked subject" step of the
     * replace-background paths: the fused base (when non-null) is drawn
     * first, then the subject region keeps the original pixels with the
     * mask as alpha channel through an offscreen saveLayer + DST_IN draw
     * (there is no opaque base layer behind a transparent result when the
     * fused base is null, the PersonSegEngine remove-mode pattern).
     * <p>
     * The mask is only READ here and never released (a cached mask belongs
     * to the engine cache, a one-shot mask to the method that computed it);
     * the fused base is only READ here, its owner recycles it.
     *
     * @param originalBitmap bitmap to be composited, never recycled by
     *                       this method
     * @param mask           mask matching the bitmap dimensions
     * @param fusedBase      the base layer beneath the subject built by
     *                       {@link #buildBase(int, int, Mat, BackgroundSpec)},
     *                       null for the transparent background
     * @return the composite (ARGB_8888), owned by the caller
     * @throws IllegalArgumentException when the mask has other dimensions
     *         than the bitmap
     */
    public Bitmap compositeSubject(Bitmap originalBitmap, Mat mask,
                                   Bitmap fusedBase) {
        checkMask(mask, originalBitmap);
        Bitmap maskBitmap = toMaskBitmap(mask);
        Bitmap result = null;
        boolean delivered = false;
        try {
            result = Bitmap.createBitmap(originalBitmap.getWidth(),
                    originalBitmap.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(result);
            if (fusedBase != null) {
                canvas.drawBitmap(fusedBase, 0, 0, null);
            }
            // the kept subject region is drawn as an offscreen layer so the
            // DST_IN multiplication only affects it and the base beneath
            // stays untouched
            int saveCount = canvas.saveLayer(0, 0, originalBitmap.getWidth(),
                    originalBitmap.getHeight(), null);
            try {
                canvas.drawBitmap(originalBitmap, 0, 0, null);
                Paint maskPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
                maskPaint.setXfermode(
                        new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
                canvas.drawBitmap(maskBitmap, 0, 0, maskPaint);
            } finally {
                canvas.restoreToCount(saveCount);
            }
            delivered = true;
            return result;
        } finally {
            maskBitmap.recycle();
            // a composite that threw hands no result to the caller
            if (!delivered && result != null) {
                result.recycle();
            }
        }
    }

    /**
     * Decode the photo background with the EXIF orientation applied and
     * cover-fit centre-crop it to exactly width x height, so the base
     * keeps the composite's aspect while the photo fills it edge to edge.
     * A decode failure THROWS (never a null return: a null base under a
     * PHOTO spec would export a black JPEG, see {@link #buildBase}). The
     * decoded photo and the scaled intermediate are aliased-aware and
     * recycled on EVERY path (a throw mid-path must not leak the already
     * decoded photo); the returned base, which may be aliased to one of
     * the intermediates, stays alive for the caller.
     */
    private Bitmap decodePhotoBase(Uri photoUri, int width, int height)
            throws IOException {
        Bitmap photo = mImageHelper.get().decodeFullBitmap(photoUri);
        Bitmap scaled = null;
        Bitmap base = null;
        try {
            // cover fit: the scale that fills the base on BOTH axes (the max
            // of the axis ratios, never the min which would letterbox)
            float scale = Math.max(width / (float) photo.getWidth(),
                    height / (float) photo.getHeight());
            int scaledWidth = Math.max(width,
                    Math.round(photo.getWidth() * scale));
            int scaledHeight = Math.max(height,
                    Math.round(photo.getHeight() * scale));
            if (photo.getWidth() == scaledWidth
                    && photo.getHeight() == scaledHeight) {
                // createScaledBitmap hands the source bitmap back for a same
                // size scale, the aliased references are tracked so every
                // intermediate is recycled exactly once
                scaled = photo;
            } else {
                scaled = Bitmap.createScaledBitmap(photo, scaledWidth,
                        scaledHeight, true);
            }
            if (scaled.getWidth() == width && scaled.getHeight() == height) {
                base = scaled;
            } else {
                int cropX = (scaled.getWidth() - width) / 2;
                int cropY = (scaled.getHeight() - height) / 2;
                base = Bitmap.createBitmap(scaled, cropX, cropY, width, height);
            }
            return base;
        } finally {
            // the delivered base may be aliased to one of the
            // intermediates, the identity checks recycle each bitmap
            // exactly once on every path (delivery or throw)
            if (scaled != null && scaled != base) {
                scaled.recycle();
            }
            if (photo != scaled) {
                photo.recycle();
            }
        }
    }

    /**
     * Draw the soft shadow of the segmented subject onto the given base:
     * the CV_8U mask is downscaled to a reduced working size, blurred
     * there and upsampled back to the base size (the featherAndUpsample
     * memory pattern — a purely cosmetic layer must not allocate full
     * resolution intermediates), converted into a premultiplied-safe black
     * bitmap (RGB = 0, alpha = blurred mask, built via Core.merge exactly
     * like the compositing mask) and drawn down-right by ~2% of the min
     * dimension. The shadow lives ON the base, so the subject composited
     * over the base is structurally above its shadow.
     * <p>
     * Every intermediate Mat is released on every path and the shadow
     * bitmap is recycled right after its draw (or on any failure).
     */
    private void drawShadow(Bitmap base, Mat mask) {
        int width = base.getWidth();
        int height = base.getHeight();
        double downscale = Math.min(1.0, SHADOW_DOWNSCALE_MAX_DIM
                / (double) Math.max(mask.cols(), mask.rows()));
        int smallWidth = Math.max(1,
                (int) Math.round(mask.cols() * downscale));
        int smallHeight = Math.max(1,
                (int) Math.round(mask.rows() * downscale));
        Mat small = new Mat();
        Mat rgba = new Mat();
        Mat black = null;
        Bitmap shadowBitmap = null;
        boolean delivered = false;
        try {
            // downscale, blur at the reduced scale, upsample back
            Imgproc.resize(mask, small, new Size(smallWidth, smallHeight),
                    0, 0, Imgproc.INTER_LINEAR);
            double sigma = Math.max(1.0,
                    Math.min(smallWidth, smallHeight)
                            * SHADOW_BLUR_SIGMA_RATIO);
            Imgproc.GaussianBlur(small, small, new Size(0, 0), sigma);
            Imgproc.resize(small, small, new Size(width, height),
                    0, 0, Imgproc.INTER_LINEAR);
            // merge black RGB + blurred-mask alpha into the premultiplied
            // safe representation (RGB = 0 is valid under any alpha)
            black = new Mat(mask.rows(), mask.cols(), CvType.CV_8U,
                    Scalar.all(0));
            List<Mat> rgbaChannels = new ArrayList<>();
            rgbaChannels.add(black);
            rgbaChannels.add(black);
            rgbaChannels.add(black);
            rgbaChannels.add(small);
            Core.merge(rgbaChannels, rgba);
            shadowBitmap = Bitmap.createBitmap(width, height,
                    Bitmap.Config.ARGB_8888);
            Utils.matToBitmap(rgba, shadowBitmap);
            delivered = true;
        } finally {
            small.release();
            rgba.release();
            if (black != null) {
                black.release();
            }
            if (!delivered && shadowBitmap != null) {
                shadowBitmap.recycle();
            }
        }
        // the shadow is drawn offset down-and-right, a shadow cast from an
        // upper-left light
        int offset = Math.max(1,
                Math.round(Math.min(width, height) * SHADOW_OFFSET_RATIO));
        Canvas canvas = new Canvas(base);
        canvas.drawBitmap(shadowBitmap, offset, offset, null);
        shadowBitmap.recycle();
    }

    /**
     * Convert the CV_8U single channel mask to a white ARGB_8888 bitmap with
     * the mask value as alpha channel, ready to be drawn as a Porter-Duff
     * mask. matToBitmap supports the verified CV_8UC4 &lt;-&gt; ARGB_8888
     * pair, so the single channel mask is merged into an RGBA Mat first. All
     * four merged channels are the mask itself (RGB = alpha = mask value):
     * Android ARGB_8888 bitmaps are premultiplied by default and matToBitmap
     * copies the Mat bytes straight into that premultiplied storage, so
     * merging constant white would produce INVALID premultiplied data
     * (RGB=255 under alpha=0) which the framework composites as full white
     * on every pixel of the draw rect. RGB = alpha is exactly the valid
     * premultiplied representation of white with the mask opacity: it
     * contributes white at alpha strength and nothing where the mask is 0.
     * <p>
     * The shared implementation of the segmentation engines (the
     * SubjectSegEngine variant with the delivered flag): a mask bitmap no
     * caller received is recycled immediately instead of lingering until
     * the next GC.
     */
    static Bitmap toMaskBitmap(Mat mask) {
        int width = mask.cols();
        int height = mask.rows();
        Mat rgba = new Mat();
        Bitmap maskBitmap = null;
        boolean delivered = false;
        try {
            // every list handed to an org.opencv API must be a real
            // java.util.ArrayList instance (see EfficientSamProcessor: the
            // OpenCV 5 JNI list handling aborts under CheckJNI on an
            // Arrays.asList view)
            List<Mat> rgbaChannels = new ArrayList<>();
            rgbaChannels.add(mask);
            rgbaChannels.add(mask);
            rgbaChannels.add(mask);
            rgbaChannels.add(mask);
            Core.merge(rgbaChannels, rgba);
            maskBitmap = Bitmap.createBitmap(width, height,
                    Bitmap.Config.ARGB_8888);
            Utils.matToBitmap(rgba, maskBitmap);
            delivered = true;
            return maskBitmap;
        } finally {
            rgba.release();
            // a mask bitmap no caller received must not linger until the
            // next GC
            if (!delivered && maskBitmap != null) {
                maskBitmap.recycle();
            }
        }
    }

    /**
     * The compositing reads the mask pixels aligned with the base pixels,
     * a dimension mismatch would produce a shifted or clipped mask
     * silently
     */
    private static void checkMask(Mat mask, int width, int height) {
        if (mask.cols() != width || mask.rows() != height) {
            throw new IllegalArgumentException("Mask dimensions ("
                    + mask.cols() + "x" + mask.rows()
                    + ") must match the base dimensions ("
                    + width + "x" + height + ")");
        }
    }

    private static void checkMask(Mat mask, Bitmap originalBitmap) {
        checkMask(mask, originalBitmap.getWidth(),
                originalBitmap.getHeight());
    }
}
