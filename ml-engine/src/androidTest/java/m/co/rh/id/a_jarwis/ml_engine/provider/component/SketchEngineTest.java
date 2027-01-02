package m.co.rh.id.a_jarwis.ml_engine.provider.component;

import static junit.framework.TestCase.assertNotNull;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import m.co.rh.id.a_jarwis.ml_engine.model.SketchRenderParams;
import m.co.rh.id.a_jarwis.ml_engine.model.SketchStyle;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.MLEngineInstance.ModelType;
import m.co.rh.id.a_jarwis.ml_engine.provider.MLEngineTestProviderModule;
import m.co.rh.id.a_jarwis.ml_engine.test.R;
import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.aprovider.Provider;

/**
 * Instrumented test of {@link SketchEngine}, which will execute on an
 * Android device (the ~47 MB DexiNed model auto-downloads via
 * {@link ModelTestHelper} — expect a ~47 MB download on the first connected
 * run), verifying the two-stage public surface: the detect() end-to-end
 * forward, the ALL-40-PRESETS render sweep and the mode behaviors of the
 * pure post-processing render stage on a SYNTHETIC edge map (no model
 * output involved, so threshold/dilate/colorize/screen behavior is asserted
 * on exactly known map values — the DepthEngineTest synthetic-gradient
 * precedent: real-content metrics are confounded, synthetic inputs are not).
 * <p>
 * The mode-behavior maps are built as grayscale ARGB_8888 bitmaps with
 * R == G == B values: the render's RGBA2GRAY conversion reproduces the
 * value exactly for a pure gray pixel, so every assertion below reads on
 * the exact LUT/morphology result, never on model noise.
 * <p>
 * Fixture: the existing amber.jpg raw fixture (reused, no new binary
 * asset), downscaled to a 256 px square — the model input is a fixed
 * 512x512 blob regardless, so the small input keeps the forward cheap.
 * <p>
 * The AfterClass releases the engine-cached sketch processor and nudges the
 * runtime BEFORE the provider dispose so the heavy suites that run later in
 * the same instrumentation process are not starved of native memory (the
 * DepthProcessorTest precedent).
 */
@RunWith(AndroidJUnit4.class)
public class SketchEngineTest {

    private static final String TAG = "SketchEngineTest";

    /**
     * Side of the square the amber.jpg fixture is downscaled to before
     * detect (the detected map keeps exactly these dimensions)
     */
    private static final int FIXTURE_SIDE = 256;
    /**
     * Side of the synthetic mode-behavior maps and of their renders (equal
     * map and output dims, so the render's map resize is skipped and every
     * assertion reads the raw LUT/morphology result)
     */
    private static final int MAP_SIDE = 128;
    /** Output side of the 40-preset render sweep */
    private static final int SWEEP_SIDE = 256;
    /** Side of the synthetic gray-gradient source photo */
    private static final int SOURCE_SIDE = 128;
    /**
     * Save-resolution law of the large render test (>= 2048 per the plan),
     * non-square on purpose so BOTH output dimensions are pinned
     */
    private static final int LARGE_OUTPUT_WIDTH = 2048;
    private static final int LARGE_OUTPUT_HEIGHT = 1536;
    // the two-band synthetic map geometry: two full-width horizontal
    // strokes of KNOWN strengths on a zero background
    /** Band A rows (inclusive), map value 255 (above every threshold) */
    private static final int BAND_A_TOP = 30;
    private static final int BAND_A_BOTTOM = 49;
    /**
     * Band B rows (inclusive), map value 180: above the ink preset's
     * default threshold 120 but BELOW the 200 threshold override — the
     * band the override must drop
     */
    private static final int BAND_B_TOP = 80;
    private static final int BAND_B_BOTTOM = 99;
    /** Map value of the weak (top) half of the two-level density map */
    private static final int WEAK_LEVEL = 64;
    /** Map value of the strong (bottom) half of the two-level density map */
    private static final int STRONG_LEVEL = 200;
    /** Expected paper color of the blueprint preset, 0xRRGGBB + opaque */
    private static final int BLUEPRINT_PAPER = 0xFF1E3A8A;

    private static SketchEngine mSketchEngine;
    private static Provider mMLEngineProvider;
    private static ILogger mLogger;
    /** The fixture detect map, detected ONCE and shared by the tests */
    private static Bitmap mFixtureMap;
    /** The synthetic source photo, built ONCE and shared by the tests */
    private static Bitmap mSource;

