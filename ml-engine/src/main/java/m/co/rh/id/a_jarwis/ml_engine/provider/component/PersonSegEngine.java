package m.co.rh.id.a_jarwis.ml_engine.provider.component;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;

import org.opencv.android.Utils;
import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;

import m.co.rh.id.a_jarwis.ml_engine.model.BackgroundSpec;
import m.co.rh.id.a_jarwis.ml_engine.model.BlurConfig;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.MLEngineInstance.ModelType;
import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.aprovider.Provider;
import m.co.rh.id.aprovider.ProviderDisposable;
import m.co.rh.id.aprovider.ProviderValue;

/**
 * Portrait segmentation engine of the PP-HumanSeg model, enables two portrait
 * edit modes on an arbitrary photo: blur its background (JPEG result) or
 * remove its background (transparent PNG result). The person is segmented
 * once and kept as a soft alpha mask, the two modes composite the photo over
 * different base layers with the same mask.
 * <p>
 * The processing is a heavy native operation, callers are expected to run it
 * serialized (e.g. on a single background executor).
 */
public class PersonSegEngine implements ProviderDisposable {
    private static final String TAG = "PersonSegEngine";
    /**
     * Minimum Gaussian blur kernel size, OpenCV requires a positive odd kernel size
     */
    private static final int BLUR_KERNEL_SIZE_MIN = 3;
    /**
     * A mask (fully opaque pixel sum) covering less than this fraction of the
     * image area is treated as "no person detected", it absorbs false positives
     * of the model that segment only a few scattered regions
     */
    private static final double MIN_PERSON_AREA_RATIO = 0.002;

    private final ILogger mLogger;
    private final ProviderValue<MLEngineInstance> mMLEngine;
    private final ProviderValue<BackgroundComposer> mComposer;
    /**
     * Lazy mask cache keyed by an opaque cache key (e.g. an image index of an
     * editor batch), a key without a cached entry is segmented on first
     * read, improving the repeated display rebuild of the same image on
     * config toggles (the inference is not re-run)
     */
    private final ConcurrentHashMap<Object, PersonSegMask> mMaskCache;

    public PersonSegEngine(Provider provider) {
        mLogger = provider.get(ILogger.class);
        mMLEngine = provider.lazyGet(MLEngineInstance.class);
        mComposer = provider.lazyGet(BackgroundComposer.class);
        mMaskCache = new ConcurrentHashMap<>();
    }

    /**
     * Check whether the PP-HumanSeg portrait segmentation model is downloaded
     * and usable, so the portrait flow can prompt the model download before
     * opening the editor.
     *
     * @return true when the portrait segmentation model file is already
     * downloaded
     */
    public boolean isAvailable() {
        return mMLEngine.get().isModelAvailable(ModelType.PERSON_SEG);
    }

    /**
     * Opaque model id of the portrait segmentation model, used to key
     * download requests through ModelDownloadDialog/ModelDownloadWorker
     * (the engines are the only model id producers).
     *
     * @return the opaque model id of the portrait segmentation model
     */
    public String personSegModelId() {
        return ModelType.PERSON_SEG.getId();
    }

    /**
     * Compute the soft alpha mask of the person in the given bitmap without
     * using the cache.
     * The mask has the same dimensions as the input bitmap, pixel value = the
     * probability that the pixel belongs to the person (0 background,
     * 255 person, values in between at the feathered segmentation edge).
     *
     * @param bitmap bitmap to be segmented, never recycled by this method
     * @return the mask handle, the caller owns it and must release() it
     */
    public PersonSegMask computeMask(Bitmap bitmap) {
        return new PersonSegMask(mMLEngine.get().getPersonSegProcessor()
                .computeMask(bitmap, () -> false));
    }

