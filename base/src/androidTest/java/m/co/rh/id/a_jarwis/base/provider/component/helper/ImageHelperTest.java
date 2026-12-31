package m.co.rh.id.a_jarwis.base.provider.component.helper;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import androidx.exifinterface.media.ExifInterface;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Random;

import m.co.rh.id.a_jarwis.base.test.R;
import m.co.rh.id.alogger.AndroidLogger;
import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.aprovider.Provider;
import m.co.rh.id.aprovider.ProviderModule;
import m.co.rh.id.aprovider.ProviderRegistry;

/**
 * Instrumented tests of {@link ImageHelper}: the decode entry points on
 * non-image and synthetic image files — including the API 36 16-bit-PNG
 * decode normalization regression — and the issue #33 metadata, strip and
 * GPS contracts.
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
 * <p>
 * jpegStripRemovesPrivacyTagsAndKeepsPixels is the core proof: a synthetic
 * JPEG fixture carrying GPS, identity (make/model/serial/lens/owner), date,
 * free-text and XMP tags plus an embedded EXIF thumbnail strips down to a
 * file whose FRESH ExifInterface holds none of the privacy tags while the
 * orientation survives (the decode-display contract) and the decoded pixels
 * are bitmap-identical to the original (the LOSSLESS contract — androidx
 * rewrites only the metadata segments, the scan data is untouched). The
 * thumbnail assertion PINS the observed androidx 1.4.2 behavior: the
 * embedded thumbnail SURVIVES the strip because saveAttributes re-embeds
 * the parsed thumbnail bytes and the library offers no thumbnail-erase API
 * (the known limitation the page's footnote states — a listed-tag strip
 * never touches the thumbnail IFD entries).
 * <p>
 * alreadyCleanJpegIsNotRewritten guards the skip-rewrite contract: a file
 * carrying no listed tag is returned as a byte-identical copy
 * (saveAttributes is never invoked). pngStripReencodesAndKeepsAlpha covers
 * the non-writable-input path: the PNG (with an alpha channel and a written
 * EXIF chunk) re-encodes clean as PNG, keeps the alpha and loses the EXIF,
 * while webpStripLosslessRemovesTagsAndKeepsPixels proves the WebP LOSSLESS
 * path (androidx writes WebP metadata): tags removed, pixels identical,
 * format kept.
 * gpsSummaryHonestWithoutLocationPermission pins the GPS states: on
 * API 29+ a denied permission reports UNAVAILABLE (the system redaction is
 * byte-indistinguishable from absence) while the granted read of a file
 * (unredacted by construction) returns the fixture coordinates.
 * canonicalUriResolutionIsHonest is the live-E2E repro
 * regression: a photo-picker uri must reach the unredacted GPS through the
 * canonical MediaStore bridge (the picker serves redacted bytes by default
 * and the permission does not un-redact its path).
 * grantedNotEnsuredReadReportsUnavailable covers the granted-but-not-proven
 * fallback (a FileProvider source whose bridge cannot apply) reporting
 * UNAVAILABLE without a crash, and pickerMediaIdExtraction pins the pure
 * picker-id parsing. insertImageFileSavesIntoJarwisAlbum exercises the
 * raw-byte save path end to end against the real MediaStore. GPS redaction
 * of OTHER apps' media is intentionally not asserted here — the app's own
 * inserts always come back unredacted, that leaves it to live E2E.
 */
@RunWith(AndroidJUnit4.class)
public class ImageHelperTest {

    private static final String GARBAGE_FILE_PREFIX = "decode_garbage_";
    private static final String ROUNDTRIP_FILE_NAME = "decode_roundtrip.jpg";
    private static final String ORIENTED_FILE_PREFIX = "decode_oriented_";
    private static final String PNG_16BIT_FILE_PREFIX = "decode_16bit_";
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
    private static final String FIXTURE_FILE_PREFIX = "metadata_fixture_";
    private static final String CLEAN_FILE_PREFIX = "metadata_clean_";
    /** The album every MediaHelper save must land in on API 29+ */
    private static final String ALBUM_RELATIVE_PATH = "Pictures/Jarwis";
    /** GPS fixture coordinates written as dd/1,mm/1,ss/1 rationals */
    private static final double FIXTURE_LATITUDE = 52.5;
    private static final double FIXTURE_LONGITUDE = 13.4166666;
    /**
     * The standard XMP APP1 namespace marker, byte-scanned in the strip
     * tests so the removal of the separate XMP APP1 segment is proven at
     * the raw byte level (the androidx attribute read alone cannot
     * distinguish the EXIF Xmp tag from the APP1 segment carrying it)
     */
    private static final String XMP_APP1_MARKER = "http://ns.adobe.com/xap";

    private static Provider mProvider;
    private static ImageHelper mImageHelper;
    private static MediaHelper mMediaHelper;

