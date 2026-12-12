package m.co.rh.id.a_jarwis.base.provider.component.helper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

import m.co.rh.id.alogger.AndroidLogger;
import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.aprovider.Provider;
import m.co.rh.id.aprovider.ProviderModule;
import m.co.rh.id.aprovider.ProviderRegistry;

/**
 * Tests of {@link MediaHelper}:
 * <p>
 * The title normalization tests cover
 * {@link MediaHelper#ensureImageExtension(String, Bitmap.CompressFormat)},
 * the guard against extension-less gallery entries (GitHub issue #14, Magic
 * Eraser and Photo Restore saved "magic_eraser_"/"photo_restore_" timestamps
 * without a file extension). The method is a pure static string mapping, so
 * no Context or Provider is needed for them.
 * <p>
 * The insert tests cover the quality
 * {@link MediaHelper#insertImage(Bitmap, String, String, Bitmap.CompressFormat, int)}
 * overload end to end against the real MediaStore: the entry must be saved
 * into the "Pictures/Jarwis" album, finalized (not pending) after the bitmap
 * write and carry a display name matching the compress format on API 29+,
 * while the legacy insert (API 28 and below) must still return a non-null
 * url (GitHub issue #24).
 */
@RunWith(AndroidJUnit4.class)
public class MediaHelperTest {

    /** The album every MediaHelper save must land in on API 29+ */
    private static final String ALBUM_RELATIVE_PATH = "Pictures/Jarwis";

    private static Provider mProvider;
    private static MediaHelper mMediaHelper;

    @BeforeClass
    public static void beforeAnyTest() {
        Context appContext = InstrumentationRegistry.getInstrumentation()
                .getTargetContext();
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            // the legacy (API 28 and below) gallery insert writes to the
            // shared storage MediaStore, grant the runtime permission (the
            // test APK declares it, scoped storage makes it unused on 29+);
            // the shell command is async, drain its output to EOF so the
            // grant completes before the first legacy insert runs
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
        mProvider = Provider.createProvider(appContext,
                new MediaHelperTestProviderModule());
        mMediaHelper = mProvider.get(MediaHelper.class);
    }

    @AfterClass
    public static void afterAnyTest() {
        if (mProvider != null) {
            mProvider.dispose();
        }
    }

    /**
     * The quality JPEG insert must return a non-null url and, on API 29+,
     * land finalized (IS_PENDING 0) in the "Pictures/Jarwis" album with a
     * ".jpg" display name
     */
    @Test
    public void insertImageWithQualitySavesIntoJarwisAlbum() {
        insertImageWithQualityIntoJarwisAlbum(Bitmap.CompressFormat.JPEG, ".jpg");
        System.out.println("MEDIA_HELPER_TEST: insertImageWithQualitySavesIntoJarwisAlbum ok");
    }

    /**
     * The quality PNG insert must return a non-null url and, on API 29+,
     * land in the same album with a ".png" display name (the PNG encoder
     * ignores the quality)
     */
    @Test
    public void insertImagePngWithQualitySavesIntoJarwisAlbum() {
        insertImageWithQualityIntoJarwisAlbum(Bitmap.CompressFormat.PNG, ".png");
        System.out.println("MEDIA_HELPER_TEST: insertImagePngWithQualitySavesIntoJarwisAlbum ok");
    }

