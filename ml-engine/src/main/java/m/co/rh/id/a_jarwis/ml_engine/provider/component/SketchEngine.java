package m.co.rh.id.a_jarwis.ml_engine.provider.component;

import android.graphics.Bitmap;

import org.opencv.android.Utils;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.dnn.Dnn;
import org.opencv.dnn.Net;
import org.opencv.imgproc.Imgproc;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import m.co.rh.id.a_jarwis.ml_engine.model.CancelledCheck;
import m.co.rh.id.a_jarwis.ml_engine.model.PipelineCancelledException;
import m.co.rh.id.a_jarwis.ml_engine.model.SketchRenderParams;
import m.co.rh.id.a_jarwis.ml_engine.model.SketchStyle;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.MLEngineInstance.ModelType;
import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.aprovider.Provider;
import m.co.rh.id.aprovider.ProviderValue;

/**
 * Sketch engine of the DexiNed dense hedged edge detection model (upstream
 * https://github.com/xavysp/DexiNed, MIT, Copyright 2019 Xavier Soria Poma;
 * the ONNX export is the OpenCV distribution
 * https://huggingface.co/opencv/edge_detection_dexined, see the
 * {@link ModelType#SKETCH_EDGE_DETECTION} javadoc for the licence chain and
 * the pinned download). Two-stage public surface:
 * <ul>
 * <li>{@link #detect(Bitmap, CancelledCheck)} — the neural stage, one
 * 512x512 forward returning the SOFT edge-strength map (an 8U 0..255
 * continuum at the input dimensions); and</li>
 * <li>{@link #render(Bitmap, SketchStyle, SketchRenderParams, Bitmap)} —
 * the pure post-processing stage, a fully data-driven 40-preset pipeline
 * (see {@link SketchStyle}) that thresholds/curves/shades the soft map into
 * the finished drawing. It runs no model at all, so a preset re-render is
 * cheap and the preview sliders iterate without touching the net.</li>
 * </ul>
 * THE NET IS PARSED PER DETECT CALL, inside the method body, and never
 * cached — opencv/opencv#32197: on the Android AAR builds a {@link Net}
 * parsed inside a CONSTRUCTOR (or held on an instance field parsed there)
 * fails its first forward at the convInferShape weight-shape assertion for
 * this quantized graph (the RUNG-H minimal repro in SketchProcessorTest,
 * zero production classes involved), while the byte-identical parse
 * executed in a METHOD BODY always succeeds (the MICRO-IE replica and the
 * RUNG-E/G2 evidence). The ~1s parse per detect call is the accepted cost;
 * the per-call Net instance is dropped at return and its finalizer
 * reclaims the native net plus the retained dnn workspace.
 * <p>
 * The detect processing is a heavy native operation, callers are expected
 * to run it serialized (e.g. on a single background executor); the render
 * is CPU-only OpenCV with no shared state, but callers should run it on the
 * same executor as detect so preview and detect never interleave.
 */
public class SketchEngine {

    private static final String TAG = "SketchEngine";

    /**
     * The fixed model input resolution, the official demo feeds an aspect
     * distorting 512x512 resize (no letterbox padding)
     */
    private static final int MODEL_INPUT_SIZE = 512;
    /**
     * BGR scalar mean of the official demo preprocessing, subtracted by
     * blobFromImage (swapRB stays false — the input is converted to BGR
     * first, so the mean is in the model's BGR channel order)
     */
    private static final Scalar MEAN_BGR = new Scalar(103.5, 116.2, 123.6);
    /**
     * Flat-map guard threshold of the min-max normalization: a fused map
     * whose sigmoid value span is below this carries no usable edge signal
     * (a uniform input), it is written as an all-zero map (no edges)
     * instead of an undefined divide-by-(max-min) stretch (the
     * SubjectSegProcessor/DepthProcessor flat-guard convention)
     */
    private static final double FLAT_MAP_EPSILON = 1e-6;

    /**
     * Upper bound of the line dilate radius (0..3), thinner lines come from
     * a higher threshold, never from an erode
     */
    private static final int MAX_LINE_WEIGHT = 3;
    /**
     * The model-resolution anchor the px-denominated periods are derived
     * from: the preview/save renders scale their dilate kernels, texture
     * periods and blur radii by min(outputW, outputH) / 512 so the same
     * parameters are geometrically identical at every output size
     */
    private static final float MODEL_ANCHOR_SIZE = 512.0f;
    /**
     * Gamma values within this epsilon of 1.0 skip the LUT (the identity
     * curve)
     */
    private static final double GAMMA_EPSILON = 1e-3;
    /**
     * Ink fraction of the second (wider) outline layer of the double
     * outline preset: a lighter halo under the solid primary line
     */
    private static final double SECOND_OUTLINE_INK = 0.55;
    /**
     * Radius of the soft ink-glow halo (the neon presets), as a fraction of
     * the output min dimension
     */
    private static final float GLOW_RADIUS_SCALE = 0.02f;
    /**
     * Peak of the paper-grain speckle added to the ink coverage, as a
     * fraction of the grain intensity (keeps the pencil grain subtle)
     */
    private static final float GRAIN_SPECKLE_FRACTION = 0.12f;
    /**
     * Fixed bilateral filter diameter of the source-combining modes: a
     * dimension-relative diameter is a NO-GO here (the OpenCV bilateral
     * cost grows with the neighborhood squared, a 4096 render would take
     * minutes), so the smoothing is subtly finer at save resolution than at
     * preview resolution — accepted
     */
    private static final int BILATERAL_DIAMETER = 7;
    private static final double BILATERAL_SIGMA_COLOR = 40.0;
    private static final double BILATERAL_SIGMA_SPACE = 7.0;
    /**
     * Posterize levels of the source-combining modes (the comic panel is
     * the flatter variant)
     */
    private static final int POSTERIZE_LEVELS_COLOR_PENCIL = 12;
    private static final int POSTERIZE_LEVELS_COMIC = 6;
    /**
     * How strongly the DODGE_SHADING modes darken along the soft map
     * contours after the dodge blend: the neural lines must stay
     * load-bearing — a dodge-only result would duplicate the existing
     * classical sketch filter
     */
    private static final double DODGE_CONTOUR_DARKEN = -0.5;
    /**
     * Contrast halving of the FADED source mode: out = 128 + (v - 128) / 2
     */
    private static final double FADED_CONTRAST_HALF = 0.5;
    /**
     * Seeded randomness of the generated textures: java.util.Random with
     * fixed constants keeps the renders deterministic (identical preview
     * and save results, no re-render flicker)
     */
    private static final long SEED_PAPER_GRAIN = 20240901L;
    private static final long SEED_STIPPLE = 20240902L;
    private static final long SEED_WATER_PAPER = 20240903L;