    /**
     * Compute the soft alpha mask of the person in the given bitmap through the
     * per-key cache: the first read of a key without a cached mask runs the
     * segmentation, later reads of the same key reuse the cached mask until it
     * is released (see releaseMask), so repeated display rebuilds of the same
     * image on config toggles never re-run the inference.
     *
     * @param cacheKey opaque key identifying the mask (e.g. the image index
     *                 in a batch of picked images)
     * @param bitmap   bitmap to be segmented, never recycled by this method
     * @return the cached mask handle, owned by the engine until releaseMask
     */
    public PersonSegMask getMask(Object cacheKey, Bitmap bitmap) {
        PersonSegMask mask = mMaskCache.get(cacheKey);
        if (mask == null) {
            mask = computeMask(bitmap);
            // two reads of the same key can segment concurrently (e.g. two
            // images changed close together), putIfAbsent keeps the first
            // mask and the loser copy is discarded
            PersonSegMask cachedMask = mMaskCache.putIfAbsent(cacheKey, mask);
            if (cachedMask == null) {
                mLogger.d(TAG, "Mask cached for key " + cacheKey);
                return mask;
            }
            mask.release();
            mask = cachedMask;
        }
        return mask;
    }

    /**
     * Release the cached mask of the given cache key, a later read of that key
     * (e.g. the same image revisited) re-segments it. Keys without a cached
     * mask are ignored.
     *
     * @param cacheKey key possibly holding a cached mask
     */
    public void releaseMask(Object cacheKey) {
        PersonSegMask mask = mMaskCache.remove(cacheKey);
        if (mask != null) {
            mask.release();
        }
    }

    /**
     * Release every cached mask, an editor session must call this when it is
     * disposed so the session masks do not leak into the next session (the
     * same keys belong to different images then)
     */
    public void releaseAllMasks() {
        for (Object cacheKey : mMaskCache.keySet()) {
            releaseMask(cacheKey);
        }
    }

    /**
     * Drain every cached mask when the provider tears down (the engine
     * releases the native-backed masks through their {@link PersonSegMask}):
     * belt-and-braces — the editor page already releases its session masks
     * on dispose (PortraitEditorPage), this drains any mask left cached when
     * a page forgot, so no mask memory outlives the provider.
     *
     * @param context the context of the provider, unused here (draining the
     *                mask cache needs no context)
     */
    @Override
    public void dispose(Context context) {
        releaseAllMasks();
    }

    /**
     * Check whether the given mask contains a person, so engines depending on
     * a person to be present can report "no person detected" instead of
     * compositing an empty edit result.
     *
     * @param mask person mask created by computeMask or getMask
     * @return true when the masked area (sum of opaque pixel values) covers
     * at least {@link #MIN_PERSON_AREA_RATIO} of the bitmap area
     */
    public boolean hasPerson(PersonSegMask mask) {
        return hasPersonImpl(mask.mMask);
    }

    /**
     * Person detection of the raw native mask Mat, package-private so the
     * processor level helpers of this package reuse the exact computation
     */
    static boolean hasPersonImpl(Mat mask) {
        if (mask.empty()) {
            return false;
        }
        double area = (double) mask.cols() * mask.rows();
        double sum = Core.sumElems(mask).val[0];
        return sum >= area * 255.0 * MIN_PERSON_AREA_RATIO;
    }

    /**
     * Process the bitmap by compositing the configured censor style (Gaussian
     * blur, opaque black solid or pixelate) everywhere except the person
     * region, the person stays sharp above the censored background.
     * The blur kernel is first computed from the bitmap min dimension at full
     * resolution (see FaceEngine#computeFullKernelSize sharing the face blur
     * look per strength) and then scaled down by the given scale factor, the
     * pixelate mosaic reuses the full-resolution grid, so a preview render
     * visually matches the saved full resolution result.
     *
     * @param originalBitmap bitmap to be processed, never recycled by this method
     * @param mask           person mask created by computeMask or getMask
     *                       of the same bitmap, must match the bitmap dimensions,
     *                       this method does not release the mask
     * @param config         censor strength and style configuration, null falls
     *                       back to the default configuration
     * @param scale          preview to full resolution scale factor,
     *                       1.0 means the bitmap is full resolution
     * @return a copy of the originalBitmap with the background censored opaque
     * (ARGB_8888) for a JPEG export
     */
    public Bitmap blurBackground(Bitmap originalBitmap, PersonSegMask mask,
                                 BlurConfig config, float scale) {
        checkMask(mask.mMask, originalBitmap);
        Bitmap blurredBackground =
                createBlurredBitmap(originalBitmap, config, scale);
        try {
            return compositeMaskedPerson(originalBitmap, blurredBackground, mask.mMask);
        } finally {
            blurredBackground.recycle();
        }
    }

