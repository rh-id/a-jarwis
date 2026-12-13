package m.co.rh.id.a_jarwis.ml_engine.provider.component;

import static junit.framework.TestCase.assertNotNull;
import static junit.framework.TestCase.assertNull;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import java.io.File;

import m.co.rh.id.a_jarwis.ml_engine.model.BackgroundSpec;
import m.co.rh.id.a_jarwis.ml_engine.provider.MLEngineTestProviderModule;
import m.co.rh.id.aprovider.Provider;

/**
 * Instrumented test of {@link BackgroundComposer}, which will execute on
 * an Android device, verifying the fused background base layers and the
 * shared subject compositing with a synthetic CV_8U mask (no model, no
 * network): the solid colour fill keeps the mask edges (background colour
 * outside the mask, original pixel inside), the gradient shows its two
 * colours top/bottom, the shadow darkens the base beneath and beyond the
 * subject edge (offset down-right), TYPE_NONE stays the transparent
 * background and an undecodable photo spec throws instead of handing out
 * a null base.
 */
@RunWith(AndroidJUnit4.class)
public class BackgroundComposerTest {

    /**
     * Side length of the synthetic square test image and mask
     */
    private static final int TEST_SIZE = 64;
    /**
     * The synthetic mask rectangle: a white (255) rect on black background
     * covering the middle half of the frame
     */
    private static final int MASK_INSET = 16;

    private static BackgroundComposer mBackgroundComposer;
    private static Provider mMLEngineProvider;

    @BeforeClass
    public static void beforeAnyTest() {
        Context appContext = InstrumentationRegistry.getInstrumentation()
                .getTargetContext();
        mMLEngineProvider = Provider.createProvider(appContext,
                new MLEngineTestProviderModule());
        mBackgroundComposer = mMLEngineProvider.get(BackgroundComposer.class);
    }

    @AfterClass
    public static void afterAnyTest() {
        // if provider null it means there is problem creating it
        assertNotNull(mMLEngineProvider);
        mMLEngineProvider.dispose();
    }

    /**
     * The synthetic CV_8U mask: white (255) rectangle covering the middle
     * half, black (0) everywhere else
     */
    private static Mat createSyntheticMask() {
        Mat mask = new Mat(TEST_SIZE, TEST_SIZE, CvType.CV_8U,
                Scalar.all(0));
        Imgproc.rectangle(mask,
                new Point(MASK_INSET, MASK_INSET),
                new Point(TEST_SIZE - MASK_INSET - 1, TEST_SIZE - MASK_INSET - 1),
                new Scalar(255), -1);
        return mask;
    }

