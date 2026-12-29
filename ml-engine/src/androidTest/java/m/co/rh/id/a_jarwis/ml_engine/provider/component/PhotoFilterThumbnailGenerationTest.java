package m.co.rh.id.a_jarwis.ml_engine.provider.component;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Ignore;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import m.co.rh.id.a_jarwis.ml_engine.model.PhotoFilterConfig;
import m.co.rh.id.a_jarwis.ml_engine.provider.MLEngineTestProviderModule;
import m.co.rh.id.a_jarwis.ml_engine.test.R;
import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.aprovider.Provider;

/**
 * Regeneration utility for the photo filter editor's tile thumbnails: runs
 * the landscape sample photo through every registered filter at the default
 * strength, center-crops a square and writes a 192 px PNG per filter, from
 * where they are pulled into the app's drawable-nodpi folder. The OpenCV
 * photo filters are deterministic, so the same asset always produces the
 * same thumbnails.
 * <p>
 * Output location: on API 29+ every PNG is inserted into the public
 * {@link MediaStore.Downloads} collection under
 * <code>Download/jarwis_thumbs/</code> (no permission needed) — the output
 * MUST live in a location that survives AGP's post-run APK uninstall, which
 * wipes the app-private external files dir. Below API 29 the plain File
 * fallback writes to the app-private external files dir (the test device
 * is the API 36 emulator anyway, the fallback only exists for
 * completeness). Pull the result from
 * <code>/sdcard/Download/jarwis_thumbs/</code>.
 * <p>
 * This is a developer tool, NOT a regression test: it is @Ignore'd so the
 * normal suites never run it.
 *
 * @see PhotoFiltersEngine
 */
@Ignore("Regeneration utility: remove @Ignore, run per-class on an emulator, adb pull the PNGs from /sdcard/Download/jarwis_thumbs/ (root adb), convert to JPEG q88, re-add @Ignore")
@RunWith(AndroidJUnit4.class)
public class PhotoFilterThumbnailGenerationTest {

    private static final String TAG = "PhotoFilterThumbnailGenerationTest";

    /**
     * File name keys of the generated thumbnails in filter id order
     * (FILTER_NONE..FILTER_HDR_TONE), the app drawables are named
     * thumb_filter_&lt;key&gt;.png
     */
    private static final String[] FILTER_KEYS = {
            "original", "sketch", "cartoon", "smooth", "enhance", "denoise",
            "noir", "sepia", "posterize", "solarize", "auto", "sharpen",
            "pixel_art", "glow", "punch", "beauty", "comic", "vintage",
            "motion", "tilt_shift", "thermal", "vhs", "anaglyph", "dither",
            "fisheye", "kaleido", "hdr"
    };

    /**
     * Target side (px) of the longest image side after the power-of-two
     * inSampleSize decode (the achievable sides are the original divided by
     * powers of two, so the result is the first sample step that does not
     * go below this target)
     */
    private static final int SAMPLE_TARGET_LONGEST_SIDE = 512;
    /**
     * Side (px) of the square tile thumbnails the editor consumes
     */
    private static final int THUMB_SIZE = 192;
    /**
     * Public Downloads sub folder of the MediaStore output (API 29+),
     * survives the APK uninstall AGP performs after the run
     */
    private static final String MEDIASTORE_RELATIVE_PATH = "Download/jarwis_thumbs/";
    /**
     * Sub directory name of the below-29 File fallback output inside the
     * app-private external files dir
     */
    private static final String LEGACY_OUTPUT_DIR_NAME = "thumbs";

    private static PhotoFiltersEngine mPhotoFiltersEngine;
    private static ILogger mLogger;
    private static Provider mProvider;
    private static Context mTargetContext;
    private static ContentResolver mContentResolver;

    @BeforeClass
    public static void beforeAnyTest() {
        mTargetContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        mProvider = Provider.createProvider(mTargetContext, new MLEngineTestProviderModule());
        mPhotoFiltersEngine = mProvider.get(PhotoFiltersEngine.class);
        mLogger = mProvider.get(ILogger.class);
        mContentResolver = mTargetContext.getContentResolver();
    }