    @BeforeClass
    public static void beforeAnyTest() throws IOException {
        Context appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        mMLEngineProvider = Provider.createProvider(appContext, new MLEngineTestProviderModule());
        ModelTestHelper.installModels(mMLEngineProvider,
                ModelType.SKETCH_EDGE_DETECTION);
        mSketchEngine = mMLEngineProvider.get(SketchEngine.class);
        mLogger = mMLEngineProvider.get(ILogger.class);
    }

    @AfterClass
    public static void afterAnyTest() {
        // if provider null it means there is problem creating it
        assertNotNull(mMLEngineProvider);
        recycleShared(mFixtureMap);
        mFixtureMap = null;
        recycleShared(mSource);
        mSource = null;
        // the per-call detect nets are dropped at every detect() return
        // (no cached processor exists anymore), the gc/runFinalization
        // prelude accelerates the finalizer reclamation of the last
        // DexiNed dnn workspace BEFORE the provider dispose so the heavy
        // suites that run later in the same instrumentation process are
        // not starved of native memory (the DepthProcessorTest hygiene,
        // the FaceEngineTest release precedent)
        System.gc();
        Runtime.getRuntime().runFinalization();
        mMLEngineProvider.dispose();
    }

    /**
     * The neural stage end to end: after the BeforeClass install the
     * availability check must report the model present, the opaque model id
     * must be the documented download key and one detect() on the fixture
     * must deliver the soft map at exactly the input dimensions.
     */
    @Test
    public void detect_endToEnd_fixtureMapMatchesInputDimensions() {
        assertTrue("the SKETCH_EDGE_DETECTION model was installed by the"
                        + " BeforeClass, availability must be true",
                mSketchEngine.isSketchAvailable());
        assertEquals("sketch-edge-detection", mSketchEngine.sketchModelId());
        Bitmap map = sharedFixtureMap();
        assertEquals(FIXTURE_SIDE, map.getWidth());
        assertEquals(FIXTURE_SIDE, map.getHeight());
        assertEquals(Bitmap.Config.ARGB_8888, map.getConfig());
    }

    /**
     * The style-table contract the whole engine rests on: exactly 40
     * presets in an unmodifiable list, unique keys, the first entry the
     * documented ink default, forKey resolving by key and returning null
     * for an unknown key.
     */
    @Test
    public void styleTable_fortyPresetsContract() {
        List<SketchStyle> presets = SketchStyle.presets();
        assertEquals(40, presets.size());
        assertThrows("the preset list must be unmodifiable",
                UnsupportedOperationException.class,
                () -> presets.add(presets.get(0)));
        Set<String> keys = new HashSet<>();
        for (SketchStyle style : presets) {
            keys.add(style.getKey());
        }
        assertEquals("every preset key must be unique", 40, keys.size());
        assertSame("the default style must be the first preset",
                presets.get(0), SketchStyle.defaultStyle());
        assertEquals("sketch_style_ink", SketchStyle.defaultStyle().getKey());
        assertSame(presets.get(0), SketchStyle.forKey("sketch_style_ink"));
        assertNull(SketchStyle.forKey("no_such_preset"));
    }

    /**
     * The all-40-presets render sweep: every preset of
     * {@link SketchStyle#presets()} renders the detect() map without
     * throwing, at exactly the requested output dimensions and not as a
     * constant image. The map-only styles run with a NULL source photo (the
     * documented contract), the usesSource() styles with the synthetic
     * source — a null-source NPE/throw on a map-only style or a missing-
     * source pass on a source style would fail the sweep loudly per preset.
     */
    @Test
    public void render_allFortyPresets_requestedDimsAndNonNull() {
        Bitmap map = sharedFixtureMap();
        List<SketchStyle> presets = SketchStyle.presets();
        assertEquals(40, presets.size());
        for (SketchStyle style : presets) {
            Bitmap result = null;
            try {
                result = mSketchEngine.render(map, style,
                        new SketchRenderParams(null, null, null,
                                SWEEP_SIDE, SWEEP_SIDE),
                        style.usesSource() ? sharedSource() : null);
                assertNotNull("preset " + style.getKey()
                        + " produced no result", result);
                assertEquals("preset " + style.getKey() + " output width",
                        SWEEP_SIDE, result.getWidth());
                assertEquals("preset " + style.getKey() + " output height",
                        SWEEP_SIDE, result.getHeight());
                assertFalse("preset " + style.getKey()
                                + " produced a constant image",
                        isConstant(result));
            } finally {
                if (result != null) {
                    result.recycle();
                }
            }
        }
    }

