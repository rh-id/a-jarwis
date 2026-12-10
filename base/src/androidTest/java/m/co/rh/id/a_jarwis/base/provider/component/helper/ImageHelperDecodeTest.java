package m.co.rh.id.a_jarwis.base.provider.component.helper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;

import androidx.exifinterface.media.ExifInterface;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Random;

import m.co.rh.id.alogger.AndroidLogger;
import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.aprovider.Provider;
import m.co.rh.id.aprovider.ProviderModule;
import m.co.rh.id.aprovider.ProviderRegistry;

/**
 * Instrumented tests of the ImageHelper decode entry points on non-image and
 * synthetic image files.
 * <p>
 * decodeGarbageBytesThrows guards the decode failure contract: a file holding
 * random bytes is not decodable, so decodeDownscaledBitmap and
 * decodeFullBitmap must throw an IOException instead of ever returning a null
 * bitmap (the callers treat a returned bitmap as non-null, a null would only
 * surface as a downstream NullPointerException).
 * <p>
 * roundTripPreservesOrientation is the sanity counterpart: a small synthetic
 * landscape bitmap saved through createImageTempFile decodes back with its
 * expected (non-rotated) bounds.
 */
@RunWith(AndroidJUnit4.class)
public class ImageHelperDecodeTest {

    private static final String GARBAGE_FILE_PREFIX = "decode_garbage_";
    private static final String ROUNDTRIP_FILE_NAME = "decode_roundtrip.jpg";
    private static final String ORIENTED_FILE_PREFIX = "decode_oriented_";
    /**
     * Size of the asymmetric orientation test pattern, both divisible by
     * {@link #DOWNSCALED_IN_SAMPLE_SIZE} so each downscaled pixel covers
     * whole source blocks
     */
    private static final int SOURCE_WIDTH = 64;
    private static final int SOURCE_HEIGHT = 32;
    /**
     * The inSampleSize the downscaled decode resolves for the
     * SOURCE_WIDTH x SOURCE_HEIGHT source with maxDimension 16, each
     * downscaled pixel then covers a 4x4 source block
     */
    private static final int DOWNSCALED_IN_SAMPLE_SIZE = 4;
    /**
     * Sample points inside the test pattern color regions, each at least 2px
     * away from every color boundary so JPEG edge smearing cannot flake the
     * assertions (the 4x4 source block around each point is a single color)
     */
    private static final int RED_INSIDE_X = 12;
    private static final int RED_INSIDE_Y = 8;
    private static final int GREEN_INSIDE_X = 54;
    private static final int GREEN_INSIDE_Y = 26;
    private static final int WHITE_TOP_RIGHT_X = 62;
    private static final int WHITE_TOP_RIGHT_Y = 2;
    private static final int WHITE_BOTTOM_LEFT_X = 1;
    private static final int WHITE_BOTTOM_LEFT_Y = 29;
    /**
     * JPEG 4:2:0 chroma subsampling and DCT rounding can shift region
     * interior pixels a few steps away from the drawn constant (the red and
     * green regions are smaller than a 16x16 chroma block, so no sample
     * point fully escapes the chroma ringing of the nearby region edges),
     * the pixel assertions allow this tolerance, RED, GREEN and WHITE still
     * differ by far more than it
     */
    private static final int JPEG_CHANNEL_TOLERANCE = 8;

    private static Provider mProvider;
    private static ImageHelper mImageHelper;

    @BeforeClass
    public static void beforeAnyTest() {
        Context appContext = InstrumentationRegistry.getInstrumentation()
                .getTargetContext();
        mProvider = Provider.createProvider(appContext,
                new ImageHelperTestProviderModule());
        mImageHelper = mProvider.get(ImageHelper.class);
    }

    @AfterClass
    public static void afterAnyTest() {
        if (mProvider != null) {
            mProvider.dispose();
        }
    }