    /**
     * Process the bitmap by making its background fully transparent, the person
     * region keeps the original pixels with the mask as alpha channel.
     *
     * @param originalBitmap bitmap to be processed, never recycled by this method
     * @param mask           person mask created by computeMask or getMask
     *                       of the same bitmap, must match the bitmap dimensions,
     *                       this method does not release the mask
     * @return a copy of the originalBitmap with only the person kept
     * (ARGB_8888) for a transparent PNG export
     */
    public Bitmap removeBackground(Bitmap originalBitmap, PersonSegMask mask) {
        checkMask(mask.mMask, originalBitmap);
        return compositeMaskedPerson(originalBitmap, null, mask.mMask);
    }

    /**
     * Process the bitmap by compositing the person over the background
     * layer described by the given spec, the background replace path of
     * the portrait editor's remove mode (issue #36): identical effects to
     * the existing remove-mode compositing, with a fused background base
     * layer (solid colour, gradient, custom photo, optional subject shadow
     * — see {@link BackgroundComposer#buildBase}) drawn beneath the person
     * instead of the empty transparent base.
     *
     * @param originalBitmap bitmap to be processed, never recycled by this
     *                       method
     * @param mask           person mask created by computeMask or getMask
     *                       of the same bitmap, must match the bitmap
     *                       dimensions, this method does not release the
     *                       mask
     * @param spec           the background specification
     * @return a copy of the originalBitmap with the person kept over the
     * spec's background layer (ARGB_8888); for a
     * {@link BackgroundSpec#TYPE_NONE} spec identical to
     * {@link #removeBackground(Bitmap, PersonSegMask)} (transparent
     * background)
     * @throws IOException when a TYPE_PHOTO spec's photo file cannot be
     *         read or decoded
     */
    public Bitmap replaceBackground(Bitmap originalBitmap, PersonSegMask mask,
                                    BackgroundSpec spec) throws IOException {
        checkMask(mask.mMask, originalBitmap);
        Bitmap fusedBase = mComposer.get().buildBase(
                originalBitmap.getWidth(), originalBitmap.getHeight(),
                mask.mMask, spec);
        try {
            return compositeMaskedPerson(originalBitmap, fusedBase,
                    mask.mMask);
        } finally {
            if (fusedBase != null) {
                fusedBase.recycle();
            }
        }
    }