    /**
     * Ink/threshold mode on the synthetic two-band map: the default ink
     * preset (threshold 120, weight 0) must produce a BINARY black-on-white
     * drawing (every pixel pure black or pure white — the threshold LUT has
     * no intermediate) with the black pixels confined to a band around the
     * known strokes: both bands (255 and 180) sit above the 120 threshold,
     * so exactly the 40 stroke rows of 128 may render dark.
     */
    @Test
    public void render_inkThreshold_binaryBlackOnWhite() {
        Bitmap map = twoBandMap();
        Bitmap result = null;
        try {
            result = mSketchEngine.render(map, SketchStyle.defaultStyle(),
                    new SketchRenderParams(null, null, null,
                            MAP_SIDE, MAP_SIDE), null);
            assertEquals(MAP_SIDE, result.getWidth());
            assertEquals(MAP_SIDE, result.getHeight());
            assertBinaryBlackOrWhite(result);
            double black = blackFraction(result);
            assertTrue("black fraction " + black + " outside the expected"
                            + " stroke band [0.28..0.35] (the two 20-row"
                            + " strokes above the 120 threshold cover 40 of"
                            + " the 128 rows)",
                    black >= 0.28 && black <= 0.35);
        } finally {
            if (result != null) {
                result.recycle();
            }
            map.recycle();
        }
    }

    /**
     * White-on-black inverts: the preset differs from the ink default ONLY
     * in its default invert flag, so its render must be the exact bitwise
     * inversion of the ink render of the same map (deterministic pipeline,
     * single-channel grayscale Core.bitwise_not), pixel for pixel.
     */
    @Test
    public void render_whiteOnBlack_exactBitwiseInversion() {
        Bitmap map = twoBandMap();
        Bitmap ink = null;
        Bitmap whiteOnBlack = null;
        try {
            ink = mSketchEngine.render(map, SketchStyle.defaultStyle(),
                    new SketchRenderParams(null, null, null,
                            MAP_SIDE, MAP_SIDE), null);
            whiteOnBlack = mSketchEngine.render(map,
                    SketchStyle.forKey("sketch_style_white_on_black"),
                    new SketchRenderParams(null, null, null,
                            MAP_SIDE, MAP_SIDE), null);
            int[] inkPixels = pixelsOf(ink);
            int[] invertedPixels = pixelsOf(whiteOnBlack);
            for (int i = 0; i < inkPixels.length; i++) {
                int inkColor = inkPixels[i] & 0x00FFFFFF;
                int invertedColor = invertedPixels[i] & 0x00FFFFFF;
                assertEquals("pixel " + i + " must be the exact bitwise"
                                + " inversion of the ink render",
                        0xFFFFFF - inkColor, invertedColor);
                assertEquals("the inverted render must stay opaque",
                        255, Color.alpha(invertedPixels[i]));
            }
        } finally {
            if (whiteOnBlack != null) {
                whiteOnBlack.recycle();
            }
            if (ink != null) {
                ink.recycle();
            }
            map.recycle();
        }
    }