    /**
     * A temp file filled with random bytes must make both decode methods
     * throw an IOException (never a null return), the file is deleted after
     * the assertions
     */
    @Test
    public void decodeGarbageBytesThrows() throws IOException {
        Context appContext = InstrumentationRegistry.getInstrumentation()
                .getTargetContext();
        File garbageFile = File.createTempFile(GARBAGE_FILE_PREFIX,
                ".jpg", appContext.getCacheDir());
        try {
            byte[] garbage = new byte[2048];
            new Random(42).nextBytes(garbage);
            try (FileOutputStream outputStream = new FileOutputStream(garbageFile)) {
                outputStream.write(garbage);
            }
            Uri garbageUri = Uri.fromFile(garbageFile);
            assertThrows(IOException.class,
                    () -> mImageHelper.decodeDownscaledBitmap(garbageUri, 1280));
            assertThrows(IOException.class,
                    () -> mImageHelper.decodeFullBitmap(garbageUri));
        } finally {
            garbageFile.delete();
        }
    }

    /**
     * A 64x32 landscape bitmap saved via createImageTempFile decodes back
     * non-null with the same orientation bounds (64 wide, 32 high)
     */
    @Test
    public void roundTripPreservesOrientation() throws IOException {
        Bitmap source = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888);
        File tempFile = null;
        Bitmap decoded = null;
        try {
            Canvas canvas = new Canvas(source);
            canvas.drawColor(Color.WHITE);
            Paint paint = new Paint();
            paint.setColor(Color.RED);
            canvas.drawRect(8, 8, 56, 24, paint);
            tempFile = mImageHelper.createImageTempFile(
                    ROUNDTRIP_FILE_NAME, source);
            decoded = mImageHelper.decodeDownscaledBitmap(
                    Uri.fromFile(tempFile), 1280);
            assertNotNull("the decoded bitmap must not be null", decoded);
            assertEquals("the decoded width must match the source", 64,
                    decoded.getWidth());
            assertEquals("the decoded height must match the source", 32,
                    decoded.getHeight());
            System.out.println("IMAGE_HELPER_TEST: roundTrip decoded="
                    + decoded.getWidth() + "x" + decoded.getHeight()
                    + " from " + tempFile.getName());
        } finally {
            if (decoded != null) {
                decoded.recycle();
            }
            if (tempFile != null) {
                tempFile.delete();
            }
            source.recycle();
        }
    }

    /**
     * Covers GitHub issue #13: EXIF flip orientations were ignored because
     * the decode only mapped the pure rotation values. A strongly asymmetric
     * test pattern (the red rect and the green marker have different margins
     * on every side, so no orientation mirrors onto another) is written as a
     * JPEG and tagged with each orientation value 1..8, both decode entry
     * points must then return the pattern rotated AND mirrored accordingly:
     * expected dimensions, red/green placement and white opposite corners at
     * full resolution, plus the same placement on the inSampleSize=4
     * downscaled decode where the orientation transform is composed after
     * the power-of-2 downsampling. The tagged temp file is deleted after the
     * assertions
     */
    @Test
    public void decodeAppliesAllExifOrientations() throws IOException {
        Context appContext = InstrumentationRegistry.getInstrumentation()
                .getTargetContext();
        for (int orientation = ExifInterface.ORIENTATION_NORMAL;
             orientation <= ExifInterface.ORIENTATION_ROTATE_270;
             orientation++) {
            Bitmap source = Bitmap.createBitmap(SOURCE_WIDTH, SOURCE_HEIGHT,
                    Bitmap.Config.ARGB_8888);
            File tempFile = null;
            Bitmap fullBitmap = null;
            Bitmap downscaledBitmap = null;
            try {
                drawOrientationTestPattern(source);
                tempFile = File.createTempFile(ORIENTED_FILE_PREFIX,
                        ".jpg", appContext.getCacheDir());
                try (FileOutputStream outputStream = new FileOutputStream(tempFile)) {
                    source.compress(Bitmap.CompressFormat.JPEG, 100, outputStream);
                }
                // insert the APP1 EXIF segment holding the orientation being tested
                ExifInterface exifInterface = new ExifInterface(
                        tempFile.getAbsolutePath());
                exifInterface.setAttribute(ExifInterface.TAG_ORIENTATION,
                        String.valueOf(orientation));
                exifInterface.saveAttributes();
                Uri orientedUri = Uri.fromFile(tempFile);
                fullBitmap = mImageHelper.decodeFullBitmap(orientedUri);
                downscaledBitmap = mImageHelper.decodeDownscaledBitmap(
                        orientedUri, 16);
                assertDecodedOrientation(orientation, fullBitmap, downscaledBitmap);
                System.out.println("IMAGE_HELPER_TEST: exifOrientation=" + orientation
                        + " full=" + fullBitmap.getWidth() + "x" + fullBitmap.getHeight()
                        + " downscaled=" + downscaledBitmap.getWidth() + "x"
                        + downscaledBitmap.getHeight());
            } finally {
                if (downscaledBitmap != null) {
                    downscaledBitmap.recycle();
                }
                if (fullBitmap != null) {
                    fullBitmap.recycle();
                }
                if (tempFile != null) {
                    tempFile.delete();
                }
                source.recycle();
            }
        }
    }

    /**
     * Draws the asymmetric orientation test pattern: a white canvas, a red
     * rect with margins (left 2, right 34, top 2, bottom 16) and a green
     * marker near the bottom right, no side of the pattern mirrors onto
     * itself so all 8 EXIF orientations produce distinct pixel arrangements
     */
    private static void drawOrientationTestPattern(Bitmap bitmap) {
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(Color.WHITE);
        Paint paint = new Paint();
        paint.setColor(Color.RED);
        canvas.drawRect(2, 2, 30, 16, paint);
        paint.setColor(Color.GREEN);
        canvas.drawRect(52, 22, 62, 30, paint);
    }

    /**
     * Maps a test pattern pixel to its expected position in the decoded
     * bitmap after the given EXIF orientation is applied, following the
     * same rotate + flip combinations the decode applies
     */
    private static int[] expectedPoint(int exifOrientation, int x, int y) {
        switch (exifOrientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                return new int[]{SOURCE_WIDTH - 1 - x, y};
            case ExifInterface.ORIENTATION_ROTATE_180:
                return new int[]{SOURCE_WIDTH - 1 - x, SOURCE_HEIGHT - 1 - y};
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                return new int[]{x, SOURCE_HEIGHT - 1 - y};
            case ExifInterface.ORIENTATION_TRANSPOSE:
                return new int[]{y, x};
            case ExifInterface.ORIENTATION_ROTATE_90:
                return new int[]{SOURCE_HEIGHT - 1 - y, x};
            case ExifInterface.ORIENTATION_TRANSVERSE:
                return new int[]{SOURCE_HEIGHT - 1 - y, SOURCE_WIDTH - 1 - x};
            case ExifInterface.ORIENTATION_ROTATE_270:
                return new int[]{y, SOURCE_WIDTH - 1 - x};
            case ExifInterface.ORIENTATION_NORMAL:
            default:
                return new int[]{x, y};
        }
    }

    /**
     * Asserts both decodes of the tagged test pattern match the given EXIF
     * orientation: the dimensions (width/height swapped for the transposing
     * orientations 5..8), the red rect and green marker placement and white
     * at opposite corners so a mirrored or unrotated result cannot pass.
     * The downscaled assertions divide the expected full decode position by
     * {@link #DOWNSCALED_IN_SAMPLE_SIZE}, each downscaled pixel then covers
     * a 4x4 source block that is a single color
     */
    private static void assertDecodedOrientation(int exifOrientation,
                                                 Bitmap fullBitmap,
                                                 Bitmap downscaledBitmap) {
        boolean swapped = exifOrientation >= ExifInterface.ORIENTATION_TRANSPOSE;
        assertEquals("full decode width must match orientation " + exifOrientation,
                swapped ? SOURCE_HEIGHT : SOURCE_WIDTH, fullBitmap.getWidth());
        assertEquals("full decode height must match orientation " + exifOrientation,
                swapped ? SOURCE_WIDTH : SOURCE_HEIGHT, fullBitmap.getHeight());
        assertEquals("downscaled decode width must match orientation "
                        + exifOrientation,
                swapped ? SOURCE_HEIGHT / DOWNSCALED_IN_SAMPLE_SIZE
                        : SOURCE_WIDTH / DOWNSCALED_IN_SAMPLE_SIZE,
                downscaledBitmap.getWidth());
        assertEquals("downscaled decode height must match orientation "
                        + exifOrientation,
                swapped ? SOURCE_WIDTH / DOWNSCALED_IN_SAMPLE_SIZE
                        : SOURCE_HEIGHT / DOWNSCALED_IN_SAMPLE_SIZE,
                downscaledBitmap.getHeight());
        assertPatternPixel(fullBitmap, exifOrientation, RED_INSIDE_X, RED_INSIDE_Y,
                Color.RED, 1, "red rect");
        assertPatternPixel(fullBitmap, exifOrientation, GREEN_INSIDE_X, GREEN_INSIDE_Y,
                Color.GREEN, 1, "green marker");
        assertPatternPixel(fullBitmap, exifOrientation, WHITE_TOP_RIGHT_X,
                WHITE_TOP_RIGHT_Y, Color.WHITE, 1, "white top right corner");
        assertPatternPixel(fullBitmap, exifOrientation, WHITE_BOTTOM_LEFT_X,
                WHITE_BOTTOM_LEFT_Y, Color.WHITE, 1, "white bottom left corner");
        assertPatternPixel(downscaledBitmap, exifOrientation, RED_INSIDE_X,
                RED_INSIDE_Y, Color.RED, DOWNSCALED_IN_SAMPLE_SIZE, "red rect");
        assertPatternPixel(downscaledBitmap, exifOrientation, GREEN_INSIDE_X,
                GREEN_INSIDE_Y, Color.GREEN, DOWNSCALED_IN_SAMPLE_SIZE, "green marker");
        assertPatternPixel(downscaledBitmap, exifOrientation, WHITE_TOP_RIGHT_X,
                WHITE_TOP_RIGHT_Y, Color.WHITE, DOWNSCALED_IN_SAMPLE_SIZE,
                "white top right corner");
        assertPatternPixel(downscaledBitmap, exifOrientation, WHITE_BOTTOM_LEFT_X,
                WHITE_BOTTOM_LEFT_Y, Color.WHITE, DOWNSCALED_IN_SAMPLE_SIZE,
                "white bottom left corner");
    }

    /**
     * Asserts the given test pattern point is decoded with the expected color
     * (within {@link #JPEG_CHANNEL_TOLERANCE} per channel) at the position
     * the EXIF orientation maps it to (divided by the scale of the decode,
     * 1 for the full decode)
     */
    private static void assertPatternPixel(Bitmap decoded, int exifOrientation,
                                           int x, int y, int expectedColor,
                                           int scale, String pointName) {
        int[] point = expectedPoint(exifOrientation, x, y);
        int expectedX = point[0] / scale;
        int expectedY = point[1] / scale;
        int actualColor = decoded.getPixel(expectedX, expectedY);
        assertEquals(pointName + " must stay opaque at (" + expectedX + ", "
                        + expectedY + ") for orientation " + exifOrientation,
                255, Color.alpha(actualColor));
        assertChannelClose(pointName + " red channel must match at (" + expectedX
                        + ", " + expectedY + ") for orientation " + exifOrientation,
                Color.red(expectedColor), Color.red(actualColor));
        assertChannelClose(pointName + " green channel must match at (" + expectedX
                        + ", " + expectedY + ") for orientation " + exifOrientation,
                Color.green(expectedColor), Color.green(actualColor));
        assertChannelClose(pointName + " blue channel must match at (" + expectedX
                        + ", " + expectedY + ") for orientation " + exifOrientation,
                Color.blue(expectedColor), Color.blue(actualColor));
    }

    private static void assertChannelClose(String message, int expected, int actual) {
        assertTrue(message + " expected around " + expected + " but was "
                + actual, Math.abs(expected - actual) <= JPEG_CHANNEL_TOLERANCE);
    }

    /**
     * Registers only the components this test needs: the logger first (the
     * helper constructors resolve it, the BaseProviderModule registers it
     * before the helpers for the same reason), then the same helper
     * registrations the BaseProviderModule performs
     */
    private static class ImageHelperTestProviderModule implements ProviderModule {

        @Override
        public void provides(ProviderRegistry providerRegistry, Provider provider) {
            providerRegistry.register(ILogger.class,
                    () -> new AndroidLogger(ILogger.VERBOSE));
            providerRegistry.register(FileHelper.class, () -> new FileHelper(provider));
            providerRegistry.register(ImageHelper.class, () -> new ImageHelper(provider));
        }

        @Override
        public void dispose(Provider provider) {
            // nothing to dispose
        }
    }
}
