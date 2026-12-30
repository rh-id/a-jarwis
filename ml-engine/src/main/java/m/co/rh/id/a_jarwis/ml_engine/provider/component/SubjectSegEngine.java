package m.co.rh.id.a_jarwis.ml_engine.provider.component;

import android.content.Context;
import android.graphics.Bitmap;

import org.opencv.core.Mat;

import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;

import m.co.rh.id.a_jarwis.ml_engine.model.BackgroundSpec;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.MLEngineInstance.ModelType;
import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.aprovider.Provider;
import m.co.rh.id.aprovider.ProviderDisposable;
import m.co.rh.id.aprovider.ProviderValue;

/**
 * Subject segmentation engine of the IS-Net general-use model, removes the
 * background of an arbitrary photo: the salient subject is segmented once
 * and kept as a soft alpha mask, the background is made fully transparent
 * (transparent PNG result) through the mask.
 * <p>
 * WHY A DEDICATED ENGINE (issue #4): the subject background removal feature
 * pivoted from the BiRefNet-lite candidate (NO-GO — its Swin forward
 * workspace blew past 2 GB on the app's gate RAM tiers, the
 * {@link ModelType#SUBJECT_SEG} javadoc holds the spike record) to the
 * IS-Net general-use export, whose pure-CNN graph fits both tiers at a ~1 GB
 * retained dnn workspace. Because of that ~1 GB workspace the cached
 * processor is SESSION-LIFETIME (not app-lifetime like the portrait
 * PersonSegProcessor): the editor session releases it on dispose through
 * {@link #releaseProcessor()} and the next session re-parses the model
 * behind the engine instance's bounded native-heap settle — never hold this
 * processor next to another heavy net.
 * <p>
 * The mask cache is fully ENGINE-INTERNAL, no mask ever leaves the engine
 * (:app has no OpenCV on its classpath, so no public signature names a
 * native type): the caller only ever holds an opaque cache key and the
 * returned bitmaps (the DepthEngine shape).
 * {@link #prepareSubject(Object, Bitmap)} segments a bitmap, caches its
 * soft mask under that key and reports the subject verdict; the key-driven
 * {@link #removeBackground(Object, Bitmap)} composites a bitmap through
 * the mask cached under the key and segments just in time on a cache
 * miss; the one-shot {@link #removeBackground(Bitmap)} is the uncached
 * full resolution path of the save/share export. The
 * {@link #replaceBackground(Object, Bitmap, BackgroundSpec)} /
 * {@link #replaceBackground(Bitmap, BackgroundSpec)} pair is the
 * background replace feature (issue #36): the same two paths composited
 * over a fused background base layer instead of transparency, built by
 * the shared {@link BackgroundComposer}. A cached mask is never
 * handed out: it is only destroyed, through {@link #releaseMask(Object)},
 * {@link #releaseAllMasks()} or the provider dispose.
 * <p>
 * The processing is a heavy native operation, callers are expected to run it
 * serialized (e.g. on a single background executor).
 */
public class SubjectSegEngine implements ProviderDisposable {
    private static final String TAG = "SubjectSegEngine";
    /**
     * Per-key mask cache of the preview segmentation: the editor segments
     * its image once under its key (prepareSubject) and every later display
     * rebuild of that image composites through the cached mask instead of
     * re-running the inference. Fully engine-internal, the raw Mat never
     * leaves this class
     */
    private final ConcurrentHashMap<Object, Mat> mMaskCache;
    private final ILogger mLogger;
    private final ProviderValue<MLEngineInstance> mMLEngine;
    private final ProviderValue<BackgroundComposer> mComposer;

    public SubjectSegEngine(Provider provider) {
        mLogger = provider.get(ILogger.class);
        mMLEngine = provider.lazyGet(MLEngineInstance.class);
        mComposer = provider.lazyGet(BackgroundComposer.class);
        mMaskCache = new ConcurrentHashMap<>();
    }

    /**
     * Check whether the IS-Net general-use subject segmentation model is
     * downloaded and usable, so the subject background removal flow can
     * prompt the model download before the editor opens.
     *
     * @return true when the subject segmentation model file is already
     * downloaded
     */
    public boolean isAvailable() {
        return mMLEngine.get().isModelAvailable(ModelType.SUBJECT_SEG);
    }