    /**
     * Blueprint duotone colorize on the synthetic two-band map: the paper
     * (zero coverage) pixels must be EXACTLY the preset's paperColor
     * 0x1E3A8A (the dark blueprint blue) and the ink (full coverage)
     * pixels exactly its white ink — the paper-to-ink LUT endpoints are
     * exact at coverage 0 and 255, so no tolerance is involved.
     */
    @Test
    public void render_blueprint_exactPaperAndInkColors() {
        Bitmap map = twoBandMap();
        Bitmap result = null;
        try {
            result = mSketchEngine.render(map,
                    SketchStyle.forKey("sketch_style_blueprint"),
                    new SketchRenderParams(null, null, null,
                            MAP_SIDE, MAP_SIDE), null);
            assertEquals(MAP_SIDE, result.getWidth());
            int[] pixels = pixelsOf(result);
            long paper = 0;
            long ink = 0;
            for (int pixel : pixels) {
                if (pixel == BLUEPRINT_PAPER) {
                    paper++;
                } else if (pixel == Color.WHITE) {
                    ink++;
                } else {
                    fail("blueprint pixel " + Integer.toHexString(pixel)
                            + " is neither the preset paper color "
                            + Integer.toHexString(BLUEPRINT_PAPER)
                            + " nor its white ink");
                }
            }
            // band A + band B (both above the 120 threshold) render as ink,
            // the 88 zero rows as paper: 88 of 128 rows
            double paperFraction = paper / (double) pixels.length;
            assertTrue("paper fraction " + paperFraction
                            + " outside the expected [0.65..0.72] band (the"
                            + " zero background covers 88 of the 128 rows)",
                    paperFraction >= 0.65 && paperFraction <= 0.72);
            assertTrue("the blueprint must contain ink pixels",
                    ink > 0);
        } finally {
            if (result != null) {
                result.recycle();
            }
            map.recycle();
        }
    }

    /**
     * Stipple/halftone density on the synthetic two-level map: the
     * edge-masked screens take their dot density from the SOFT map value,
     * so the strong half (map 200) must render a clearly higher ink
     * fraction than the weak half (map 64) — the screens must discriminate
     * map strengths instead of banding on a binary mask. The expected
     * physics: stipple dots appear where seeded noise falls under
     * map x intensity (fractions ~0.23 weak vs ~0.70 strong), the halftone
     * dot pixels carry pattern x map x intensity/255 (~58 weak = paper,
     * ~180 strong = ink).
     */
    @Test
    public void render_stippleAndHalftone_densityFollowsMapStrength() {
        Bitmap map = twoLevelMap();
        try {
            String[] screenPresets = {"sketch_style_stipple",
                    "sketch_style_halftone_dots"};
            for (String key : screenPresets) {
                Bitmap result = null;
                try {
                    result = mSketchEngine.render(map, SketchStyle.forKey(key),
                            new SketchRenderParams(null, null, null,
                                    MAP_SIDE, MAP_SIDE), null);
                    assertEquals(MAP_SIDE, result.getWidth());
                    double weakInk = inkFractionOfRows(result, 0, MAP_SIDE / 2);
                    double strongInk = inkFractionOfRows(result, MAP_SIDE / 2,
                            MAP_SIDE);
                    mLogger.d(TAG, key + " weakInk=" + weakInk
                            + " strongInk=" + strongInk);
                    assertTrue(key + ": strong-half ink fraction " + strongInk
                                    + " must exceed the weak-half fraction "
                                    + weakInk + " by more than 0.2 (the screen"
                                    + " density must follow the soft map"
                                    + " strength)",
                            strongInk > weakInk + 0.2);
                } finally {
                    if (result != null) {
                        result.recycle();
                    }
                }
            }
        } finally {
            map.recycle();
        }
    }

    /**
     * Photo overlay on the synthetic two-band map with a known gray
     * gradient source: outside the strokes the desaturated source must
     * keep its exact luminance (the line-mask weight is 255 there, a full
     * passthrough), inside the strokes the neural lines must render dark.
     */
    @Test
    public void render_photoOverlay_keepsSourceLuminanceOutsideEdges() {
        Bitmap map = twoBandMap();
        Bitmap result = null;
        try {
            result = mSketchEngine.render(map,
                    SketchStyle.forKey("sketch_style_photo_overlay"),
                    new SketchRenderParams(null, null, null,
                            MAP_SIDE, MAP_SIDE), sharedSource());
            assertEquals(MAP_SIDE, result.getWidth());
            int[] pixels = pixelsOf(result);
            for (int y = 0; y < MAP_SIDE; y++) {
                for (int x = 0; x < MAP_SIDE; x++) {
                    int pixel = pixels[y * MAP_SIDE + x];
                    int luma = (Color.red(pixel) + Color.green(pixel)
                            + Color.blue(pixel)) / 3;
                    boolean inStroke = (y >= BAND_A_TOP && y <= BAND_A_BOTTOM)
                            || (y >= BAND_B_TOP && y <= BAND_B_BOTTOM);
                    int expected = (x * 255) / (SOURCE_SIDE - 1);
                    if (inStroke) {
                        assertTrue("stroke pixel (" + x + "," + y
                                        + ") luma " + luma + " must render"
                                        + " dark",
                                luma < 32);
                    } else {
                        assertTrue("source pixel (" + x + "," + y
                                        + ") luma " + luma + " must keep the"
                                        + " source luminance " + expected
                                        + " (+-1)",
                                Math.abs(luma - expected) <= 1);
                    }
                }
            }
        } finally {
            if (result != null) {
                result.recycle();
            }
            map.recycle();
        }
    }

