package m.co.rh.id.a_jarwis.base.provider.component.helper;

import static android.Manifest.permission.WRITE_EXTERNAL_STORAGE;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;

import androidx.annotation.RequiresPermission;

import java.io.OutputStream;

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

    @RequiresPermission(WRITE_EXTERNAL_STORAGE)
    public String insertImage(Bitmap source,
                              String title,
                              String description) {
        return insertImage(source, title, description, Bitmap.CompressFormat.JPEG);
    }

    /**
     * Insert the given bitmap into the media store gallery compressed with the
     * given compress format. A PNG format keeps the bitmap alpha channel so a
     * transparent result (e.g. remove background mode) is stored as is,
     * while JPEG exports flatten it opaque.
     *
     * @param source      bitmap to be stored, null deletes the inserted entry
     * @param title       title of the image entry
     * @param description description of the image entry
     * @param format      compress format of the stored image,
     *                    e.g. {@link Bitmap.CompressFormat#JPEG} or
     *                    {@link Bitmap.CompressFormat#PNG}
     * @return url string to the inserted image or null when failed
     */
    @RequiresPermission(WRITE_EXTERNAL_STORAGE)
    public String insertImage(Bitmap source,
                              String title,
                              String description,
                              Bitmap.CompressFormat format) {
        ContentResolver cr = mAppContext.getContentResolver();
        long currentMillis = System.currentTimeMillis();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.TITLE, title);
        values.put(MediaStore.Images.Media.DISPLAY_NAME, title);
        values.put(MediaStore.Images.Media.DESCRIPTION, description);
        values.put(MediaStore.Images.Media.MIME_TYPE,
                format == Bitmap.CompressFormat.PNG ? "image/png" : "image/jpeg");
        // Add the date meta data to ensure the image is added at the front of the gallery
        values.put(MediaStore.Images.Media.DATE_ADDED, currentMillis / 1000);
        values.put(MediaStore.Images.Media.DATE_TAKEN, currentMillis);

        Uri url = null;
        String stringUrl = null;    /* value to be returned */

        try {
            url = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);

            if (source != null) {
                OutputStream imageOut = cr.openOutputStream(url);
                try {
                    source.compress(format, 100, imageOut);
                } finally {
                    imageOut.close();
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