    /**
     * Opaque model id of the subject segmentation model, used to key
     * download requests through ModelDownloadDialog/ModelDownloadWorker
     * (the engines are the only model id producers).
     *
     * @return the opaque model id of the subject segmentation model
     */
    public String subjectSegModelId() {
        return ModelType.SUBJECT_SEG.getId();
    }

    /**
     * Segment the salient subject of the given bitmap and cache its soft
     * alpha mask under the given opaque cache key through the per-key
     * cache: the first call for a key without a cached mask runs the
     * segmentation, later calls with the same key reuse the cached mask and
     * never look at the bitmap again (the inference is not re-run), until
     * the mask is released (see {@link #releaseMask(Object)}). This warms
     * the key for the later key-driven
     * {@link #removeBackground(Object, Bitmap)} of the same image — the
     * caller MUST use the same opaque key in both calls, a different key
     * would silently segment the image again. No mask is handed out, the
     * mask stays inside the engine.
     * <p>
     * The returned verdict is always that of the mask that ends up cached
     * under the key: when two calls for the same key segment concurrently
     * the cache keeps the first mask, and the verdict of the losing mask is
     * discarded together with the mask itself — so the verdict never
     * describes a mask the key-driven removeBackground would not use.
     * <p>
     * A no-subject mask is cached all the same (the verdict is the
     * caller's gate, the key-driven removeBackground deliberately runs no
     * gate of its own).
     *
     * @param cacheKey opaque key identifying the mask (the editor's key of
     *                 its single image)
     * @param bitmap   bitmap to be segmented, never recycled by this method
     * @return true when the cached mask covers at least the
     * {@link SubjectSegProcessor#MIN_SUBJECT_AREA_RATIO} of the image area,
     * false when it covers less. The gate is the processor's two-step
     * rejection: the raw-signal contrast gate FIRST zeroes a shapeless
     * salience map (uniform gray, smooth gradients) before the min-max
     * normalization can inflate it into a full-contrast mask, then the
     * area check rejects a flat / near-flat model output. The contrast
     * gate has one known over-rejection class — a subject filling the
     * whole frame pushes the raw mean against its max (see
     * SubjectSegProcessor#normalizeSalience); a false verdict is the
     * signal to skip the export
     */
    public boolean prepareSubject(Object cacheKey, Bitmap bitmap) {
        return SubjectSegProcessor.hasSubject(
                resolveCachedMask(cacheKey, bitmap));
    }

    /**
     * Process the bitmap by making its background fully transparent, the
     * subject region keeps the original pixels with the mask as alpha
     * channel. The mask comes from the per-key cache: on a cache hit the
     * bitmap is composited through the mask cached under the key (the one
     * {@link #prepareSubject(Object, Bitmap)} warmed) without re-running
     * the inference; on a cache miss (e.g. a display rebuild after a
     * process death restore, when the engine cache is empty) the bitmap is
     * segmented just in time and its mask is cached under the key. The mask
     * stays owned by the engine cache, this method does not release it.
     * <p>
     * This method runs no subject gate (it never returns null): whether the
     * image has a subject at all is the
     * {@link #prepareSubject(Object, Bitmap)} contract.
     *
     * @param cacheKey       the opaque cache key the mask was prepared under
     *                       (see {@link #prepareSubject(Object, Bitmap)}),
     *                       also the key a just-in-time mask is cached
     *                       under
     * @param originalBitmap bitmap to be processed, never recycled by this
     *                       method
     * @return a copy of the originalBitmap with only the subject kept
     * (ARGB_8888) for a transparent PNG export, owned by the caller
     * @throws IllegalArgumentException when the mask already cached under
     *         the key has other dimensions than the bitmap: the compositing
     *         reads the mask pixels aligned with the bitmap pixels, a
     *         mismatch would produce a shifted or clipped mask silently
     */
    public Bitmap removeBackground(Object cacheKey, Bitmap originalBitmap) {
        return compositeSubject(originalBitmap,
                resolveCachedMask(cacheKey, originalBitmap));
    }

