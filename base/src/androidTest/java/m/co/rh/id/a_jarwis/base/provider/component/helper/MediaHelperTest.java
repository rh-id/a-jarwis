package m.co.rh.id.a_jarwis.base.provider.component.helper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import android.graphics.Bitmap;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Plain logic tests of {@link MediaHelper#ensureImageExtension(String,
 * Bitmap.CompressFormat)}: the title normalization that guards the gallery
 * insert against extension-less entries (GitHub issue #14, Magic Eraser and
 * Photo Restore saved "magic_eraser_"/"photo_restore_" timestamps without a
 * file extension). The method is a pure static string mapping, so no Context
 * or Provider is needed here.
 */
@RunWith(AndroidJUnit4.class)
public class MediaHelperTest {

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