    /**
     * Threshold override plumbing on the synthetic two-band map: band B
     * (value 180) sits between the ink preset's default threshold 120 and
     * the 200 override, so the override must drop exactly that band — a
     * smaller black-pixel count, still binary.
     */
    @Test
    public void render_thresholdOverride_dropsMidBand() {
        Bitmap map = twoBandMap();
        Bitmap defaultRender = null;
        Bitmap overrideRender = null;
        try {
            defaultRender = mSketchEngine.render(map,
                    SketchStyle.defaultStyle(),
                    new SketchRenderParams(null, null, null,
                            MAP_SIDE, MAP_SIDE), null);
            overrideRender = mSketchEngine.render(map,
                    SketchStyle.defaultStyle(),
                    new SketchRenderParams(200, null, null,
                            MAP_SIDE, MAP_SIDE), null);
            assertBinaryBlackOrWhite(defaultRender);
            assertBinaryBlackOrWhite(overrideRender);
            double defaultBlack = blackFraction(defaultRender);
            double overrideBlack = blackFraction(overrideRender);
            assertTrue("the 200 threshold override black fraction "
                            + overrideBlack + " must be clearly smaller than"
                            + " the default-120 fraction " + defaultBlack
                            + " (band B worth of ink dropped)",
                    overrideBlack < defaultBlack - 0.1);
            assertTrue("the override black fraction " + overrideBlack
                            + " must match band A alone [0.12..0.20]",
                    overrideBlack >= 0.12 && overrideBlack <= 0.20);
        } finally {
            if (overrideRender != null) {
                overrideRender.recycle();
            }
            if (defaultRender != null) {
                defaultRender.recycle();
            }
            map.recycle();
        }
    }

    /**
     * Line-weight override plumbing: dilating the ink line layer (weight 3
     * against the weight-0 preset default) must strictly grow the ink —
     * thicker lines, same threshold.
     */
    @Test
    public void render_lineWeightOverride_thickensInk() {
        Bitmap map = twoBandMap();
        Bitmap defaultRender = null;
        Bitmap thickRender = null;
        try {
            defaultRender = mSketchEngine.render(map,
                    SketchStyle.defaultStyle(),
                    new SketchRenderParams(null, null, null,
                            MAP_SIDE, MAP_SIDE), null);
            thickRender = mSketchEngine.render(map,
                    SketchStyle.defaultStyle(),
                    new SketchRenderParams(null, 3, null,
                            MAP_SIDE, MAP_SIDE), null);
            double defaultBlack = blackFraction(defaultRender);
            double thickBlack = blackFraction(thickRender);
            assertTrue("the line-weight-3 render black fraction "
                            + thickBlack + " must exceed the weight-0"
                            + " fraction " + defaultBlack + " (the dilate"
                            + " must thicken the strokes)",
                    thickBlack > defaultBlack);
        } finally {
            if (thickRender != null) {
                thickRender.recycle();
            }
            if (defaultRender != null) {
                defaultRender.recycle();
            }
            map.recycle();
        }
    }