    /**
     * Process the bitmap by making its background fully transparent through
     * a mask computed from the bitmap itself, without using the cache: the
     * one-shot path of the full resolution save/share export, whose mask
     * (full resolution, hence different from the cached preview mask) is
     * never worth caching. The subject gate runs first, exactly like
     * {@link #prepareSubject(Object, Bitmap)} does for the cached path.
     *
     * @param originalBitmap bitmap to be processed, never recycled by this
     *                       method
     * @return a copy of the originalBitmap with only the subject kept
     * (ARGB_8888) for a transparent PNG export, owned by the caller; or
     * null when the mask covers less than the
     * {@link SubjectSegProcessor#MIN_SUBJECT_AREA_RATIO} of the image area
     * — the caller must skip the export then. The same gate as
     * {@link #prepareSubject(Object, Bitmap)}: the raw-signal contrast gate
     * first zeroes a shapeless salience map (uniform gray, smooth
     * gradients), then the area check rejects a flat / near-flat model
     * output
     */
    public Bitmap removeBackground(Bitmap originalBitmap) {
        // the mask is owned by this method alone and released on every path
        Mat mask = mMLEngine.get().getSubjectSegProcessor()
                .computeMask(originalBitmap, () -> false);
        try {
            if (!SubjectSegProcessor.hasSubject(mask)) {
                return null;
            }
            return compositeSubject(originalBitmap, mask);
        } finally {
            mask.release();
        }
    }

    /**
     * Process the bitmap by compositing the subject over the background
     * layer described by the given spec, the cached-mask preview path of
     * the background replace feature (issue #36): the mask comes from the
     * per-key cache exactly like the key-driven
     * {@link #removeBackground(Object, Bitmap)} (re-segmented just in time
     * on a cache miss, never re-running the inference for the common
     * preview rebuild). The fused base layer (solid colour, gradient,
     * photo, optional subject shadow — see
     * {@link BackgroundComposer#buildBase}) is built from the cached mask
     * and composited beneath the subject, the caller owns and recycles
     * nothing of it (the composer base is consumed inside this method).
     * <p>
     * This method runs no subject gate (it never returns null for a
     * TYPE_NONE spec): whether the image has a subject at all is the
     * {@link #prepareSubject(Object, Bitmap)} contract, exactly like the
     * key-driven removeBackground. A spec of type
     * {@link BackgroundSpec#TYPE_PHOTO} may throw when its photo file is
     * unreadable (see {@link BackgroundComposer#buildBase}), the preview
     * task treats that as a load failure.
     *
     * @param cacheKey       the opaque cache key the mask was prepared
     *                       under (see
     *                       {@link #prepareSubject(Object, Bitmap)})
     * @param originalBitmap bitmap to be processed, never recycled by this
     *                       method
     * @param spec           the background specification
     * @return a copy of the originalBitmap with the subject kept over the
     * spec's background layer (ARGB_8888), owned by the caller
     * @throws IOException when a TYPE_PHOTO spec's photo file cannot be
     *         read or decoded
     */
    public Bitmap replaceBackground(Object cacheKey, Bitmap originalBitmap,
                                    BackgroundSpec spec) throws IOException {
        Mat mask = resolveCachedMask(cacheKey, originalBitmap);
        Bitmap fusedBase = mComposer.get().buildBase(
                originalBitmap.getWidth(), originalBitmap.getHeight(),
                mask, spec);
        try {
            return mComposer.get().compositeSubject(
                    originalBitmap, mask, fusedBase);
        } finally {
            if (fusedBase != null) {
                fusedBase.recycle();
            }
        }
    }

    /**
     * Process the bitmap by compositing the subject over the background
     * layer described by the given spec, the one-shot full resolution path
     * of the background replace save/share export: the mask is computed
     * from the bitmap itself (never cached, the full resolution mask is
     * the wrong resolution for the preview cache) and the subject gate
     * runs first, exactly like {@link #removeBackground(Bitmap)}. On a
     * passed gate the fused base layer of the spec (see
     * {@link BackgroundComposer#buildBase}) is composited beneath the
     * subject.
     *
     * @param originalBitmap bitmap to be processed, never recycled by this
     *                       method
     * @param spec           the background specification
     * @return a copy of the originalBitmap with the subject kept over the
     * spec's background layer (ARGB_8888), owned by the caller; or null
     * when the mask covers less than the
     * {@link SubjectSegProcessor#MIN_SUBJECT_AREA_RATIO} of the image
     * area — the caller must skip the export then (the same gate as
     * {@link #removeBackground(Bitmap)})
     * @throws IOException when a TYPE_PHOTO spec's photo file cannot be
     *         read or decoded
     */
    public Bitmap replaceBackground(Bitmap originalBitmap,
                                    BackgroundSpec spec) throws IOException {
        // the mask is owned by this method alone and released on every path
        Mat mask = mMLEngine.get().getSubjectSegProcessor()
                .computeMask(originalBitmap, () -> false);
        try {
            if (!SubjectSegProcessor.hasSubject(mask)) {
                return null;
            }
            Bitmap fusedBase = mComposer.get().buildBase(
                    originalBitmap.getWidth(), originalBitmap.getHeight(),
                    mask, spec);
            try {
                return mComposer.get().compositeSubject(
                        originalBitmap, mask, fusedBase);
            } finally {
                if (fusedBase != null) {
                    fusedBase.recycle();
                }
            }
        } finally {
            mask.release();
        }
    }