    /**
     * Composite the person region of the originalBitmap (its pixels multiplied
     * by the mask alpha) over the given base layer: a blurred background copy
     * for the blur mode, a fused background base layer for the replace mode,
     * or nothing for the transparent remove mode.
     */
    private static Bitmap compositeMaskedPerson(Bitmap originalBitmap,
                                                Bitmap baseBitmap, Mat mask) {
        Bitmap maskBitmap = BackgroundComposer.toMaskBitmap(mask);
        try {
            Bitmap result = Bitmap.createBitmap(originalBitmap.getWidth(),
                    originalBitmap.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(result);
            if (baseBitmap != null) {
                canvas.drawBitmap(baseBitmap, 0, 0, null);
            }
            // the masked person region is drawn as an offscreen layer so the
            // DST_IN multiplication only affects the person layer, not the base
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
            return result;
        } finally {
            maskBitmap.recycle();
        }
    }

    /**
     * Censored background base layer beneath the sharp person, following the
     * config's censor style: the Gaussian blur of the whole bitmap (the
     * kernel mirrors FaceEngine#blurFaceCrop: computed from the full
     * resolution min dimension per blur strength, then scaled down to this
     * bitmap resolution and forced to a positive odd value), the pixelate
     * mosaic (reuses the full-resolution grid: the cell counts are the exact
     * ones the full resolution path derives from the bitmap dimensions, so
     * the preview block boundaries land at the same relative positions as
     * the saved result) or the opaque black solid overlay (no OpenCV Mat
     * involved).
     */
    private Bitmap createBlurredBitmap(Bitmap originalBitmap,
                                       BlurConfig config, float scale) {
        BlurConfig blurConfig = config == null ? new BlurConfig() : config;
        if (scale <= 0f) {
            // a failed dimension decode falls back to a full resolution censor
            scale = 1f;
        }
        int style = blurConfig.getStyle();
        if (style == BlurConfig.STYLE_SOLID) {
            return createSolidBitmap(originalBitmap.getWidth(),
                    originalBitmap.getHeight());
        }
        if (style == BlurConfig.STYLE_PIXELATE) {
            int fullWidth = Math.round(originalBitmap.getWidth() / scale);
            int fullHeight = Math.round(originalBitmap.getHeight() / scale);
            int fullBlockSize = CensorEffects.pixelateBlockSize(
                    Math.min(fullWidth, fullHeight), blurConfig.getStrength());
            int cellsX = Math.max(1, fullWidth / fullBlockSize);
            int cellsY = Math.max(1, fullHeight / fullBlockSize);
            Mat pixelated = new Mat();
            Utils.bitmapToMat(originalBitmap, pixelated);
            try {
                Mat mosaic = new Mat();
                try {
                    Imgproc.resize(pixelated, mosaic,
                            new Size(cellsX, cellsY), 0, 0, Imgproc.INTER_AREA);
                    Imgproc.resize(mosaic, pixelated,
                            new Size(originalBitmap.getWidth(),
                                    originalBitmap.getHeight()),
                            0, 0, Imgproc.INTER_NEAREST);
                } finally {
                    mosaic.release();
                }
                Bitmap result = Bitmap.createBitmap(originalBitmap.getWidth(),
                        originalBitmap.getHeight(), Bitmap.Config.ARGB_8888);
                Utils.matToBitmap(pixelated, result);
                return result;
            } finally {
                pixelated.release();
            }
        }
        int minDim = Math.min(originalBitmap.getWidth(), originalBitmap.getHeight());
        // the preview min dimension back-scaled to the full resolution min dimension
        int fullMinDim = Math.round(minDim / scale);
        int fullKernelSize = FaceEngine.computeFullKernelSize(
                fullMinDim, blurConfig.getStrength());
        // scale the full resolution kernel down to this bitmap resolution
        int kernelSize = Math.round(fullKernelSize * scale);
        if (kernelSize < BLUR_KERNEL_SIZE_MIN) {
            kernelSize = BLUR_KERNEL_SIZE_MIN;
        }
        if (kernelSize % 2 == 0) {
            kernelSize++;
        }
        Mat blurred = new Mat();
        Utils.bitmapToMat(originalBitmap, blurred);
        try {
            Imgproc.GaussianBlur(blurred, blurred,
                    new Size(kernelSize, kernelSize),
                    kernelSize * FaceEngine.BLUR_SIGMA_SCALE);
            Bitmap result = Bitmap.createBitmap(originalBitmap.getWidth(),
                    originalBitmap.getHeight(), Bitmap.Config.ARGB_8888);
            Utils.matToBitmap(blurred, result);
            return result;
        } finally {
            blurred.release();
        }
    }

    /**
     * An opaque black ARGB_8888 bitmap of the given size, the solid censor
     * style background layer
     */
    private static Bitmap createSolidBitmap(int width, int height) {
        Bitmap solid = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        new Canvas(solid).drawColor(Color.BLACK);
        return solid;
    }

    /**
     * The compositing reads the mask pixels aligned with the bitmap pixels,
     * a dimension mismatch would produce a shifted or clipped mask silently
     */
    private static void checkMask(Mat mask, Bitmap originalBitmap) {
        if (mask.cols() != originalBitmap.getWidth()
                || mask.rows() != originalBitmap.getHeight()) {
            throw new IllegalArgumentException("Mask dimensions ("
                    + mask.cols() + "x" + mask.rows()
                    + ") must match the bitmap dimensions ("
                    + originalBitmap.getWidth() + "x" + originalBitmap.getHeight() + ")");
        }
    }
}
