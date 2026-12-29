package m.co.rh.id.a_jarwis.ml_engine.provider.component;

import android.graphics.Bitmap;

import org.opencv.android.Utils;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.CLAHE;
import org.opencv.imgproc.Imgproc;
import org.opencv.photo.Photo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import m.co.rh.id.a_jarwis.ml_engine.model.PhotoFilterConfig;
import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.aprovider.Provider;
import m.co.rh.id.aprovider.ProviderValue;

/**
 * Mat-free photo filter engine facade of the module, the provider-registered
 * entry point for the Filters editor: it applies one of the whole-image
 * effects of the {@link PhotoFilterConfig} to a bitmap. Like the QR censoring
 * and the manual redaction this runs fully on the in-box OpenCV modules
 * (photo, imgproc, core), no ML model is involved or downloaded.
 * <p>
 * Every filter lives in a registry entry ({@link FilterHandler}) so a new
 * filter of a later batch is one registration plus one handler method; the
 * RGBA/BGR conversions, the bitmap ownership and the Mat cleanup are shared
 * by the {@link #apply} pipeline and never duplicated per filter. All the
 * per-pixel work stays inside OpenCV (LUT tables, remap maps and kernel rows
 * are built from small Java arrays — a 256-entry LUT table or an 8x8 Bayer
 * cell, never a per-image-pixel loop), the geometry filters build their remap
 * maps at a reduced resolution and resize them up, and the stacked-look
 * filters work on capped intermediate copies (the censor engine's
 * capped-intermediate trick) so the full-resolution output is preserved at a
 * bounded cost.
 * <p>
 * No OpenCV type ever crosses the module boundary: app code hands in a
 * Bitmap and receives a Bitmap, every Mat is created, used and released
 * inside this module and strictly within the apply call (Utils.bitmapToMat
 * yields 8UC4 RGBA while the color-sensitive functions assert 8-bit
 * 3-channel input, so the pipeline converts RGBA2BGR before and BGR2RGBA
 * after).
 * <p>
 * OpenCV init guarantee: the first statement of {@link #apply} resolves the
 * engine instance through the held ProviderValue, and resolving it
 * guarantees the MLEngineInstance constructor already ran
 * OpenCVLoader.initLocal() — strictly before this facade makes its first
 * OpenCV call (the documented engine pattern, see {@link QREngine}).
 * <p>
 * Stateless and thread-safe: the facade holds no per-apply state, all Mats
 * and bitmaps are call-local, calls from any thread are safe. There is no
 * downloadable model and nothing to release. The effects are heavy native
 * operations, callers are expected to serialize their calls (e.g. on a
 * single background executor).
 */
public class PhotoFiltersEngine {
    private static final String TAG = "PhotoFiltersEngine";

    // Strength 1..5 interpolates linearly between the two ends of each
    // parameter range below (strength 1 = the *_MIN value, strength 5 =
    // the *_MAX value). The ranges are hand-tuned around the OpenCV
    // defaults so the slider spans a subtle-to-heavy effect.

    /**
     * Pencil sketch sigma_s range (color-space sigma of the sketch's edge
     * preserving filter), a larger value flattens more into the drawing
     */
    private static final float SKETCH_SIGMA_S_MIN = 40f;
    private static final float SKETCH_SIGMA_S_MAX = 120f;
    /**
     * Pencil sketch sigma_r (range sigma) and shade factor, the OpenCV
     * tutorial defaults (fixed, the strength moves sigma_s only)
     */
    private static final float SKETCH_SIGMA_R = 0.07f;
    private static final float SKETCH_SHADE_FACTOR = 0.02f;
    /**
     * Cartoon stylization sigma_s range (color-space sigma of the
     * stylization's edge preserving blur)
     */
    private static final float CARTOON_SIGMA_S_MIN = 60f;
    private static final float CARTOON_SIGMA_S_MAX = 150f;
    /**
     * Cartoon stylization sigma_r (range sigma), the OpenCV default
     * (fixed, the strength moves sigma_s only)
     */
    private static final float CARTOON_SIGMA_R = 0.45f;
    /**
     * Smoothing (edge preserving filter) sigma_s range
     */
    private static final float SMOOTH_SIGMA_S_MIN = 40f;
    private static final float SMOOTH_SIGMA_S_MAX = 100f;
    /**
     * Smoothing sigma_r (range sigma), the OpenCV default
     * (fixed, the strength moves sigma_s only)
     */
    private static final float SMOOTH_SIGMA_R = 0.4f;
    /**
     * Enhancement (detail enhance) sigma_s range
     */
    private static final float ENHANCE_SIGMA_S_MIN = 10f;
    private static final float ENHANCE_SIGMA_S_MAX = 40f;
    /**
     * Enhancement sigma_r (range sigma), the OpenCV default
     * (fixed, the strength moves sigma_s only)
     */
    private static final float ENHANCE_SIGMA_R = 0.15f;
    /**
     * Denoising strength range of the h parameter (luminance filter
     * strength), hColor follows at {@link #DENOISE_H_COLOR_SCALE} * h
     */
    private static final float DENOISE_H_MIN = 3f;
    private static final float DENOISE_H_MAX = 15f;
    /**
     * Color denoising strength relative to the luminance h, the OpenCV
     * recommendation for a balanced color smoothing
     */
    private static final float DENOISE_H_COLOR_SCALE = 1.5f;
    /**
     * Fixed template (patch) window size of the colored denoising, odd as
     * OpenCV requires
     */
    private static final int DENOISE_TEMPLATE_WINDOW = 7;
    /**
     * Fixed search window size of the colored denoising, odd as OpenCV
     * requires
     */
    private static final int DENOISE_SEARCH_WINDOW = 21;