    /**
     * Internal resolver of the per-key cached mask, the single place a mask
     * enters the cache: the first read of a key without a cached mask runs
     * the segmentation, later reads of the same key return the cached mask
     * until it is released (see {@link #releaseMask(Object)}), so the
     * display rebuilds of the same image never re-run the inference. The
     * mask has the same dimensions as the input bitmap,
     * pixel value = the salience of the pixel as part of the subject
     * (0 background, 255 subject, values in between at the feathered
     * segmentation edge).
     * <p>
     * The returned Mat stays owned by the engine cache: the callers of
     * this method only READ it and must never release it.
     *
     * @param cacheKey opaque key identifying the mask (the editor's key of
     *                 its single image)
     * @param bitmap   bitmap to be segmented on a cache miss, never recycled
     */
    private Mat resolveCachedMask(Object cacheKey, Bitmap bitmap) {
        Mat mask = mMaskCache.get(cacheKey);
        if (mask == null) {
            mask = mMLEngine.get().getSubjectSegProcessor()
                    .computeMask(bitmap, () -> false);
            // two callers can miss the same key concurrently, putIfAbsent
            // keeps the first mask and the losing copy is released
            Mat cachedMask = mMaskCache.putIfAbsent(cacheKey, mask);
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
     * Release the cached mask of the given cache key, a later read of that
     * key (e.g. the same image revisited) re-segments it. Keys without a
     * cached mask are ignored.
     *
     * @param cacheKey key possibly holding a cached mask
     */
    public void releaseMask(Object cacheKey) {
        Mat mask = mMaskCache.remove(cacheKey);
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
     * Release the cached subject segmentation processor (frees its native
     * net, see {@link MLEngineInstance#releaseSubjectSegProcessor()}):
     * OpenCV dnn retains a large workspace inside the net after its
     * inference (~1 GB native after GC, measured by the issue-#4 SPIKE #2),
     * so the subject background removal editor releases the processor when
     * its session ends instead of keeping it for the app lifetime. The next
     * {@link #prepareSubject(Object, Bitmap)},
     * {@link #removeBackground(Object, Bitmap)} or
     * {@link #removeBackground(Bitmap)} lazily recreates the processor
     * from the model file behind the bounded native-heap settle (a
     * seconds-long re-parse).
     */
    public void releaseProcessor() {
        mMLEngine.get().releaseSubjectSegProcessor();
    }

    /**
     * Drain every cached mask and the cached processor when the provider
     * tears down: belt-and-braces — the editor page already releases its
     * session masks and processor on dispose, this drains anything left
     * cached when a page forgot, so no native memory outlives the provider
     * (the DepthEngine dispose shape, see the ~1 GB workspace memory law in
     * the {@link ModelType#SUBJECT_SEG} javadoc).
     *
     * @param context the context of the provider, unused here (draining the
     *                caches needs no context)
     */
    @Override
    public void dispose(Context context) {
        releaseAllMasks();
        releaseProcessor();
    }

    /**
     * Composite the originalBitmap through the given mask, the shared body
     * of both removeBackground paths: the subject region keeps the original
     * pixels with the mask as alpha channel, everything else becomes fully
     * transparent. Delegates to the shared
     * {@link BackgroundComposer#compositeSubject(Bitmap, Mat, Bitmap)}
     * with no fused base (the transparent PNG result), the mask is only
     * READ here and is never released (a cached mask belongs to the engine
     * cache, the one-shot mask to the method that computed it).
     *
     * @param originalBitmap bitmap to be processed, never recycled by this
     *                       method
     * @param mask           mask matching the bitmap dimensions
     * @return a copy of the originalBitmap with only the subject kept
     * (ARGB_8888) for a transparent PNG export, owned by the caller
     */
    private Bitmap compositeSubject(Bitmap originalBitmap, Mat mask) {
        return mComposer.get().compositeSubject(originalBitmap, mask, null);
    }
}
