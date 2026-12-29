package m.co.rh.id.a_jarwis.ml_engine.provider.component;

import static junit.framework.TestCase.assertNotNull;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Arrays;

import m.co.rh.id.a_jarwis.ml_engine.model.PhotoFilterConfig;
import m.co.rh.id.a_jarwis.ml_engine.provider.MLEngineTestProviderModule;
import m.co.rh.id.aprovider.Provider;

/**
 * Instrumented test, which will execute on an Android device.
 * The PhotoFiltersEngine facade comes from the provider (it resolves
 * MLEngineInstance, whose constructor loads OpenCV) and runs fully on the
 * in-box OpenCV modules, no downloaded model is needed — getting the engine
 * from the provider is all the setup required, it runs on a clean device
 * without downloads.
 * <p>
 * The synthetic input is a small gradient plus deterministic noise so every
 * filter — including the detail-sensitive denoise — has structure to work
 * on: each filter must produce a non-null result of the same dimensions
 * that differs from the input AND is not a constant (flat) image, the
 * passthrough (FILTER_NONE) must reproduce the input exactly, every
 * registered filter must run at every strength, and an unknown filter id
 * must fail loudly (the raw id is validated BEFORE the normalize clamp).
 * Dedicated bug-class guards pin the live-verified regressions: the
 * geometry remaps must keep every quadrant color in the frame (reduced-
 * domain coordinate grids blank the output), the dither cell must stay at
 * the 8 px Bayer scale (a resized pattern produces giant blocks) and the
 * HDR tone must never flip black to white (solid fields AND a non-flat
 * black/white split keep their sides apart through the ACES curve).
 *
 * @see <a href="http://d.android.com/tools/testing">Testing documentation</a>
 */
@RunWith(AndroidJUnit4.class)
public class PhotoFiltersEngineTest {

    private static final int TEST_BITMAP_WIDTH = 64;
    private static final int TEST_BITMAP_HEIGHT = 64;

    private static PhotoFiltersEngine mPhotoFiltersEngine;
    private static Provider mMLEngineProvider;

    @BeforeClass
    public static void beforeAnyTest() {
        Context appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        mMLEngineProvider = Provider.createProvider(appContext, new MLEngineTestProviderModule());
        mPhotoFiltersEngine = mMLEngineProvider.get(PhotoFiltersEngine.class);
    }

    @AfterClass
    public static void afterAnyTest() {
        // if provider null it means there is problem creating it
        assertNotNull(mMLEngineProvider);
        mMLEngineProvider.dispose();
    }

    /**
     * The passthrough contract: FILTER_NONE must reproduce the input pixels
     * exactly (no OpenCV round trip may shift the untouched copy)
     */
    @Test
    public void photoFilter_original() {
        Bitmap source = newTestBitmap();
        Bitmap result = null;
        try {
            int[] inputPixels = pixelsOf(source);
            result = mPhotoFiltersEngine.apply(source,
                    new PhotoFilterConfig(PhotoFilterConfig.FILTER_NONE,
                            PhotoFilterConfig.STRENGTH_DEFAULT));
            assertNotNull(result);
            assertSameDimensions(result, source);
            assertArrayEquals("the passthrough must not change any pixel",
                    inputPixels, pixelsOf(result));
        } finally {
            if (result != null) {
                result.recycle();
            }
            source.recycle();
        }
    }

    @Test
    public void photoFilter_sketch() {
        assertFilterWorks(PhotoFilterConfig.FILTER_SKETCH);
    }

    @Test
    public void photoFilter_cartoon() {
        assertFilterWorks(PhotoFilterConfig.FILTER_CARTOON);
    }

    @Test
    public void photoFilter_smooth() {
        assertFilterWorks(PhotoFilterConfig.FILTER_SMOOTH);
    }

    @Test
    public void photoFilter_enhance() {
        assertFilterWorks(PhotoFilterConfig.FILTER_ENHANCE);
    }

    @Test
    public void photoFilter_denoise() {
        assertFilterWorks(PhotoFilterConfig.FILTER_DENOISE);
    }

    @Test
    public void photoFilter_noir() {
        assertFilterWorks(PhotoFilterConfig.FILTER_NOIR);
    }

    @Test
    public void photoFilter_sepia() {
        assertFilterWorks(PhotoFilterConfig.FILTER_SEPIA);
    }

    @Test
    public void photoFilter_posterize() {
        assertFilterWorks(PhotoFilterConfig.FILTER_POSTERIZE);
    }