    /**
     * Invert override plumbing: forcing the invert flag on the ink default
     * (non-inverted by default) must flip the polarity — a different image
     * whose mean luma crosses the mid gray.
     */
    @Test
    public void render_invertOverride_flipsPolarity() {
        Bitmap map = twoBandMap();
        Bitmap defaultRender = null;
        Bitmap invertedRender = null;
        try {
            defaultRender = mSketchEngine.render(map,
                    SketchStyle.defaultStyle(),
                    new SketchRenderParams(null, null, null,
                            MAP_SIDE, MAP_SIDE), null);
            invertedRender = mSketchEngine.render(map,
                    SketchStyle.defaultStyle(),
                    new SketchRenderParams(null, null, Boolean.TRUE,
                            MAP_SIDE, MAP_SIDE), null);
            assertFalse("the inverted render must differ from the default",
                    Arrays.equals(pixelsOf(defaultRender),
                            pixelsOf(invertedRender)));
            double defaultMean = lumaMean(defaultRender);
            double invertedMean = lumaMean(invertedRender);
            assertTrue("the default ink render mean luma " + defaultMean
                            + " must be bright (black on white)",
                    defaultMean > 128);
            assertTrue("the inverted render mean luma " + invertedMean
                            + " must be dark (white on black)",
                    invertedMean < 128);
        } finally {
            if (invertedRender != null) {
                invertedRender.recycle();
            }
            if (defaultRender != null) {
                defaultRender.recycle();
            }
            map.recycle();
        }
    }

    /**
     * The save-resolution law through the heaviest path: a source-combining
     * style (colored pencil) must build the finished sketch at EXACTLY the
     * requested output dimensions at a >= 2048 render (the map and the
     * source are resized to it, the save-resolution render test of the
     * plan).
     */
    @Test
    public void render_largeOutputDims_sourceCombineStyle() {
        Bitmap map = sharedFixtureMap();
        Bitmap result = null;
        try {
            result = mSketchEngine.render(map,
                    SketchStyle.forKey("sketch_style_colored_pencil"),
                    new SketchRenderParams(null, null, null,
                            LARGE_OUTPUT_WIDTH, LARGE_OUTPUT_HEIGHT),
                    sharedSource());
            assertEquals("the source-combining render must honor the"
                            + " requested save width",
                    LARGE_OUTPUT_WIDTH, result.getWidth());
            assertEquals("the source-combining render must honor the"
                            + " requested save height",
                    LARGE_OUTPUT_HEIGHT, result.getHeight());
        } finally {
            if (result != null) {
                result.recycle();
            }
        }
    }

    /**
     * The fixture detect map, detected lazily ONCE through the engine (the
     * expensive fp32 forward runs a single time for the whole class)
     */
    private static Bitmap sharedFixtureMap() {
        if (mFixtureMap == null) {
            Bitmap fixture = decodeTestImage(R.raw.amber);
            Bitmap input = Bitmap.createScaledBitmap(fixture, FIXTURE_SIDE,
                    FIXTURE_SIDE, true);
            fixture.recycle();
            try {
                mFixtureMap = mSketchEngine.detect(input, () -> false);
            } finally {
                input.recycle();
            }
        }
        return mFixtureMap;
    }

    /**
     * The synthetic gray-gradient source photo, built lazily ONCE (a
     * horizontal ramp R == G == B, so every render's RGBA2GRAY reproduces
     * the exact ramp value per column)
     */
    private static Bitmap sharedSource() {
        if (mSource == null) {
            mSource = grayGradientSource(SOURCE_SIDE);
        }
        return mSource;
    }

    /**
     * The synthetic two-band edge map: a MAP_SIDE square with two
     * full-width horizontal strokes of known strengths (rows
     * BAND_A_TOP..BAND_A_BOTTOM = 255, rows BAND_B_TOP..BAND_B_BOTTOM =
     * 180, everywhere else 0) — no model output involved, every threshold
     * behavior is asserted on exactly known values (see the class javadoc)
     */
    private static Bitmap twoBandMap() {
        Bitmap bitmap = Bitmap.createBitmap(MAP_SIDE, MAP_SIDE,
                Bitmap.Config.ARGB_8888);
        for (int y = 0; y < MAP_SIDE; y++) {
            int value;
            if (y >= BAND_A_TOP && y <= BAND_A_BOTTOM) {
                value = 255;
            } else if (y >= BAND_B_TOP && y <= BAND_B_BOTTOM) {
                value = 180;
            } else {
                value = 0;
            }
            for (int x = 0; x < MAP_SIDE; x++) {
                bitmap.setPixel(x, y, Color.rgb(value, value, value));
            }
        }
        return bitmap;
    }