    /**
     * Noir S-curve blend range: how much of the curved (contrasty) grayscale
     * blends over the linear one
     */
    private static final float NOIR_CURVE_ALPHA_MIN = 0.4f;
    private static final float NOIR_CURVE_ALPHA_MAX = 1.0f;
    /**
     * Sepia blend range: how much of the sepia-matrix result blends over
     * the original colors
     */
    private static final float SEPIA_ALPHA_MIN = 0.4f;
    private static final float SEPIA_ALPHA_MAX = 1.0f;
    /**
     * Posterize quantization levels range (per channel), rounded per call
     * and clamped to at least 2
     */
    private static final float POSTERIZE_LEVELS_MIN = 8f;
    private static final float POSTERIZE_LEVELS_MAX = 3f;
    /**
     * Solarize inversion threshold range: values at/above the threshold are
     * inverted
     */
    private static final float SOLARIZE_THRESHOLD_MIN = 160f;
    private static final float SOLARIZE_THRESHOLD_MAX = 64f;
    /**
     * Gray-world white balance per-channel gain clamp, a scene that would
     * demand more than this is not a white-balance cast but a colored
     * subject (a forced correction would paint it gray)
     */
    private static final double AUTO_GAIN_MIN = 0.5;
    private static final double AUTO_GAIN_MAX = 2.0;
    /**
     * Auto gamma correction clamp (the computed gamma = ln(0.5)/ln(luminance)
     * clamped into this range)
     */
    private static final double AUTO_GAMMA_MIN = 0.5;
    private static final double AUTO_GAMMA_MAX = 2.0;
    /**
     * Auto blend range: how much of the auto-corrected result (white
     * balance + gamma) blends over the source image
     */
    private static final float AUTO_ALPHA_MIN = 0.4f;
    private static final float AUTO_ALPHA_MAX = 1.0f;
    /**
     * Sharpen (unsharp mask) Gaussian sigma range and blend strength range
     * (dst = (1+alpha)*src - alpha*blurred)
     */
    private static final float SHARPEN_SIGMA_MIN = 1f;
    private static final float SHARPEN_SIGMA_MAX = 3f;
    private static final float SHARPEN_ALPHA_MIN = 0.3f;
    private static final float SHARPEN_ALPHA_MAX = 1.0f;
    /**
     * Pixel art block size range (px per output block), rounded per call and
     * clamped to at least 2
     */
    private static final float PIXEL_ART_BLOCK_MIN = 4f;
    private static final float PIXEL_ART_BLOCK_MAX = 16f;
    /**
     * Glow bloom Gaussian sigma range and additive blend range
     */
    private static final float GLOW_SIGMA_MIN = 15f;
    private static final float GLOW_SIGMA_MAX = 35f;
    private static final float GLOW_ALPHA_MIN = 0.2f;
    private static final float GLOW_ALPHA_MAX = 0.8f;
    /**
     * Punch CLAHE clip limit range over the LAB L channel (fixed 8x8 tile
     * grid)
     */
    private static final float PUNCH_CLIP_LIMIT_MIN = 1.5f;
    private static final float PUNCH_CLIP_LIMIT_MAX = 4.0f;
    private static final int PUNCH_TILES = 8;
    /**
     * Beauty bilateral filter: the working copy is capped at this longest
     * side and upscaled after (the bilateral cost is quadratic in the
     * radius, the censor engine's capped-intermediate trick), the fixed d
     * and the strength-interpolated sigmas
     */
    private static final int BEAUTY_WORK_MAX_DIM = 1600;
    private static final int BEAUTY_DIAMETER = 9;
    private static final float BEAUTY_SIGMA_COLOR_MIN = 15f;
    private static final float BEAUTY_SIGMA_COLOR_MAX = 60f;
    private static final float BEAUTY_SIGMA_SPACE_MIN = 5f;
    private static final float BEAUTY_SIGMA_SPACE_MAX = 15f;
    /**
     * Comic pipeline: the working copy cap, the two fixed bilateral passes,
     * the fixed posterize level count, the edge block size as a fraction of
     * the working min dimension (forced odd) and the edge C range
     * (a smaller C = more classified edge pixels = heavier inking)
     */
    private static final int COMIC_WORK_MAX_DIM = 1024;
    private static final int COMIC_BILATERAL_DIAMETER = 9;
    private static final double COMIC_BILATERAL_SIGMA_COLOR = 30.0;
    private static final double COMIC_BILATERAL_SIGMA_SPACE = 9.0;
    private static final int COMIC_POSTER_LEVELS = 6;
    private static final float COMIC_EDGE_BLOCK_SCALE = 0.02f;
    private static final float COMIC_EDGE_C_MIN = 12f;
    private static final float COMIC_EDGE_C_MAX = 4f;
    /**
     * Vintage: the mild desaturation range over the grayscale copy and the
     * film-look blend range over the original
     */
    private static final float VINTAGE_DESATURATION_MIN = 0.15f;
    private static final float VINTAGE_DESATURATION_MAX = 0.35f;
    private static final float VINTAGE_ALPHA_MIN = 0.4f;
    private static final float VINTAGE_ALPHA_MAX = 1.0f;
    /**
     * Motion blur kernel length range (px), forced odd
     */
    private static final float MOTION_KERNEL_MIN = 5f;
    private static final float MOTION_KERNEL_MAX = 25f;
    /**
     * Tilt shift: blur sigma range, the sharp band half-height and the ramp
     * width as fractions of the image height
     */
    private static final float TILT_SHIFT_SIGMA_MIN = 3f;
    private static final float TILT_SHIFT_SIGMA_MAX = 15f;
    private static final float TILT_SHIFT_BAND_FRACTION = 0.15f;
    private static final float TILT_SHIFT_RAMP_FRACTION = 0.25f;
    /**
     * Thermal false color palettes by strength (see
     * {@link #thermalColormap}), verified against the shipped OpenCV 5.1.0
     * bindings: COLORMAP_JET = 2, COLORMAP_HOT = 11, COLORMAP_OCEAN = 5
     */
    private static final int THERMAL_JET_STRENGTH_MAX = 2;
    private static final int THERMAL_HOT_STRENGTH = 3;
    /**
     * VHS: the red-channel shift range (px), the dimmed-scanline level, the
     * grain working cap and sigma, and the grain blend range
     */
    private static final float VHS_SHIFT_MIN = 2f;
    private static final float VHS_SHIFT_MAX = 10f;
    private static final float VHS_SCANLINE_LEVEL = 0.7f;
    private static final int VHS_GRAIN_MAX_DIM = 512;
    private static final double VHS_GRAIN_SIGMA = 25.0;
    private static final float VHS_GRAIN_ALPHA_MIN = 0.05f;
    private static final float VHS_GRAIN_ALPHA_MAX = 0.15f;
    /**
     * Anaglyph red/cyan channel shift range (px)
     */
    private static final float ANAGLYPH_SHIFT_MIN = 2f;
    private static final float ANAGLYPH_SHIFT_MAX = 10f;
    /**
     * Dither: strengths up to this are the 1-bit black/white Bayer dither,
     * above it the halftone-screen threshold grid
     */
    private static final int DITHER_BW_STRENGTH_MAX = 3;
    /**
     * Geometry filters: the remap maps are built at this longest side and
     * resized up before the remap (never a per-pixel Java map loop), the
     * fisheye distortion factor range and the kaleido wedge mirror count
     * range
     */
    private static final int GEOMETRY_MAP_MAX_DIM = 256;
    private static final float FISHEYE_K_MIN = 0.1f;
    private static final float FISHEYE_K_MAX = 0.5f;
    private static final float KALEIDO_MIRRORS_MIN = 6f;
    private static final float KALEIDO_MIRRORS_MAX = 12f;
    /**
     * HDR tone ACES exposure pre-multiplier range (applied on the
     * saturating 8U plane before the curve LUT)
     */
    private static final float HDR_EXPOSURE_MIN = 1.0f;
    private static final float HDR_EXPOSURE_MAX = 1.6f;

    /**
     * A single registered filter: applies its photo-module effect to the
     * BGR source plane and writes the (BGR) result into the fresh dst Mat,
     * the shared {@link #apply} pipeline owns both planes and the bitmap
     * conversion around it.
     */
    private interface FilterHandler {
        void apply(Mat bgr, Mat dst, PhotoFilterConfig config);
    }

    private final ILogger mLogger;
    private final ProviderValue<MLEngineInstance> mMLEngine;
    private final Map<Integer, FilterHandler> mFilterHandlers;