    @Test
    public void photoFilter_solarize() {
        assertFilterWorks(PhotoFilterConfig.FILTER_SOLARIZE);
    }

    @Test
    public void photoFilter_auto() {
        assertFilterWorks(PhotoFilterConfig.FILTER_AUTO);
    }

    /**
     * Strength-sensitivity guard for Auto (the only filter whose core is
     * strength-free — the correction math is fixed and only the blend
     * moves): the strength 1 and strength 5 outputs must DIFFER, pinning
     * the "strength control on every filter" acceptance criterion (a
     * strength-ignoring Auto passes the generic differs-from-input test
     * vacuously)
     */
    @Test
    public void photoFilter_auto_strengthSensitive() {
        Bitmap source = newTestBitmap();
        Bitmap weak = null;
        Bitmap strong = null;
        try {
            weak = mPhotoFiltersEngine.apply(source,
                    new PhotoFilterConfig(PhotoFilterConfig.FILTER_AUTO,
                            PhotoFilterConfig.STRENGTH_MIN));
            strong = mPhotoFiltersEngine.apply(source,
                    new PhotoFilterConfig(PhotoFilterConfig.FILTER_AUTO,
                            PhotoFilterConfig.STRENGTH_MAX));
            int[] weakPixels = pixelsOf(weak);
            int[] strongPixels = pixelsOf(strong);
            long difference = 0;
            for (int i = 0; i < weakPixels.length; i++) {
                difference += Math.abs(Color.red(weakPixels[i]) - Color.red(strongPixels[i]));
                difference += Math.abs(Color.green(weakPixels[i]) - Color.green(strongPixels[i]));
                difference += Math.abs(Color.blue(weakPixels[i]) - Color.blue(strongPixels[i]));
            }
            double meanAbsoluteDifference = (double) difference
                    / (3L * weakPixels.length);
            assertTrue("Auto at strength 1 and strength 5 must differ (mean "
                            + "absolute difference " + meanAbsoluteDifference
                            + " > 0.5), the strength slider must affect the result",
                    meanAbsoluteDifference > 0.5);
        } finally {
            if (weak != null) {
                weak.recycle();
            }
            if (strong != null) {
                strong.recycle();
            }
            source.recycle();
        }
    }

    @Test
    public void photoFilter_sharpen() {
        assertFilterWorks(PhotoFilterConfig.FILTER_SHARPEN);
    }

    @Test
    public void photoFilter_pixelArt() {
        assertFilterWorks(PhotoFilterConfig.FILTER_PIXEL_ART);
    }

    @Test
    public void photoFilter_glow() {
        assertFilterWorks(PhotoFilterConfig.FILTER_GLOW);
    }

    @Test
    public void photoFilter_punch() {
        assertFilterWorks(PhotoFilterConfig.FILTER_PUNCH);
    }

    @Test
    public void photoFilter_beauty() {
        assertFilterWorks(PhotoFilterConfig.FILTER_BEAUTY);
    }

    @Test
    public void photoFilter_comic() {
        assertFilterWorks(PhotoFilterConfig.FILTER_COMIC);
    }

    @Test
    public void photoFilter_vintage() {
        assertFilterWorks(PhotoFilterConfig.FILTER_VINTAGE);
    }

    @Test
    public void photoFilter_motion() {
        assertFilterWorks(PhotoFilterConfig.FILTER_MOTION);
    }

    @Test
    public void photoFilter_tiltShift() {
        assertFilterWorks(PhotoFilterConfig.FILTER_TILT_SHIFT);
    }

    @Test
    public void photoFilter_thermal() {
        assertFilterWorks(PhotoFilterConfig.FILTER_THERMAL);
    }

    @Test
    public void photoFilter_vhs() {
        assertFilterWorks(PhotoFilterConfig.FILTER_VHS);
    }

    @Test
    public void photoFilter_anaglyph() {
        assertFilterWorks(PhotoFilterConfig.FILTER_ANAGLYPH);
    }

    @Test
    public void photoFilter_dither() {
        assertFilterWorks(PhotoFilterConfig.FILTER_DITHER);
    }

    @Test
    public void photoFilter_fisheye() {
        assertFilterWorks(PhotoFilterConfig.FILTER_FISHEYE);
    }

    @Test
    public void photoFilter_kaleido() {
        assertFilterWorks(PhotoFilterConfig.FILTER_KALEIDO);
    }