    /**
     * A solid green original: the composited subject centre must stay this
     * green, the background must show the base layer colour instead
     */
    private static Bitmap createSolidOriginal() {
        Bitmap bitmap = Bitmap.createBitmap(TEST_SIZE, TEST_SIZE,
                Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(Color.GREEN);
        return bitmap;
    }

    /**
     * TYPE_COLOR fills the background with the spec colour while the mask
     * edges stay: the corner outside the mask reads the spec colour, the
     * centre inside the mask keeps the original pixel.
     */
    @Test
    public void buildBase_colorFillsBackgroundKeepsMaskEdges() throws Exception {
        Mat mask = createSyntheticMask();
        Bitmap original = createSolidOriginal();
        Bitmap base = null;
        Bitmap result = null;
        try {
            base = mBackgroundComposer.buildBase(TEST_SIZE, TEST_SIZE, mask,
                    new BackgroundSpec(Color.RED));
            assertNotNull(base);
            assertEquals(TEST_SIZE, base.getWidth());
            assertEquals(TEST_SIZE, base.getHeight());
            assertTrue("background corner must be the spec colour",
                    sameColor(Color.RED, base.getPixel(0, 0)));
            result = mBackgroundComposer.compositeSubject(original, mask, base);
            assertEquals(Bitmap.Config.ARGB_8888, result.getConfig());
            assertTrue("corner outside the mask must be the spec colour",
                    sameColor(Color.RED, result.getPixel(0, 0)));
            assertTrue("centre inside the mask must keep the original pixel",
                    sameColor(Color.GREEN,
                            result.getPixel(TEST_SIZE / 2, TEST_SIZE / 2)));
            int cornerAlpha = Color.alpha(result.getPixel(0, 0));
            int centreAlpha = Color.alpha(
                    result.getPixel(TEST_SIZE / 2, TEST_SIZE / 2));
            assertTrue("background corner must stay opaque", cornerAlpha == 255);
            assertTrue("subject centre must stay opaque", centreAlpha == 255);
        } finally {
            if (base != null) {
                base.recycle();
            }
            if (result != null) {
                result.recycle();
            }
            mask.release();
            original.recycle();
        }
    }

    /**
     * TYPE_GRADIENT interpolates from the top colour to the bottom colour
     * outside the mask: the top frame reads the top colour, the bottom
     * frame reads the bottom colour.
     */
    @Test
    public void buildBase_gradientShowsTopAndBottomColors() throws Exception {
        Mat mask = createSyntheticMask();
        Bitmap original = createSolidOriginal();
        Bitmap base = null;
        Bitmap result = null;
        try {
            base = mBackgroundComposer.buildBase(TEST_SIZE, TEST_SIZE, mask,
                    new BackgroundSpec(Color.RED, Color.BLUE));
            assertNotNull(base);
            // sample the top and bottom frame outside the mask rect (the
            // gradient interpolates vertically across the whole base)
            int topPixel = base.getPixel(TEST_SIZE / 2, 2);
            int bottomPixel = base.getPixel(TEST_SIZE / 2, TEST_SIZE - 3);
            assertTrue("top background must be close to the top colour",
                    sameColorWithin(40, Color.RED, topPixel));
            assertTrue("bottom background must be close to the bottom colour",
                    sameColorWithin(40, Color.BLUE, bottomPixel));
            result = mBackgroundComposer.compositeSubject(original, mask, base);
            assertTrue("top composited background must be close to the top colour",
                    sameColorWithin(40, Color.RED, result.getPixel(2, 2)));
            assertTrue("bottom composited background must be close to the bottom colour",
                    sameColorWithin(40, Color.BLUE,
                            result.getPixel(2, TEST_SIZE - 3)));
            assertTrue("centre inside the mask must keep the original pixel",
                    sameColor(Color.GREEN,
                            result.getPixel(TEST_SIZE / 2, TEST_SIZE / 2)));
        } finally {
            if (base != null) {
                base.recycle();
            }
            if (result != null) {
                result.recycle();
            }
            mask.release();
            original.recycle();
        }
    }

    /**
     * The shadow darkens the base below the subject: with the shadow
     * enabled the pixels beneath and beyond the down-right offset of the
     * mask rect are darker than the same pixels of the shadowless base
     * (the blur of the shifted mask reaches there, the mask rect corner is
     * at 47 and the offset is ~2% of 64 = 1 px).
     */
    @Test
    public void buildBase_shadowDarkensBeneathSubject() throws Exception {
        Mat mask = createSyntheticMask();
        BackgroundSpec spec = new BackgroundSpec(Color.WHITE);
        BackgroundSpec shadowSpec = new BackgroundSpec(Color.WHITE);
        shadowSpec.setShadow(true);
        Bitmap base = null;
        Bitmap shadowBase = null;
        try {
            base = mBackgroundComposer.buildBase(TEST_SIZE, TEST_SIZE, mask,
                    spec);
            shadowBase = mBackgroundComposer.buildBase(TEST_SIZE, TEST_SIZE,
                    mask, shadowSpec);
            assertNotNull(base);
            assertNotNull(shadowBase);
            // sample points beneath the mask rect edge (the mask rect ends
            // at 47): straight beneath it and diagonally down-right of it,
            // both inside the blurred shifted shadow's reach
            int beneathX = MASK_INSET + 8;
            int beneathY = TEST_SIZE - MASK_INSET + 3;
            int diagonalX = TEST_SIZE - MASK_INSET + 3;
            int diagonalY = TEST_SIZE - MASK_INSET + 3;
            assertTrue("straight shadow region must be darker",
                    base.getPixel(beneathX, beneathY)
                            != shadowBase.getPixel(beneathX, beneathY));
            assertTrue("diagonal shadow region must be darker",
                    brightness(base.getPixel(diagonalX, diagonalY))
                            - brightness(shadowBase.getPixel(diagonalX, diagonalY))
                            >= 10);
            // the shadow must not darken the far corner outside its blur
            // reach (top-left frame, opposite side of the offset)
            assertTrue("far corner must stay untouched",
                    sameColorWithin(3, base.getPixel(2, 2),
                            shadowBase.getPixel(2, 2)));
        } finally {
            if (base != null) {
                base.recycle();
            }
            if (shadowBase != null) {
                shadowBase.recycle();
            }
            mask.release();
        }
    }

    /**
     * TYPE_NONE reserves the null return: no base at all, and the shared
     * composite with a null fused base is the transparent background
     * result (the subject centre opaque, the background corner
     * transparent).
     */
    @Test
    public void buildBase_typeNoneReturnsNull() throws Exception {
        Mat mask = createSyntheticMask();
        Bitmap original = createSolidOriginal();
        Bitmap result = null;
        try {
            assertNull(mBackgroundComposer.buildBase(TEST_SIZE, TEST_SIZE,
                    mask, new BackgroundSpec()));
            // a null spec behaves as TYPE_NONE too
            assertNull(mBackgroundComposer.buildBase(TEST_SIZE, TEST_SIZE,
                    mask, null));
            result = mBackgroundComposer.compositeSubject(original, mask, null);
            assertTrue("background corner must be transparent",
                    Color.alpha(result.getPixel(0, 0)) == 0);
            assertTrue("subject centre must stay opaque",
                    Color.alpha(result.getPixel(TEST_SIZE / 2, TEST_SIZE / 2))
                            == 255);
            assertTrue("subject centre must keep the original pixel",
                    sameColor(Color.GREEN,
                            result.getPixel(TEST_SIZE / 2, TEST_SIZE / 2)));
        } finally {
            if (result != null) {
                result.recycle();
            }
            mask.release();
            original.recycle();
        }
    }

    /**
     * A TYPE_PHOTO spec with an undecodable uri THROWS (never a null
     * base: a null base under a PHOTO spec would export a black JPEG).
     */
    @Test
    public void buildBase_undecodablePhotoThrows() {
        Mat mask = createSyntheticMask();
        try {
            File missing = new File(
                    mMLEngineProvider.getContext().getCacheDir(),
                    "background_photo_missing_test.jpg");
            BackgroundSpec spec =
                    new BackgroundSpec(Uri.fromFile(missing).toString());
            try {
                mBackgroundComposer.buildBase(TEST_SIZE, TEST_SIZE, mask, spec);
                fail("an undecodable photo background must throw");
            } catch (Exception expected) {
                // the documented photo decode failure contract
                assertNotNull(expected.getMessage());
            }
        } finally {
            mask.release();
        }
    }

    private static int brightness(int argb) {
        return (Color.red(argb) + Color.green(argb) + Color.blue(argb)) / 3;
    }

    private static boolean sameColor(int expected, int actual) {
        return sameColorWithin(0, expected, actual);
    }

    private static boolean sameColorWithin(int tolerance, int expected,
                                          int actual) {
        return Math.abs(Color.red(expected) - Color.red(actual)) <= tolerance
                && Math.abs(Color.green(expected) - Color.green(actual)) <= tolerance
                && Math.abs(Color.blue(expected) - Color.blue(actual)) <= tolerance;
    }
}