    @AfterClass
    public static void afterAnyTest() {
        // if provider null it means there is problem creating it
        assertNotNull(mProvider);
        mProvider.dispose();
    }

    /**
     * Generate one PNG thumbnail per registered filter: the landscape
     * sample (default strength, the thumbnails are the honest "default
     * look" previews) is filtered, center-cropped to a square, scaled to
     * {@link #THUMB_SIZE} and written as thumb_filter_&lt;key&gt;.png into
     * the MediaStore Downloads collection ({@link #MEDIASTORE_RELATIVE_PATH})
     * on API 29+, or into the app-private external files dir on older
     * systems (see the class javadoc)
     */
    @Test
    public void generateThumbnails() throws IOException {
        // sanity: the key list must cover every registered filter id in order
        assertEquals(PhotoFilterConfig.FILTER_LATEST + 1, FILTER_KEYS.length);
        boolean useMediaStore =
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q;
        String[] displayNames = displayNames();
        Bitmap source = decodeSampledLandscape();
        // the MediaStore rows are inserted UP FRONT (collecting their URIs),
        // the loop below only streams the pixels into the pre-created
        // entries
        Uri[] outputUris = useMediaStore
                ? insertMediaStoreTargets(displayNames) : null;
        File legacyOutputDir = useMediaStore
                ? null : ensureLegacyOutputDir();
        try {
            for (int filter = PhotoFilterConfig.FILTER_NONE;
                 filter <= PhotoFilterConfig.FILTER_LATEST; filter++) {
                Bitmap filtered = null;
                Bitmap square = null;
                Bitmap thumb = null;
                try {
                    filtered = mPhotoFiltersEngine.apply(source,
                            new PhotoFilterConfig(filter,
                                    PhotoFilterConfig.STRENGTH_DEFAULT));
                    square = centerCropSquare(filtered);
                    thumb = Bitmap.createScaledBitmap(square,
                            THUMB_SIZE, THUMB_SIZE, true);
                    if (useMediaStore) {
                        try (OutputStream out =
                                     mContentResolver.openOutputStream(outputUris[filter])) {
                            if (out == null) {
                                throw new IOException("Failed to open the output "
                                        + "stream for " + displayNames[filter]);
                            }
                            thumb.compress(Bitmap.CompressFormat.PNG, 100, out);
                        }
                    } else {
                        File outputFile = new File(legacyOutputDir,
                                displayNames[filter]);
                        try (FileOutputStream out = new FileOutputStream(outputFile)) {
                            thumb.compress(Bitmap.CompressFormat.PNG, 100, out);
                        }
                    }
                } finally {
                    if (filtered != null) {
                        filtered.recycle();
                    }
                    if (square != null) {
                        square.recycle();
                    }
                    if (thumb != null) {
                        thumb.recycle();
                    }
                }
            }
        } finally {
            source.recycle();
        }
        assertAllOutputsExist(displayNames, outputUris, legacyOutputDir);
        if (useMediaStore) {
            mLogger.i(TAG, "Generated " + displayNames.length
                    + " filter thumbnails in MediaStore Downloads, RELATIVE_PATH "
                    + MEDIASTORE_RELATIVE_PATH
                    + " (adb pull /sdcard/" + MEDIASTORE_RELATIVE_PATH + ")");
        } else {
            mLogger.i(TAG, "Generated " + displayNames.length
                    + " filter thumbnails in " + legacyOutputDir.getAbsolutePath());
        }
    }

    /**
     * @return the output display names (thumb_filter_&lt;key&gt;.png) in
     * filter id order
     */
    private static String[] displayNames() {
        String[] displayNames = new String[FILTER_KEYS.length];
        for (int i = 0; i < FILTER_KEYS.length; i++) {
            displayNames[i] = "thumb_filter_" + FILTER_KEYS[i] + ".png";
        }
        return displayNames;
    }

