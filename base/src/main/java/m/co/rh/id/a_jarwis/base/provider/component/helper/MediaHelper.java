package m.co.rh.id.a_jarwis.base.provider.component.helper;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.aprovider.Provider;

public class MediaHelper {
    private static final String TAG = "MediaHelper";

    private Context mAppContext;
    private ILogger mLogger;

    public MediaHelper(Provider provider) {
        mAppContext = provider.getContext().getApplicationContext();
        mLogger = provider.get(ILogger.class);
    }

    public String insertImage(Bitmap source,
                              String title,
                              String description) {
        return insertImage(source, title, description, Bitmap.CompressFormat.JPEG);
    }

    /**
     * Insert the given bitmap into the media store gallery compressed with the
     * given compress format at quality 100. A PNG format keeps the bitmap alpha
     * channel so a transparent result (e.g. remove background mode) is stored
     * as is, while JPEG exports flatten it opaque.
     *
     * @param source      bitmap to be stored, null deletes the inserted entry
     * @param title       title of the image entry, normalized by
     *                    {@link #ensureImageExtension(String, Bitmap.CompressFormat)}
     *                    so the entry always carries a file extension
     *                    matching the given compress format
     * @param description description of the image entry
     * @param format      compress format of the stored image,
     *                    e.g. {@link Bitmap.CompressFormat#JPEG} or
     *                    {@link Bitmap.CompressFormat#PNG}
     * @return url string to the inserted image or null when failed
     * @see #insertImage(Bitmap, String, String, Bitmap.CompressFormat, int)
     */
    public String insertImage(Bitmap source,
                              String title,
                              String description,
                              Bitmap.CompressFormat format) {
        return insertImage(source, title, description, format, 100);
    }

    /**
     * Insert the given bitmap into the media store gallery compressed with the
     * given compress format at the given compress quality. A PNG format keeps
     * the bitmap alpha channel so a transparent result (e.g. remove background
     * mode) is stored as is, while JPEG exports flatten it opaque, the quality
     * is ignored by the PNG encoder.
     * <p>
     * On Android 10 (API 29) and above the entry is inserted into the
     * "Pictures/Jarwis" album with {@link MediaStore.MediaColumns#IS_PENDING}
     * set and the pending flag is cleared after the bitmap has been written,
     * so gallery apps never see a half-written image. On API 28 and below the
     * legacy gallery insert runs unchanged.
     *
     * @param source      bitmap to be stored, null deletes the inserted entry
     * @param title       title of the image entry, normalized by
     *                    {@link #ensureImageExtension(String, Bitmap.CompressFormat)}
     *                    so the entry always carries a file extension
     *                    matching the given compress format
     * @param description description of the image entry
     * @param format      compress format of the stored image,
     *                    e.g. {@link Bitmap.CompressFormat#JPEG} or
     *                    {@link Bitmap.CompressFormat#PNG}
     * @param quality     compress quality 0..100, clamped defensively,
     *                    ignored by the PNG encoder
     * @return url string to the inserted image or null when failed
     */
    public String insertImage(Bitmap source,
                              String title,
                              String description,
                              Bitmap.CompressFormat format,
                              int quality) {
        // clamp defensively into the 0..100 range Bitmap.compress documents
        // (JPEG accepts 0, PNG ignores the quality entirely)
        int clampedQuality = Math.max(0, Math.min(100, quality));
        // gallery entries must carry a file extension, normalize the title
        // once so TITLE and DISPLAY_NAME both receive it (the DESCRIPTION
        // parameter stays as passed in)
        title = ensureImageExtension(title, format);
        ContentResolver cr = mAppContext.getContentResolver();
        long currentMillis = System.currentTimeMillis();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.TITLE, title);
        values.put(MediaStore.Images.Media.DISPLAY_NAME, title);
        values.put(MediaStore.Images.Media.DESCRIPTION, description);
        values.put(MediaStore.Images.Media.MIME_TYPE, mimeForFormat(format));
        // Add the date meta data to ensure the image is added at the front of the gallery
        values.put(MediaStore.Images.Media.DATE_ADDED, currentMillis / 1000);
        values.put(MediaStore.Images.Media.DATE_TAKEN, currentMillis);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // API 29+: save into the app album and keep the entry pending
            // until the bitmap has been fully written
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Jarwis");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        }

        Uri url = null;
        String stringUrl = null;    /* value to be returned */

        try {
            url = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);