    private final ILogger mLogger;
    private final ProviderValue<MLEngineInstance> mMLEngine;

    public SketchEngine(Provider provider) {
        mLogger = provider.get(ILogger.class);
        mMLEngine = provider.lazyGet(MLEngineInstance.class);
    }

    /**
     * Check whether the DexiNed edge detection model is downloaded and
     * usable, so the sketch flow can prompt the model download before the
     * editor opens.
     *
     * @return true when the sketch edge detection model file is already
     * downloaded
     */
    public boolean isSketchAvailable() {
        return mMLEngine.get().isModelAvailable(ModelType.SKETCH_EDGE_DETECTION);
    }

    /**
     * Opaque model id of the sketch edge detection model, used to key
     * download requests through ModelDownloadDialog/ModelDownloadWorker
     * (the engines are the only model id producers).
     *
     * @return the opaque model id of the sketch edge detection model
     */
    public String sketchModelId() {
        return ModelType.SKETCH_EDGE_DETECTION.getId();
    }

    /**
     * Detect the soft edge-strength map of the given bitmap: one 512x512
     * DexiNed forward (all side outputs read, the LAST side output fused —
     * the official demo semantics), sigmoided, normalized to a 0..255
     * continuum and resized back to the input dimensions.
     * <p>
     * THE NET IS PARSED IN THIS METHOD BODY, EVERY CALL, and never cached:
     * opencv/opencv#32197 — on the Android AAR builds a Net parsed inside
     * a constructor (or held on an instance field parsed there) fails its
     * first forward at the convInferShape weight-shape assertion for this
     * quantized graph, while the byte-identical parse in a method body
     * always succeeds (the RUNG-H/MICRO-IE/RUNG-E/G2 bisect evidence in
     * SketchProcessorTest/DnnMinimalReproTest). The ~1s parse per call is
     * the accepted cost of the only proven-green shape; the per-call Net
     * instance is dropped at return and its finalizer reclaims the native
     * net plus the retained dnn workspace.
     * <p>
     * The processing is a heavy native operation, callers are expected to
     * run it serialized (e.g. on a single background executor).
     *
     * @param input bitmap to be processed, never recycled by this method
     * @param cancelled abort hook, checked immediately before the native
     * forward so a dead consumer can stop the pipeline (a cancellation
     * throws PipelineCancelledException — the silent-abort contract)
     * @return the soft edge-strength map as a grayscale ARGB_8888 bitmap
     * (255 = strong edge), matching the input dimensions, the caller owns
     * it; feed it to {@link #render(Bitmap, SketchStyle, SketchRenderParams,
     * Bitmap)}
     */
    public Bitmap detect(Bitmap input, CancelledCheck cancelled) {
        File modelFile = mMLEngine.get().requireModelFile(
                ModelType.SKETCH_EDGE_DETECTION);
        Net net = Dnn.readNetFromONNX(modelFile.getAbsolutePath());
        Mat rgba = null;
        Mat bgr = null;
        Mat blob = null;
        Mat fused = null;
        try {
            if (net.empty()) {
                // readNetFromONNX does not reliably throw on an unparseable
                // graph, an empty net is its silent failure form
                throw new IllegalStateException("Failed to load "
                        + modelFile.getName()
                        + " with the default DNN engine");
            }
            rgba = new Mat();
            Utils.bitmapToMat(input, rgba);
            int width = rgba.cols();
            int height = rgba.rows();
            bgr = new Mat();
            Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR);
            rgba.release();
            rgba = null;
            // the official demo preprocessing: fixed 512x512, BGR scalar
            // means, no swapRB, no crop
            blob = Dnn.blobFromImage(bgr, 1.0,
                    new Size(MODEL_INPUT_SIZE, MODEL_INPUT_SIZE),
                    MEAN_BGR, false, false);
            bgr.release();
            bgr = null;
            mLogger.d(TAG, "preProcess_mat:" + blob);
            // the cancel checkpoint fires immediately before the native
            // forward (the finally below releases every Mat)
            if (cancelled.isCancelled()) {
                throw new PipelineCancelledException(
                        "Sketch edge detection aborted: the consumer is"
                                + " cancelled");
            }
            List<Mat> outputs = new ArrayList<>();
            try {
                net.setInput(blob);
                net.forward(outputs);
                if (outputs.isEmpty()) {
                    throw new IllegalStateException(
                            "DexiNed forward produced no output blobs");
                }
                Mat lastOutput = outputs.get(outputs.size() - 1);
                mLogger.d(TAG, "forward output blobs:" + outputs.size()
                        + ", fused " + sizesText(lastOutput));
                // the FUSED map = the LAST unconnected output ('block_cat',
                // the official demo semantics); the min-max runs through a
                // 2-D reshape view (the reshape shares the blob memory, the
                // normalized map is freshly allocated)
                Mat fusedView = lastOutput.dims() == 4
                        ? lastOutput.reshape(1, lastOutput.size(2))
                        : lastOutput;
                fused = toStrengthMapFromLogits(fusedView);
            } finally {
                // every forward output is released on every path
                for (Mat output : outputs) {
                    output.release();
                }
                outputs.clear();
            }
            Imgproc.resize(fused, fused, new Size(width, height),
                    0, 0, Imgproc.INTER_LINEAR);
            Bitmap bitmap = Bitmap.createBitmap(width, height,
                    Bitmap.Config.ARGB_8888);
            Utils.matToBitmap(fused, bitmap);
            return bitmap;
        } finally {
            // every Mat is released on every path: an inference failing
            // with a native "Insufficient memory" CvException must not
            // leak the input image, the input blob or the forward outputs.
            // The Net has no release binding (the NetProcessor
            // convention): the per-call instance is dropped here and its
            // finalizer reclaims the native net
            if (rgba != null) {
                rgba.release();
            }
            if (bgr != null) {
                bgr.release();
            }
            if (blob != null) {
                blob.release();
            }
            if (fused != null) {
                fused.release();
            }
        }
    }

    /**
     * Render a finished sketch from a soft edge-strength map with the given
     * preset, the pure post-processing stage: no model is involved, this is
     * a CPU-only OpenCV pipeline (LUT curves, threshold, morphology,
     * textures, source blending) that is deterministic in its seeded
     * texture randomness — identical parameters render an identical result
     * at any time and at any output size (the px-denominated texture
     * periods and blur radii are computed relative to the requested
     * dimensions).
     * <p>
     * Pipeline order: gamma curve on the 8U map → texture density taken
     * from the SOFT pre-threshold map (the screens follow edge strength, a
     * binary mask would band) → binary line layer (threshold + dilate by
     * the line weight) → per-family composition (pencil shading curve,
     * double outline, ink glow, edge-masked screens) → source-combining
     * modes (bilateral + posterize + dodge blending, intermediates kept
     * 8U) → invert. Every Mat is released on every path.
     *
     * @param edgeMap8U soft edge-strength map as produced by
     *                  {@link #detect(Bitmap, CancelledCheck)} (grayscale,
     *                  0..255 continuum), never recycled by this method;
     *                  resized to the requested output dimensions when
     *                  needed
     * @param style     the preset to render (from
     *                  {@link SketchStyle#presets()})
     * @param params    the per-render parameters (output dimensions plus
     *                  the optional preset overrides)
     * @param sourcePhoto the original photo, REQUIRED when
     *                  {@link SketchStyle#usesSource()} is true and ignored
     *                  otherwise (never recycled by this method)
     * @return the finished sketch (ARGB_8888) at the requested output
     * dimensions, the caller owns it
     * @throws IllegalArgumentException on a null/recycled map, a null
     *         style/params, out-of-range output dimensions, or a missing
     *         source photo for a style that uses one
     */
    public Bitmap render(Bitmap edgeMap8U, SketchStyle style,
                         SketchRenderParams params, Bitmap sourcePhoto) {
        if (edgeMap8U == null || edgeMap8U.isRecycled()
                || edgeMap8U.getWidth() <= 0 || edgeMap8U.getHeight() <= 0) {
            throw new IllegalArgumentException(
                    "edgeMap8U must be a non-empty, non-recycled bitmap");
        }
        if (style == null || params == null) {
            throw new IllegalArgumentException(
                    "style and params must not be null");
        }
        int width = params.getOutputWidth();
        int height = params.getOutputHeight();
        if (style.usesSource()
                && (sourcePhoto == null || sourcePhoto.isRecycled())) {
            throw new IllegalArgumentException("Sketch style "
                    + style.getKey() + " uses the source photo,"
                    + " sourcePhoto must not be null");
        }
        int threshold = clamp(resolve(params.getThresholdOverride(),
                style.getThreshold()), 0, 255);
        int lineWeight = clamp(resolve(params.getLineWeightOverride(),
                style.getLineWeight()), 0, MAX_LINE_WEIGHT);
        boolean invert = params.getInvertOverride() != null
                ? params.getInvertOverride()
                : style.isDefaultInvert();
        float anchor = Math.min(width, height) / MODEL_ANCHOR_SIZE;

        Mat softMap = null;
        Mat lineMask = null;
        Mat screenDensity = null;
        Mat grain = null;
        Mat coverage = null;
        Mat result = null;
        try {
            softMap = new Mat();
            Utils.bitmapToMat(edgeMap8U, softMap);
            if (softMap.channels() > 1) {
                Mat gray = new Mat();
                Imgproc.cvtColor(softMap, gray, Imgproc.COLOR_RGBA2GRAY);
                softMap.release();
                softMap = gray;
            }
            if (softMap.cols() != width || softMap.rows() != height) {
                Imgproc.resize(softMap, softMap, new Size(width, height),
                        0, 0, Imgproc.INTER_LINEAR);
            }
            // the gamma curve runs FIRST (a LUT), every consumer below
            // reads the curved map
            softMap = applyGamma(softMap, style.getGamma());

            lineMask = buildLineLayer(softMap, style, threshold, lineWeight,
                    anchor);
            if (style.getTexture() == SketchStyle.Texture.PAPER_GRAIN
                    && style.getTextureIntensity() > 0f) {
                // the paper grain is a whole-paper speckle, not an
                // edge-masked screen: it adds to the ink coverage after the
                // family composition
                grain = seededNoise(width, height, SEED_PAPER_GRAIN);
            } else if (style.getTexture() != SketchStyle.Texture.NONE
                    && style.getTextureIntensity() > 0f) {
                screenDensity = buildScreenDensity(style, softMap,
                        width, height, anchor);
            }

            if (style.usesSource()) {
                // the source-combining presets (the SOURCE family plus the
                // DODGE_SHADING pencils) build their own base layer from
                // the photo; the optional overlays above are all unset for
                // the shipped presets of this path
                result = composeSource(style, sourcePhoto, softMap,
                        lineMask, width, height, anchor);
            } else {
                switch (style.getFamily()) {
                    case PENCIL:
                        // the pencil shading is a continuous coverage curve
                        // (NO binary threshold), the line layer folds in
                        // after
                        coverage = pencilCoverage(softMap, style);
                        break;
                    case TEXTURE:
                        // the edge-masked screen IS the ink coverage, the
                        // line layer folds in after (the canvas/water
                        // presets)
                        coverage = screenDensity;
                        screenDensity = null;
                        break;
                    default:
                        // LINE_ART / DUOTONE / INK_COLORS: the binary line
                        // layer is the ink coverage
                        coverage = lineMask;
                        lineMask = null;
                        break;
                }
            }
            if (result == null) {
                if (coverage == null) {
                    // degenerate configuration (e.g. a screen preset with
                    // intensity 0): blank paper
                    coverage = Mat.zeros(height, width, CvType.CV_8UC1);
                }
                if (screenDensity != null) {
                    Core.max(coverage, screenDensity, coverage);
                }
                if (lineMask != null) {
                    Core.max(coverage, lineMask, coverage);
                }
                if (style.getGlowStrength() > 0f) {
                    addGlow(coverage, softMap, style.getGlowStrength(),
                            width, height);
                }
                if (grain != null) {
                    addGrain(coverage, grain, style.getTextureIntensity());
                }
                result = colorize(coverage, style);
            }
            if (invert) {
                Core.bitwise_not(result, result);
            }
            Bitmap bitmap = Bitmap.createBitmap(width, height,
                    Bitmap.Config.ARGB_8888);
            Utils.matToBitmap(result, bitmap);
            return bitmap;
        } finally {
            // every Mat is released on every path, the render must not
            // leak native memory across the preview slider iterations
            if (softMap != null) {
                softMap.release();
            }
            if (lineMask != null) {
                lineMask.release();
            }
            if (screenDensity != null) {
                screenDensity.release();
            }
            if (grain != null) {
                grain.release();
            }
            if (coverage != null) {
                coverage.release();
            }
            if (result != null) {
                result.release();
            }
        }
    }

    /**
     * Build the binary line layer of the preset: the primary threshold
     * mask (dilated by the line weight) plus the lighter secondary mask of
     * a double-outline preset, composited with a max (the widest of the
     * two wins per pixel, the secondary at a fraction of the ink so it
     * renders as a lighter halo).
     *
     * @return the line mask (CV_8U, 0..255 ink coverage), or null when the
     * preset has no line layer (threshold 0 and no double outline)
     */
    private static Mat buildLineLayer(Mat softMap, SketchStyle style,
                                      int threshold, int lineWeight,
                                      float anchor) {
        Mat primary = thresholdLayer(softMap, threshold, lineWeight, anchor);
        if (!style.isDoubleOutline()) {
            return primary;
        }
        Mat secondary = thresholdLayer(softMap,
                style.getDoubleOutlineThreshold(),
                style.getDoubleOutlineWeight(), anchor);
        if (secondary == null) {
            return primary;
        }
        Mat dimmed = new Mat();
        try {
            byte[] dimTable = new byte[256];
            for (int v = 0; v < 256; v++) {
                dimTable[v] = (byte) Math.round(v * SECOND_OUTLINE_INK);
            }
            Core.LUT(secondary, lutMat(dimTable), dimmed);
        } finally {
            secondary.release();
        }
        if (primary == null) {
            return dimmed;
        }
        Core.max(primary, dimmed, primary);
        dimmed.release();
        return primary;
    }

    /**
     * One thresholded line layer: a LUT threshold of the soft map ("map
     * &gt;= threshold rendered dark") followed by the ellipse-kernel dilate
     * of the line weight (the kernel size scales with the output
     * dimensions, so preview and save lines thicken identically).
     *
     * @return the mask, or null for a threshold &lt; 1 (no line layer)
     */
    private static Mat thresholdLayer(Mat softMap, int threshold,
                                      int lineWeight, float anchor) {
        if (threshold < 1) {
            return null;
        }
        Mat mask = new Mat();
        Core.LUT(softMap, lutMat(thresholdTable(threshold)), mask);
        if (lineWeight > 0) {
            int radius = Math.max(1, Math.round(lineWeight * anchor));
            int size = 2 * radius + 1;
            Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE,
                    new Size(size, size));
            try {
                Imgproc.dilate(mask, mask, kernel);
            } finally {
                kernel.release();
            }
        }
        return mask;
    }

    /**
     * Edge-masked contour screen of the TEXTURE family: the generated
     * pattern's intensity is driven by the SOFT pre-threshold map
     * (pattern x map x intensity / 255), so hatch/dot density follows the
     * edge strength instead of banding on a binary mask. The stipple is
     * the seeded-stochastic variant (dots appear where the seeded uniform
     * noise falls under the scaled map), the water paper is a soft blotch
     * field (coarse seeded value noise, linearly upscaled).
     *
     * @return the screen density in 0..255 ink coverage, never null
     */
    private static Mat buildScreenDensity(SketchStyle style, Mat softMap,
                                          int width, int height,
                                          float anchor) {
        float intensity = style.getTextureIntensity();
        if (style.getTexture() == SketchStyle.Texture.STIPPLE) {
            Mat noise = seededNoise(width, height, SEED_STIPPLE);
            Mat scaled = new Mat();
            Mat density = new Mat();
            try {
                // dot density proportional to the soft map: a dot shows
                // where its seeded noise value falls under the scaled map
                Core.multiply(softMap, Scalar.all(intensity), scaled);
                Core.compare(noise, scaled, density, Core.CMP_LT);
            } finally {
                noise.release();
                scaled.release();
            }
            return density;
        }
        Mat pattern = buildTexturePattern(style.getTexture(), width, height,
                anchor);
        Mat density = new Mat();
        try {
            Core.multiply(pattern, softMap, density, intensity / 255.0);
        } finally {
            pattern.release();
        }
        return density;
    }

    /**
     * Generate the deterministic texture pattern of the given type at the
     * render dimensions (0..255 pattern intensity, 255 = full ink). The
     * periods are px-denominated at the model anchor and scale with the
     * output size, so preview and save weave the same pattern.
     *
     * @return the pattern Mat (CV_8UC1), never null for a caller-valid
     * texture (the paper grain is handled separately as coverage speckle)
     */
    private static Mat buildTexturePattern(SketchStyle.Texture texture,
                                           int width, int height,
                                           float anchor) {
        switch (texture) {
            case CANVAS:
                // the weave period stays a multiple of 4 so the stripe
                // pattern tiles cleanly
                int weavePeriod = 4 * Math.max(1,
                        Math.round(4 * anchor));
                return tiledPattern(width, height, weavePeriod,
                        weaveTile(weavePeriod));
            case HATCH45:
                // the fine hatch spacing of the engraving screen
                int hatchPeriod = texturePeriod(anchor, 6f, 3);
                return tiledPattern(width, height, hatchPeriod,
                        hatchTile(hatchPeriod,
                                Math.max(1, hatchPeriod / 4), false));
            case CROSSHATCH:
                int crossPeriod = texturePeriod(anchor, 8f, 6);
                return tiledPattern(width, height, crossPeriod,
                        hatchTile(crossPeriod,
                                Math.max(1, crossPeriod / 3), true));
            case HALFTONE_DOTS:
                int dotsPeriod = texturePeriod(anchor, 10f, 4);
                return tiledPattern(width, height, dotsPeriod,
                        dotsTile(dotsPeriod));
            case WATER_PAPER:
                // coarse seeded block noise linearly upscaled into a soft
                // blotch field
                int blockPeriod = texturePeriod(anchor, 48f, 8);
                int blocksW = Math.max(2,
                        (int) Math.ceil(width / (double) blockPeriod));
                int blocksH = Math.max(2,
                        (int) Math.ceil(height / (double) blockPeriod));
                Mat blocks = seededNoise(blocksW, blocksH, SEED_WATER_PAPER);
                Mat blotch = new Mat();
                try {
                    Imgproc.resize(blocks, blotch, new Size(width, height),
                            0, 0, Imgproc.INTER_LINEAR);
                } finally {
                    blocks.release();
                }
                return blotch;
            default:
                throw new IllegalArgumentException(
                        "Texture not renderable as a screen: " + texture);
        }
    }

    /**
     * Tile a generated period tile across the render dimensions (the
     * repeat canvas is cropped back to the exact size).
     */
    private static Mat tiledPattern(int width, int height, int period,
                                    byte[] tileBytes) {
        Mat tile = new Mat(period, period, CvType.CV_8UC1);
        try {
            tile.put(0, 0, tileBytes);
            int nx = (width + period - 1) / period;
            int ny = (height + period - 1) / period;
            Mat tiled = new Mat();
            try {
                Core.repeat(tile, ny, nx, tiled);
                return tiled.submat(0, height, 0, width).clone();
            } finally {
                tiled.release();
            }
        } finally {
            tile.release();
        }
    }

    /**
     * Canvas weave tile: overlapping horizontal and vertical threads, the
     * intersections darkest
     */
    private static byte[] weaveTile(int period) {
        byte[] tile = new byte[period * period];
        for (int y = 0; y < period; y++) {
            for (int x = 0; x < period; x++) {
                boolean horizontal = (y % 4) < 2;
                boolean vertical = (x % 4) < 2;
                int v;
                if (horizontal && vertical) {
                    v = 90;
                } else if (horizontal || vertical) {
                    v = 160;
                } else {
                    v = 230;
                }
                tile[y * period + x] = (byte) v;
            }
        }
        return tile;
    }

    /**
     * Hatch tile along the 45-degree diagonal, optionally crossed with the
     * 135-degree diagonal (the crosshatch)
     */
    private static byte[] hatchTile(int period, int lineWidth,
                                    boolean cross) {
        byte[] tile = new byte[period * period];
        for (int y = 0; y < period; y++) {
            for (int x = 0; x < period; x++) {
                boolean line = ((x + y) % period) < lineWidth
                        || (cross && ((x - y + period) % period) < lineWidth);
                tile[y * period + x] = line ? (byte) 255 : (byte) 0;
            }
        }
        return tile;
    }

    /**
     * Halftone dot tile: one disc at the tile center
     */
    private static byte[] dotsTile(int period) {
        byte[] tile = new byte[period * period];
        float center = (period - 1) / 2f;
        float radius = period * 0.35f;
        for (int y = 0; y < period; y++) {
            for (int x = 0; x < period; x++) {
                float dx = x - center;
                float dy = y - center;
                tile[y * period + x] =
                        (dx * dx + dy * dy <= radius * radius)
                                ? (byte) 255 : (byte) 0;
            }
        }
        return tile;
    }

    /**
     * Seeded uniform noise (a full-resolution CV_8UC1 Mat filled from
     * java.util.Random with the given constant seed — deterministic)
     */
    private static Mat seededNoise(int width, int height, long seed) {
        byte[] data = new byte[width * height];
        new Random(seed).nextBytes(data);
        Mat noise = new Mat(height, width, CvType.CV_8UC1);
        noise.put(0, 0, data);
        return noise;
    }

    /**
     * Pencil shading coverage: the continuous stroke coverage
     * {@code pencilShadeFactor * map} through a LUT (no binary threshold —
     * the soft 255 - 0.55*map look is factor 0.55, the full-dark 255 - map
     * look is factor 1.0), colorized towards the preset's paper/ink colors.
     */
    private static Mat pencilCoverage(Mat softMap, SketchStyle style) {
        float shade = style.getPencilShadeFactor();
        byte[] table = new byte[256];
        for (int v = 0; v < 256; v++) {
            table[v] = (byte) Math.round(shade * v);
        }
        Mat coverage = new Mat();
        Core.LUT(softMap, lutMat(table), coverage);
        return coverage;
    }

    /**
     * Colorize the ink coverage through per-channel paper-to-ink LUTs: out
     * = paper + (ink - paper) x coverage / 255. A fully grayscale preset
     * keeps the single-channel pipeline (one LUT, a CV_8UC1 result), a
     * colored one applies the three channel tables and merges them into an
     * RGB Mat (the matToBitmap channel order).
     */
    private static Mat colorize(Mat coverage, SketchStyle style) {
        int paper = style.getPaperColor();
        int ink = style.getInkColor();
        byte[] rTable = colorTable(channel(paper, 16, 255),
                channel(ink, 16, 0));
        byte[] gTable = colorTable(channel(paper, 8, 255),
                channel(ink, 8, 0));
        byte[] bTable = colorTable(channel(paper, 0, 255),
                channel(ink, 0, 0));
        if (Arrays.equals(rTable, gTable)
                && Arrays.equals(gTable, bTable)) {
            Mat gray = new Mat();
            Core.LUT(coverage, lutMat(rTable), gray);
            return gray;
        }
        Mat r = new Mat();
        Mat g = new Mat();
        Mat b = new Mat();
        try {
            Core.LUT(coverage, lutMat(rTable), r);
            Core.LUT(coverage, lutMat(gTable), g);
            Core.LUT(coverage, lutMat(bTable), b);
            List<Mat> channels = new ArrayList<>();
            channels.add(r);
            channels.add(g);
            channels.add(b);
            Mat rgb = new Mat();
            Core.merge(channels, rgb);
            return rgb;
        } finally {
            r.release();
            g.release();
            b.release();
        }
    }

    /**
     * Colorize endpoint of one channel: the paper channel value for the
     * grayscale sentinel, else the requested byte of the RGB int
     */
    private static int channel(int rgb, int shift, int grayValue) {
        return rgb < 0 ? grayValue : (rgb >> shift) & 0xFF;
    }

    /**
     * Paper-to-ink LUT of one channel: paper + (ink - paper) x v / 255
     */
    private static byte[] colorTable(int paper, int ink) {
        byte[] table = new byte[256];
        for (int v = 0; v < 256; v++) {
            table[v] = (byte) Math.round(paper
                    + (ink - paper) * v / 255.0);
        }
        return table;
    }

    /**
     * Add the soft ink-glow halo of the neon presets: the blurred soft map
     * (a wide kernel relative to the output dimensions) scaled by the glow
     * strength and max-folded into the ink coverage, so the colorize tints
     * a soft halo around the lines.
     */
    private static void addGlow(Mat coverage, Mat softMap, float glowStrength,
                                int width, int height) {
        int radius = oddAtLeast(
                Math.round(Math.min(width, height) * GLOW_RADIUS_SCALE), 3);
        Mat glow = new Mat();
        Mat scaled = new Mat();
        try {
            Imgproc.GaussianBlur(softMap, glow, new Size(radius, radius),
                    radius * 0.5);
            byte[] table = new byte[256];
            for (int v = 0; v < 256; v++) {
                table[v] = (byte) Math.round(v * glowStrength);
            }
            Core.LUT(glow, lutMat(table), scaled);
            Core.max(coverage, scaled, coverage);
        } finally {
            glow.release();
            scaled.release();
        }
    }

    /**
     * Add the pencil paper grain: a seeded noise scaled down to a subtle
     * speckle and added to the ink coverage (Core.add saturates, so the
     * grain only darkens the paper).
     */
    private static void addGrain(Mat coverage, Mat grain,
                                 float textureIntensity) {
        Mat speckle = new Mat();
        try {
            Core.multiply(grain,
                    Scalar.all(textureIntensity * GRAIN_SPECKLE_FRACTION),
                    speckle);
            Core.add(coverage, speckle, coverage);
        } finally {
            speckle.release();
        }
    }

    /**
     * The source-combining composition (only called for presets with a
     * non-NONE source combine, see {@link SketchStyle#usesSource()}): the
     * photo is desaturated/posterized/blended per mode and the neural map
     * stays load-bearing in every variant. All intermediates are CV_8U, all
     * Mats released on every path.
     *
     * @return the composed base as a CV_8UC1 (gray modes) or CV_8UC3 (color
     * modes) Mat in 0..255 values
     */
    private static Mat composeSource(SketchStyle style, Bitmap sourcePhoto,
                                     Mat softMap, Mat lineMask, int width,
                                     int height, float anchor) {
        Mat rgba = null;
        Mat src = null;
        Mat smooth = null;
        Mat poster = null;
        Mat weight = null;
        Mat weightRgb = null;
        Mat pencilValue = null;
        Mat out = new Mat();
        try {
            rgba = new Mat();
            Utils.bitmapToMat(sourcePhoto, rgba);
            if (rgba.cols() != width || rgba.rows() != height) {
                Imgproc.resize(rgba, rgba, new Size(width, height),
                        0, 0, Imgproc.INTER_LINEAR);
            }
            SketchStyle.SourceCombine combine = style.getSourceCombine();
            switch (combine) {
                case PHOTO_OVERLAY: {
                    // desaturated source with black neural lines
                    src = grayFrom(rgba);
                    weight = maskInverse(lineMask);
                    if (weight != null) {
                        Core.multiply(src, weight, out, 1.0 / 255.0);
                    } else {
                        src.copyTo(out);
                    }
                    break;
                }
                case COLOR_OUTLINE: {
                    // the source, darkened only along the soft map edges
                    src = rgbFrom(rgba);
                    weight = lutInto(softMap, subtractTable(255, 1.0));
                    weightRgb = mergeWeight(weight);
                    Core.multiply(src, weightRgb, out, 1.0 / 255.0);
                    break;
                }
                case COLOR_PENCIL: {
                    // bilateral-smoothed, posterized source darkened by the
                    // soft map
                    src = rgbFrom(rgba);
                    smooth = bilateral(src);
                    poster = new Mat();
                    Core.LUT(smooth,
                            lutMat(posterizeTable(
                                    POSTERIZE_LEVELS_COLOR_PENCIL)), poster);
                    weight = lutInto(softMap, subtractTable(255, 0.6));
                    weightRgb = mergeWeight(weight);
                    Core.multiply(poster, weightRgb, out, 1.0 / 255.0);
                    break;
                }
                case COMIC_PANEL: {
                    // posterized source with the neural ink line layer (the
                    // neural-ink variant of the classical comic filter)
                    src = rgbFrom(rgba);
                    smooth = bilateral(src);
                    poster = new Mat();
                    Core.LUT(smooth,
                            lutMat(posterizeTable(POSTERIZE_LEVELS_COMIC)),
                            poster);
                    weight = maskInverse(lineMask);
                    if (weight != null) {
                        weightRgb = mergeWeight(weight);
                        Core.multiply(poster, weightRgb, out, 1.0 / 255.0);
                    } else {
                        poster.copyTo(out);
                    }
                    break;
                }
                case DODGE_SHADING: {
                    // blurred color-dodge shading blended under the pencil
                    // shading, then the soft map contours darkened on top
                    // (the dodge must never dominate — that would duplicate
                    // the classical sketch filter)
                    src = grayFrom(rgba);
                    smooth = bilateral(src);
                    Mat blurred = blurRelative(smooth,
                            style.getSourceBlurScale(), anchor);
                    try {
                        Mat denom = lutInto(softMap, subtractTable(255, 1.0));
                        Mat dodge = new Mat();
                        try {
                            // color dodge: base x 255 / (255 - map); the
                            // integer divide yields 0 where the map
                            // saturated (255 - map = 0), an accepted rare
                            // black speck at a fully saturated edge pixel
                            Core.divide(blurred, denom, dodge, 255.0);
                            pencilValue = colorize(
                                    pencilCoverage(softMap, style), style);
                            float w = style.getSourceBlendWeight();
                            Core.addWeighted(dodge, 1.0 - w, pencilValue, w,
                                    0.0, out);
                        } finally {
                            denom.release();
                            dodge.release();
                        }
                        Core.addWeighted(out, 1.0, softMap,
                                DODGE_CONTOUR_DARKEN, 0.0, out);
                    } finally {
                        blurred.release();
                    }
                    break;
                }
                case FADED: {
                    // low-contrast source blended with the soft map shading
                    src = grayFrom(rgba);
                    Mat faded = new Mat();
                    try {
                        Core.LUT(src, lutMat(fadedTable()), faded);
                        pencilValue = colorize(
                                pencilCoverage(softMap, style), style);
                        float w = style.getSourceBlendWeight();
                        Core.addWeighted(faded, 1.0 - w, pencilValue, w,
                                0.0, out);
                    } finally {
                        faded.release();
                    }
                    break;
                }
                default:
                    out.release();
                    throw new IllegalArgumentException("Sketch style "
                            + style.getKey() + " has no source combine"
                            + " to render");
            }
            if (lineMask != null
                    && (combine == SketchStyle.SourceCombine.DODGE_SHADING
                    || combine == SketchStyle.SourceCombine.FADED)) {
                // the gray source modes darken through the binary line
                // layer on top (the lead smudge strokes; the dodge contour
                // darkening carries the T0 graphite)
                Mat lineWeight = maskInverse(lineMask);
                try {
                    Core.multiply(out, lineWeight, out, 1.0 / 255.0);
                } finally {
                    lineWeight.release();
                }
            }
            Mat composed = out;
            out = null;
            return composed;
        } finally {
            if (rgba != null) {
                rgba.release();
            }
            if (src != null) {
                src.release();
            }
            if (smooth != null) {
                smooth.release();
            }
            if (poster != null) {
                poster.release();
            }
            if (weight != null) {
                weight.release();
            }
            if (weightRgb != null) {
                weightRgb.release();
            }
            if (pencilValue != null) {
                pencilValue.release();
            }
            if (out != null) {
                out.release();
            }
        }
    }

    /**
     * Grayscale conversion of the RGBA source (the desaturated base of the
     * gray source modes)
     */
    private static Mat grayFrom(Mat rgba) {
        Mat gray = new Mat();
        Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY);
        return gray;
    }

    /**
     * RGB-order conversion of the RGBA source (the color base of the color
     * source modes, kept in the matToBitmap channel order)
     */
    private static Mat rgbFrom(Mat rgba) {
        Mat rgb = new Mat();
        Imgproc.cvtColor(rgba, rgb, Imgproc.COLOR_RGBA2RGB);
        return rgb;
    }

    /**
     * Fixed-parameter bilateral smoothing of the source (see
     * {@link #BILATERAL_DIAMETER} for why the diameter is NOT
     * dimension-relative)
     */
    private static Mat bilateral(Mat src) {
        Mat smooth = new Mat();
        Imgproc.bilateralFilter(src, smooth, BILATERAL_DIAMETER,
                BILATERAL_SIGMA_COLOR, BILATERAL_SIGMA_SPACE);
        return smooth;
    }

    /**
     * Gaussian blur with a dimension-relative radius (the heavy lead
     * smudge); radius 0 returns the input Mat unreleased (the caller owns
     * it either way)
     */
    private static Mat blurRelative(Mat src, float blurScale, float anchor) {
        if (blurScale <= 0f) {
            return src;
        }
        int radius = oddAtLeast(
                Math.round(Math.min(src.cols(), src.rows()) * blurScale), 3);
        Mat blurred = new Mat();
        try {
            Imgproc.GaussianBlur(src, blurred, new Size(radius, radius),
                    radius * 0.5);
        } catch (RuntimeException e) {
            blurred.release();
            throw e;
        }
        return blurred;
    }

    /**
     * 255 - mask weight of a binary line layer (a 0 mask means "keep the
     * source"), or null when there is no line layer to darken with
     */
    private static Mat maskInverse(Mat lineMask) {
        if (lineMask == null) {
            return null;
        }
        return lutInto(lineMask, subtractTable(255, 1.0));
    }

    /**
     * The per-pixel darkening weight of a color source merged into three
     * channel copies (the element-wise multiply needs matching channel
     * counts, a 1-channel operand is NOT broadcast — the DepthEngine
     * convention)
     */
    private static Mat mergeWeight(Mat weight) {
        List<Mat> channels = new ArrayList<>();
        channels.add(weight);
        channels.add(weight);
        channels.add(weight);
        Mat weightRgb = new Mat();
        Core.merge(channels, weightRgb);
        return weightRgb;
    }

    /**
     * Posterize LUT: flat steps of 256 / levels with the step midpoint
     * value
     */
    private static byte[] posterizeTable(int levels) {
        byte[] table = new byte[256];
        int step = Math.max(1, 256 / levels);
        for (int v = 0; v < 256; v++) {
            int bucket = Math.min(levels - 1, v / step);
            table[v] = (byte) Math.min(255,
                    bucket * step + step / 2);
        }
        return table;
    }

    /**
     * Low-contrast LUT of the FADED source mode: 128 + (v - 128) / 2
     */
    private static byte[] fadedTable() {
        byte[] table = new byte[256];
        for (int v = 0; v < 256; v++) {
            table[v] = (byte) Math.round(
                    128 + (v - 128) * FADED_CONTRAST_HALF);
        }
        return table;
    }

    /**
     * Darkening weight LUT of the map-driven source modes: 255 - k x v
     * (full weight where the map is flat, k-weight darkening at a pure
     * edge)
     */
    private static byte[] subtractTable(int base, double factor) {
        byte[] table = new byte[256];
        for (int v = 0; v < 256; v++) {
            table[v] = (byte) Math.round(base - factor * v);
        }
        return table;
    }

    /**
     * Apply the gamma curve of the preset through a LUT, in place (a new
     * Mat is returned and the input released, keeping the reassignment
     * pattern of the callers); a gamma within
     * {@link #GAMMA_EPSILON} of 1.0 skips the LUT entirely.
     */
    private static Mat applyGamma(Mat map, double gamma) {
        if (Math.abs(gamma - 1.0) < GAMMA_EPSILON) {
            return map;
        }
        byte[] table = new byte[256];
        for (int v = 0; v < 256; v++) {
            table[v] = (byte) Math.round(
                    255.0 * Math.pow(v / 255.0, gamma));
        }
        Mat mapped = new Mat();
        try {
            Core.LUT(map, lutMat(table), mapped);
        } catch (RuntimeException e) {
            mapped.release();
            throw e;
        }
        map.release();
        return mapped;
    }

    /**
     * Threshold LUT: "map &gt;= threshold rendered dark" (255 = ink)
     */
    private static byte[] thresholdTable(int threshold) {
        byte[] table = new byte[256];
        for (int v = 0; v < 256; v++) {
            table[v] = v >= threshold ? (byte) 255 : (byte) 0;
        }
        return table;
    }

    /**
     * Wraps a 256-entry table into the 1x256 CV_8UC1 LUT Mat
     * Core.LUT consumes
     */
    private static Mat lutMat(byte[] table) {
        Mat lut = new Mat(1, 256, CvType.CV_8UC1);
        lut.put(0, 0, table);
        return lut;
    }

    /**
     * LUT the source through the table into a fresh Mat (the caller owns
     * the result; the source is only read)
     */
    private static Mat lutInto(Mat src, byte[] table) {
        Mat dst = new Mat();
        Core.LUT(src, lutMat(table), dst);
        return dst;
    }

    /**
     * A positive odd value of at least the given (odd) minimum, for the
     * OpenCV kernel sizes
     */
    private static int oddAtLeast(int value, int min) {
        int result = Math.max(value, min);
        if (result % 2 == 0) {
            result++;
        }
        return result;
    }

    /**
     * Sigmoid the CV_32F logits map in place, then min-max normalize it
     * into a fresh CV_8U 0..255 map (the official demo per-map postprocess,
     * NORM_MINMAX). Flat guard: a constant map (a uniform input) carries no
     * edge signal and is written as an all-zero map instead of an undefined
     * divide-by-(max-min) stretch (the SubjectSegProcessor flat-guard
     * convention).
     */
    private static Mat toStrengthMapFromLogits(Mat map) {
        sigmoidInPlace(map);
        Core.MinMaxLocResult minMax = Core.minMaxLoc(map);
        if (minMax.maxVal - minMax.minVal < FLAT_MAP_EPSILON) {
            // the flat branch must return a SIZED zero map: a bare new Mat()
            // is 0x0 and setTo() returns early on an empty matrix (a no-op)
            return Mat.zeros(map.rows(), map.cols(), CvType.CV_8UC1);
        }
        Mat normalized = new Mat();
        Core.normalize(map, normalized, 0.0, 255.0, Core.NORM_MINMAX,
                CvType.CV_8U);
        return normalized;
    }

    /**
     * Sigmoid the given CV_32F map in place:
     * sigmoid(x) = 1 / (1 + e^-x), fully vectorized (exp on the detached
     * negated copy, +1, then the reciprocal through the scalar-first
     * divide). There is deliberately NO in-place depth conversion of the
     * map — an in-place convertTo is only safe when the target type
     * matches the current depth (the SubjectSegProcessor detached-form
     * convention).
     */
    private static void sigmoidInPlace(Mat map) {
        Mat expNeg = new Mat();
        try {
            map.convertTo(expNeg, CvType.CV_32F, -1.0, 0.0);
            Core.exp(expNeg, expNeg);
            Core.add(expNeg, Scalar.all(1.0), expNeg);
            Core.divide(1.0, expNeg, map);
        } finally {
            expNeg.release();
        }
    }

    private static String sizesText(Mat mat) {
        StringBuilder text = new StringBuilder("dims=").append(mat.dims())
                .append(" sizes=[");
        for (int i = 0; i < mat.dims(); i++) {
            if (i > 0) {
                text.append(',');
            }
            text.append(mat.size(i));
        }
        return text.append(']').toString();
    }

    /**
     * Px-denominated texture period of a base period at the model anchor,
     * floored at the given minimum
     */
    private static int texturePeriod(float anchor, float basePeriod,
                                     int minPeriod) {
        return Math.max(minPeriod, Math.round(basePeriod * anchor));
    }

    private static int resolve(Integer override, int presetValue) {
        return override != null ? override : presetValue;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