    /**
     * Insert one {@link MediaStore.Downloads} row per display name under
     * {@link #MEDIASTORE_RELATIVE_PATH} and return the collected URIs in
     * the same order (the pixels are streamed into the pre-created entries
     * afterwards). No permission needed: the app contributes its own
     * MediaStore.Downloads entries.
     */
    private static Uri[] insertMediaStoreTargets(String[] displayNames) {
        Uri[] outputUris = new Uri[displayNames.length];
        for (int i = 0; i < displayNames.length; i++) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayNames[i]);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "image/png");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    MEDIASTORE_RELATIVE_PATH);
            Uri uri = mContentResolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            assertNotNull("MediaStore rejected the insert for "
                    + displayNames[i], uri);
            outputUris[i] = uri;
        }
        return outputUris;
    }

    /**
     * The below-29 File fallback output dir (created on demand)
     */
    private static File ensureLegacyOutputDir() {
        File legacyOutputDir = new File(mTargetContext.getExternalFilesDir(null),
                LEGACY_OUTPUT_DIR_NAME);
        if (!legacyOutputDir.exists() && !legacyOutputDir.mkdirs()) {
            throw new IllegalStateException("Failed to create the thumbnail "
                    + "output dir " + legacyOutputDir.getAbsolutePath());
        }
        return legacyOutputDir;
    }

    /**
     * Assert every output target exists and carries content: the collected
     * MediaStore URIs are re-opened and stat-checked, the legacy files are
     * checked on disk
     */
    private static void assertAllOutputsExist(String[] displayNames,
                                              Uri[] outputUris,
                                              File legacyOutputDir)
            throws IOException {
        for (int i = 0; i < displayNames.length; i++) {
            if (outputUris != null) {
                try (ParcelFileDescriptor descriptor =
                             mContentResolver.openFileDescriptor(outputUris[i], "r")) {
                    assertNotNull("missing thumbnail " + displayNames[i], descriptor);
                    assertTrue("empty thumbnail " + displayNames[i],
                            descriptor.getStatSize() > 0);
                }
            } else {
                File outputFile = new File(legacyOutputDir, displayNames[i]);
                assertTrue("missing thumbnail " + outputFile.getAbsolutePath(),
                        outputFile.exists());
                assertTrue("empty thumbnail " + outputFile.getAbsolutePath(),
                        outputFile.length() > 0);
            }
        }
    }

    /**
     * Decode the landscape sample downsampled to a ≈{@link
     * #SAMPLE_TARGET_LONGEST_SIDE} px longest side via the power-of-two
     * inSampleSize (the two-pass idiom: the bounds pass reads only the
     * image header, the decode pass re-opens the stream with the sample
     * step)
     */
    private static Bitmap decodeSampledLandscape() {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = openLandscapeStream()) {
            BitmapFactory.decodeStream(in, null, bounds);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read the landscape sample", e);
        }
        int inSampleSize = 1;
        int longestSide = Math.max(bounds.outWidth, bounds.outHeight);
        while (longestSide / (inSampleSize * 2) >= SAMPLE_TARGET_LONGEST_SIDE) {
            inSampleSize *= 2;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = inSampleSize;
        try (InputStream in = openLandscapeStream()) {
            Bitmap decoded = BitmapFactory.decodeStream(in, null, options);
            assertNotNull(decoded);
            return decoded;
        } catch (IOException e) {
            throw new IllegalStateException("Failed to decode the landscape sample", e);
        }
    }

    private static InputStream openLandscapeStream() throws IOException {
        return mProvider.getContext().getResources()
                .openRawResource(R.raw.landscape);
    }

    /**
     * Center-crop the given bitmap to a square of its shorter side (the
     * crop shares the source pixels, the caller recycles both)
     */
    private static Bitmap centerCropSquare(Bitmap source) {
        int side = Math.min(source.getWidth(), source.getHeight());
        int left = (source.getWidth() - side) / 2;
        int top = (source.getHeight() - side) / 2;
        return Bitmap.createBitmap(source, left, top, side, side);
    }
}