    public PhotoFiltersEngine(Provider provider) {
        mLogger = provider.get(ILogger.class);
        mMLEngine = provider.lazyGet(MLEngineInstance.class);
        mFilterHandlers = new HashMap<>();
        mFilterHandlers.put(PhotoFilterConfig.FILTER_NONE, this::applyOriginal);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_SKETCH, this::applySketch);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_CARTOON, this::applyCartoon);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_SMOOTH, this::applySmooth);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_ENHANCE, this::applyEnhance);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_DENOISE, this::applyDenoise);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_NOIR, this::applyNoir);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_SEPIA, this::applySepia);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_POSTERIZE, this::applyPosterize);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_SOLARIZE, this::applySolarize);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_AUTO, this::applyAuto);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_SHARPEN, this::applySharpen);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_PIXEL_ART, this::applyPixelArt);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_GLOW, this::applyGlow);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_PUNCH, this::applyPunch);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_BEAUTY, this::applyBeauty);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_COMIC, this::applyComic);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_VINTAGE, this::applyVintage);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_MOTION, this::applyMotion);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_TILT_SHIFT, this::applyTiltShift);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_THERMAL, this::applyThermal);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_VHS, this::applyVhs);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_ANAGLYPH, this::applyAnaglyph);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_DITHER, this::applyDither);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_FISHEYE, this::applyFisheye);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_KALEIDO, this::applyKaleido);
        mFilterHandlers.put(PhotoFilterConfig.FILTER_HDR_TONE, this::applyHdrTone);
    }

    /**
     * Apply the photo filter of the given config to the given bitmap.
     * The strength interpolates the OpenCV parameters linearly between the
     * strength 1 and strength 5 ends of the filter's parameter range (see
     * the constant javadocs), a null config falls back to the
     * {@link PhotoFilterConfig} default.
     *
     * @param source bitmap to be filtered, never modified and never
     *               recycled by this method
     * @param config the filter and strength, null falls back to the
     *               {@link PhotoFilterConfig} default
     * @return a filtered copy of the input in ARGB_8888, the caller owns it
     * and must recycle() it
     * @throws IllegalArgumentException when the config carries a RAW filter
     *                                  id that has no registered handler
     *                                  (checked BEFORE the normalize clamp,
     *                                  so an unknown id always fails loudly
     *                                  instead of being folded into the
     *                                  snapshot fallback)
     */
    public synchronized Bitmap apply(Bitmap source, PhotoFilterConfig config) {
        // resolve the engine instance FIRST: its constructor ran
        // OpenCVLoader.initLocal(), so every native call below has OpenCV
        // loaded (the documented engine pattern of this class)
        mMLEngine.get();
        // validate the RAW filter id BEFORE normalizing: normalize() is the
        // deserialization safety net and would silently fold an unknown id
        // into the default filter, hiding the caller's programming error —
        // the strength clamp of normalize() only applies to a KNOWN id
        int rawFilter = config == null
                ? PhotoFilterConfig.FILTER_NONE : config.getFilter();
        if (!mFilterHandlers.containsKey(rawFilter)) {
            throw new IllegalArgumentException(
                    "Unknown photo filter: " + rawFilter);
        }
        PhotoFilterConfig filterConfig = config == null
                ? new PhotoFilterConfig() : config.normalize();
        FilterHandler handler = mFilterHandlers.get(filterConfig.getFilter());
        if (handler == null) {
            throw new IllegalArgumentException(
                    "Unknown photo filter: " + filterConfig.getFilter());
        }
        long startMillis = System.currentTimeMillis();
        Bitmap result = source.copy(Bitmap.Config.ARGB_8888, true);
        Mat rgba = null;
        Mat bgr = null;
        Mat filtered = null;
        try {
            rgba = new Mat();
            Utils.bitmapToMat(source, rgba);
            bgr = new Mat();
            Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR);
            filtered = new Mat();
            handler.apply(bgr, filtered, filterConfig);
            Imgproc.cvtColor(filtered, rgba, Imgproc.COLOR_BGR2RGBA);
            Utils.matToBitmap(rgba, result);
        } catch (RuntimeException | OutOfMemoryError e) {
            result.recycle();
            throw e;
        } finally {
            if (rgba != null) {
                rgba.release();
            }
            if (bgr != null) {
                bgr.release();
            }
            if (filtered != null) {
                filtered.release();
            }
        }
        mLogger.d(TAG, "Applied photo filter " + filterConfig.getFilter()
                + " (" + source.getWidth() + "x" + source.getHeight() + ") in "
                + (System.currentTimeMillis() - startMillis) + " ms");
        return result;
    }

    /**
     * Passthrough (the "Original" tile): an unchanged copy of the BGR plane.
     */
    private void applyOriginal(Mat bgr, Mat dst, PhotoFilterConfig config) {
        bgr.copyTo(dst);
    }

    /**
     * Pencil sketch: the photo module writes the GRAYSCALE 8UC1 sketch into
     * dst1 and a 3-channel color sketch into dst2 — REVERSED vs the 4.x
     * tutorials — this engine uses dst1 and colorizes it back to BGR for
     * the shared pipeline.
     */
    private void applySketch(Mat bgr, Mat dst, PhotoFilterConfig config) {
        Mat graySketch = new Mat();
        Mat colorSketch = new Mat();
        try {
            Photo.pencilSketch(bgr, graySketch, colorSketch,
                    lerp(SKETCH_SIGMA_S_MIN, SKETCH_SIGMA_S_MAX, config.getStrength()),
                    SKETCH_SIGMA_R, SKETCH_SHADE_FACTOR);
            Imgproc.cvtColor(graySketch, dst, Imgproc.COLOR_GRAY2BGR);
        } finally {
            graySketch.release();
            colorSketch.release();
        }
    }

    /**
     * Cartoon: the stylization flattens the colors (sigma_r) with an edge
     * preserving blur (sigma_s), the strength moves the flattening radius.
     */
    private void applyCartoon(Mat bgr, Mat dst, PhotoFilterConfig config) {
        Photo.stylization(bgr, dst,
                lerp(CARTOON_SIGMA_S_MIN, CARTOON_SIGMA_S_MAX, config.getStrength()),
                CARTOON_SIGMA_R);
    }

    /**
     * Smooth: the recursive edge preserving filter softens the detail while
     * the edges stay crisp, the strength moves the softening radius.
     */
    private void applySmooth(Mat bgr, Mat dst, PhotoFilterConfig config) {
        Photo.edgePreservingFilter(bgr, dst, Photo.RECURS_FILTER,
                lerp(SMOOTH_SIGMA_S_MIN, SMOOTH_SIGMA_S_MAX, config.getStrength()),
                SMOOTH_SIGMA_R);
    }

    /**
     * Enhance: the detail enhance raises the local contrast and sharpens
     * the detail, the strength moves the detail radius.
     */
    private void applyEnhance(Mat bgr, Mat dst, PhotoFilterConfig config) {
        Photo.detailEnhance(bgr, dst,
                lerp(ENHANCE_SIGMA_S_MIN, ENHANCE_SIGMA_S_MAX, config.getStrength()),
                ENHANCE_SIGMA_R);
    }

    /**
     * Denoise: the non-local means colored denoising reduces luminance and
     * color noise, the strength moves both (hColor follows h), the patch
     * and search windows are the fixed odd OpenCV defaults.
     */
    private void applyDenoise(Mat bgr, Mat dst, PhotoFilterConfig config) {
        float h = lerp(DENOISE_H_MIN, DENOISE_H_MAX, config.getStrength());
        Photo.fastNlMeansDenoisingColored(bgr, dst, h,
                h * DENOISE_H_COLOR_SCALE, DENOISE_TEMPLATE_WINDOW,
                DENOISE_SEARCH_WINDOW);
    }

    /**
     * Noir: the grayscale image pushed through an S-curve contrast table,
     * the strength blends the curved result over the linear grayscale
     * before the colorize back to BGR.
     */
    private void applyNoir(Mat bgr, Mat dst, PhotoFilterConfig config) {
        Mat gray = new Mat();
        try {
            Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY);
            Mat curved = new Mat();
            try {
                Mat lut = buildLut8U(noirSCurveTable());
                try {
                    Core.LUT(gray, lut, curved);
                } finally {
                    lut.release();
                }
                Mat blended = new Mat();
                try {
                    double alpha = lerp(NOIR_CURVE_ALPHA_MIN,
                            NOIR_CURVE_ALPHA_MAX, config.getStrength());
                    Core.addWeighted(curved, alpha, gray, 1.0 - alpha, 0, blended);
                    Imgproc.cvtColor(blended, dst, Imgproc.COLOR_GRAY2BGR);
                } finally {
                    blended.release();
                }
            } finally {
                curved.release();
            }
        } finally {
            gray.release();
        }
    }

    /**
     * Sepia: the classic sepia color matrix applied through Core.transform
     * (kernel rows are the B, G, R output channels in this BGR plane), the
     * strength blends the tinted result over the original colors.
     */
    private void applySepia(Mat bgr, Mat dst, PhotoFilterConfig config) {
        Mat kernel = new Mat(3, 3, CvType.CV_32FC1);
        Mat sepia = new Mat();
        try {
            kernel.put(0, 0,
                    0.131, 0.534, 0.272,
                    0.168, 0.686, 0.349,
                    0.189, 0.769, 0.393);
            Core.transform(bgr, sepia, kernel);
            double alpha = lerp(SEPIA_ALPHA_MIN, SEPIA_ALPHA_MAX, config.getStrength());
            Core.addWeighted(sepia, alpha, bgr, 1.0 - alpha, 0, dst);
        } finally {
            kernel.release();
            sepia.release();
        }
    }

    /**
     * Posterize: a per-channel quantization table (the levels shrink with
     * the strength), applied with a single-channel LUT so every color
     * channel shares the same levels.
     */
    private void applyPosterize(Mat bgr, Mat dst, PhotoFilterConfig config) {
        int levels = Math.max(2, Math.round(lerp(POSTERIZE_LEVELS_MIN,
                POSTERIZE_LEVELS_MAX, config.getStrength())));
        double stepSize = 255.0 / (levels - 1);
        byte[] table = new byte[256];
        for (int v = 0; v < 256; v++) {
            table[v] = (byte) Math.round(Math.round(v / stepSize) * stepSize);
        }
        Mat lut = buildLut8U(table);
        try {
            Core.LUT(bgr, lut, dst);
        } finally {
            lut.release();
        }
    }

    /**
     * Solarize: a LUT that inverts every value at/above the threshold (the
     * threshold moves down with the strength so more of the image flips).
     */
    private void applySolarize(Mat bgr, Mat dst, PhotoFilterConfig config) {
        int threshold = Math.round(lerp(SOLARIZE_THRESHOLD_MIN,
                SOLARIZE_THRESHOLD_MAX, config.getStrength()));
        byte[] table = new byte[256];
        for (int v = 0; v < 256; v++) {
            table[v] = (byte) (v >= threshold ? 255 - v : v);
        }
        Mat lut = buildLut8U(table);
        try {
            Core.LUT(bgr, lut, dst);
        } finally {
            lut.release();
        }
    }

    /**
     * Auto: gray-world white balance (per-channel gains toward the gray
     * mean, each gain clamped and the gains normalized so the
     * mean-of-means — the overall luminance — is preserved) followed by an
     * auto gamma correction toward the 0.5 midtone, both applied as LUTs.
     * The strength blends the auto-corrected result over the source (the
     * same idiom as the Noir/Sepia blends).
     */
    private void applyAuto(Mat bgr, Mat dst, PhotoFilterConfig config) {
        Scalar means = Core.mean(bgr);
        double grayMean = (means.val[0] + means.val[1] + means.val[2]) / 3.0;
        if (means.val[0] < 1.0 || means.val[1] < 1.0 || means.val[2] < 1.0) {
            // a (near-)black frame would explode the mean-ratio gains,
            // the passthrough is the only sane answer
            bgr.copyTo(dst);
            return;
        }
        double[] gains = new double[3];
        double weightedGain = 0;
        for (int c = 0; c < 3; c++) {
            gains[c] = Math.max(AUTO_GAIN_MIN,
                    Math.min(AUTO_GAIN_MAX, grayMean / means.val[c]));
            weightedGain += means.val[c] * gains[c];
        }
        // normalize so the gained channels average back to the gray mean
        double normalizeScale = (3.0 * grayMean) / weightedGain;
        for (int c = 0; c < 3; c++) {
            gains[c] *= normalizeScale;
        }
        Mat balanced = new Mat();
        Mat corrected = new Mat();
        Mat gray = new Mat();
        try {
            Mat wbLut = buildLut8UC3(gainTable(gains[0]), gainTable(gains[1]),
                    gainTable(gains[2]));
            try {
                Core.LUT(bgr, wbLut, balanced);
            } finally {
                wbLut.release();
            }
            Imgproc.cvtColor(balanced, gray, Imgproc.COLOR_BGR2GRAY);
            double luminance = Core.mean(gray).val[0] / 255.0;
            double gamma = 1.0;
            if (luminance > 0.01 && luminance < 0.99) {
                gamma = Math.max(AUTO_GAMMA_MIN, Math.min(AUTO_GAMMA_MAX,
                        Math.log(0.5) / Math.log(luminance)));
            }
            Mat gammaLut = buildLut8U(gammaTable(gamma));
            try {
                Core.LUT(balanced, gammaLut, corrected);
            } finally {
                gammaLut.release();
            }
            double alpha = lerp(AUTO_ALPHA_MIN, AUTO_ALPHA_MAX, config.getStrength());
            Core.addWeighted(corrected, alpha, bgr, 1.0 - alpha, 0, dst);
        } finally {
            balanced.release();
            corrected.release();
            gray.release();
        }
    }

    /**
     * Sharpen: the unsharp mask — a Gaussian of the image subtracted from a
     * boosted original, the strength moves both the Gaussian sigma and the
     * blend.
     */
    private void applySharpen(Mat bgr, Mat dst, PhotoFilterConfig config) {
        Mat blurred = new Mat();
        try {
            double sigma = lerp(SHARPEN_SIGMA_MIN, SHARPEN_SIGMA_MAX, config.getStrength());
            Imgproc.GaussianBlur(bgr, blurred, new Size(0, 0), sigma);
            double alpha = lerp(SHARPEN_ALPHA_MIN, SHARPEN_ALPHA_MAX, config.getStrength());
            Core.addWeighted(bgr, 1.0 + alpha, blurred, -alpha, 0, dst);
        } finally {
            blurred.release();
        }
    }

    /**
     * Pixel art: a linear downscale to one block pixel followed by a
     * nearest-neighbour upscale (the blocks stay crisp), the strength moves
     * the block size.
     */
    private void applyPixelArt(Mat bgr, Mat dst, PhotoFilterConfig config) {
        int block = Math.max(2, Math.round(lerp(PIXEL_ART_BLOCK_MIN,
                PIXEL_ART_BLOCK_MAX, config.getStrength())));
        int smallWidth = Math.max(1, bgr.cols() / block);
        int smallHeight = Math.max(1, bgr.rows() / block);
        Mat small = new Mat();
        try {
            Imgproc.resize(bgr, small, new Size(smallWidth, smallHeight),
                    0, 0, Imgproc.INTER_LINEAR);
            Imgproc.resize(small, dst, new Size(bgr.cols(), bgr.rows()),
                    0, 0, Imgproc.INTER_NEAREST);
        } finally {
            small.release();
        }
    }

    /**
     * Glow: a large-sigma Gaussian bloom blended additively over the image
     * (the saturated 8U sum is the bloom), the strength moves both the
     * bloom radius and the blend.
     */
    private void applyGlow(Mat bgr, Mat dst, PhotoFilterConfig config) {
        Mat bloom = new Mat();
        try {
            double sigma = lerp(GLOW_SIGMA_MIN, GLOW_SIGMA_MAX, config.getStrength());
            Imgproc.GaussianBlur(bgr, bloom, new Size(0, 0), sigma);
            double alpha = lerp(GLOW_ALPHA_MIN, GLOW_ALPHA_MAX, config.getStrength());
            Core.addWeighted(bgr, 1.0, bloom, alpha, 0, dst);
        } finally {
            bloom.release();
        }
    }

    /**
     * Punch: a contrast-limited adaptive histogram equalization of the LAB
     * L channel (the lightness only, the colors stay balanced), the
     * strength moves the clip limit.
     */
    private void applyPunch(Mat bgr, Mat dst, PhotoFilterConfig config) {
        Mat lab = new Mat();
        Mat merged = new Mat();
        List<Mat> channels = new ArrayList<>(3);
        try {
            Imgproc.cvtColor(bgr, lab, Imgproc.COLOR_BGR2Lab);
            Core.split(lab, channels);
            CLAHE clahe = Imgproc.createCLAHE(
                    lerp(PUNCH_CLIP_LIMIT_MIN, PUNCH_CLIP_LIMIT_MAX, config.getStrength()),
                    new Size(PUNCH_TILES, PUNCH_TILES));
            Mat originalL = channels.get(0);
            Mat equalizedL = new Mat();
            // swap before the apply, so the finally below owns both planes
            // on every path (a failed apply releases the fresh dst too)
            channels.set(0, equalizedL);
            try {
                clahe.apply(originalL, equalizedL);
            } finally {
                originalL.release();
                // the bindings expose no close() on Algorithm, clear() frees
                // the internal state (the object itself is GC-finalized)
                clahe.clear();
            }
            Core.merge(channels, merged);
            Imgproc.cvtColor(merged, dst, Imgproc.COLOR_Lab2BGR);
        } finally {
            for (Mat channel : channels) {
                channel.release();
            }
            lab.release();
            merged.release();
        }
    }

    /**
     * Beauty: a bilateral (edge preserving) smoothing on a capped working
     * copy upscaled back to the source size (the bilateral cost is
     * quadratic in the radius — the censor engine's capped-intermediate
     * trick), the strength moves both sigmas.
     */
    private void applyBeauty(Mat bgr, Mat dst, PhotoFilterConfig config) {
        int[] workSize = cappedSize(bgr.cols(), bgr.rows(), BEAUTY_WORK_MAX_DIM);
        Mat working = new Mat();
        Mat smoothed = new Mat();
        Mat upscaled = new Mat();
        try {
            Imgproc.resize(bgr, working, new Size(workSize[0], workSize[1]),
                    0, 0, Imgproc.INTER_AREA);
            Imgproc.bilateralFilter(working, smoothed, BEAUTY_DIAMETER,
                    lerp(BEAUTY_SIGMA_COLOR_MIN, BEAUTY_SIGMA_COLOR_MAX, config.getStrength()),
                    lerp(BEAUTY_SIGMA_SPACE_MIN, BEAUTY_SIGMA_SPACE_MAX, config.getStrength()));
            Imgproc.resize(smoothed, upscaled,
                    new Size(bgr.cols(), bgr.rows()), 0, 0, Imgproc.INTER_LINEAR);
            upscaled.copyTo(dst);
        } finally {
            working.release();
            smoothed.release();
            upscaled.release();
        }
    }

    /**
     * Comic: two bilateral passes flatten the colors of a capped working
     * copy, the flattened colors are posterized and masked down by the
     * adaptive-threshold ink lines of the working grayscale, the result is
     * upscaled to the source size. The strength moves the edge C (a smaller
     * C classifies more pixels as edge = heavier inking).
     */
    private void applyComic(Mat bgr, Mat dst, PhotoFilterConfig config) {
        int[] workSize = cappedSize(bgr.cols(), bgr.rows(), COMIC_WORK_MAX_DIM);
        Mat working = new Mat();
        Mat flat = new Mat();
        Mat flat2 = new Mat();
        Mat comic = new Mat();
        try {
            Imgproc.resize(bgr, working, new Size(workSize[0], workSize[1]),
                    0, 0, Imgproc.INTER_AREA);
            Imgproc.bilateralFilter(working, flat, COMIC_BILATERAL_DIAMETER,
                    COMIC_BILATERAL_SIGMA_COLOR, COMIC_BILATERAL_SIGMA_SPACE);
            Imgproc.bilateralFilter(flat, flat2, COMIC_BILATERAL_DIAMETER,
                    COMIC_BILATERAL_SIGMA_COLOR, COMIC_BILATERAL_SIGMA_SPACE);
            Mat poster = new Mat();
            try {
                Mat lut = buildLut8U(posterizeTable(COMIC_POSTER_LEVELS));
                try {
                    Core.LUT(flat2, lut, poster);
                } finally {
                    lut.release();
                }
                Mat gray = new Mat();
                try {
                    Imgproc.cvtColor(working, gray, Imgproc.COLOR_BGR2GRAY);
                    Mat edges = new Mat();
                    try {
                        int blockSize = toOdd(Math.max(7, Math.round(
                                Math.min(workSize[0], workSize[1])
                                        * COMIC_EDGE_BLOCK_SCALE)));
                        Imgproc.adaptiveThreshold(gray, edges, 255,
                                Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY,
                                blockSize,
                                lerp(COMIC_EDGE_C_MIN, COMIC_EDGE_C_MAX, config.getStrength()));
                        // keep the poster colors only where the mask is set,
                        // the edge pixels fall to black (the ink)
                        Core.bitwise_and(poster, poster, comic, edges);
                    } finally {
                        edges.release();
                    }
                } finally {
                    gray.release();
                }
            } finally {
                poster.release();
            }
            Imgproc.resize(comic, dst, new Size(bgr.cols(), bgr.rows()),
                    0, 0, Imgproc.INTER_LINEAR);
        } finally {
            working.release();
            flat.release();
            flat2.release();
            comic.release();
        }
    }

    /**
     * Vintage: a mild desaturation over the grayscale copy pushed through a
     * warm film-curve LUT (per-channel gamma-style lifts, the table is
     * built in Java), the strength blends the look over the original.
     */
    private void applyVintage(Mat bgr, Mat dst, PhotoFilterConfig config) {
        Mat gray = new Mat();
        Mat grayBgr = new Mat();
        Mat desaturated = new Mat();
        Mat vintage = new Mat();
        try {
            Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY);
            Imgproc.cvtColor(gray, grayBgr, Imgproc.COLOR_GRAY2BGR);
            double desaturation = lerp(VINTAGE_DESATURATION_MIN,
                    VINTAGE_DESATURATION_MAX, config.getStrength());
            Core.addWeighted(bgr, 1.0 - desaturation, grayBgr, desaturation,
                    0, desaturated);
            Mat lut = buildLut8UC3(vintageCurveTable(VINTAGE_BLUE_GAMMA),
                    vintageCurveTable(VINTAGE_GREEN_GAMMA),
                    vintageCurveTable(VINTAGE_RED_GAMMA));
            try {
                Core.LUT(desaturated, lut, vintage);
            } finally {
                lut.release();
            }
            double alpha = lerp(VINTAGE_ALPHA_MIN, VINTAGE_ALPHA_MAX, config.getStrength());
            Core.addWeighted(vintage, alpha, bgr, 1.0 - alpha, 0, dst);
        } finally {
            gray.release();
            grayBgr.release();
            desaturated.release();
            vintage.release();
        }
    }

    /**
     * Warm film-curve gamma exponents per BGR channel (reds lifted, blues
     * compressed — the film look)
     */
    private static final double VINTAGE_BLUE_GAMMA = 1.12;
    private static final double VINTAGE_GREEN_GAMMA = 0.98;
    private static final double VINTAGE_RED_GAMMA = 0.85;

    /**
     * Motion: a horizontal motion blur — a 1/k row kernel convolved with
     * filter2D, the strength moves the kernel length (forced odd).
     */
    private void applyMotion(Mat bgr, Mat dst, PhotoFilterConfig config) {
        int kernelSize = toOdd(Math.round(lerp(MOTION_KERNEL_MIN,
                MOTION_KERNEL_MAX, config.getStrength())));
        Mat kernel = new Mat(1, kernelSize, CvType.CV_32FC1);
        try {
            float weight = 1.0f / kernelSize;
            float[] weights = new float[kernelSize];
            Arrays.fill(weights, weight);
            kernel.put(0, 0, weights);
            Imgproc.filter2D(bgr, dst, -1, kernel);
        } finally {
            kernel.release();
        }
    }

    /**
     * Tilt shift: a Gaussian-blurred copy blended with the sharp original
     * through a row-weight mask (1.0 in the sharp center band, linear ramps
     * to 0 toward the top/bottom edges). The mask is an 8U row vector
     * tiled by Core.repeat and merged to 3 channels, the blend runs as
     * scale-1/255 Core.multiply sums (dst = src*mask + blurred*(255-mask),
     * exact to one rounding step and free of full-image float planes — the
     * literal 32F mask blend would allocate ~6 float copies of a 12 MP
     * save input and OOM the save path).
     */
    private void applyTiltShift(Mat bgr, Mat dst, PhotoFilterConfig config) {
        Mat blurred = new Mat();
        Mat rowMask = new Mat();
        Mat mask = new Mat();
        Mat mask3 = new Mat();
        Mat maskInverse3 = new Mat();
        Mat sharpPart = new Mat();
        Mat blurPart = new Mat();
        try {
            double sigma = lerp(TILT_SHIFT_SIGMA_MIN, TILT_SHIFT_SIGMA_MAX,
                    config.getStrength());
            Imgproc.GaussianBlur(bgr, blurred, new Size(0, 0), sigma);
            int height = bgr.rows();
            int center = height / 2;
            int halfBand = Math.max(1, Math.round(height * TILT_SHIFT_BAND_FRACTION));
            int ramp = Math.max(1, Math.round(height * TILT_SHIFT_RAMP_FRACTION));
            int sharpStart = center - halfBand;
            int sharpEnd = center + halfBand;
            byte[] rowWeights = new byte[height];
            for (int y = 0; y < height; y++) {
                float weight;
                if (y >= sharpStart && y <= sharpEnd) {
                    weight = 1f;
                } else if (y < sharpStart) {
                    weight = Math.max(0f, (y - (sharpStart - ramp)) / (float) ramp);
                } else {
                    weight = Math.max(0f, ((sharpEnd + ramp) - y) / (float) ramp);
                }
                rowWeights[y] = (byte) Math.round(weight * 255);
            }
            rowMask.create(height, 1, CvType.CV_8UC1);
            rowMask.put(0, 0, rowWeights);
            Core.repeat(rowMask, 1, bgr.cols(), mask);
            Core.merge(Arrays.asList(mask, mask, mask), mask3);
            // absdiff against 255 is the per-pixel 255 - mask (mask <= 255)
            Core.absdiff(mask3, new Scalar(255, 255, 255), maskInverse3);
            Core.multiply(bgr, mask3, sharpPart, 1.0 / 255.0);
            Core.multiply(blurred, maskInverse3, blurPart, 1.0 / 255.0);
            Core.add(sharpPart, blurPart, dst);
        } finally {
            blurred.release();
            rowMask.release();
            mask.release();
            mask3.release();
            maskInverse3.release();
            sharpPart.release();
            blurPart.release();
        }
    }

    /**
     * Thermal: the grayscale image mapped through a false color palette —
     * JET at the subtle strengths, HOT in the middle, OCEAN at the top
     * (see {@link #thermalColormap}).
     */
    private void applyThermal(Mat bgr, Mat dst, PhotoFilterConfig config) {
        Mat gray = new Mat();
        try {
            Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY);
            Imgproc.applyColorMap(gray, dst, thermalColormap(config.getStrength()));
        } finally {
            gray.release();
        }
    }

    /**
     * False color palette by strength: the shipped OpenCV 5.1.0 bindings
     * carry COLORMAP_JET = 2, COLORMAP_HOT = 11 and COLORMAP_OCEAN = 5
     * (verified against the AAR's classes.jar with javap)
     */
    private static int thermalColormap(int strength) {
        if (strength <= THERMAL_JET_STRENGTH_MAX) {
            return Imgproc.COLORMAP_JET;
        }
        if (strength == THERMAL_HOT_STRENGTH) {
            return Imgproc.COLORMAP_HOT;
        }
        return Imgproc.COLORMAP_OCEAN;
    }

    /**
     * VHS: the red channel shifted right against the untouched cyan
     * channels (the tape chroma smear), scanline rows dimmed through an 8U
     * row mask and a capped gaussian grain blended in one saturating step.
     */
    private void applyVhs(Mat bgr, Mat dst, PhotoFilterConfig config) {
        int shiftPx = Math.max(1, Math.round(lerp(VHS_SHIFT_MIN, VHS_SHIFT_MAX,
                config.getStrength())));
        List<Mat> channels = new ArrayList<>(3);
        Mat redShifted = new Mat();
        Mat shifted = new Mat();
        Mat rowMask = new Mat();
        Mat mask = new Mat();
        Mat mask3 = new Mat();
        Mat scanlined = new Mat();
        Mat noiseSmall = new Mat();
        Mat noise = new Mat();
        try {
            Core.split(bgr, channels);
            // swap the red plane out of the list before the shift, so the
            // finally below owns exactly the three planes that go into the
            // merge (the replaced red copy keeps its own local reference)
            Mat red = channels.get(2);
            channels.set(2, redShifted);
            try {
                shiftChannelRight(red, redShifted, shiftPx);
            } finally {
                red.release();
            }
            Core.merge(channels, shifted);
            // scanline mask: alternating full/dimmed rows (the tape flicker)
            int height = bgr.rows();
            byte dimmedRow = (byte) Math.round(255 * VHS_SCANLINE_LEVEL);
            byte[] rowWeights = new byte[height];
            for (int y = 0; y < height; y++) {
                rowWeights[y] = (y % 2 == 0) ? (byte) 255 : dimmedRow;
            }
            rowMask.create(height, 1, CvType.CV_8UC1);
            rowMask.put(0, 0, rowWeights);
            Core.repeat(rowMask, 1, bgr.cols(), mask);
            Core.merge(Arrays.asList(mask, mask, mask), mask3);
            Core.multiply(shifted, mask3, scanlined, 1.0 / 255.0);
            // capped grain: gaussian noise around 128 at the capped size,
            // smoothed up to the source (the grain softens like on tape)
            int[] grainSize = cappedSize(bgr.cols(), bgr.rows(), VHS_GRAIN_MAX_DIM);
            noiseSmall.create(grainSize[1], grainSize[0], CvType.CV_8UC3);
            Core.randn(noiseSmall, 128.0, VHS_GRAIN_SIGMA);
            Imgproc.resize(noiseSmall, noise, new Size(bgr.cols(), bgr.rows()),
                    0, 0, Imgproc.INTER_LINEAR);
            double alpha = lerp(VHS_GRAIN_ALPHA_MIN, VHS_GRAIN_ALPHA_MAX,
                    config.getStrength());
            // dst = scanlined + alpha*(noise - 128): the -128 offset folds
            // into beta so the 8U saturation happens exactly once (noise
            // around 128 keeps the signed perturbation recoverable)
            Core.addWeighted(scanlined, 1.0, noise, alpha, -128.0 * alpha, dst);
        } finally {
            for (Mat channel : channels) {
                channel.release();
            }
            shifted.release();
            rowMask.release();
            mask.release();
            mask3.release();
            scanlined.release();
            noiseSmall.release();
            noise.release();
        }
    }

    /**
     * Anaglyph: the red channel shifted right against the cyan (the blue +
     * green average) shifted left, merged into the red/cyan 3D glasses
     * look through replicated borders (no black fringes at the edges).
     */
    private void applyAnaglyph(Mat bgr, Mat dst, PhotoFilterConfig config) {
        int shiftPx = Math.max(1, Math.round(lerp(ANAGLYPH_SHIFT_MIN,
                ANAGLYPH_SHIFT_MAX, config.getStrength())));
        Mat cyan = new Mat();
        Mat redShifted = new Mat();
        Mat cyanShifted = new Mat();
        List<Mat> channels = new ArrayList<>(3);
        try {
            Core.split(bgr, channels);
            Core.addWeighted(channels.get(0), 0.5, channels.get(1), 0.5, 0, cyan);
            shiftChannelRight(channels.get(2), redShifted, shiftPx);
            shiftChannelLeft(cyan, cyanShifted, shiftPx);
            Core.merge(Arrays.asList(cyanShifted, cyanShifted, redShifted), dst);
        } finally {
            for (Mat channel : channels) {
                channel.release();
            }
            cyan.release();
            redShifted.release();
            cyanShifted.release();
        }
    }

    /**
     * Dither: an ordered (Bayer matrix) threshold dithering — the grayscale
     * is compared against the 8x8 threshold grid tiled to the image size
     * (a nearest resize of the cell table, no per-pixel loop). Strengths
     * 1-3 use the plain 1-bit black/white Bayer grid, strengths 4-5 the
     * halftone-screen grid (the Bayer values modulated by a per-cell radial
     * dot ramp so the dots grow with darkness).
     */
    private void applyDither(Mat bgr, Mat dst, PhotoFilterConfig config) {
        Mat gray = new Mat();
        try {
            Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY);
            Mat thresholdGrid = new Mat();
            try {
                byte[] cellTable = config.getStrength() <= DITHER_BW_STRENGTH_MAX
                        ? bayerTable() : halftoneTable();
                Mat cells = new Mat(8, 8, CvType.CV_8UC1);
                try {
                    cells.put(0, 0, cellTable);
                    // tile the 8x8 cell matrix to the image size: repeat
                    // with ceil counts, then crop the overlap away. NEVER
                    // Imgproc.resize — that would SCALE the cell size (the
                    // giant-block dither bug), the cells must stay 8 px
                    int tilesY = (bgr.rows() + 7) / 8;
                    int tilesX = (bgr.cols() + 7) / 8;
                    Mat tiled = new Mat();
                    try {
                        Core.repeat(cells, tilesY, tilesX, tiled);
                        Mat cropped = tiled.rowRange(0, bgr.rows())
                                .colRange(0, bgr.cols());
                        try {
                            cropped.copyTo(thresholdGrid);
                        } finally {
                            // the range views share the tiled buffer,
                            // released before the owner (the repo's view
                            // discipline)
                            cropped.release();
                        }
                    } finally {
                        tiled.release();
                    }
                } finally {
                    cells.release();
                }
                Mat bits = new Mat();
                try {
                    Core.compare(gray, thresholdGrid, bits, Core.CMP_GT);
                    Imgproc.cvtColor(bits, dst, Imgproc.COLOR_GRAY2BGR);
                } finally {
                    bits.release();
                }
            } finally {
                thresholdGrid.release();
            }
        } finally {
            gray.release();
        }
    }

    /**
     * Fisheye: a barrel distortion remap — the source sample radius grows
     * with the squared normalized destination radius
     * (1 + k*(r/rMax)^2, no r division so the center never sees a NaN), the
     * maps are built at the reduced {@link #GEOMETRY_MAP_MAX_DIM} size with
     * a put row + repeat coordinate grid whose VALUES span the full-res
     * source domain (see {@link #buildCoordinateGrids}), resized up with
     * INTER_LINEAR and the remap reads replicated borders (no black
     * fringes).
     */
    private void applyFisheye(Mat bgr, Mat dst, PhotoFilterConfig config) {
        int[] mapSize = cappedSize(bgr.cols(), bgr.rows(), GEOMETRY_MAP_MAX_DIM);
        // the distortion domain is the FULL-RES source frame (the coarse
        // grid merely samples it), so the center and the corner radius are
        // full-res values
        double centerX = (bgr.cols() - 1) / 2.0;
        double centerY = (bgr.rows() - 1) / 2.0;
        double rMaxSq = centerX * centerX + centerY * centerY;
        double k = lerp(FISHEYE_K_MIN, FISHEYE_K_MAX, config.getStrength());
        Mat dx = new Mat();
        Mat dy = new Mat();
        Mat rSq = new Mat();
        Mat dySq = new Mat();
        Mat factor = new Mat();
        Mat mapX = new Mat();
        Mat mapY = new Mat();
        Mat mapXFull = new Mat();
        Mat mapYFull = new Mat();
        try {
            Mat[] grids = buildCoordinateGrids(mapSize[0], mapSize[1],
                    bgr.cols(), bgr.rows());
            try {
                Core.subtract(grids[0], new Scalar(centerX), dx);
                Core.subtract(grids[1], new Scalar(centerY), dy);
                Core.multiply(dx, dx, rSq);
                Core.multiply(dy, dy, dySq);
                Core.add(rSq, dySq, rSq);
                Core.divide(rSq, new Scalar(rMaxSq), factor);
                Core.multiply(factor, new Scalar(k), factor);
                Core.add(factor, new Scalar(1.0), factor);
                Core.multiply(dx, factor, mapX);
                Core.add(mapX, new Scalar(centerX), mapX);
                Core.multiply(dy, factor, mapY);
                Core.add(mapY, new Scalar(centerY), mapY);
            } finally {
                grids[0].release();
                grids[1].release();
            }
            Imgproc.resize(mapX, mapXFull, new Size(bgr.cols(), bgr.rows()),
                    0, 0, Imgproc.INTER_LINEAR);
            Imgproc.resize(mapY, mapYFull, new Size(bgr.cols(), bgr.rows()),
                    0, 0, Imgproc.INTER_LINEAR);
            Imgproc.remap(bgr, dst, mapXFull, mapYFull,
                    Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE);
        } finally {
            dx.release();
            dy.release();
            rSq.release();
            dySq.release();
            factor.release();
            mapX.release();
            mapY.release();
            mapXFull.release();
            mapYFull.release();
        }
    }

    /**
     * Kaleido: each output wedge mirrors ITS OWN source wedge (the source
     * angle reflects about every wedge mid-line, sourceTheta = 2*q*step -
     * theta with q = round(theta/step), the wedge index resolved by a 32S
     * round trip — pure element-wise Mat operations, no pixel loop), the
     * radius is kept, so every source angle stays in the output and the
     * mirrored content fills the whole frame. The maps are built at the
     * reduced {@link #GEOMETRY_MAP_MAX_DIM} size with the full-domain
     * coordinate grid (see {@link #buildCoordinateGrids}), resized up and
     * the remap reads replicated borders. Angles wrap naturally: any
     * sourceTheta outside [0, 2pi] is periodic for polarToCart.
     */
    private void applyKaleido(Mat bgr, Mat dst, PhotoFilterConfig config) {
        int[] mapSize = cappedSize(bgr.cols(), bgr.rows(), GEOMETRY_MAP_MAX_DIM);
        double centerX = (bgr.cols() - 1) / 2.0;
        double centerY = (bgr.rows() - 1) / 2.0;
        int mirrors = Math.max(2, Math.round(lerp(KALEIDO_MIRRORS_MIN,
                KALEIDO_MIRRORS_MAX, config.getStrength())));
        double step = 2.0 * Math.PI / mirrors;
        Mat dx = new Mat();
        Mat dy = new Mat();
        Mat mag = new Mat();
        Mat angle = new Mat();
        Mat wedge = new Mat();
        Mat wedgeIndex = new Mat();
        Mat sourceAngle = new Mat();
        Mat mapX = new Mat();
        Mat mapY = new Mat();
        Mat mapXFull = new Mat();
        Mat mapYFull = new Mat();
        try {
            Mat[] grids = buildCoordinateGrids(mapSize[0], mapSize[1],
                    bgr.cols(), bgr.rows());
            try {
                Core.subtract(grids[0], new Scalar(centerX), dx);
                Core.subtract(grids[1], new Scalar(centerY), dy);
            } finally {
                grids[0].release();
                grids[1].release();
            }
            Core.cartToPolar(dx, dy, mag, angle, false);
            // per-wedge mirror: q = round(theta/step) via the 32S round
            // trip (convertTo rounds to nearest), then reflect the angle
            // about the q*step line
            Core.divide(angle, new Scalar(step), wedge);
            wedge.convertTo(wedgeIndex, CvType.CV_32S);
            wedgeIndex.convertTo(wedge, CvType.CV_32F);
            Core.multiply(wedge, new Scalar(2.0 * step), wedge);
            Core.subtract(wedge, angle, sourceAngle);
            Core.polarToCart(mag, sourceAngle, mapX, mapY, false);
            Core.add(mapX, new Scalar(centerX), mapX);
            Core.add(mapY, new Scalar(centerY), mapY);
            Imgproc.resize(mapX, mapXFull, new Size(bgr.cols(), bgr.rows()),
                    0, 0, Imgproc.INTER_LINEAR);
            Imgproc.resize(mapY, mapYFull, new Size(bgr.cols(), bgr.rows()),
                    0, 0, Imgproc.INTER_LINEAR);
            Imgproc.remap(bgr, dst, mapXFull, mapYFull,
                    Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE);
        } finally {
            dx.release();
            dy.release();
            mag.release();
            angle.release();
            wedge.release();
            wedgeIndex.release();
            sourceAngle.release();
            mapX.release();
            mapY.release();
            mapXFull.release();
            mapYFull.release();
        }
    }

    /**
     * HDR tone: the ACES filmic curve through an 8U LUT on EVERY image —
     * the monotone curve keeps black at black and compresses the shoulder,
     * the strength moves the exposure pre-multiplier (Core.multiply on the
     * saturating 8U plane before the curve; the table itself is
     * exposure-free, built in Java — a 256-entry loop). A Drago tonemap
     * branch (CV_32FC3 [0,1] round trip behind a size gate) was DROPPED:
     * the on-device inversion was traced to the deleted 32F/8U round-trip
     * glue rather than the Drago algorithm itself; per the OpenCV source
     * the branch is provably exposure-invariant (its internal min/max
     * normalizations undo any input floor) and yields 0*inf=NaN at the
     * darkest pixel of any non-flat image, which alone disqualifies it for
     * 8-bit LDR input. The ACES path is the parity-safe default, revisit
     * Drago only if ever needed.
     */
    private void applyHdrTone(Mat bgr, Mat dst, PhotoFilterConfig config) {
        double exposure = lerp(HDR_EXPOSURE_MIN, HDR_EXPOSURE_MAX, config.getStrength());
        Mat exposed = new Mat();
        try {
            Core.multiply(bgr, new Scalar(exposure, exposure, exposure), exposed);
            Mat lut = buildLut8U(acesTable());
            try {
                Core.LUT(exposed, lut, dst);
            } finally {
                lut.release();
            }
        } finally {
            exposed.release();
        }
    }

    /**
     * Linear interpolation of a parameter between its strength-1 and
     * strength-5 values for the given strength (the supported
     * {@link PhotoFilterConfig} range)
     */
    private static float lerp(float min, float max, int strength) {
        float t = (float) (strength - PhotoFilterConfig.STRENGTH_MIN)
                / (PhotoFilterConfig.STRENGTH_MAX - PhotoFilterConfig.STRENGTH_MIN);
        return min + t * (max - min);
    }

    /**
     * Force the given kernel/block size to a positive odd value, OpenCV
     * requires a positive odd kernel size (the shared engine idiom)
     */
    private static int toOdd(int kernelSize) {
        int size = Math.max(1, kernelSize);
        if (size % 2 == 0) {
            size++;
        }
        return size;
    }

    /**
     * @return {width, height} of a working copy whose longest side is
     * capped at maxDim (the censor engine's capped-intermediate trick),
     * the input size unchanged when it already fits
     */
    private static int[] cappedSize(int width, int height, int maxDim) {
        int maxSide = Math.max(width, height);
        if (maxSide <= maxDim) {
            return new int[]{width, height};
        }
        double scale = (double) maxDim / maxSide;
        return new int[]{
                Math.max(1, (int) Math.round(width * scale)),
                Math.max(1, (int) Math.round(height * scale))
        };
    }

    /**
     * 8UC1 LUT Mat of a full 256-entry table (the caller releases it)
     */
    private static Mat buildLut8U(byte[] table) {
        Mat lut = new Mat(1, 256, CvType.CV_8UC1);
        lut.put(0, 0, table);
        return lut;
    }

    /**
     * 8UC3 LUT Mat from the three per-channel tables in BGR order (the
     * caller releases it)
     */
    private static Mat buildLut8UC3(byte[] blue, byte[] green, byte[] red) {
        byte[] interleaved = new byte[768];
        for (int v = 0; v < 256; v++) {
            interleaved[3 * v] = blue[v];
            interleaved[3 * v + 1] = green[v];
            interleaved[3 * v + 2] = red[v];
        }
        Mat lut = new Mat(1, 256, CvType.CV_8UC3);
        lut.put(0, 0, interleaved);
        return lut;
    }

    /**
     * @return the Noir S-curve contrast table (a cosine smoothstep, the
     * midtones are pushed apart while 0 and 255 stay fixed)
     */
    private static byte[] noirSCurveTable() {
        byte[] table = new byte[256];
        for (int v = 0; v < 256; v++) {
            double curved = 0.5 - 0.5 * Math.cos(Math.PI * v / 255.0);
            table[v] = (byte) Math.round(255.0 * curved);
        }
        return table;
    }

    /**
     * @param levels the per-channel quantization levels (>= 2)
     * @return the posterize quantization table for the given level count
     */
    private static byte[] posterizeTable(int levels) {
        double stepSize = 255.0 / (levels - 1);
        byte[] table = new byte[256];
        for (int v = 0; v < 256; v++) {
            table[v] = (byte) Math.round(Math.round(v / stepSize) * stepSize);
        }
        return table;
    }

    /**
     * @param gain the clamped white-balance gain of one channel
     * @return the per-channel gain LUT table
     */
    private static byte[] gainTable(double gain) {
        byte[] table = new byte[256];
        for (int v = 0; v < 256; v++) {
            table[v] = (byte) Math.round(v * gain);
        }
        return table;
    }

    /**
     * @param gamma the clamped gamma correction (dst = (src/255)^(1/gamma),
     *              gamma > 1 brightens)
     * @return the gamma correction LUT table
     */
    private static byte[] gammaTable(double gamma) {
        byte[] table = new byte[256];
        for (int v = 0; v < 256; v++) {
            double corrected = Math.pow(v / 255.0, 1.0 / gamma);
            table[v] = (byte) Math.round(255.0 * corrected);
        }
        return table;
    }

    /**
     * @param gammaExponent the warm film-curve exponent of one channel
     * @return the vintage film-curve LUT table of that channel
     */
    private static byte[] vintageCurveTable(double gammaExponent) {
        byte[] table = new byte[256];
        for (int v = 0; v < 256; v++) {
            double curved = Math.pow(v / 255.0, gammaExponent);
            table[v] = (byte) Math.round(255.0 * curved);
        }
        return table;
    }

    /**
     * @return the ACES filmic tone curve table
     * (f(x) = (x*(2.51x + 0.03)) / (x*(2.43x + 0.27) + 0.14) on the
     * normalized input): black maps to black and white compresses on the
     * filmic shoulder (x=1 maps to ≈0.894, ≈228/255 — never clipped to a
     * flat white)
     */
    private static byte[] acesTable() {
        byte[] table = new byte[256];
        for (int v = 0; v < 256; v++) {
            double x = v / 255.0;
            double mapped = (x * (2.51 * x + 0.03))
                    / (x * (2.43 * x + 0.27) + 0.14);
            table[v] = (byte) Math.round(255.0 * Math.max(0.0, Math.min(1.0, mapped)));
        }
        return table;
    }

    /**
     * @return the 8x8 ordered-dither Bayer cell thresholds
     * ((rank + 0.5) * 255/64, row-major 8x8 = 64 entries), built once per
     * call from the classic rank matrix
     */
    private static byte[] bayerTable() {
        int[] ranks = {
                0, 32, 8, 40, 2, 34, 10, 42,
                48, 16, 56, 24, 50, 18, 58, 26,
                12, 44, 4, 36, 14, 46, 6, 38,
                60, 28, 52, 20, 62, 30, 54, 22,
                3, 35, 11, 43, 1, 33, 9, 41,
                51, 19, 59, 27, 49, 17, 57, 25,
                15, 47, 7, 39, 13, 45, 5, 37,
                63, 31, 55, 23, 61, 29, 53, 21
        };
        byte[] table = new byte[64];
        for (int i = 0; i < 64; i++) {
            table[i] = (byte) Math.round((ranks[i] + 0.5) * 255.0 / 64.0);
        }
        return table;
    }

    /**
     * @return the halftone-screen cell thresholds: the Bayer ranks blended
     * 50/50 with a per-cell radial dot ramp (the threshold dips at the cell
     * center so the white dots grow with darkness — the dot-size-modulated
     * screen of the higher dither strengths)
     */
    private static byte[] halftoneTable() {
        byte[] bayer = bayerTable();
        byte[] table = new byte[64];
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                double dx = (x - 3.5) / 3.5;
                double dy = (y - 3.5) / 3.5;
                double dist = Math.min(1.0, Math.sqrt(dx * dx + dy * dy) / Math.sqrt(2.0));
                double radial = 255.0 * Math.pow(dist, 1.5);
                int i = 8 * y + x;
                double threshold = 0.5 * ((bayer[i] & 0xFF) + radial);
                table[i] = (byte) Math.round(threshold);
            }
        }
        return table;
    }

    /**
     * Shift the single-channel plane RIGHT by px pixels, the left border is
     * replicated (copyMakeBorder + colRange crop, no black fringes).
     */
    private static void shiftChannelRight(Mat src, Mat dst, int px) {
        Mat padded = new Mat();
        Mat view = null;
        try {
            Core.copyMakeBorder(src, padded, 0, 0, px, px, Core.BORDER_REPLICATE);
            view = padded.colRange(0, src.cols());
            view.copyTo(dst);
        } finally {
            if (view != null) {
                // the view shares the padded buffer, released before the
                // owner (the repo's row/submat view discipline)
                view.release();
            }
            padded.release();
        }
    }

    /**
     * Shift the single-channel plane LEFT by px pixels, the right border is
     * replicated (copyMakeBorder + colRange crop, no black fringes).
     */
    private static void shiftChannelLeft(Mat src, Mat dst, int px) {
        Mat padded = new Mat();
        Mat view = null;
        try {
            Core.copyMakeBorder(src, padded, 0, 0, px, px, Core.BORDER_REPLICATE);
            view = padded.colRange(2 * px, 2 * px + src.cols());
            view.copyTo(dst);
        } finally {
            if (view != null) {
                view.release();
            }
            padded.release();
        }
    }

    /**
     * Destination-coordinate grid pair {gridX, gridY} (CV_32FC1, each
     * reducedWidth x reducedHeight) built from one put row/column +
     * Core.repeat — the remap map base of the geometry filters, no
     * per-pixel Java loop. The grid VALUES already span the FULL-RES
     * source domain (x = i * (fullWidth-1)/(reducedWidth-1)): the coarse
     * maps are resized up with INTER_LINEAR and the linear interpolation
     * of VALUES keeps every map entry a valid source coordinate. A grid
     * whose values live in the reduced domain would sample the source only
     * in its top-left reduced region after the resize (the blank-frame
     * geometry bug class). The caller owns and releases both Mats.
     */
    private static Mat[] buildCoordinateGrids(int reducedWidth, int reducedHeight,
                                              int fullWidth, int fullHeight) {
        double stepX = reducedWidth > 1
                ? (double) (fullWidth - 1) / (reducedWidth - 1) : 0.0;
        double stepY = reducedHeight > 1
                ? (double) (fullHeight - 1) / (reducedHeight - 1) : 0.0;
        Mat rowX = new Mat(1, reducedWidth, CvType.CV_32FC1);
        Mat colY = new Mat(reducedHeight, 1, CvType.CV_32FC1);
        Mat gridX = new Mat(reducedHeight, reducedWidth, CvType.CV_32FC1);
        Mat gridY = new Mat(reducedHeight, reducedWidth, CvType.CV_32FC1);
        try {
            float[] xs = new float[reducedWidth];
            for (int x = 0; x < reducedWidth; x++) {
                xs[x] = (float) (x * stepX);
            }
            float[] ys = new float[reducedHeight];
            for (int y = 0; y < reducedHeight; y++) {
                ys[y] = (float) (y * stepY);
            }
            rowX.put(0, 0, xs);
            colY.put(0, 0, ys);
            Core.repeat(rowX, reducedHeight, 1, gridX);
            Core.repeat(colY, 1, reducedWidth, gridY);
        } catch (RuntimeException | Error e) {
            gridX.release();
            gridY.release();
            throw e;
        } finally {
            rowX.release();
            colY.release();
        }
        return new Mat[]{gridX, gridY};
    }
}