            if (source != null) {
                OutputStream imageOut = cr.openOutputStream(url);
                try {
                    source.compress(format, clampedQuality, imageOut);
                } finally {
                    imageOut.close();
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    // finalize the pending entry after the write succeeded, a
                    // fresh ContentValues is used so the insert values are
                    // never reused or mutated; a failure here falls into the
                    // catch below which deletes the owned pending row
                    ContentValues finalizeValues = new ContentValues();
                    finalizeValues.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    cr.update(url, finalizeValues, null, null);
                }

                insertThumbnail(cr, url);
            } else {
                cr.delete(url, null, null);
                url = null;
            }
        } catch (Exception e) {
            if (url != null) {
                cr.delete(url, null, null);
                url = null;
            }
            mLogger.e(TAG, e.getMessage(), e);
        }

        if (url != null) {
            stringUrl = url.toString();
        }

        return stringUrl;
    }

    /**
     * Insert the bytes of the given image file into the media store gallery
     * as a RAW byte copy — no bitmap decode and no recompression happens,
     * the stored pixels (and any surviving metadata) are exactly the file's
     * bytes. This is the save path of the metadata cleaner's LOSSLESS
     * cleaned JPEG/WebP (issue #33) and it also stores the re-encoded
     * cleaned outputs without a pointless decode + recompress round trip.
     * <p>
     * The insert follows the SAME album, pending-flag and legacy flow as
     * {@link #insertImage(Bitmap, String, String, Bitmap.CompressFormat, int)}:
     * on Android 10 (API 29) and above the entry lands in the
     * "Pictures/Jarwis" album with {@link MediaStore.MediaColumns#IS_PENDING}
     * set and the pending flag is cleared after the bytes have been written,
     * on API 28 and below the legacy gallery insert runs. The compress
     * format is only consulted for the entry MIME type and the title
     * extension normalization — the file content is never re-encoded.
     *
     * @param imageFile   image file to store, the file is only read (never
     *                    moved or deleted, the caller owns its lifetime)
     * @param title       title of the image entry, normalized by
     *                    {@link #ensureImageExtension(String, Bitmap.CompressFormat)}
     *                    so the entry always carries a file extension
     *                    matching the given compress format
     * @param description description of the image entry
     * @param format      compress format the stored bytes correspond to,
     *                    e.g. {@link Bitmap.CompressFormat#JPEG},
     *                    {@link Bitmap.CompressFormat#PNG} or the classic
     *                    {@link Bitmap.CompressFormat#WEBP}
     * @return url string to the inserted image or null when failed
     */
    public String insertImageFile(File imageFile,
                                  String title,
                                  String description,
                                  Bitmap.CompressFormat format) {
        // gallery entries must carry a file extension, normalize the title
        // once so TITLE and DISPLAY_NAME both receive it (the DESCRIPTION
        // parameter stays as passed in)
        title = ensureImageExtension(title, format);
        ContentResolver cr = mAppContext.getContentResolver();
        long currentMillis = System.currentTimeMillis();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.TITLE, title);
        values.put(MediaStore.Images.Media.DISPLAY_NAME, title);
        values.put(MediaStore.Images.Media.DESCRIPTION, description);
        values.put(MediaStore.Images.Media.MIME_TYPE, mimeForFormat(format));
        // Add the date meta data to ensure the image is added at the front of the gallery
        values.put(MediaStore.Images.Media.DATE_ADDED, currentMillis / 1000);
        values.put(MediaStore.Images.Media.DATE_TAKEN, currentMillis);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // API 29+: save into the app album and keep the entry pending
            // until the image bytes have been fully written
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Jarwis");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        }

        Uri url = null;
        String stringUrl = null;    /* value to be returned */

        try (InputStream imageIn = new FileInputStream(imageFile)) {
            url = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);

            OutputStream imageOut = cr.openOutputStream(url);
            try {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = imageIn.read(buffer)) != -1) {
                    imageOut.write(buffer, 0, read);
                }
            } finally {
                imageOut.close();
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // finalize the pending entry after the write succeeded, a
                // fresh ContentValues is used so the insert values are
                // never reused or mutated; a failure here falls into the
                // catch below which deletes the owned pending row
                ContentValues finalizeValues = new ContentValues();
                finalizeValues.put(MediaStore.MediaColumns.IS_PENDING, 0);
                cr.update(url, finalizeValues, null, null);
            }

            insertThumbnail(cr, url);
        } catch (Exception e) {
            if (url != null) {
                cr.delete(url, null, null);
                url = null;
            }
            mLogger.e(TAG, e.getMessage(), e);
        }

        if (url != null) {
            stringUrl = url.toString();
        }

        return stringUrl;
    }

    /**
     * @return the entry MIME type the given compress format corresponds to
     * (only consulted for the gallery row, never for re-encoding), the
     * classic {@link Bitmap.CompressFormat#WEBP} constant maps to
     * "image/webp" — the API 30 WEBP_LOSSY/WEBP_LOSSLESS constants are
     * deliberately NOT referenced (their lazy field resolution would crash
     * below API 30)
     */
    private static String mimeForFormat(Bitmap.CompressFormat format) {
        if (format == Bitmap.CompressFormat.PNG) {
            return "image/png";
        }
        if (format == Bitmap.CompressFormat.WEBP) {
            return "image/webp";
        }
        return "image/jpeg";
    }

    /**
     * Ensures the given title ends with a file extension matching the given
     * compress format, so gallery entries always carry one.
     * <p>
     * Contract:
     * - null or empty title is returned unchanged (ContentValues accepts null today; do not NPE)
     * - a title already ending with ".jpg", ".jpeg", ".png" or ".webp" (case-insensitive, incl. mixed case) is returned unchanged
     * - otherwise the extension derived from the format is appended (".png" for {@link Bitmap.CompressFormat#PNG}, ".webp" for {@link Bitmap.CompressFormat#WEBP}, ".jpg" otherwise)
     * - an unrelated trailing extension (e.g. ".txt") is kept and the format extension is appended after it
     * - an extension mismatching the format (e.g. ".PNG" with JPEG) is intentionally left as-is
     */
    public static String ensureImageExtension(String title, Bitmap.CompressFormat format) {
        // null/empty pass through unchanged: ContentValues accepts them today,
        // the normalization must not introduce a NullPointerException
        if (title == null || title.isEmpty()) {
            return title;
        }
        String lowerTitle = title.toLowerCase(Locale.US);
        if (lowerTitle.endsWith(".jpg") || lowerTitle.endsWith(".jpeg")
                || lowerTitle.endsWith(".png") || lowerTitle.endsWith(".webp")) {
            // already carries an image extension in any case, keep it as-is
            // even when it mismatches the compress format
            return title;
        }
        // no image extension (an unrelated one like ".txt" is kept), append
        // the extension the stored compress format corresponds to
        String extension;
        if (format == Bitmap.CompressFormat.PNG) {
            extension = ".png";
        } else if (format == Bitmap.CompressFormat.WEBP) {
            extension = ".webp";
        } else {
            extension = ".jpg";
        }
        return title + extension;
    }

    /**
     * Generate and store the thumbnails of the inserted image on API 28 and
     * below, where legacy gallery apps may still consult the thumbnails
     * table. On API 29 and above this is a no-op: the thumbnails API is
     * deprecated, MediaStore generates gallery thumbnails on demand, and
     * {@link MediaStore.Images.Thumbnails#getThumbnail} may return null
     * which previously caused a swallowed NPE escalated to the user as an
     * error toast. A thumbnail failure must not roll back the image insert,
     * any failure here is only logged and swallowed.
     */
    @SuppressWarnings("deprecation")
    private void insertThumbnail(ContentResolver cr, Uri url) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // API 29+: MediaStore generates gallery thumbnails on demand and
            // the deprecated thumbnails table is no longer written by the
            // system, skip the legacy thumbnail work.
            return;
        }
        try {
            long id = ContentUris.parseId(url);
            // Wait until MINI_KIND thumbnail is generated.
            Bitmap miniThumb = MediaStore.Images.Thumbnails.getThumbnail(cr, id, MediaStore.Images.Thumbnails.MINI_KIND, null);
            // This is for backward compatibility.
            storeThumbnail(cr, miniThumb, id, 50F, 50F, MediaStore.Images.Thumbnails.MICRO_KIND);
        } catch (Exception e) {
            mLogger.e(TAG, e.getMessage(), e);
        }
    }

    private Bitmap storeThumbnail(
            ContentResolver cr,
            Bitmap source,
            long id,
            float width,
            float height,
            int kind) {

        // create the matrix to scale it
        Matrix matrix = new Matrix();

        float scaleX = width / source.getWidth();
        float scaleY = height / source.getHeight();

        matrix.setScale(scaleX, scaleY);

        Bitmap thumb = Bitmap.createBitmap(source, 0, 0,
                source.getWidth(),
                source.getHeight(), matrix,
                true
        );

        ContentValues values = new ContentValues(4);
        values.put(MediaStore.Images.Thumbnails.KIND, kind);
        values.put(MediaStore.Images.Thumbnails.IMAGE_ID, (int) id);
        values.put(MediaStore.Images.Thumbnails.HEIGHT, thumb.getHeight());
        values.put(MediaStore.Images.Thumbnails.WIDTH, thumb.getWidth());

        Uri url = cr.insert(MediaStore.Images.Thumbnails.EXTERNAL_CONTENT_URI, values);

        try {
            OutputStream thumbOut = cr.openOutputStream(url);
            thumb.compress(Bitmap.CompressFormat.JPEG, 100, thumbOut);
            thumbOut.close();
            return thumb;
        } catch (Exception e) {
            mLogger.d(TAG, e.getMessage(), e);
            return null;
        }
    }

}