    @BeforeClass
    public static void beforeAnyTest() {
        Context appContext = InstrumentationRegistry.getInstrumentation()
                .getTargetContext();
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            // the MediaStore byte insert on API 28 and below writes to the
            // shared storage MediaStore, grant the runtime permission (the
            // test APK declares it, scoped storage makes it unused on 29+);
            // the shell command is async, drain its output to EOF so the
            // grant completes before the first insert runs (the
            // MediaHelperTest pattern)
            try (InputStream commandOutput = new ParcelFileDescriptor.AutoCloseInputStream(
                    InstrumentationRegistry.getInstrumentation().getUiAutomation()
                            .executeShellCommand("pm grant " + appContext.getPackageName()
                                    + " android.permission.WRITE_EXTERNAL_STORAGE"))) {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int n;
                while ((n = commandOutput.read(chunk)) != -1) {
                    buffer.write(chunk, 0, n);
                }
            } catch (IOException e) {
                // a failed output drain must not fail the test setup
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // the unredacted require-original bridge is only proven when
            // ACCESS_MEDIA_LOCATION is held by the test target (the
            // permission it declares in its androidTest manifest), grant it
            // the same drained shell-command way so the grant completes
            // before the first bridge runs
            try (InputStream commandOutput = new ParcelFileDescriptor.AutoCloseInputStream(
                    InstrumentationRegistry.getInstrumentation().getUiAutomation()
                            .executeShellCommand("pm grant " + appContext.getPackageName()
                                    + " android.permission.ACCESS_MEDIA_LOCATION"))) {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int n;
                while ((n = commandOutput.read(chunk)) != -1) {
                    buffer.write(chunk, 0, n);
                }
            } catch (IOException e) {
                // a failed output drain must not fail the test setup
            }
        }
        mProvider = Provider.createProvider(appContext,
                new ImageHelperTestProviderModule());
        mImageHelper = mProvider.get(ImageHelper.class);
        mMediaHelper = mProvider.get(MediaHelper.class);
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
     * Covers the API 36 decode regression: for a 16-bit-depth RGBA PNG the
     * inPreferredConfig ARGB_8888 decode is only a HINT (the decode hands out
     * a wider config instead), and OpenCV's Utils.bitmapToMat asserts the
     * bitmap format to be RGBA_8888 or RGB_565, so every OpenCV editor failed
     * for such an input. The committed 16-bit fixture is copied to a temp
     * file and decoded through BOTH entry points (the shared
     * decodeFileDescriptor choke point), each result must carry the
     * normalized ARGB_8888 config and keep the fixture bounds
     */
    @Test
    public void decode16BitPng_configNormalized() throws IOException {
        Context appContext = InstrumentationRegistry.getInstrumentation()
                .getTargetContext();
        File pngFile = File.createTempFile(PNG_16BIT_FILE_PREFIX,
                ".png", appContext.getCacheDir());
        Bitmap fullBitmap = null;
        Bitmap downscaledBitmap = null;
        try {
            try (InputStream inputStream = appContext.getResources()
                    .openRawResource(R.raw.decode_16bit_rgba);
                 FileOutputStream outputStream = new FileOutputStream(pngFile)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = inputStream.read(buffer)) != -1) {
                    outputStream.write(buffer, 0, read);
                }
            }
            Uri pngUri = Uri.fromFile(pngFile);
            fullBitmap = mImageHelper.decodeFullBitmap(pngUri);
            downscaledBitmap = mImageHelper.decodeDownscaledBitmap(pngUri, 64);
            assertNotNull("the full decode of the 16-bit PNG must not be null",
                    fullBitmap);
            assertNotNull("the downscaled decode of the 16-bit PNG must not "
                    + "be null", downscaledBitmap);
            assertEquals("the full decode config must be normalized to "
                    + "ARGB_8888", Bitmap.Config.ARGB_8888,
                    fullBitmap.getConfig());
            assertEquals("the downscaled decode config must be normalized to "
                    + "ARGB_8888", Bitmap.Config.ARGB_8888,
                    downscaledBitmap.getConfig());
            assertEquals("the full decode must keep the fixture width", 64,
                    fullBitmap.getWidth());
            assertEquals("the full decode must keep the fixture height", 64,
                    fullBitmap.getHeight());
            assertEquals("the downscaled decode must keep the fixture width",
                    64, downscaledBitmap.getWidth());
            assertEquals("the downscaled decode must keep the fixture height",
                    64, downscaledBitmap.getHeight());
            System.out.println("IMAGE_HELPER_TEST: decode16BitPng full="
                    + fullBitmap.getWidth() + "x" + fullBitmap.getHeight()
                    + " config=" + fullBitmap.getConfig()
                    + " downscaled=" + downscaledBitmap.getWidth() + "x"
                    + downscaledBitmap.getHeight() + " config="
                    + downscaledBitmap.getConfig());
        } finally {
            if (downscaledBitmap != null) {
                downscaledBitmap.recycle();
            }
            if (fullBitmap != null) {
                fullBitmap.recycle();
            }
            pngFile.delete();
        }
    }

    /**
     * The tagged JPEG strip removes every privacy tag, preserves the
     * orientation and the pixels (sameAs), and the embedded EXIF thumbnail
     * survives (the pinned androidx behavior, see the class javadoc)
     */
    @Test
    public void jpegStripRemovesPrivacyTagsAndKeepsPixels() throws IOException {
        Context appContext = InstrumentationRegistry.getInstrumentation()
                .getTargetContext();
        File fixtureFile = createTaggedJpegFixture(appContext, FIXTURE_FILE_PREFIX);
        File cleanedFile = null;
        Bitmap originalBitmap = null;
        Bitmap cleanedBitmap = null;
        try {
            ImageHelper.StripResult stripResult = mImageHelper.stripMetadata(
                    appContext.getContentResolver(), Uri.fromFile(fixtureFile),
                    false, 90);
            cleanedFile = stripResult.getCleanedFile();
            assertNotNull("the strip must produce a cleaned file", cleanedFile);
            assertEquals("a tagged JPEG strips losslessly as JPEG",
                    "image/jpeg", stripResult.getMimeType());
            assertTrue("the tagged fixture must strip more than one tag",
                    stripResult.getStrippedTagCount() > 1);
            // a FRESH ExifInterface on the cleaned file must hold none of
            // the stripped fields
            ExifInterface cleanedExif =
                    new ExifInterface(cleanedFile.getAbsolutePath());
            assertNull("the GPS lat/long must be gone",
                    cleanedExif.getLatLong());
            assertNull("the GPS latitude tag must be gone",
                    cleanedExif.getAttribute(ExifInterface.TAG_GPS_LATITUDE));
            assertNull("the GPS longitude tag must be gone",
                    cleanedExif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE));
            assertNull("the make tag must be gone",
                    cleanedExif.getAttribute(ExifInterface.TAG_MAKE));
            assertNull("the model tag must be gone",
                    cleanedExif.getAttribute(ExifInterface.TAG_MODEL));
            assertNull("the software tag must be gone",
                    cleanedExif.getAttribute(ExifInterface.TAG_SOFTWARE));
            assertNull("the date-time-original tag must be gone",
                    cleanedExif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL));
            assertNull("the maker note must be gone",
                    cleanedExif.getAttribute(ExifInterface.TAG_MAKER_NOTE));
            assertNull("the body serial number must be gone",
                    cleanedExif.getAttribute(ExifInterface.TAG_BODY_SERIAL_NUMBER));
            assertNull("the camera owner name must be gone",
                    cleanedExif.getAttribute(ExifInterface.TAG_CAMERA_OWNER_NAME));
            assertNull("the lens make must be gone",
                    cleanedExif.getAttribute(ExifInterface.TAG_LENS_MAKE));
            assertNull("the user comment must be gone",
                    cleanedExif.getAttribute(ExifInterface.TAG_USER_COMMENT));
            assertNull("the image description must be gone",
                    cleanedExif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION));
            assertNull("the XMP tag (EXIF AND APP1) must be gone",
                    cleanedExif.getAttribute(ExifInterface.TAG_XMP));
            // byte-level proof that the separate XMP APP1 segment is gone:
            // the fixture must carry the standard XMP namespace marker
            // before the strip (the check must not be vacuous) and the
            // cleaned bytes must not carry it after
            String fixtureBytes = new String(readFileBytes(fixtureFile),
                    StandardCharsets.US_ASCII);
            String cleanedBytes = new String(readFileBytes(cleanedFile),
                    StandardCharsets.US_ASCII);
            assertTrue("the fixture must carry the XMP APP1 marker before "
                            + "the strip",
                    fixtureBytes.contains(XMP_APP1_MARKER));
            assertFalse("no XMP APP1 marker may survive the strip",
                    cleanedBytes.contains(XMP_APP1_MARKER));
            assertEquals("the orientation must survive the strip (a stripped "
                            + "orientation would display the copy sideways)",
                    ExifInterface.ORIENTATION_ROTATE_180,
                    cleanedExif.getAttributeInt(ExifInterface.TAG_ORIENTATION,
                            ExifInterface.ORIENTATION_UNDEFINED));
            // PINNED androidx behavior (verified against the 1.4.2 source:
            // saveAttributes keeps the parsed thumbnail bytes in memory and
            // the JPEG writer re-embeds them into the rewritten IFD1): the
            // embedded thumbnail survives the strip, the library has no
            // thumbnail-erase API — the page footnote states this limitation
            assertTrue("the embedded EXIF thumbnail survives the strip "
                    + "(pinned androidx behavior, no erase API exists)",
                    cleanedExif.hasThumbnail());
            // the LOSSLESS proof: identical pixels
            originalBitmap = decodeBitmap(fixtureFile);
            cleanedBitmap = decodeBitmap(cleanedFile);
            assertNotNull(originalBitmap);
            assertNotNull(cleanedBitmap);
            assertTrue("the cleaned copy must be pixel-identical to the "
                    + "original (metadata-only rewrite)", originalBitmap.sameAs(cleanedBitmap));
            System.out.println("IMAGE_HELPER_METADATA_TEST: jpegStrip ok stripped="
                    + stripResult.getStrippedTagCount() + " thumbnailSurvived="
                    + cleanedExif.hasThumbnail());
        } finally {
            if (cleanedBitmap != null) {
                cleanedBitmap.recycle();
            }
            if (originalBitmap != null) {
                originalBitmap.recycle();
            }
            if (cleanedFile != null) {
                cleanedFile.delete();
            }
            fixtureFile.delete();
        }
    }

    /**
     * A JPEG carrying no listed tag strips with a zero count and the
     * "cleaned" file is a byte-identical copy of the source (the
     * saveAttributes rewrite is skipped for an already-clean file)
     */
    @Test
    public void alreadyCleanJpegIsNotRewritten() throws IOException {
        Context appContext = InstrumentationRegistry.getInstrumentation()
                .getTargetContext();
        Bitmap source = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888);
        source.eraseColor(Color.BLUE);
        File fixtureFile = File.createTempFile(CLEAN_FILE_PREFIX, ".jpg",
                appContext.getCacheDir());
        File cleanedFile = null;
        try {
            try (FileOutputStream outputStream = new FileOutputStream(fixtureFile)) {
                source.compress(Bitmap.CompressFormat.JPEG, 100, outputStream);
            }
            ImageHelper.StripResult stripResult = mImageHelper.stripMetadata(
                    appContext.getContentResolver(), Uri.fromFile(fixtureFile),
                    false, 90);
            cleanedFile = stripResult.getCleanedFile();
            assertNotNull(cleanedFile);
            assertEquals("an already-clean file must strip nothing", 0,
                    stripResult.getStrippedTagCount());
            assertArrayEquals("an already-clean file must come back "
                    + "byte-identical (no rewrite)",
                    readFileBytes(fixtureFile), readFileBytes(cleanedFile));
            System.out.println("IMAGE_HELPER_METADATA_TEST: alreadyCleanJpegIsNotRewritten ok");
        } finally {
            if (cleanedFile != null) {
                cleanedFile.delete();
            }
            fixtureFile.delete();
            source.recycle();
        }
    }

    /**
     * The PNG strip (a written EXIF chunk on an alpha-carrying PNG) must
     * re-encode clean as PNG, keep the alpha channel and lose the EXIF
     */
    @Test
    public void pngStripReencodesAndKeepsAlpha() throws IOException {
        Context appContext = InstrumentationRegistry.getInstrumentation()
                .getTargetContext();
        // an alpha-carrying pattern: transparent background, a translucent
        // red rect (a JPEG fixture would flatten this)
        Bitmap source = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        source.eraseColor(Color.TRANSPARENT);
        Canvas canvas = new Canvas(source);
        Paint paint = new Paint();
        paint.setColor(Color.argb(128, 255, 0, 0));
        canvas.drawRect(8, 8, 56, 56, paint);
        File fixtureFile = File.createTempFile(FIXTURE_FILE_PREFIX, ".png",
                appContext.getCacheDir());
        File cleanedFile = null;
        Bitmap cleanedBitmap = null;
        try {
            try (FileOutputStream outputStream = new FileOutputStream(fixtureFile)) {
                source.compress(Bitmap.CompressFormat.PNG, 100, outputStream);
            }
            // write an EXIF chunk into the PNG (androidx supports PNG
            // metadata since 1.3)
            ExifInterface fixtureExif =
                    new ExifInterface(fixtureFile.getAbsolutePath());
            fixtureExif.setAttribute(ExifInterface.TAG_GPS_LATITUDE,
                    "52/1,30/1,0/1");
            fixtureExif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N");
            fixtureExif.setAttribute(ExifInterface.TAG_MAKE, "TestMake");
            fixtureExif.saveAttributes();
            ImageHelper.StripResult stripResult = mImageHelper.stripMetadata(
                    appContext.getContentResolver(), Uri.fromFile(fixtureFile),
                    false, 90);
            cleanedFile = stripResult.getCleanedFile();
            assertNotNull(cleanedFile);
            assertEquals("an alpha-carrying PNG must re-encode as PNG",
                    "image/png", stripResult.getMimeType());
            // a fresh read on the cleaned PNG must find no EXIF (the re-encode
            // starts from a bare bitmap)
            ExifInterface cleanedExif =
                    new ExifInterface(cleanedFile.getAbsolutePath());
            assertNull("the PNG EXIF chunk must be gone after the re-encode",
                    cleanedExif.getAttribute(ExifInterface.TAG_GPS_LATITUDE));
            assertNull("the make tag must be gone after the re-encode",
                    cleanedExif.getAttribute(ExifInterface.TAG_MAKE));
            // the alpha channel must survive the re-encode
            cleanedBitmap = decodeBitmap(cleanedFile);
            assertNotNull(cleanedBitmap);
            assertTrue("the cleaned PNG must keep its alpha channel",
                    cleanedBitmap.hasAlpha());
            System.out.println("IMAGE_HELPER_METADATA_TEST: pngStripReencodesAndKeepsAlpha ok");
        } finally {
            if (cleanedBitmap != null) {
                cleanedBitmap.recycle();
            }
            if (cleanedFile != null) {
                cleanedFile.delete();
            }
            fixtureFile.delete();
            source.recycle();
        }
    }

    /**
     * WebP takes the LOSSLESS strip path (androidx 1.4.2 supports metadata
     * WRITING for exactly JPEG, PNG and WebP — the WebP fixture EXIF is
     * written through the same androidx saveAttributes): the tagged WebP
     * strips to a file whose fresh ExifInterface holds none of the privacy
     * tags while the orientation survives, the decoded pixels are
     * bitmap-identical to the original (metadata-only rewrite) and the
     * output format stays WebP
     */
    @Test
    @SuppressWarnings("deprecation")
    public void webpStripLosslessRemovesTagsAndKeepsPixels() throws IOException {
        Context appContext = InstrumentationRegistry.getInstrumentation()
                .getTargetContext();
        Bitmap source = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(source);
        canvas.drawColor(Color.WHITE);
        Paint paint = new Paint();
        paint.setColor(Color.RED);
        canvas.drawRect(8, 8, 56, 40, paint);
        File fixtureFile = File.createTempFile(FIXTURE_FILE_PREFIX, ".webp",
                appContext.getCacheDir());
        File cleanedFile = null;
        Bitmap originalBitmap = null;
        Bitmap cleanedBitmap = null;
        try {
            try (FileOutputStream outputStream = new FileOutputStream(fixtureFile)) {
                source.compress(Bitmap.CompressFormat.WEBP, 100, outputStream);
            }
            // write the EXIF payload through androidx (WebP is one of the
            // three formats androidx can write metadata of)
            ExifInterface fixtureExif =
                    new ExifInterface(fixtureFile.getAbsolutePath());
            fixtureExif.setAttribute(ExifInterface.TAG_ORIENTATION,
                    String.valueOf(ExifInterface.ORIENTATION_ROTATE_180));
            fixtureExif.setAttribute(ExifInterface.TAG_MAKE, "TestMake");
            fixtureExif.setAttribute(ExifInterface.TAG_MODEL, "TestModel");
            fixtureExif.setAttribute(ExifInterface.TAG_GPS_LATITUDE,
                    "52/1,30/1,0/1");
            fixtureExif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N");
            fixtureExif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE,
                    "13/1,25/1,0/1");
            fixtureExif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "E");
            fixtureExif.setAttribute(ExifInterface.TAG_XMP,
                    "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">"
                            + "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">"
                            + "<rdf:Description rdf:about=\"\"/>"
                            + "</rdf:RDF></x:xmpmeta>");
            fixtureExif.saveAttributes();
            ImageHelper.StripResult stripResult = mImageHelper.stripMetadata(
                    appContext.getContentResolver(), Uri.fromFile(fixtureFile),
                    false, 90);
            cleanedFile = stripResult.getCleanedFile();
            assertNotNull("the strip must produce a cleaned file", cleanedFile);
            assertEquals("a tagged WebP strips losslessly as WebP",
                    "image/webp", stripResult.getMimeType());
            assertTrue("the tagged WebP fixture must strip more than one tag",
                    stripResult.getStrippedTagCount() > 1);
            // a FRESH ExifInterface on the cleaned file must hold none of
            // the stripped fields while the orientation survives
            ExifInterface cleanedExif =
                    new ExifInterface(cleanedFile.getAbsolutePath());
            assertNull("the GPS lat/long must be gone",
                    cleanedExif.getLatLong());
            assertNull("the GPS latitude tag must be gone",
                    cleanedExif.getAttribute(ExifInterface.TAG_GPS_LATITUDE));
            assertNull("the make tag must be gone",
                    cleanedExif.getAttribute(ExifInterface.TAG_MAKE));
            assertNull("the model tag must be gone",
                    cleanedExif.getAttribute(ExifInterface.TAG_MODEL));
            assertNull("the XMP tag must be gone",
                    cleanedExif.getAttribute(ExifInterface.TAG_XMP));
            assertFalse("no XMP APP1 marker may survive the strip",
                    new String(readFileBytes(cleanedFile),
                            StandardCharsets.US_ASCII).contains(XMP_APP1_MARKER));
            assertEquals("the orientation must survive the WebP strip",
                    ExifInterface.ORIENTATION_ROTATE_180,
                    cleanedExif.getAttributeInt(ExifInterface.TAG_ORIENTATION,
                            ExifInterface.ORIENTATION_UNDEFINED));
            // the LOSSLESS proof: identical pixels
            originalBitmap = decodeBitmap(fixtureFile);
            cleanedBitmap = decodeBitmap(cleanedFile);
            assertNotNull(originalBitmap);
            assertNotNull(cleanedBitmap);
            assertTrue("the cleaned WebP must be pixel-identical to the "
                    + "original (metadata-only rewrite)",
                    originalBitmap.sameAs(cleanedBitmap));
            // the output format must still be WebP
            android.graphics.BitmapFactory.Options boundsOptions =
                    new android.graphics.BitmapFactory.Options();
            boundsOptions.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(
                    cleanedFile.getAbsolutePath(), boundsOptions);
            assertEquals("the cleaned output must still decode as WebP",
                    "image/webp", boundsOptions.outMimeType);
            System.out.println("IMAGE_HELPER_METADATA_TEST: webpStripLosslessRemovesTagsAndKeepsPixels ok stripped="
                    + stripResult.getStrippedTagCount());
        } finally {
            if (cleanedBitmap != null) {
                cleanedBitmap.recycle();
            }
            if (originalBitmap != null) {
                originalBitmap.recycle();
            }
            if (cleanedFile != null) {
                cleanedFile.delete();
            }
            fixtureFile.delete();
            source.recycle();
        }
    }

    /**
     * The GPS tri-state of the summary: on API 29+ a denied location
     * permission reports UNAVAILABLE (never "none" — the redaction is
     * byte-indistinguishable from absence), the granted read returns the
     * fixture coordinates; below Q the EXIF GPS is always readable
     */
    @Test
    public void gpsSummaryHonestWithoutLocationPermission() throws IOException {
        Context appContext = InstrumentationRegistry.getInstrumentation()
                .getTargetContext();
        File fixtureFile = createTaggedJpegFixture(appContext, FIXTURE_FILE_PREFIX);
        try {
            ImageHelper.ExifSummary deniedSummary = mImageHelper.readExifSummary(
                    appContext.getContentResolver(), Uri.fromFile(fixtureFile),
                    false);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                assertEquals("a denied permission on API 29+ must report the "
                                + "location as unavailable",
                        ImageHelper.GPS_STATE_UNAVAILABLE,
                        deniedSummary.getGpsState());
            } else {
                // below Q no redaction exists, the GPS is readable
                assertEquals(ImageHelper.GPS_STATE_VALUE,
                        deniedSummary.getGpsState());
            }
            ImageHelper.ExifSummary grantedSummary = mImageHelper.readExifSummary(
                    appContext.getContentResolver(), Uri.fromFile(fixtureFile),
                    true);
            assertEquals("the granted read must report the fixture GPS",
                    ImageHelper.GPS_STATE_VALUE, grantedSummary.getGpsState());
            assertEquals(FIXTURE_LATITUDE, grantedSummary.getGpsLatitude(), 0.001);
            assertEquals(FIXTURE_LONGITUDE, grantedSummary.getGpsLongitude(), 0.001);
            assertTrue("the tagged fixture must carry a positive field count",
                    grantedSummary.getMetadataTagCount() > 1);
            System.out.println("IMAGE_HELPER_METADATA_TEST: gpsSummaryHonestWithoutLocationPermission ok");
        } finally {
            fixtureFile.delete();
        }
    }

    /**
     * Pure coverage of the photo-picker media id extraction: the picker uri
     * of the live repro yields its media id, a plain MediaStore document
     * uri, a foreign authority, a path without a trailing "/media/" and a
     * non-numeric id all yield no match
     */
    @Test
    public void pickerMediaIdExtraction() {
        assertEquals("the repro picker uri must yield its media id", "88",
                ImageHelper.extractPickerMediaId(Uri.parse(
                        "content://media/picker_get_content/0/"
                                + "com.android.providers.media.photopicker/media/88")));
        assertNull("a plain MediaStore document uri is not a picker uri",
                ImageHelper.extractPickerMediaId(Uri.parse(
                        "content://media/external/images/media/88")));
        assertNull("a non-numeric media id must not match",
                ImageHelper.extractPickerMediaId(Uri.parse(
                        "content://media/picker_get_content/0/"
                                + "com.android.providers.media.photopicker/media/not-a-number")));
        assertNull("a foreign authority must not match",
                ImageHelper.extractPickerMediaId(Uri.parse(
                        "content://some.other.provider/picker/media/88")));
        assertNull("a picker uri without a trailing /media/ must not match",
                ImageHelper.extractPickerMediaId(Uri.parse(
                        "content://media/picker_get_content/0/media")));
        System.out.println("IMAGE_HELPER_METADATA_TEST: pickerMediaIdExtraction ok");
    }

    /**
     * The canonical-MediaStore resolution path (the machinery the
     * photo-picker fallback of {@code resolveReadableUri} relies on): the
     * tagged fixture is inserted into the real MediaStore (an app-owned
     * row) and read back through its canonical
     * content://media/external/images/media/&lt;id&gt; uri with the location
     * permission granted. The summary must be HONEST either way the
     * platform's getMediaUri access check decides: a proven-unredacted read
     * (when the environment allows the bridge — MediaProvider gates it on
     * the photo picker's GRANT TABLE, so an instrumentation run without a
     * real picker interaction is refused, see the live repro where the
     * granted picker uri passed the check before the translation threw)
     * reports the fixture GPS as VALUE with the exact fixture coordinates,
     * a refused bridge reports UNAVAILABLE — it must NEVER report NONE (a
     * false "no location data") and never a zeroed-redaction 0.0/0.0
     * coordinate. The picker-granted VALUE path stays with live E2E (the
     * gps_test.jpg tile flow). API 29+ only, below Q no redaction exists.
     * The inserted entry is deleted afterwards, the test owns it.
     */
    @Test
    public void canonicalUriResolutionIsHonest() throws IOException {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            // no redaction and no picker uris below Q
            return;
        }
        Context appContext = InstrumentationRegistry.getInstrumentation()
                .getTargetContext();
        File fixtureFile = createTaggedJpegFixture(appContext, FIXTURE_FILE_PREFIX);
        Uri insertedUri = null;
        try {
            // insert the tagged bytes through the raw-byte save path so the
            // MediaStore row carries the fixture's EXIF (and its GPS)
            String title = "metadata_helper_test_" + System.currentTimeMillis()
                    + ".jpg";
            String stringUrl = mMediaHelper.insertImageFile(fixtureFile, title,
                    title, Bitmap.CompressFormat.JPEG);
            assertNotNull("the fixture insert must return the row url",
                    stringUrl);
            insertedUri = Uri.parse(stringUrl);
            assertEquals("the insert must land on the canonical images form",
                    "content://media/external/images/media/",
                    insertedUri.toString().substring(0,
                            insertedUri.toString().lastIndexOf('/') + 1));
            ImageHelper.ExifSummary summary = mImageHelper.readExifSummary(
                    appContext.getContentResolver(), insertedUri, true);
            int gpsState = summary.getGpsState();
            assertTrue("the canonical read must be honest: proven-unredacted "
                            + "VALUE or refused UNAVAILABLE, never NONE/HIDDEN (was "
                            + gpsState + ")",
                    gpsState == ImageHelper.GPS_STATE_VALUE
                            || gpsState == ImageHelper.GPS_STATE_UNAVAILABLE);
            if (gpsState == ImageHelper.GPS_STATE_VALUE) {
                // the bridge was permitted by this environment, the exact
                // fixture coordinates must have come through
                assertEquals(FIXTURE_LATITUDE, summary.getGpsLatitude(), 0.001);
                assertEquals(FIXTURE_LONGITUDE, summary.getGpsLongitude(), 0.001);
            }
            System.out.println("IMAGE_HELPER_METADATA_TEST: canonicalUriResolutionIsHonest ok state="
                    + gpsState);
        } finally {
            if (insertedUri != null) {
                // the test owns the inserted entry, clean it up
                appContext.getContentResolver().delete(insertedUri, null, null);
            }
            fixtureFile.delete();
        }
    }

    /**
     * The granted-but-NOT-ensured path (no crash): the fixture is served
     * through the test's own {@link MetadataFixtureProvider} — a content
     * source whose unredacted bridge fails (a non-MediaProvider authority
     * the getMediaUri bridge cannot resolve) while the plain read still
     * works. On API 29+ the summary must report the GPS as UNAVAILABLE (a
     * non-picker source cannot be proven unredacted, the HIDDEN wording is
     * reserved for photo-picker uris) and never as a value or an absence;
     * below Q the GPS is plainly readable.
     */
    @Test
    public void grantedNotEnsuredReadReportsUnavailable() throws IOException {
        Context appContext = InstrumentationRegistry.getInstrumentation()
                .getTargetContext();
        File fixtureFile = createTaggedJpegFixture(appContext, FIXTURE_FILE_PREFIX);
        File servedFile = new File(appContext.getCacheDir(),
                MetadataFixtureProvider.FIXTURE_FILE_NAME);
        try {
            // the provider serves this exact path, copy the tagged fixture
            // into place before reading it through the content uri
            try (FileInputStream inputStream = new FileInputStream(fixtureFile);
                 FileOutputStream outputStream = new FileOutputStream(servedFile)) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = inputStream.read(buffer)) != -1) {
                    outputStream.write(buffer, 0, n);
                }
            }
            Uri providerUri = Uri.parse("content://"
                    + MetadataFixtureProvider.AUTHORITY + "/fixture");
            ImageHelper.ExifSummary summary = mImageHelper.readExifSummary(
                    appContext.getContentResolver(), providerUri, true);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                assertEquals("a granted read whose unredacted bridge failed "
                        + "must report the location as unavailable",
                        ImageHelper.GPS_STATE_UNAVAILABLE,
                        summary.getGpsState());
            } else {
                // below Q no redaction exists, the GPS is readable
                assertEquals(ImageHelper.GPS_STATE_VALUE,
                        summary.getGpsState());
            }
            System.out.println("IMAGE_HELPER_METADATA_TEST: grantedNotEnsuredReadReportsUnavailable ok");
        } finally {
            fixtureFile.delete();
            servedFile.delete();
        }
    }

    /**
     * The raw-byte insert must land finalized (IS_PENDING 0) in the
     * "Pictures/Jarwis" album with a ".jpg" display name on API 29+ and
     * return a non-null url on every API level (the MediaHelperTest end to
     * end pattern). The inserted entry is deleted afterwards, the test owns
     * it.
     */
    @Test
    public void insertImageFileSavesIntoJarwisAlbum() throws IOException {
        Context appContext = InstrumentationRegistry.getInstrumentation()
                .getTargetContext();
        File fixtureFile = createTaggedJpegFixture(appContext, FIXTURE_FILE_PREFIX);
        try {
            String title = "metadata_helper_test_" + System.currentTimeMillis()
                    + ".jpg";
            String stringUrl = mMediaHelper.insertImageFile(fixtureFile, title,
                    title, Bitmap.CompressFormat.JPEG);
            assertNotNull("the insert must return the url of the saved entry",
                    stringUrl);
            Uri uri = Uri.parse(stringUrl);
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    String[] projection = {
                            MediaStore.MediaColumns.RELATIVE_PATH,
                            MediaStore.MediaColumns.IS_PENDING,
                            MediaStore.MediaColumns.DISPLAY_NAME};
                    try (Cursor cursor = appContext.getContentResolver().query(
                            uri, projection, null, null, null)) {
                        assertNotNull("the saved entry must be queryable", cursor);
                        assertTrue("the saved entry must have exactly one row",
                                cursor.moveToFirst());
                        // MediaStore canonicalizes RELATIVE_PATH with a trailing
                        // slash ("Pictures/Jarwis/"), strip it before comparing
                        String relativePath = cursor.getString(0);
                        if (relativePath != null && relativePath.endsWith("/")) {
                            relativePath = relativePath.substring(
                                    0, relativePath.length() - 1);
                        }
                        assertEquals("the entry must land in the "
                                        + ALBUM_RELATIVE_PATH + " album",
                                ALBUM_RELATIVE_PATH, relativePath);
                        assertEquals("the entry must be finalized after the write",
                                0, cursor.getInt(1));
                        String displayName = cursor.getString(2);
                        assertNotNull("the entry must carry a display name",
                                displayName);
                        assertTrue("the display name must end with .jpg",
                                displayName.toLowerCase(Locale.US).endsWith(".jpg"));
                    }
                }
            } finally {
                // the test owns the inserted entry, clean it up
                appContext.getContentResolver().delete(uri, null, null);
            }
            System.out.println("IMAGE_HELPER_METADATA_TEST: insertImageFileSavesIntoJarwisAlbum ok");
        } finally {
            fixtureFile.delete();
        }
    }

    /**
     * Covers GitHub issue #42, rotateBitmap: a 0 degree rotation is a
     * passthrough (the INPUT instance itself, never a copy), a 90/270
     * rotation swaps the dimensions and moves a colored corner pixel to the
     * exact rotated position (a multiple of 90 is a pixel-exact
     * permutation, no filtering is involved), and a 180 rotation preserves
     * the dimensions and inverts the corner pixel. The source is a
     * non-square bitmap so a dimension swap cannot pass unnoticed. The
     * RECYCLING CONTRACT is pinned too: rotateBitmap NEVER recycles its
     * input (the source stays usable across every call here and is
     * recycled by the TEST exactly once at the end, doubling as the 0
     * degree result).
     */
    @Test
    public void rotateBitmapPassthroughDimsAndCornerPixels() {
        int width = 4;
        int height = 2;
        Bitmap source = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        source.eraseColor(Color.WHITE);
        source.setPixel(0, 0, Color.RED);
        Bitmap zero = null;
        Bitmap rotated90 = null;
        Bitmap rotated180 = null;
        Bitmap rotated270 = null;
        Bitmap rotatedMinus90 = null;
        try {
            zero = mImageHelper.rotateBitmap(source, 0);
            assertSame("a 0 degree rotation must return the input unchanged",
                    source, zero);
            assertEquals(width, zero.getWidth());
            assertEquals(height, zero.getHeight());
            assertFalse("rotateBitmap must NEVER recycle its input",
                    source.isRecycled());
            rotated90 = mImageHelper.rotateBitmap(source, 90);
            assertEquals("a 90 degree rotation must swap the dimensions",
                    height, rotated90.getWidth());
            assertEquals(width, rotated90.getHeight());
            // clockwise 90: (x, y) -> (H - 1 - y, x), so (0, 0) -> (1, 0)
            assertEquals("the top left corner pixel must land at (1, 0) "
                    + "after a 90 degree rotation", Color.RED,
                    rotated90.getPixel(1, 0));
            assertFalse("rotateBitmap must NEVER recycle its input",
                    source.isRecycled());
            rotated180 = mImageHelper.rotateBitmap(source, 180);
            assertEquals("a 180 degree rotation must preserve the dimensions",
                    width, rotated180.getWidth());
            assertEquals(height, rotated180.getHeight());
            // clockwise 180: (x, y) -> (W - 1 - x, H - 1 - y), so (0, 0) -> (3, 1)
            assertEquals("the top left corner pixel must land at (3, 1) "
                    + "after a 180 degree rotation", Color.RED,
                    rotated180.getPixel(3, 1));
            rotated270 = mImageHelper.rotateBitmap(source, 270);
            assertEquals("a 270 degree rotation must swap the dimensions",
                    height, rotated270.getWidth());
            assertEquals(width, rotated270.getHeight());
            // clockwise 270: (x, y) -> (y, W - 1 - x), so (0, 0) -> (0, 3)
            assertEquals("the top left corner pixel must land at (0, 3) "
                    + "after a 270 degree rotation", Color.RED,
                    rotated270.getPixel(0, 3));
            // a negative rotation normalizes into 0..359 (270 = -90 CCW)
            rotatedMinus90 = mImageHelper.rotateBitmap(source, -90);
            assertEquals("a -90 degree rotation must behave as 270",
                    height, rotatedMinus90.getWidth());
            assertEquals(Color.RED, rotatedMinus90.getPixel(0, 3));
            assertFalse("rotateBitmap must NEVER recycle its input",
                    source.isRecycled());
            System.out.println("IMAGE_HELPER_TEST: rotateBitmapPassthroughDimsAndCornerPixels ok");
        } finally {
            if (rotated90 != null) {
                rotated90.recycle();
            }
            if (rotated180 != null) {
                rotated180.recycle();
            }
            if (rotated270 != null) {
                rotated270.recycle();
            }
            if (rotatedMinus90 != null) {
                rotatedMinus90.recycle();
            }
            // the 0 degree result IS the source: recycled here exactly once
            source.recycle();
        }
    }

    /**
     * Covers GitHub issue #42, resizeBitmap: a downscale reaches the exact
     * target dimensions (through the halving steps when both sides are
     * more than twice the target, e.g. 1000x500 to 100x50 crosses several
     * halvings without error), an upscale reaches the exact target too, a
     * same-size request returns the INPUT instance unchanged, and a solid
     * color survives every path (the interior pixel stays the exact color,
     * a uniform color is a fixed point of the filtered scaling)
     */
    @Test
    public void resizeBitmapExactDimsHalvingAndUpscale() {
        Bitmap bigSource = Bitmap.createBitmap(1000, 500, Bitmap.Config.ARGB_8888);
        bigSource.eraseColor(Color.BLUE);
        Bitmap downscaled = null;
        Bitmap upscaled = null;
        Bitmap sameSize = null;
        Bitmap squareDownscaled = null;
        try {
            downscaled = mImageHelper.resizeBitmap(bigSource, 100, 50);
            assertNotNull(downscaled);
            assertEquals("the downscale must reach the exact target width",
                    100, downscaled.getWidth());
            assertEquals("the downscale must reach the exact target height",
                    50, downscaled.getHeight());
            assertEquals("a solid color must survive the halving downscale",
                    Color.BLUE, downscaled.getPixel(50, 25));
            assertFalse("resizeBitmap must NEVER recycle its input",
                    bigSource.isRecycled());
            upscaled = mImageHelper.resizeBitmap(downscaled, 400, 200);
            assertEquals("the upscale must reach the exact target width",
                    400, upscaled.getWidth());
            assertEquals("the upscale must reach the exact target height",
                    200, upscaled.getHeight());
            assertEquals(Color.BLUE, upscaled.getPixel(200, 100));
            sameSize = mImageHelper.resizeBitmap(downscaled, 100, 50);
            assertSame("a same-size request must return the input unchanged",
                    downscaled, sameSize);
            squareDownscaled = mImageHelper.resizeBitmap(bigSource, 100, 100);
            assertEquals(100, squareDownscaled.getWidth());
            assertEquals(100, squareDownscaled.getHeight());
            System.out.println("IMAGE_HELPER_TEST: resizeBitmapExactDimsHalvingAndUpscale ok");
        } finally {
            bigSource.recycle();
            if (downscaled != null) {
                downscaled.recycle();
            }
            if (upscaled != null) {
                upscaled.recycle();
            }
            // the sameSize result IS the downscaled instance, recycled above
            if (squareDownscaled != null) {
                squareDownscaled.recycle();
            }
        }
    }

    /**
     * Covers GitHub issue #42, applyEdits — THE canonical composition:
     * crop THEN rotate THEN resize, always in this order. The order proof
     * uses an asymmetric pattern whose crop-then-rotate result differs
     * from the rotated-then-cropped one in BOTH dimensions and pixel
     * placement (a red pixel that only survives when the crop ran first),
     * so a reordered implementation cannot pass. The skip paths (null
     * crop, 0 rotation, 0/0 resize) must return the source unchanged, the
     * combined full path must reach the exact final dimension, and the
     * RECYCLING CONTRACT is pinned: applyEdits NEVER recycles the
     * caller's source (the source stays usable — pixel-readable — across
     * every call here and every applyEdits input may still be recycled by
     * the test afterwards).
     */
    @Test
    public void applyEditsCompositionOrderAndSkipPaths() {
        Bitmap source = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        source.eraseColor(Color.WHITE);
        source.setPixel(0, 0, Color.RED);
        source.setPixel(1, 3, Color.GREEN);
        Bitmap croppedRotated = null;
        Bitmap identity = null;
        Bitmap croppedOnly = null;
        Bitmap rotatedOnly = null;
        Bitmap combined = null;
        try {
            // crop the LEFT half (2x4), then rotate 90: dims 4x2, the red
            // pixel at (0, 0) lands at (3, 0) and the green pixel at (1, 3)
            // lands at (0, 1). A wrong rotate-first order would produce a
            // 2x4 result and LOSE the red pixel (it moves outside the left
            // half crop), so both the dims and the pixel prove the order
            croppedRotated = mImageHelper.applyEdits(source,
                    new Rect(0, 0, 2, 4), 90, 0, 0);
            assertEquals("crop-then-rotate must yield a 4x2 result",
                    4, croppedRotated.getWidth());
            assertEquals(2, croppedRotated.getHeight());
            assertEquals("the red pixel must survive (the crop ran FIRST)",
                    Color.RED, croppedRotated.getPixel(3, 0));
            assertEquals(Color.GREEN, croppedRotated.getPixel(0, 1));
            assertEquals("the untouched corner must stay white",
                    Color.WHITE, croppedRotated.getPixel(0, 0));
            assertFalse("applyEdits must NEVER recycle the caller's source",
                    source.isRecycled());
            identity = mImageHelper.applyEdits(source, null, 0, 0, 0);
            assertSame("every step skipped must return the source instance",
                    source, identity);
            assertFalse("applyEdits must NEVER recycle the caller's source",
                    source.isRecycled());
            croppedOnly = mImageHelper.applyEdits(source,
                    new Rect(0, 0, 2, 4), 0, 0, 0);
            assertEquals("the crop skip path (0 rotation) must crop only",
                    2, croppedOnly.getWidth());
            assertEquals(4, croppedOnly.getHeight());
            assertEquals(Color.RED, croppedOnly.getPixel(0, 0));
            assertFalse("applyEdits must NEVER recycle the caller's source",
                    source.isRecycled());
            rotatedOnly = mImageHelper.applyEdits(source, null, 270, 0, 0);
            assertEquals("the crop skip path (null rect) must rotate only",
                    4, rotatedOnly.getWidth());
            assertEquals(4, rotatedOnly.getHeight());
            // clockwise 270: (x, y) -> (y, W - 1 - x), so (0, 0) -> (0, 3)
            assertEquals(Color.RED, rotatedOnly.getPixel(0, 3));
            assertFalse("applyEdits must NEVER recycle the caller's source",
                    source.isRecycled());
            // combined full path: top half red over blue, crop the top
            // half, rotate 90 (2x4), resize into 4x8 (upscale) — the exact
            // final dimension proves the resize ran after the rotation
            Bitmap pattern = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
            try {
                pattern.eraseColor(Color.BLUE);
                Canvas canvas = new Canvas(pattern);
                Paint paint = new Paint();
                paint.setColor(Color.RED);
                canvas.drawRect(0, 0, 4, 2, paint);
                combined = mImageHelper.applyEdits(pattern,
                        new Rect(0, 0, 4, 2), 90, 4, 8);
                assertEquals("the combined path must reach the exact "
                        + "resized width", 4, combined.getWidth());
                assertEquals("the combined path must reach the exact "
                        + "resized height", 8, combined.getHeight());
                assertEquals("the cropped red half must fill the result",
                        Color.RED, combined.getPixel(2, 4));
            } finally {
                pattern.recycle();
            }
            System.out.println("IMAGE_HELPER_TEST: applyEditsCompositionOrderAndSkipPaths ok");
        } finally {
            if (croppedRotated != null) {
                croppedRotated.recycle();
            }
            // the identity result IS the source, recycled below exactly once
            if (croppedOnly != null) {
                croppedOnly.recycle();
            }
            if (rotatedOnly != null) {
                rotatedOnly.recycle();
            }
            if (combined != null) {
                combined.recycle();
            }
            source.recycle();
        }
    }

    /**
     * Covers GitHub issue #42, measureEncodedSize: the in-memory encode
     * returns a positive byte count for JPEG, PNG and the classic WEBP
     * constant, a lower JPEG quality encodes to no more bytes than a
     * higher one, and the PNG encoder IGNORES the quality (a lossless
     * format encodes byte-identical output at quality 10 and 90). The
     * pattern is a smooth multi-channel gradient so the JPEG quality
     * difference cannot collapse to equal sizes.
     */
    @Test
    public void measureEncodedSizeFormatsAndQuality() {
        Bitmap gradient = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        try {
            for (int y = 0; y < gradient.getHeight(); y++) {
                for (int x = 0; x < gradient.getWidth(); x++) {
                    gradient.setPixel(x, y, Color.rgb(x * 4, y * 4, (x + y) * 2));
                }
            }
            long jpegLow = mImageHelper.measureEncodedSize(gradient,
                    Bitmap.CompressFormat.JPEG, 10);
            long jpegHigh = mImageHelper.measureEncodedSize(gradient,
                    Bitmap.CompressFormat.JPEG, 90);
            long pngLow = mImageHelper.measureEncodedSize(gradient,
                    Bitmap.CompressFormat.PNG, 10);
            long pngHigh = mImageHelper.measureEncodedSize(gradient,
                    Bitmap.CompressFormat.PNG, 90);
            long webp = mImageHelper.measureEncodedSize(gradient,
                    Bitmap.CompressFormat.WEBP, 80);
            assertTrue("the JPEG measurement must be positive", jpegLow > 0);
            assertTrue("the PNG measurement must be positive", pngLow > 0);
            assertTrue("the classic WEBP measurement must be positive on "
                    + "every API level", webp > 0);
            assertTrue("JPEG quality 10 must encode to no more bytes than "
                    + "quality 90", jpegLow <= jpegHigh);
            assertEquals("the PNG encoder must ignore the quality (lossless)",
                    pngLow, pngHigh);
            System.out.println("IMAGE_HELPER_TEST: measureEncodedSizeFormatsAndQuality ok"
                    + " jpegLow=" + jpegLow + " jpegHigh=" + jpegHigh
                    + " png=" + pngLow + " webp=" + webp);
        } finally {
            gradient.recycle();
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
     * Assemble a little-endian TIFF blob holding an IFD0 with the ROTATE_180
     * orientation and a chained IFD1 thumbnail (Compression = 6, JPEG
     * interchange format offset/length pointing at the given thumbnail JPEG
     * bytes) — the exact structure the androidx ExifInterface reads a camera
     * thumbnail from (see its handleThumbnailFromJfif path). Layout:
     * 8-byte header, 18-byte IFD0 (1 entry + next-IFD pointer), 42-byte IFD1
     * (3 entries, no next IFD), thumbnail bytes at offset 68.
     */
    private static byte[] buildExifTiffWithThumbnail(byte[] thumbnailJpeg) {
        int ifd0Offset = 8;
        int ifd0Size = 2 + 12 + 4;
        int ifd1Offset = ifd0Offset + ifd0Size;
        int ifd1Size = 2 + 3 * 12 + 4;
        int thumbnailOffset = ifd1Offset + ifd1Size;
        ByteBuffer tiff = ByteBuffer
                .allocate(thumbnailOffset + thumbnailJpeg.length)
                .order(ByteOrder.LITTLE_ENDIAN);
        tiff.putShort((short) 0x4949); // "II" little-endian byte order mark
        tiff.putShort((short) 0x002A); // the TIFF magic 42
        tiff.putInt(ifd0Offset);
        tiff.position(ifd0Offset);
        tiff.putShort((short) 1); // one IFD0 entry
        // Orientation (0x0112), SHORT, count 1, value 3 = ROTATE_180
        tiff.putShort((short) 0x0112);
        tiff.putShort((short) 3);
        tiff.putInt(1);
        tiff.putShort((short) 3);
        tiff.putShort((short) 0); // SHORT values pad to the 4-byte field
        tiff.putInt(ifd1Offset);  // the IFD1 chain pointer
        tiff.position(ifd1Offset);
        tiff.putShort((short) 3); // three IFD1 entries
        // Compression (0x0103), SHORT, count 1, value 6 = JPEG thumbnail
        tiff.putShort((short) 0x0103);
        tiff.putShort((short) 3);
        tiff.putInt(1);
        tiff.putShort((short) 6);
        tiff.putShort((short) 0);
        // JPEGInterchangeFormat (0x0201), LONG, count 1, thumbnail offset
        tiff.putShort((short) 0x0201);
        tiff.putShort((short) 4);
        tiff.putInt(1);
        tiff.putInt(thumbnailOffset);
        // JPEGInterchangeFormatLength (0x0202), LONG, count 1, length
        tiff.putShort((short) 0x0202);
        tiff.putShort((short) 4);
        tiff.putInt(1);
        tiff.putInt(thumbnailJpeg.length);
        tiff.putInt(0); // no IFD2
        tiff.put(thumbnailJpeg);
        return tiff.array();
    }

    /**
     * Build the tagged JPEG fixture: a 64x64 synthetic bitmap compressed to
     * JPEG, a HAND-CRAFTED EXIF APP1 segment prepended to it carrying an
     * embedded EXIF thumbnail (IFD1 with Compression 6 =
     * JPEGInterchangeFormat data, exactly the structure a camera file has —
     * neither androidx 1.4.2 nor the platform ExifInterface offers a
     * thumbnail writer, so the segment is assembled byte by byte; see
     * {@link #buildExifTiffWithThumbnail(byte[])}), and finally the androidx
     * ExifInterface writing the full privacy-relevant EXIF payload (GPS,
     * identity, dates, lens, owner, free text, XMP) with one saveAttributes
     * (the decode tests' write pattern: construct ExifInterface from
     * the file path). The ROTATE_180 orientation comes from the crafted
     * TIFF itself, so the preservation assertion proves the tag survives the
     * parse-strip-save cycle untouched.
     */
    private static File createTaggedJpegFixture(Context appContext,
                                                String prefix) throws IOException {
        Bitmap source = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(source);
        canvas.drawColor(Color.WHITE);
        Paint paint = new Paint();
        paint.setColor(Color.RED);
        canvas.drawRect(8, 8, 56, 40, paint);
        ByteArrayOutputStream baseOut = new ByteArrayOutputStream();
        source.compress(Bitmap.CompressFormat.JPEG, 100, baseOut);
        source.recycle();
        byte[] baseJpeg = baseOut.toByteArray();
        Bitmap thumbnail = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        thumbnail.eraseColor(Color.GREEN);
        ByteArrayOutputStream thumbnailOut = new ByteArrayOutputStream();
        thumbnail.compress(Bitmap.CompressFormat.JPEG, 100, thumbnailOut);
        thumbnail.recycle();
        byte[] thumbnailJpeg = thumbnailOut.toByteArray();
        byte[] exifTiff = buildExifTiffWithThumbnail(thumbnailJpeg);
        File fixtureFile = File.createTempFile(prefix, ".jpg",
                appContext.getCacheDir());
        try (FileOutputStream outputStream = new FileOutputStream(fixtureFile)) {
            // SOI of the assembled file
            outputStream.write(new byte[]{(byte) 0xFF, (byte) 0xD8});
            // APP1 marker + big-endian segment length (the length field
            // counts itself), the Exif\\0\\0 signature and the TIFF blob
            int app1Length = 2 + 6 + exifTiff.length;
            outputStream.write(new byte[]{(byte) 0xFF, (byte) 0xE1,
                    (byte) ((app1Length >> 8) & 0xFF), (byte) (app1Length & 0xFF)});
            outputStream.write("Exif".getBytes(StandardCharsets.US_ASCII));
            outputStream.write(new byte[]{0, 0});
            outputStream.write(exifTiff);
            // the compressed scan data, its own SOI skipped (the assembled
            // file already opened with one)
            outputStream.write(baseJpeg, 2, baseJpeg.length - 2);
        }
        ExifInterface exifInterface =
                new ExifInterface(fixtureFile.getAbsolutePath());
        exifInterface.setAttribute(ExifInterface.TAG_MAKE, "TestMake");
        exifInterface.setAttribute(ExifInterface.TAG_MODEL, "TestModel");
        exifInterface.setAttribute(ExifInterface.TAG_SOFTWARE, "JarwisTest 1.0");
        exifInterface.setAttribute(ExifInterface.TAG_DATETIME,
                "2024:01:15 10:30:00");
        exifInterface.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,
                "2024:01:15 10:30:00");
        exifInterface.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
                "+02:00");
        exifInterface.setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
                "123");
        exifInterface.setAttribute(ExifInterface.TAG_GPS_LATITUDE,
                "52/1,30/1,0/1");
        exifInterface.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N");
        exifInterface.setAttribute(ExifInterface.TAG_GPS_LONGITUDE,
                "13/1,25/1,0/1");
        exifInterface.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "E");
        exifInterface.setAttribute(ExifInterface.TAG_GPS_ALTITUDE, "500/1");
        exifInterface.setAttribute(ExifInterface.TAG_GPS_ALTITUDE_REF, "0");
        exifInterface.setAttribute(ExifInterface.TAG_GPS_DATESTAMP,
                "2024:01:15");
        exifInterface.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION,
                "Test description");
        exifInterface.setAttribute(ExifInterface.TAG_USER_COMMENT,
                "Test comment");
        exifInterface.setAttribute(ExifInterface.TAG_BODY_SERIAL_NUMBER,
                "SN123456");
        exifInterface.setAttribute(ExifInterface.TAG_CAMERA_OWNER_NAME,
                "Test Owner");
        exifInterface.setAttribute(ExifInterface.TAG_LENS_MAKE, "TestLensMake");
        exifInterface.setAttribute(ExifInterface.TAG_LENS_MODEL,
                "TestLensModel");
        exifInterface.setAttribute(ExifInterface.TAG_LENS_SERIAL_NUMBER,
                "LSN789");
        exifInterface.setAttribute(ExifInterface.TAG_MAKER_NOTE,
                "MakerNoteBytes");
        exifInterface.setAttribute(ExifInterface.TAG_XMP,
                "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">"
                        + "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">"
                        + "<rdf:Description rdf:about=\"\"/>"
                        + "</rdf:RDF></x:xmpmeta>");
        exifInterface.saveAttributes();
        return fixtureFile;
    }

    /**
     * Decode the given file at full resolution as ARGB_8888 (the plain
     * BitmapFactory path, the EXIF orientation is deliberately NOT applied
     * so the pixel compare sees the stored scan data of both files)
     */
    private static Bitmap decodeBitmap(File file) {
        android.graphics.BitmapFactory.Options options =
                new android.graphics.BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return android.graphics.BitmapFactory.decodeFile(
                file.getAbsolutePath(), options);
    }

    /**
     * @return the raw bytes of the given file for the byte-identical assert
     */
    private static byte[] readFileBytes(File file) throws IOException {
        try (FileInputStream inputStream = new FileInputStream(file)) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = inputStream.read(chunk)) != -1) {
                buffer.write(chunk, 0, n);
            }
            return buffer.toByteArray();
        }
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
            providerRegistry.register(MediaHelper.class, () -> new MediaHelper(provider));
        }

        @Override
        public void dispose(Provider provider) {
            // nothing to dispose
        }
    }
}