    @Test
    public void photoFilter_hdrTone() {
        assertFilterWorks(PhotoFilterConfig.FILTER_HDR_TONE);
    }

    @Test
    public void photoFilter_everyStrengthWorks() {
        Bitmap source = newTestBitmap();
        try {
            for (int filter = PhotoFilterConfig.FILTER_NONE;
                 filter <= PhotoFilterConfig.FILTER_LATEST; filter++) {
                for (int strength = PhotoFilterConfig.STRENGTH_MIN;
                     strength <= PhotoFilterConfig.STRENGTH_MAX; strength++) {
                    Bitmap result = null;
                    try {
                        result = mPhotoFiltersEngine.apply(source,
                                new PhotoFilterConfig(filter, strength));
                        assertNotNull("filter " + filter + " strength " + strength
                                + " produced no result", result);
                        assertSameDimensions(result, source);
                        assertFalse("filter " + filter + " strength " + strength
                                        + " produced a constant image",
                                isConstant(result));
                    } finally {
                        if (result != null) {
                            result.recycle();
                        }
                    }
                }
            }
        } finally {
            source.recycle();
        }
    }

    @Test
    public void photoFilter_unknownFilterThrows() {
        Bitmap source = newTestBitmap();
        try {
            // the unknown id is set POST-construction: the constructor's
            // normalize() is the deserialization safety net and folds an
            // out-of-range id into the passthrough before the engine ever
            // sees it, while setFilter does not normalize — so the raw
            // unknown id genuinely reaches apply()'s pre-normalize
            // registry check and must fail loudly there
            PhotoFilterConfig config = new PhotoFilterConfig();
            config.setFilter(PhotoFilterConfig.FILTER_LATEST + 99);
            try {
                mPhotoFiltersEngine.apply(source, config);
                fail("an unknown filter id must throw");
            } catch (IllegalArgumentException expected) {
                // the documented failure style of the engine facades for a
                // bad filter id (checked before the normalize clamp)
            }
        } finally {
            source.recycle();
        }
    }

    /**
     * Geometry bug class guard: every quadrant color of a 4-quadrant input
     * must still occupy a meaningful fraction (> 5%) of the output — a
     * remap map whose coordinates left the source domain (the reduced-
     * domain grid bug) blanks whole regions of the frame
     */
    @Test
    public void photoFilter_fisheye_keepsQuadrants() {
        assertQuadrantsSurvive(PhotoFilterConfig.FILTER_FISHEYE);
    }

    @Test
    public void photoFilter_kaleido_keepsQuadrants() {
        assertQuadrantsSurvive(PhotoFilterConfig.FILTER_KALEIDO);
    }

    /**
     * Dither bug class guard: a solid mid-gray input must dither into BOTH
     * colors at a near-50/50 split with short monochrome runs (an 8 px
     * Bayer cell stays under the bound; the giant-block tiling bug scaled
     * the cells to the image size and produced row runs far above it). The
     * input is deliberately larger than 8*N so a wrong per-cell scale
     * cannot hide under the bound. Runs at strength 3 (the 1-bit Bayer
     * grid)
     */
    @Test
    public void photoFilter_dither_grayStipple() {
        assertDitherStipple(PhotoFilterConfig.STRENGTH_DEFAULT);
    }

    /**
     * The strength 4 variant of the stipple guard, covering
     * {@code halftoneTable()} — the halftone-screen threshold grid (Bayer
     * blended 50/50 with the per-cell radial dot ramp) must keep the same
     * near-50/50 split and cell-scale runs on a solid mid-gray
     */
    @Test
    public void photoFilter_dither_halftoneStipple() {
        assertDitherStipple(PhotoFilterConfig.STRENGTH_DEFAULT + 1);
    }