    /**
     * Insert a small solid bitmap with the quality overload and assert the
     * returned entry's album, pending flag and display name on API 29+ (the
     * API 28 and below insert only asserts the non-null url). The inserted
     * entry is deleted afterwards, the test owns it.
     */
    private void insertImageWithQualityIntoJarwisAlbum(Bitmap.CompressFormat format,
                                                       String expectedExtension) {
        Context appContext = InstrumentationRegistry.getInstrumentation()
                .getTargetContext();
        Bitmap source = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
        source.eraseColor(Color.RED);
        // the title already carries the matching extension, the entry keeps it
        String title = "media_helper_test_" + System.currentTimeMillis()
                + expectedExtension;
        String stringUrl = mMediaHelper.insertImage(source, title, title, format, 85);
        assertNotNull("the insert must return the url of the saved entry", stringUrl);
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
                    assertEquals("the entry must land in the " + ALBUM_RELATIVE_PATH
                                    + " album",
                            ALBUM_RELATIVE_PATH, relativePath);
                    assertEquals("the entry must be finalized after the write",
                            0, cursor.getInt(1));
                    String displayName = cursor.getString(2);
                    assertNotNull("the entry must carry a display name", displayName);
                    assertTrue("the display name must end with " + expectedExtension,
                            displayName.toLowerCase(Locale.US)
                                    .endsWith(expectedExtension));
                }
            }
        } finally {
            // the test owns the inserted entry, clean it up
            appContext.getContentResolver().delete(uri, null, null);
        }
    }

    private static class MediaHelperTestProviderModule implements ProviderModule {

        @Override
        public void provides(ProviderRegistry providerRegistry, Provider provider) {
            providerRegistry.register(ILogger.class,
                    () -> new AndroidLogger(ILogger.VERBOSE));
            providerRegistry.register(MediaHelper.class,
                    () -> new MediaHelper(provider));
        }

        @Override
        public void dispose(Provider provider) {
            // nothing to dispose
        }
    }

    /**
     * A null title passes through unchanged and without an exception
     * (ContentValues accepts a null title today, the normalization must
     * not introduce a NullPointerException)
     */
    @Test
    public void nullTitlePassesThrough() {
        assertNull("a null title must be returned unchanged",
                MediaHelper.ensureImageExtension(null, Bitmap.CompressFormat.JPEG));
        System.out.println("MEDIA_HELPER_TEST: nullTitlePassesThrough ok");
    }

    /**
     * An empty title passes through unchanged (nothing to append a readable
     * extension onto, the caller decides what an empty title means)
     */
    @Test
    public void emptyTitlePassesThrough() {
        assertEquals("an empty title must be returned unchanged", "",
                MediaHelper.ensureImageExtension("", Bitmap.CompressFormat.JPEG));
        System.out.println("MEDIA_HELPER_TEST: emptyTitlePassesThrough ok");
    }

    /**
     * An extension-less title gets the JPEG extension appended, the exact
     * shape the Magic Eraser and Photo Restore save titles produce
     */
    @Test
    public void extensionlessTitleGetsJpgExtension() {
        assertEquals("an extension-less title must gain the JPEG extension",
                "photo_restore_123.jpg",
                MediaHelper.ensureImageExtension("photo_restore_123",
                        Bitmap.CompressFormat.JPEG));
        System.out.println("MEDIA_HELPER_TEST: extensionlessTitleGetsJpgExtension ok");
    }

    /**
     * An extension-less title gets the PNG extension appended when the
     * compress format is PNG (e.g. the remove background mode)
     */
    @Test
    public void extensionlessTitleGetsPngExtension() {
        assertEquals("an extension-less title must gain the PNG extension",
                "photo_restore_123.png",
                MediaHelper.ensureImageExtension("photo_restore_123",
                        Bitmap.CompressFormat.PNG));
        System.out.println("MEDIA_HELPER_TEST: extensionlessTitleGetsPngExtension ok");
    }

    /**
     * A title already ending with ".jpg" is returned unchanged
     */
    @Test
    public void existingJpgExtensionKept() {
        assertEquals("a .jpg title must be returned unchanged",
                "bgremoval_123.jpg",
                MediaHelper.ensureImageExtension("bgremoval_123.jpg",
                        Bitmap.CompressFormat.JPEG));
        System.out.println("MEDIA_HELPER_TEST: existingJpgExtensionKept ok");
    }

    /**
     * A title already ending with ".jpeg" is returned unchanged
     */
    @Test
    public void existingJpegExtensionKept() {
        assertEquals("a .jpeg title must be returned unchanged",
                "x.jpeg",
                MediaHelper.ensureImageExtension("x.jpeg",
                        Bitmap.CompressFormat.JPEG));
        System.out.println("MEDIA_HELPER_TEST: existingJpegExtensionKept ok");
    }

    /**
     * A title already ending with ".png" is returned unchanged
     */
    @Test
    public void existingPngExtensionKept() {
        assertEquals("a .png title must be returned unchanged",
                "bgremoval_123.png",
                MediaHelper.ensureImageExtension("bgremoval_123.png",
                        Bitmap.CompressFormat.PNG));
        System.out.println("MEDIA_HELPER_TEST: existingPngExtensionKept ok");
    }

    /**
     * An extension mismatching the compress format (".PNG" with a JPEG
     * format) is intentionally left as-is, the original title is never
     * rewritten to a different extension
     */
    @Test
    public void mismatchingExtensionLeftAsIs() {
        assertEquals("a .PNG title must stay unchanged with a JPEG format",
                "x.PNG",
                MediaHelper.ensureImageExtension("x.PNG", Bitmap.CompressFormat.JPEG));
        System.out.println("MEDIA_HELPER_TEST: mismatchingExtensionLeftAsIs ok");
    }

    /**
     * The extension check is case-insensitive, a mixed case ".Jpg" is
     * recognized as an image extension and kept unchanged
     */
    @Test
    public void mixedCaseExtensionKept() {
        assertEquals("a mixed case .Jpg title must be returned unchanged",
                "IMG_1.Jpg",
                MediaHelper.ensureImageExtension("IMG_1.Jpg",
                        Bitmap.CompressFormat.JPEG));
        System.out.println("MEDIA_HELPER_TEST: mixedCaseExtensionKept ok");
    }

    /**
     * An unrelated trailing extension (".txt") is kept and the format's
     * extension is appended after it, the original title is never truncated
     */
    @Test
    public void unrelatedExtensionGetsFormatExtensionAppended() {
        assertEquals("an unrelated extension must be kept with the format "
                        + "extension appended after it",
                "note.txt.jpg",
                MediaHelper.ensureImageExtension("note.txt",
                        Bitmap.CompressFormat.JPEG));
        System.out.println("MEDIA_HELPER_TEST: unrelatedExtensionGetsFormatExtensionAppended ok");
    }
}