    /**
     * The synthetic two-level density map: the top half weak
     * ({@link #WEAK_LEVEL}), the bottom half strong
     * ({@link #STRONG_LEVEL}) — the screen-density tests compare the ink
     * fractions of the two halves
     */
    private static Bitmap twoLevelMap() {
        Bitmap bitmap = Bitmap.createBitmap(MAP_SIDE, MAP_SIDE,
                Bitmap.Config.ARGB_8888);
        for (int y = 0; y < MAP_SIDE; y++) {
            int value = y < MAP_SIDE / 2 ? WEAK_LEVEL : STRONG_LEVEL;
            for (int x = 0; x < MAP_SIDE; x++) {
                bitmap.setPixel(x, y, Color.rgb(value, value, value));
            }
        }
        return bitmap;
    }

    /**
     * A horizontal gray gradient source (R == G == B, column x carries the
     * value x * 255 / (side - 1)), the known-luminance source of the photo
     * overlay and source-combining tests
     */
    private static Bitmap grayGradientSource(int side) {
        Bitmap bitmap = Bitmap.createBitmap(side, side,
                Bitmap.Config.ARGB_8888);
        for (int y = 0; y < side; y++) {
            for (int x = 0; x < side; x++) {
                int value = (x * 255) / (side - 1);
                bitmap.setPixel(x, y, Color.rgb(value, value, value));
            }
        }
        return bitmap;
    }

    /**
     * Every pixel must be pure black or pure white (the binary line layer
     * has no intermediate — a threshold LUT, not a curve)
     */
    private static void assertBinaryBlackOrWhite(Bitmap bitmap) {
        int[] pixels = pixelsOf(bitmap);
        for (int pixel : pixels) {
            assertTrue("every pixel must be pure black or pure white, found "
                            + Integer.toHexString(pixel),
                    pixel == Color.BLACK || pixel == Color.WHITE);
        }
    }

    /**
     * @return the fraction of pure-black pixels of the given bitmap
     */
    private static double blackFraction(Bitmap bitmap) {
        int[] pixels = pixelsOf(bitmap);
        long black = 0;
        for (int pixel : pixels) {
            if (pixel == Color.BLACK) {
                black++;
            }
        }
        return black / (double) pixels.length;
    }

    /**
     * @return the fraction of ink pixels (luma below the mid gray) within
     * the given [fromRow, toRow) horizontal band of the bitmap
     */
    private static double inkFractionOfRows(Bitmap bitmap, int fromRow,
                                            int toRow) {
        int width = bitmap.getWidth();
        int[] row = new int[width];
        long ink = 0;
        long total = 0;
        for (int y = fromRow; y < toRow; y++) {
            bitmap.getPixels(row, 0, width, 0, y, width, 1);
            for (int pixel : row) {
                int luma = (Color.red(pixel) + Color.green(pixel)
                        + Color.blue(pixel)) / 3;
                if (luma < 128) {
                    ink++;
                }
                total++;
            }
        }
        return ink / (double) total;
    }

    /**
     * @return the average (r+g+b)/3 luma of the given bitmap
     */
    private static double lumaMean(Bitmap bitmap) {
        int[] pixels = pixelsOf(bitmap);
        long sum = 0;
        for (int pixel : pixels) {
            sum += Color.red(pixel) + Color.green(pixel) + Color.blue(pixel);
        }
        return (double) sum / (3L * pixels.length);
    }

    /**
     * @return true when every pixel of the given bitmap holds the same
     * value (a broken render that flattens the map)
     */
    private static boolean isConstant(Bitmap bitmap) {
        int[] pixels = pixelsOf(bitmap);
        int first = pixels[0];
        for (int pixel : pixels) {
            if (pixel != first) {
                return false;
            }
        }
        return true;
    }

    private static void recycleShared(Bitmap bitmap) {
        if (bitmap != null && !bitmap.isRecycled()) {
            bitmap.recycle();
        }
    }

    /**
     * Decode one of the instrumented test images from res/raw, closing the
     * resource stream (decodeStream does not close it).
     */
    private static Bitmap decodeTestImage(int rawId) {
        Context context = mMLEngineProvider.getContext();
        try (InputStream in = context.getResources().openRawResource(rawId)) {
            return BitmapFactory.decodeStream(in);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to decode raw resource", e);
        }
    }

    private static int[] pixelsOf(Bitmap bitmap) {
        int[] pixels = new int[bitmap.getWidth() * bitmap.getHeight()];
        bitmap.getPixels(pixels, 0, bitmap.getWidth(), 0, 0,
                bitmap.getWidth(), bitmap.getHeight());
        return pixels;
    }
}