    private static void assertDitherStipple(int strength) {
        int size = 192;
        Bitmap source = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Bitmap result = null;
        try {
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    source.setPixel(x, y, Color.rgb(128, 128, 128));
                }
            }
            result = mPhotoFiltersEngine.apply(source,
                    new PhotoFilterConfig(PhotoFilterConfig.FILTER_DITHER,
                            strength));
            assertNotNull(result);
            assertSameDimensions(result, source);
            int[] pixels = pixelsOf(result);
            int black = 0;
            int white = 0;
            for (int pixel : pixels) {
                if (pixel == Color.BLACK) {
                    black++;
                } else if (pixel == Color.WHITE) {
                    white++;
                }
            }
            assertTrue("the dithered gray must contain both colors, black="
                    + black + " white=" + white, black > 0 && white > 0);
            double blackFraction = (double) black / pixels.length;
            assertTrue("the black fraction " + blackFraction
                            + " must be near the mid-gray split (0.5 +- 0.2)",
                    blackFraction >= 0.3 && blackFraction <= 0.7);
            assertTrue("the longest monochrome run " + longestMonochromeRun(result)
                            + " px must stay at the cell scale (<= 16 px)",
                    longestMonochromeRun(result) <= 16);
        } finally {
            if (result != null) {
                result.recycle();
            }
            source.recycle();
        }
    }

    /**
     * HDR bug class guards: tonemapping must never flip black to white —
     * solid black stays (near) black, solid white stays (near) white, and
     * a NON-FLAT split field must keep both sides apart (the guard that
     * pins the symptom class of the dropped Drago round-trip glue: the
     * inversion showed only inside real content, which the solid-field
     * tests alone never exercised because a solid input carries no
     * structure to invert)
     */
    @Test
    public void photoFilter_hdr_blackStaysBlack() {
        assertSolidFieldStays("black", Color.BLACK, 32, true);
    }

    @Test
    public void photoFilter_hdr_whiteStaysWhite() {
        assertSolidFieldStays("white", Color.WHITE, 200, false);
    }

    @Test
    public void photoFilter_hdr_splitStaysSplit() {
        int half = TEST_BITMAP_WIDTH / 2;
        Bitmap source = splitField();
        Bitmap result = null;
        try {
            result = mPhotoFiltersEngine.apply(source,
                    new PhotoFilterConfig(PhotoFilterConfig.FILTER_HDR_TONE,
                            PhotoFilterConfig.STRENGTH_DEFAULT));
            assertNotNull(result);
            assertSameDimensions(result, source);
            int[] pixels = pixelsOf(result);
            long leftSum = 0;
            long rightSum = 0;
            for (int y = 0; y < TEST_BITMAP_HEIGHT; y++) {
                for (int x = 0; x < TEST_BITMAP_WIDTH; x++) {
                    int pixel = pixels[y * TEST_BITMAP_WIDTH + x];
                    int luma = (Color.red(pixel) + Color.green(pixel)
                            + Color.blue(pixel)) / 3;
                    if (x < half) {
                        leftSum += luma;
                    } else {
                        rightSum += luma;
                    }
                }
            }
            double leftMean = (double) leftSum
                    / (half * TEST_BITMAP_HEIGHT);
            double rightMean = (double) rightSum
                    / (half * TEST_BITMAP_HEIGHT);
            assertTrue("the black half mean " + leftMean
                    + " must stay dark (< 64)", leftMean < 64);
            assertTrue("the white half mean " + rightMean
                    + " must stay bright (> 180)", rightMean > 180);
        } finally {
            if (result != null) {
                result.recycle();
            }
            source.recycle();
        }
    }

    /**
     * HDR chroma guard: a hue assertion — the luma-only field guards
     * cannot catch a channel inversion class (yellow rendered pink on
     * device through the dropped Drago glue); the ACES LUT must keep a
     * pure yellow field red+green dominant and blue at (near) zero
     */
    @Test
    public void photoFilter_hdr_yellowKeepsHue() {
        Bitmap source = solidField(Color.rgb(255, 255, 0));
        Bitmap result = null;
        try {
            result = mPhotoFiltersEngine.apply(source,
                    new PhotoFilterConfig(PhotoFilterConfig.FILTER_HDR_TONE,
                            PhotoFilterConfig.STRENGTH_DEFAULT));
            assertNotNull(result);
            double[] means = channelMeans(result);
            assertTrue("the yellow field red channel mean " + means[0]
                    + " must stay >= 200", means[0] >= 200);
            assertTrue("the yellow field green channel mean " + means[1]
                    + " must stay >= 200", means[1] >= 200);
            assertTrue("the yellow field blue channel mean " + means[2]
                    + " must stay <= 100", means[2] <= 100);
        } finally {
            if (result != null) {
                result.recycle();
            }
            source.recycle();
        }
    }

    /**
     * Flat-region uniformity guard: a pure LUT must map equal inputs to
     * equal outputs, so each region of the split field stays EXACTLY
     * uniform after the filter (any per-pixel state or float glue would
     * spread shades inside a constant region)
     */
    @Test
    public void photoFilter_hdr_splitRegionsStayUniform() {
        int half = TEST_BITMAP_WIDTH / 2;
        Bitmap source = splitField();
        Bitmap result = null;
        try {
            result = mPhotoFiltersEngine.apply(source,
                    new PhotoFilterConfig(PhotoFilterConfig.FILTER_HDR_TONE,
                            PhotoFilterConfig.STRENGTH_DEFAULT));
            assertNotNull(result);
            assertSameDimensions(result, source);
            int[] pixels = pixelsOf(result);
            int blackShade = -1;
            int whiteShade = -1;
            boolean blackUniform = true;
            boolean whiteUniform = true;
            for (int y = 0; y < TEST_BITMAP_HEIGHT; y++) {
                for (int x = 0; x < TEST_BITMAP_WIDTH; x++) {
                    int pixel = pixels[y * TEST_BITMAP_WIDTH + x];
                    if (x < half) {
                        if (blackShade == -1) {
                            blackShade = pixel;
                        } else if (pixel != blackShade) {
                            blackUniform = false;
                        }
                    } else {
                        if (whiteShade == -1) {
                            whiteShade = pixel;
                        } else if (pixel != whiteShade) {
                            whiteUniform = false;
                        }
                    }
                }
            }
            assertTrue("the black region must stay exactly uniform (one shade)",
                    blackUniform);
            assertTrue("the white region must stay exactly uniform (one shade)",
                    whiteUniform);
        } finally {
            if (result != null) {
                result.recycle();
            }
            source.recycle();
        }
    }

    /**
     * Apply the HDR filter to a solid field and assert its luma mean stays
     * on the given side of the given bound
     */
    private static void assertSolidFieldStays(String name, int color,
                                              int bound, boolean below) {
        Bitmap source = solidField(color);
        Bitmap result = null;
        try {
            result = mPhotoFiltersEngine.apply(source,
                    new PhotoFilterConfig(PhotoFilterConfig.FILTER_HDR_TONE,
                            PhotoFilterConfig.STRENGTH_DEFAULT));
            assertNotNull(result);
            double mean = lumaMean(result);
            if (below) {
                assertTrue("the " + name + " field mean " + mean
                        + " must stay below " + bound, mean < bound);
            } else {
                assertTrue("the " + name + " field mean " + mean
                        + " must stay above " + bound, mean > bound);
            }
        } finally {
            if (result != null) {
                result.recycle();
            }
            source.recycle();
        }
    }

    private static Bitmap solidField(int color) {
        Bitmap bitmap = Bitmap.createBitmap(TEST_BITMAP_WIDTH, TEST_BITMAP_HEIGHT,
                Bitmap.Config.ARGB_8888);
        for (int y = 0; y < TEST_BITMAP_HEIGHT; y++) {
            for (int x = 0; x < TEST_BITMAP_WIDTH; x++) {
                bitmap.setPixel(x, y, color);
            }
        }
        return bitmap;
    }

    /**
     * @return a non-flat field: the left half solid black, the right half
     * solid white
     */
    private static Bitmap splitField() {
        Bitmap bitmap = Bitmap.createBitmap(TEST_BITMAP_WIDTH, TEST_BITMAP_HEIGHT,
                Bitmap.Config.ARGB_8888);
        int half = TEST_BITMAP_WIDTH / 2;
        for (int y = 0; y < TEST_BITMAP_HEIGHT; y++) {
            for (int x = 0; x < TEST_BITMAP_WIDTH; x++) {
                bitmap.setPixel(x, y, x < half ? Color.BLACK : Color.WHITE);
            }
        }
        return bitmap;
    }

    /**
     * @return the average red/green/blue channel values of the given
     * bitmap as {meanRed, meanGreen, meanBlue}
     */
    private static double[] channelMeans(Bitmap bitmap) {
        int[] pixels = pixelsOf(bitmap);
        long red = 0;
        long green = 0;
        long blue = 0;
        for (int pixel : pixels) {
            red += Color.red(pixel);
            green += Color.green(pixel);
            blue += Color.blue(pixel);
        }
        int count = pixels.length;
        return new double[]{
                (double) red / count,
                (double) green / count,
                (double) blue / count
        };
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
     * @return the longest run of identical consecutive pixels within any
     * row of the given bitmap
     */
    private static int longestMonochromeRun(Bitmap bitmap) {
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int[] row = new int[width];
        int longest = 1;
        for (int y = 0; y < height; y++) {
            bitmap.getPixels(row, 0, width, 0, y, width, 1);
            int run = 1;
            for (int x = 1; x < width; x++) {
                if (row[x] == row[x - 1]) {
                    run++;
                    if (run > longest) {
                        longest = run;
                    }
                } else {
                    run = 1;
                }
            }
        }
        return longest;
    }

    /**
     * 64x64 input with 4 distinct quadrant colors; every quadrant color
     * must still occupy a meaningful fraction (> 5%) of the output
     */
    private static void assertQuadrantsSurvive(int filter) {
        int[] quadrantColors = {Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW};
        Bitmap source = Bitmap.createBitmap(TEST_BITMAP_WIDTH, TEST_BITMAP_HEIGHT,
                Bitmap.Config.ARGB_8888);
        Bitmap result = null;
        try {
            int half = TEST_BITMAP_WIDTH / 2;
            for (int qy = 0; qy < 2; qy++) {
                for (int qx = 0; qx < 2; qx++) {
                    int color = quadrantColors[qy * 2 + qx];
                    for (int y = 0; y < half; y++) {
                        for (int x = 0; x < half; x++) {
                            source.setPixel(qx * half + x, qy * half + y, color);
                        }
                    }
                }
            }
            result = mPhotoFiltersEngine.apply(source,
                    new PhotoFilterConfig(filter, PhotoFilterConfig.STRENGTH_DEFAULT));
            assertNotNull(result);
            assertSameDimensions(result, source);
            int[] pixels = pixelsOf(result);
            int[] counts = new int[4];
            for (int pixel : pixels) {
                for (int q = 0; q < 4; q++) {
                    if (pixel == quadrantColors[q]) {
                        counts[q]++;
                        break;
                    }
                }
            }
            for (int q = 0; q < 4; q++) {
                assertTrue("quadrant color " + Integer.toHexString(quadrantColors[q])
                                + " covers only " + (100 * counts[q] / pixels.length)
                                + "% of the output, every quadrant must survive the remap",
                        counts[q] > pixels.length / 20);
            }
        } finally {
            if (result != null) {
                result.recycle();
            }
            source.recycle();
        }
    }

    /**
     * Assert the given filter produces a non-null result of the same
     * dimensions that differs from the input and is not a constant image
     */
    private static void assertFilterWorks(int filter) {
        Bitmap source = newTestBitmap();
        Bitmap result = null;
        try {
            int[] inputPixels = pixelsOf(source);
            result = mPhotoFiltersEngine.apply(source,
                    new PhotoFilterConfig(filter, PhotoFilterConfig.STRENGTH_DEFAULT));
            assertNotNull(result);
            assertSameDimensions(result, source);
            assertFalse("the filtered output must differ from the input",
                    Arrays.equals(inputPixels, pixelsOf(result)));
            assertFalse("the filtered output must not be a constant image",
                    isConstant(result));
        } finally {
            if (result != null) {
                result.recycle();
            }
            source.recycle();
        }
    }

    private static void assertSameDimensions(Bitmap result, Bitmap source) {
        assertEquals(source.getWidth(), result.getWidth());
        assertEquals(source.getHeight(), result.getHeight());
    }

    /**
     * @return true when every pixel of the given bitmap holds the same
     * value (a broken filter that flattens the image)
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

    /**
     * @return a synthetic ARGB_8888 test image: a gradient plus
     * deterministic noise so every filter (including the detail-sensitive
     * denoise) has structure to work on
     */
    private static Bitmap newTestBitmap() {
        Bitmap bitmap = Bitmap.createBitmap(TEST_BITMAP_WIDTH, TEST_BITMAP_HEIGHT,
                Bitmap.Config.ARGB_8888);
        for (int y = 0; y < TEST_BITMAP_HEIGHT; y++) {
            for (int x = 0; x < TEST_BITMAP_WIDTH; x++) {
                int noise = (x * 31 + y * 17) % 64;
                int r = Math.min(255, x * 4 + noise);
                int g = Math.min(255, y * 4 + noise);
                int b = Math.min(255, (x + y) * 2 + noise);
                bitmap.setPixel(x, y, Color.rgb(r, g, b));
            }
        }
        return bitmap;
    }

    private static int[] pixelsOf(Bitmap bitmap) {
        int[] pixels = new int[bitmap.getWidth() * bitmap.getHeight()];
        bitmap.getPixels(pixels, 0, bitmap.getWidth(), 0, 0,
                bitmap.getWidth(), bitmap.getHeight());
        return pixels;
    }
}
