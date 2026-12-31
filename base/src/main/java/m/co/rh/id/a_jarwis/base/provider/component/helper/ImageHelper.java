package m.co.rh.id.a_jarwis.base.provider.component.helper;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import androidx.annotation.RequiresApi;
import androidx.exifinterface.media.ExifInterface;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.Serializable;

import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.aprovider.Provider;
import m.co.rh.id.aprovider.ProviderValue;

/**
 * Class to provide image handling (bitmap decode, crop and image temp file)
 * through this app, and the photo metadata handling on the same file axis
 * (EXIF summary reading and privacy-oriented metadata stripping, issue #33).
 * <p>
 * The summary is a READ-ONLY report of the picked photo's embedded EXIF:
 * camera make/model, software, date, dimensions, orientation and the GPS
 * location. The GPS is reported as honest states (value, none, and two
 * distinct "cannot know" states): on Android 10 (API 29) and above the
 * system redacts the GPS EXIF of other apps' media until the caller holds
 * {@code ACCESS_MEDIA_LOCATION} AND opts into the original through
 * {@link MediaStore#setRequireOriginal}, and that redaction is
 * byte-indistinguishable from a photo genuinely taken without a GPS — the
 * helper therefore never claims "no location data" when the read was not
 * proven unredacted. The system PHOTO PICKER (which serves the
 * {@code content://media/picker_get_content/...} uris of the
 * ACTION_GET_CONTENT pick) redacts the location by default and the
 * permission does NOT un-redact the picker path — a picker uri is therefore
 * bridged to its canonical {@code content://media/external/images/media/&lt;id&gt;}
 * form where the require-original opt-in works (see
 * {@link #resolveReadableUri}); when even that best-effort bridge fails the
 * location is reported as HIDDEN, never as absent. The long-term opt-in for
 * picker location is the androidx photopicker location metadata API and is
 * out of scope here (see
 * https://developer.android.com/training/data-storage/shared/photo-picker).
 * <p>
 * The strip produces a NEW cleaned copy, the original uri is never
 * modified. JPEG AND WebP inputs are a LOSSLESS metadata-only rewrite: the
 * pixels are copied byte-exact into a temp file and only the metadata
 * segments are rewritten by androidx {@link ExifInterface} (it re-encodes
 * the EXIF APP1 and clears the XMP APP1, the scan data is untouched).
 * androidx 1.4.2 supports metadata WRITING for exactly JPEG, PNG and WebP
 * files — PNG is deliberately re-encoded instead (an alpha-preserving
 * clean re-encode), and every other format (e.g. HEIC) goes through a
 * bitmap decode + clean re-encode too (the orientation is baked into the
 * pixels by the decode, see {@link #decodeFullBitmap}). A strip
 * of a redacted read is still fully clean: the GPS tags of whatever bytes
 * were read are removed wholesale.
 */
public class ImageHelper {
    private static final String TAG = ImageHelper.class.getName();
    /**
     * Cap for the longest side of a full resolution decode result,
     * applied only as an OutOfMemoryError fallback. Public because the
     * image-utilities editor (issue #42) pre-checks every source against
     * the SAME threshold before decoding at full resolution, so its
     * "result capped" note reports exactly the cap the decode may apply.
     */
    public static final int MAX_DECODE_DIMENSION = 4096;
    /**
     * Cap for the inSampleSize escalation on OutOfMemoryError,
     * the decode is given up when the decode still fails at this sample size
     */
    private static final int MAX_IN_SAMPLE_SIZE = 64;

    /**
     * GPS state of the summary: the coordinates were read from a PROVEN
     * unredacted source and are carried by
     * {@link ExifSummary#mGpsLatitude}/{@link ExifSummary#mGpsLongitude}
     * (a 0.0/0.0 reading is a legit Gulf-of-Guinea coordinate on a proven
     * unredacted read and is displayed as-is)
     */
    public static final int GPS_STATE_VALUE = 0;
    /**
     * GPS state of the summary: the GPS presence cannot be determined —
     * either the ACCESS_MEDIA_LOCATION permission is missing (API 29+) or a
     * non-picker source could not be proven unredacted (the system
     * redaction is byte-indistinguishable from absence, so this is never
     * reported as "no location data")
     */
    public static final int GPS_STATE_UNAVAILABLE = 1;
    /**
     * GPS state of the summary: the source was read PROVEN unredacted and
     * carries no GPS EXIF at all
     */
    public static final int GPS_STATE_NONE = 2;
    /**
     * GPS state of the summary: the permission was GRANTED but the
     * unredacted read could NOT be ensured on a photo-picker source — the
     * picker hides location metadata by default and
     * {@code ACCESS_MEDIA_LOCATION} does NOT un-redact the picker path
     * (https://developer.android.com/training/data-storage/shared/photo-picker),
     * so presence and absence are indistinguishable and this is never
     * reported as "no location data" (a redacted picker read even keeps the
     * GPS tags but zeroes their values — reporting the tags would show a
     * false 0.0/0.0 coordinate)
     */
    public static final int GPS_STATE_HIDDEN = 3;

    /**
     * File name prefix of the cleaned temp copy created by
     * {@link #stripMetadata(ContentResolver, Uri, boolean, int)}, the aged
     * purge of a later session deletes the leftovers by age
     */
    private static final String STRIP_FILE_PREFIX = "metadata_cleaner_";

    /**
     * Authority of the system photo picker and MediaStore uris
     * ({@code content://media/...})
     */
    private static final String AUTHORITY_MEDIA = "media";

    /**
     * Canonical MediaProvider uri prefixes a photo-picker uri is bridged to
     * (the picker's numeric media id maps 1:1 onto the MediaStore id), the
     * require-original opt-in works on the canonical form only
     */
    private static final String CANONICAL_IMAGES_URI =
            "content://media/external/images/media/";
    private static final String CANONICAL_VIDEO_URI =
            "content://media/external/video/media/";

    /**
     * The explicit strip list (issue #33): androidx ExifInterface 1.4.2 has
     * NO attribute enumeration API, so the strip loops exactly this list —
     * the full set of privacy-relevant tags the 1.4.2 writable tag maps
     * register (everything except orientation-preserving structural tags).
     * Every identifier in it is privacy-relevant: the GPS group carries the
     * (potentially home-revealing) location, make/model/serial/lens specs
     * identify the photographer's hardware, the dates and software narrow
     * the person behind the photo, maker notes embed vendor internals,
     * artist/copyright/image description/user comment carry free text,
     * related sound file and device setting description leak context, and
     * the XMP tag nulls BOTH the EXIF Xmp tag and the separate XMP APP1
     * segment — drone and camera XMP (which duplicates the GPS) would
     * otherwise survive a GPS-only strip. {@link ExifInterface#TAG_ORIENTATION}
     * is deliberately NOT in the list: stripping it would make the cleaned
     * copy of a rotated original display sideways.
     */
    private static final String[] STRIP_TAG_NAMES = {
            // the full TAG_GPS_* group of androidx ExifInterface
            ExifInterface.TAG_GPS_LATITUDE,
            ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_GPS_LONGITUDE_REF,
            ExifInterface.TAG_GPS_ALTITUDE,
            ExifInterface.TAG_GPS_ALTITUDE_REF,
            ExifInterface.TAG_GPS_TIMESTAMP,
            ExifInterface.TAG_GPS_DATESTAMP,
            ExifInterface.TAG_GPS_PROCESSING_METHOD,
            ExifInterface.TAG_GPS_VERSION_ID,
            ExifInterface.TAG_GPS_AREA_INFORMATION,
            ExifInterface.TAG_GPS_DEST_LATITUDE,
            ExifInterface.TAG_GPS_DEST_LATITUDE_REF,
            ExifInterface.TAG_GPS_DEST_LONGITUDE,
            ExifInterface.TAG_GPS_DEST_LONGITUDE_REF,
            ExifInterface.TAG_GPS_DEST_BEARING,
            ExifInterface.TAG_GPS_DEST_BEARING_REF,
            ExifInterface.TAG_GPS_DEST_DISTANCE,
            ExifInterface.TAG_GPS_DEST_DISTANCE_REF,
            ExifInterface.TAG_GPS_IMG_DIRECTION,
            ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
            ExifInterface.TAG_GPS_MAP_DATUM,
            ExifInterface.TAG_GPS_SATELLITES,
            ExifInterface.TAG_GPS_STATUS,
            ExifInterface.TAG_GPS_MEASURE_MODE,
            ExifInterface.TAG_GPS_DOP,
            ExifInterface.TAG_GPS_SPEED_REF,
            ExifInterface.TAG_GPS_SPEED,
            ExifInterface.TAG_GPS_TRACK_REF,
            ExifInterface.TAG_GPS_TRACK,
            ExifInterface.TAG_GPS_DIFFERENTIAL,
            ExifInterface.TAG_GPS_H_POSITIONING_ERROR,
            // identity / provenance
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_SOFTWARE,
            ExifInterface.TAG_MAKER_NOTE,
            ExifInterface.TAG_BODY_SERIAL_NUMBER,
            // TAG_CAMERA_OWNER_NAME and its deprecated typo sibling
            // TAG_CAMARA_OWNER_NAME carry the SAME tag name, this single
            // entry clears both constants at once
            ExifInterface.TAG_CAMERA_OWNER_NAME,
            ExifInterface.TAG_LENS_MAKE,
            ExifInterface.TAG_LENS_MODEL,
            ExifInterface.TAG_LENS_SERIAL_NUMBER,
            // dates
            ExifInterface.TAG_DATETIME,
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_OFFSET_TIME,
            ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
            ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
            ExifInterface.TAG_SUBSEC_TIME,
            ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
            ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
            // free text / rights / misc provenance
            ExifInterface.TAG_IMAGE_DESCRIPTION,
            ExifInterface.TAG_USER_COMMENT,
            ExifInterface.TAG_ARTIST,
            ExifInterface.TAG_COPYRIGHT,
            ExifInterface.TAG_IMAGE_UNIQUE_ID,
            ExifInterface.TAG_LENS_SPECIFICATION,
            ExifInterface.TAG_RELATED_SOUND_FILE,
            ExifInterface.TAG_DEVICE_SETTING_DESCRIPTION,
            // XMP (EXIF tag AND separate APP1 segment)
            ExifInterface.TAG_XMP,
    };

    private final Context mAppContext;
    private final ProviderValue<ILogger> mLogger;
    private final FileHelper mFileHelper;

    public ImageHelper(Provider provider) {
        mAppContext = provider.getContext().getApplicationContext();
        mLogger = provider.lazyGet(ILogger.class);
        mFileHelper = provider.get(FileHelper.class);
    }

    /**
     * Crop the given bitmap into the given dest rect
     */
    public Bitmap cropBitmap(Bitmap bitmap, Rect dest) {
        return Bitmap.createBitmap(bitmap, dest.left, dest.top, dest.width(), dest.height());
    }

    /**
     * Rotate the given bitmap by the given degrees (clockwise, any multiple
     * of 90; other values are normalized into 0..359 first). A 0 degree
     * rotation returns the input unchanged. Pixel-exact for every multiple
     * of 90 (the transform is a permutation, no filtering is involved).
     * RECYCLING CONTRACT: this method NEVER recycles its input, the caller
     * owns input AND result recycling; the result may be the SAME instance
     * as the input, so the caller must identity-check before recycling
     * both.
     *
     * @param bitmap  bitmap to be rotated
     * @param degrees rotation degrees, clockwise
     * @return the rotated bitmap, or the input instance when the rotation
     * changed nothing
     */
    public Bitmap rotateBitmap(Bitmap bitmap, int degrees) {
        if (bitmap == null) {
            return null;
        }
        int normalized = ((degrees % 360) + 360) % 360;
        if (normalized == 0) {
            return bitmap;
        }
        Matrix matrix = new Matrix();
        matrix.postRotate(normalized);
        Bitmap rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(),
                bitmap.getHeight(), matrix, true);
        // createBitmap hands back the input itself when the transform is
        // the identity (defensive: never happens for a non-zero rotation)
        return rotated != bitmap ? rotated : bitmap;
    }

    /**
     * Resize the given bitmap into the given target dimension. A downscale
     * halving-steps with createScaledBitmap while BOTH sides are still
     * more than twice the target (each step at most halves, the
     * aliasing-free multi-step downscale the ID photo sheet writer uses)
     * and then finishes with one filtered createScaledBitmap — for extreme
     * aspect ratios that final single scale may still shrink one side by
     * more than 2x, because the halving loop stops as soon as EITHER side
     * is within the bound. An upscale and every other resize run as a
     * single filtered createScaledBitmap, and a target equal to the input
     * dimension returns the input unchanged. The aspect ratio is whatever
     * the caller computed into the target dimension, the resize never
     * preserves it on its own.
     * RECYCLING CONTRACT: this method NEVER recycles its input, the caller
     * owns input AND result recycling; the result may be the SAME instance
     * as the input (a target equal to the input dimension returns the
     * input unchanged), so the caller must identity-check before recycling
     * both.
     *
     * @param bitmap       bitmap to be resized
     * @param targetWidth  target width in pixels, positive
     * @param targetHeight target height in pixels, positive
     * @return the resized bitmap, or the input instance when the target
     * matches the input dimension
     */
    public Bitmap resizeBitmap(Bitmap bitmap, int targetWidth, int targetHeight) {
        if (bitmap == null || targetWidth <= 0 || targetHeight <= 0
                || (bitmap.getWidth() == targetWidth
                && bitmap.getHeight() == targetHeight)) {
            return bitmap;
        }
        Bitmap step = bitmap;
        boolean ownsStep = false;
        try {
            // aliasing-free halving path (IdPhotoSheetWriter technique):
            // runs only while BOTH sides are still more than twice the
            // target, so with extreme aspect ratios the final single scale
            // may still shrink one side by more than 2x (the loop stops as
            // soon as EITHER side is within the bound)
            while (step.getWidth() > targetWidth * 2
                    && step.getHeight() > targetHeight * 2) {
                Bitmap halved = Bitmap.createScaledBitmap(step,
                        Math.max(1, step.getWidth() / 2),
                        Math.max(1, step.getHeight() / 2), true);
                if (ownsStep) {
                    step.recycle();
                }
                step = halved;
                ownsStep = true;
            }
            return Bitmap.createScaledBitmap(step, targetWidth, targetHeight, true);
        } finally {
            if (ownsStep) {
                step.recycle();
            }
        }
    }

    /**
     * The canonical image-utilities composition (issue #42): crop, then
     * rotate, then resize — ALWAYS in this order, and it is the ONLY
     * composition the editor's preview and save/share paths may use, so
     * the preview cannot diverge from the saved result.
     * <ul>
     * <li>{@code cropRect} null skips the crop; pixel coordinates are
     * clamped into the source bounds and degenerate rects (width or height
     * below one pixel) are treated as no crop</li>
     * <li>{@code rotationDegrees} 0 skips the rotation, any other value is
     * normalized into 0..359 by {@link #rotateBitmap}</li>
     * <li>{@code targetWidth}/{@code targetHeight} 0 or less on either
     * side skips the resize, otherwise {@link #resizeBitmap} scales into
     * the exact target</li>
     * </ul>
     * RECYCLING CONTRACT: the caller's source bitmap is NEVER recycled by
     * this method — it stays usable after the call and stays the caller's
     * property (the caller recycles it in its own finally). Only
     * intermediates THIS method allocated are recycled, guarded by
     * identity checks so a step that hands back the running bitmap itself
     * (a full-bounds crop and a same-size resize return the input
     * instance, and a 0 rotation returns it unchanged) never recycles it
     * under its holder. The result may be the source instance itself when
     * every step was skipped or changed nothing — the caller must
     * identity-check before recycling.
     *
     * @param source          source bitmap (EXIF orientation already baked
     *                        in by the decode), owned by the caller, never
     *                        recycled here
     * @param cropRect        crop rect in source pixel coordinates, null
     *                        for no crop
     * @param rotationDegrees rotation to apply after the crop, clockwise
     * @param targetWidth     resize target width after the rotation, 0 or
     *                        less skips the resize
     * @param targetHeight    resize target height after the rotation, 0 or
     *                        less skips the resize
     * @return the composited bitmap (may be the source instance itself)
     */
    public Bitmap applyEdits(Bitmap source, Rect cropRect, int rotationDegrees,
                             int targetWidth, int targetHeight) {
        Bitmap current = source;
        if (cropRect != null) {
            int left = Math.max(0, cropRect.left);
            int top = Math.max(0, cropRect.top);
            int right = Math.min(current.getWidth(), cropRect.right);
            int bottom = Math.min(current.getHeight(), cropRect.bottom);
            if (right - left >= 1 && bottom - top >= 1) {
                Rect clamped = new Rect(left, top, right, bottom);
                Bitmap cropped = cropBitmap(current, clamped);
                // recycle only intermediates THIS method allocated: the
                // running bitmap is the caller's source on the first step
                // and a step may hand the running bitmap back itself (a
                // full-bounds crop returns the source instance), the
                // identity checks keep both from ever being recycled
                // under their holders
                if (cropped != current && current != source) {
                    current.recycle();
                }
                current = cropped;
            }
        }
        if (rotationDegrees % 360 != 0) {
            Bitmap rotated = rotateBitmap(current, rotationDegrees);
            if (rotated != current && current != source) {
                current.recycle();
            }
            current = rotated;
        }
        if (targetWidth > 0 && targetHeight > 0
                && (current.getWidth() != targetWidth
                || current.getHeight() != targetHeight)) {
            Bitmap resized = resizeBitmap(current, targetWidth, targetHeight);
            if (resized != current && current != source) {
                current.recycle();
            }
            current = resized;
        }
        return current;
    }

    /**
     * Measure the encoded byte size the given bitmap compresses into with
     * the given compress format and quality, WITHOUT writing any file: the
     * bitmap is compressed into an in-memory stream through the same
     * {@link Bitmap#compress} call the save path uses, so the estimate is
     * exactly the encoder output size (issue #42 size preview). The
     * quality is clamped defensively to 0..100 and ignored by the PNG
     * encoder, the classic {@link Bitmap.CompressFormat#WEBP} constant is
     * supported on every API level.
     *
     * @param bitmap  bitmap to measure
     * @param format  compress format to measure with
     * @param quality compress quality 0..100, ignored by the PNG encoder
     * @return the encoded size in bytes, 0 when the compression failed
     */
    public long measureEncodedSize(Bitmap bitmap, Bitmap.CompressFormat format,
                                   int quality) {
        int clampedQuality = Math.max(0, Math.min(100, quality));
        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        try {
            boolean compressed = bitmap.compress(format, clampedQuality, outputStream);
            return compressed ? outputStream.size() : 0L;
        } catch (Exception | OutOfMemoryError e) {
            mLogger.get().e(TAG, "Failed to measure the encoded size: "
                    + e.getMessage(), e);
            return 0L;
        }
    }

    /**
     * Create a temp file under the temp root and compress the given bitmap into it
     * as JPEG quality 100. The file is deleted on best effort when the compression fails.
     *
     * @param fileName file name for this file
     * @param bitmap   bitmap to be compressed into the file
     * @return temporary file
     * @throws IOException when failed to create file
     */
    public File createImageTempFile(String fileName, Bitmap bitmap) throws IOException {
        return createImageTempFile(fileName, bitmap, Bitmap.CompressFormat.JPEG);
    }

    /**
     * Create a temp file under the temp root and compress the given bitmap into it
     * with the given compress format (quality 100). PNG keeps the bitmap alpha channel
     * so transparent results (e.g. remove background mode) survive the round trip.
     * The file is deleted on best effort when the compression fails.
     *
     * @param fileName file name for this file
     * @param bitmap   bitmap to be compressed into the file
     * @param format   compress format of the file, e.g. {@link Bitmap.CompressFormat#JPEG}
     *                 or {@link Bitmap.CompressFormat#PNG}
     * @return temporary file
     * @throws IOException when failed to create file
     * @see #createImageTempFile(String, Bitmap, Bitmap.CompressFormat, int)
     */
    public File createImageTempFile(String fileName, Bitmap bitmap,
                                    Bitmap.CompressFormat format) throws IOException {
        return createImageTempFile(fileName, bitmap, format, 100);
    }

    /**
     * Create a temp file under the temp root and compress the given bitmap into it
     * with the given compress format at the given compress quality (clamped
     * defensively to 0..100, the quality is ignored by the PNG encoder). PNG
     * keeps the bitmap alpha channel so transparent results (e.g. remove
     * background mode) survive the round trip.
     * The file is deleted on best effort when the compression fails.
     *
     * @param fileName file name for this file
     * @param bitmap   bitmap to be compressed into the file
     * @param format   compress format of the file, e.g. {@link Bitmap.CompressFormat#JPEG}
     *                 or {@link Bitmap.CompressFormat#PNG}
     * @param quality  compress quality 0..100, ignored by the PNG encoder
     * @return temporary file
     * @throws IOException when failed to create file
     */
    public File createImageTempFile(String fileName, Bitmap bitmap,
                                    Bitmap.CompressFormat format,
                                    int quality) throws IOException {
        // clamp defensively into the 0..100 range Bitmap.compress documents
        // (JPEG accepts 0, PNG ignores the quality entirely)
        int clampedQuality = Math.max(0, Math.min(100, quality));
        File outFile = mFileHelper.createImageTempFile(fileName);
        try (OutputStream outputStream = new BufferedOutputStream(
                new FileOutputStream(outFile))) {
            boolean compressed = bitmap.compress(format, clampedQuality, outputStream);
            if (!compressed) {
                throw new IOException("Failed to compress the bitmap into: "
                        + outFile.getAbsolutePath());
            }
        } catch (Exception | OutOfMemoryError e) {
            outFile.delete();
            throw e;
        }
        return outFile;
    }

    /**
     * Decode the image referenced by the given URI at its full resolution,
     * with the EXIF orientation applied so the result orientation matches
     * what the user sees on the gallery.
     * When decoding at full resolution causes an OutOfMemoryError, the decode is
     * retried with an increasing inSampleSize so the longest side of the result is
     * at most {@link #MAX_DECODE_DIMENSION} pixels.
     *
     * @param content uri of the image to be decoded
     * @return the decoded bitmap
     * @throws IOException when failed to read the image
     */
    public Bitmap decodeFullBitmap(Uri content) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        int inSampleSize = 1;
        while (true) {
            try {
                return decodeBitmapInternal(content, options);
            } catch (OutOfMemoryError error) {
                if (inSampleSize >= MAX_IN_SAMPLE_SIZE) {
                    throw error;
                }
                inSampleSize = nextInSampleSizeForMaxDimension(content, inSampleSize);
                options.inSampleSize = inSampleSize;
            }
        }
    }

    /**
     * Decode the image referenced by the given URI with the EXIF orientation applied,
     * downsampled so its longest side is around the given max dimension.
     * The actual result dimension depends on the decoder power-of-2 downsampling,
     * it is always between maxDimension and 2x maxDimension.
     *
     * @param content      uri of the image to be decoded
     * @param maxDimension max dimension of the result, 0 or less means no downsampling
     * @return the decoded bitmap
     * @throws IOException when failed to read the image
     */
    public Bitmap decodeDownscaledBitmap(Uri content, int maxDimension) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        options.inJustDecodeBounds = true;
        decodeBounds(content, options);
        int maxSide = Math.max(options.outWidth, options.outHeight);
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        if (maxDimension > 0) {
            while (maxSide / (options.inSampleSize * 2) >= maxDimension) {
                options.inSampleSize *= 2;
            }
        }
        while (true) {
            try {
                return decodeBitmapInternal(content, options);
            } catch (OutOfMemoryError error) {
                if (options.inSampleSize >= MAX_IN_SAMPLE_SIZE) {
                    throw error;
                }
                options.inSampleSize *= 2;
            }
        }
    }

    /**
     * Decode the effective dimension of the image referenced by the given URI
     * (EXIF orientation applied) without loading the bitmap into memory.
     *
     * @param content uri of the image
     * @return int array of the effective {width, height}
     * @throws IOException when failed to read the image
     */
    public int[] decodeImageDimension(Uri content) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        decodeBounds(content, options);
        int width = options.outWidth;
        int height = options.outHeight;
        int exifOrientation = readExifOrientation(content);
        if (exifOrientation == ExifInterface.ORIENTATION_TRANSPOSE
                || exifOrientation == ExifInterface.ORIENTATION_ROTATE_90
                || exifOrientation == ExifInterface.ORIENTATION_TRANSVERSE
                || exifOrientation == ExifInterface.ORIENTATION_ROTATE_270) {
            int temp = width;
            width = height;
            height = temp;
        }
        return new int[]{width, height};
    }

    /**
     * Decode the image referenced by the given URI using the given options,
     * with the EXIF orientation applied so the result orientation matches
     * what the user sees on the gallery.
     */
    private Bitmap decodeBitmapInternal(Uri content, BitmapFactory.Options bmOptions) throws IOException {
        int exifOrientation = readExifOrientation(content);
        Bitmap bitmap;
        try (ParcelFileDescriptor pfd = mAppContext.getContentResolver()
                .openFileDescriptor(content, "r")) {
            bitmap = BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor(), null, bmOptions);
        }
        if (bitmap == null) {
            throw new IOException("Failed to decode image: " + content);
        }
        if (bitmap.getConfig() != Bitmap.Config.ARGB_8888) {
            // inPreferredConfig is only a HINT: on API 36 a 16-bit-depth PNG
            // decodes to a wider config, and OpenCV's Utils.bitmapToMat
            // asserts the bitmap's AndroidBitmap format to be RGBA_8888 or
            // RGB_565 (anything else surfaces as a CvException that breaks
            // every OpenCV editor for such an input). Normalize here at the
            // shared choke point of both decode entry points so every caller
            // hands out an ARGB_8888 bitmap.
            mLogger.get().d(TAG,
                    "Decoded config " + bitmap.getConfig()
                            + " is not ARGB_8888, normalizing: " + content);
            Bitmap normalized;
            try {
                normalized = bitmap.copy(Bitmap.Config.ARGB_8888, false);
            } catch (OutOfMemoryError error) {
                // release the failed attempt eagerly so the OOM retry loops
                // in decodeFullBitmap / decodeDownscaledBitmap don't leave
                // this bitmap around for GC while retrying with a smaller
                // inSampleSize
                bitmap.recycle();
                throw error;
            }
            if (normalized == null) {
                // copy() is documented to return null on failure
                bitmap.recycle();
                throw new IOException("Failed to copy decoded image to "
                        + Bitmap.Config.ARGB_8888 + ": " + content);
            }
            bitmap.recycle();
            bitmap = normalized;
        }
        // apply the EXIF orientation (a combination of rotation and mirroring)
        // so the bitmap pixels match what the user sees on the gallery
        Matrix matrix = new Matrix();
        switch (exifOrientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                matrix.setScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_ROTATE_180:
                matrix.setRotate(180);
                break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                matrix.setRotate(180);
                matrix.postScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_TRANSPOSE:
                matrix.setRotate(90);
                matrix.postScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_ROTATE_90:
                matrix.setRotate(90);
                break;
            case ExifInterface.ORIENTATION_TRANSVERSE:
                matrix.setRotate(270);
                matrix.postScale(-1, 1);
                break;
            case ExifInterface.ORIENTATION_ROTATE_270:
                matrix.setRotate(270);
                break;
            case ExifInterface.ORIENTATION_UNDEFINED:
            case ExifInterface.ORIENTATION_NORMAL:
            default:
                // nothing to transform
                return bitmap;
        }
        Bitmap orientedBitmap = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(),
                bitmap.getHeight(), matrix, true);
        if (orientedBitmap != bitmap) {
            bitmap.recycle();
        }
        return orientedBitmap;
    }

    private int readExifOrientation(Uri content) throws IOException {
        try (ParcelFileDescriptor pfd = mAppContext.getContentResolver()
                .openFileDescriptor(content, "r")) {
            ExifInterface exifInterface = new ExifInterface(pfd.getFileDescriptor());
            return exifInterface.getAttributeInt(ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_UNDEFINED);
        }
    }

    private BitmapFactory.Options decodeBounds(Uri content, BitmapFactory.Options options) throws IOException {
        try (ParcelFileDescriptor pfd = mAppContext.getContentResolver()
                .openFileDescriptor(content, "r")) {
            BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor(), null, options);
        }
        return options;
    }

    /**
     * @return the next inSampleSize (at least double the given one) so that
     * the decoded longest side is at most {@link #MAX_DECODE_DIMENSION} pixels
     */
    private int nextInSampleSizeForMaxDimension(Uri content, int currentInSampleSize) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        decodeBounds(content, options);
        int maxSide = Math.max(options.outWidth, options.outHeight);
        int inSampleSize = currentInSampleSize * 2;
        while (maxSide / inSampleSize > MAX_DECODE_DIMENSION) {
            inSampleSize *= 2;
        }
        return inSampleSize;
    }

    /**
     * Result of the uri resolution: the readable uri, whether the read on
     * it is PROVEN unredacted (the require-original uri was actually opened,
     * or the source is a file:// uri whose bytes are the original by
     * construction — no provider sits in its path that could redact
     * anything) and whether the input was a photo-picker uri (whose
     * not-ensured fallback read is a HIDDEN location, never an absent one)
     */
    private static final class ResolvedUri {
        final Uri mUri;
        final boolean mUnredactedEnsured;
        final boolean mPickerPath;

        ResolvedUri(Uri uri, boolean unredactedEnsured, boolean pickerPath) {
            mUri = uri;
            mUnredactedEnsured = unredactedEnsured;
            mPickerPath = pickerPath;
        }
    }

    /**
     * Extract the numeric media id out of a system photo-picker uri (the
     * ACTION_GET_CONTENT pick serves
     * {@code content://media/picker_get_content/0/com.android.providers.media.photopicker/media/&lt;id&gt;}
     * uris, the id maps 1:1 onto the MediaStore id). Pure and static so the
     * picker-id parsing contract is directly testable.
     *
     * @param uri the candidate uri
     * @return the numeric media id string, or null when the uri is not a
     * picker media uri (wrong authority, no picker path segment, no
     * trailing "/media/" or a non-numeric id)
     */
    static String extractPickerMediaId(Uri uri) {
        if (!AUTHORITY_MEDIA.equals(uri.getAuthority())) {
            return null;
        }
        String path = uri.getPath();
        if (path == null || !path.contains("picker")) {
            return null;
        }
        int mediaIndex = path.lastIndexOf("/media/");
        if (mediaIndex < 0) {
            return null;
        }
        String id = path.substring(mediaIndex + "/media/".length());
        int trailingSlash = id.indexOf('/');
        if (trailingSlash >= 0) {
            id = id.substring(0, trailingSlash);
        }
        if (id.isEmpty()) {
            return null;
        }
        try {
            // the MediaStore ids are ints, parsed as long defensively
            Long.parseLong(id);
        } catch (NumberFormatException e) {
            return null;
        }
        return id;
    }

    /**
     * Serializable summary model of the EXIF read, plain Java like the
     * navigation param classes so it survives the navigator snapshot
     */
    public static class ExifSummary implements Serializable {
        private static final long serialVersionUID = 1L;

        private String mCameraMake;
        private String mCameraModel;
        private String mSoftware;
        private String mDateTime;
        private int mWidth;
        private int mHeight;
        private int mOrientation;
        /**
         * One of {@link ImageHelper#GPS_STATE_VALUE},
         * {@link ImageHelper#GPS_STATE_UNAVAILABLE},
         * {@link ImageHelper#GPS_STATE_NONE} and
         * {@link ImageHelper#GPS_STATE_HIDDEN} (see the state constant
         * javadocs for the honesty contract)
         */
        private int mGpsState;
        private double mGpsLatitude;
        private double mGpsLongitude;
        /**
         * How many of the known privacy-relevant tags (the strip list of
         * {@link ImageHelper}) were present BEFORE any strip, displayed
         * as "N metadata fields found"
         */
        private int mMetadataTagCount;

        public String getCameraMake() {
            return mCameraMake;
        }

        public String getCameraModel() {
            return mCameraModel;
        }

        public String getSoftware() {
            return mSoftware;
        }

        public String getDateTime() {
            return mDateTime;
        }

        public int getWidth() {
            return mWidth;
        }

        public int getHeight() {
            return mHeight;
        }

        public int getOrientation() {
            return mOrientation;
        }

        public int getGpsState() {
            return mGpsState;
        }

        public double getGpsLatitude() {
            return mGpsLatitude;
        }

        public double getGpsLongitude() {
            return mGpsLongitude;
        }

        public int getMetadataTagCount() {
            return mMetadataTagCount;
        }
    }

    /**
     * Result of a metadata strip: the cleaned temp file (owned by the
     * caller, deleted after use), how many strip-list tags were actually
     * removed and the MIME type of the cleaned output (the input format
     * decides whether the strip was a lossless metadata-only JPEG rewrite
     * or a clean re-encode)
     */
    public static class StripResult {
        private final File mCleanedFile;
        private final int mStrippedTagCount;
        private final String mMimeType;

        private StripResult(File cleanedFile, int strippedTagCount,
                            String mimeType) {
            mCleanedFile = cleanedFile;
            mStrippedTagCount = strippedTagCount;
            mMimeType = mimeType;
        }

        public File getCleanedFile() {
            return mCleanedFile;
        }

        public int getStrippedTagCount() {
            return mStrippedTagCount;
        }

        public String getMimeType() {
            return mMimeType;
        }
    }

    /**
     * Read the EXIF summary of the given image into a
     * {@link ExifSummary}. On API 29+ with the location permission granted
     * the uri is first resolved to a PROVEN unredacted source (the
     * require-original bridge, see {@link #resolveReadableUri}), so the GPS
     * of other apps' media is read from the TRUE original bytes; every
     * read that is not proven unredacted reports the GPS as
     * {@link #GPS_STATE_UNAVAILABLE} or {@link #GPS_STATE_HIDDEN} without
     * ever claiming absence (see the class javadoc). Runs on a background
     * thread.
     *
     * @param contentResolver          resolver of the app context
     * @param uri                      uri of the image to summarize
     * @param locationPermissionGranted whether the ACCESS_MEDIA_LOCATION
     *                                 permission is currently granted
     *                                 (checked on the main thread by the
     *                                 caller before subscribing)
     * @return the summary model
     * @throws IOException when failed to read the image
     */
    public ExifSummary readExifSummary(ContentResolver contentResolver,
                                       Uri uri, boolean locationPermissionGranted) throws IOException {
        ResolvedUri resolved = resolveReadableUri(contentResolver, uri,
                locationPermissionGranted);
        Uri readableUri = resolved.mUri;
        ExifSummary summary = new ExifSummary();
        try (ParcelFileDescriptor pfd = contentResolver
                .openFileDescriptor(readableUri, "r")) {
            ExifInterface exifInterface =
                    new ExifInterface(pfd.getFileDescriptor());
            summary.mCameraMake = exifInterface.getAttribute(ExifInterface.TAG_MAKE);
            summary.mCameraModel = exifInterface.getAttribute(ExifInterface.TAG_MODEL);
            summary.mSoftware = exifInterface.getAttribute(ExifInterface.TAG_SOFTWARE);
            // the shot date, the original date wins over the generic one
            String dateTimeOriginal = exifInterface
                    .getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
            if (dateTimeOriginal != null && !dateTimeOriginal.isEmpty()) {
                summary.mDateTime = dateTimeOriginal;
            } else {
                summary.mDateTime = exifInterface.getAttribute(ExifInterface.TAG_DATETIME);
            }
            summary.mOrientation = exifInterface.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED);
            // the honest GPS states: below Q no redaction exists and the
            // EXIF GPS is always readable; on API 29+ ONLY a proven
            // unredacted read may surface coordinates or claim absence — a
            // redacted read keeps the GPS tags but ZEROES their values
            // (documented field reports), so a not-ensured read is mapped
            // to UNAVAILABLE/HIDDEN and can never display a false 0.0/0.0
            // coordinate nor claim "no location data"; when the read IS
            // proven unredacted a 0.0/0.0 reading is a legit
            // Gulf-of-Guinea coordinate and is displayed as-is
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    && !locationPermissionGranted) {
                // no permission: the redaction makes presence and absence
                // indistinguishable
                summary.mGpsState = GPS_STATE_UNAVAILABLE;
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    && !resolved.mUnredactedEnsured) {
                if (resolved.mPickerPath) {
                    // granted but the unredacted read could not be ensured
                    // on a photo-picker source: the picker hides location
                    // metadata by default and the permission does NOT
                    // un-redact the picker path (the canonical bridge in
                    // resolveReadableUri is only best-effort)
                    summary.mGpsState = GPS_STATE_HIDDEN;
                } else {
                    // granted but not proven unredacted on a non-picker
                    // source: system redaction possible, indistinguishable
                    summary.mGpsState = GPS_STATE_UNAVAILABLE;
                }
            } else {
                // the androidx ExifInterface reads the lat/long into a
                // float[] (the platform variant uses double[])
                float[] latLong = new float[2];
                if (exifInterface.getLatLong(latLong)) {
                    summary.mGpsState = GPS_STATE_VALUE;
                    summary.mGpsLatitude = latLong[0];
                    summary.mGpsLongitude = latLong[1];
                } else {
                    summary.mGpsState = GPS_STATE_NONE;
                }
            }
            // how many known privacy-relevant tags the file carries before
            // any strip (displayed as "N metadata fields found")
            int metadataTagCount = 0;
            for (String tagName : STRIP_TAG_NAMES) {
                if (exifInterface.getAttribute(tagName) != null) {
                    metadataTagCount++;
                }
            }
            summary.mMetadataTagCount = metadataTagCount;
        }
        int[] dimensions = decodeDimensions(contentResolver, readableUri);
        summary.mWidth = dimensions[0];
        summary.mHeight = dimensions[1];
        return summary;
    }

    /**
     * Create a NEW cleaned copy of the given image, the original is never
     * modified. JPEG AND WebP inputs are a LOSSLESS metadata-only rewrite:
     * the source is copied byte-exact into a temp file, an
     * {@link ExifInterface} is constructed FROM THE FILE PATH (never from a
     * stream, the rewrite needs the full segment layout) and every strip
     * list tag present is cleared, then the file is saved. When NO listed
     * tag is present the copy is already clean and the metadata rewrite is
     * SKIPPED entirely (an already-clean file is returned as-is instead of
     * being rewritten). Every other input (PNG deliberately, for its
     * alpha-preserving re-encode, and every non-writable format like HEIC)
     * is decoded (orientation baked) and re-encoded clean: alpha-capable
     * formats keep a PNG output, everything else is compressed as JPEG at
     * the given quality. Runs on a background thread.
     *
     * @param contentResolver          resolver of the app context
     * @param uri                      uri of the image to clean
     * @param locationPermissionGranted whether the ACCESS_MEDIA_LOCATION
     *                                 permission is currently granted; on
     *                                 API 29+ the strip reads the same
     *                                 require-original bytes as the
     *                                 summary so the exported copy is the
     *                                 TRUE original's pixels
     * @param jpegQuality              compress quality of a re-encoded
     *                                 JPEG output 0..100 (ignored for the
     *                                 lossless path and PNG)
     * @return the strip result with the cleaned temp file
     * @throws IOException when failed to read, strip or re-encode the image
     */
    public StripResult stripMetadata(ContentResolver contentResolver,
                                     Uri uri, boolean locationPermissionGranted,
                                     int jpegQuality) throws IOException {
        String mimeType = detectMimeType(contentResolver, uri);
        // androidx 1.4.2 supports metadata WRITING for JPEG AND WebP: both
        // take the LOSSLESS strip path; PNG (deliberate alpha-preserving
        // re-encode) and every other format re-encode clean
        boolean losslessStripInput = mimeType != null
                && (mimeType.contains("jpeg") || mimeType.contains("webp"));
        if (losslessStripInput) {
            return stripLossless(contentResolver, uri, locationPermissionGranted,
                    mimeType);
        }
        return stripByReencode(contentResolver, uri, locationPermissionGranted,
                mimeType, jpegQuality);
    }

    /**
     * The lossless strip for the writable formats (JPEG and WebP):
     * byte-exact temp copy of the (unredacted) source, ExifInterface FROM
     * THE FILE PATH, strip list applied, {@code saveAttributes()} only when
     * something was actually stripped. The output keeps the input format
     * (the cleaned file extension and the result MIME follow it).
     */
    private StripResult stripLossless(ContentResolver contentResolver, Uri uri,
                                      boolean locationPermissionGranted,
                                      String mimeType) throws IOException {
        Uri readableUri = resolveReadableUri(contentResolver, uri,
                locationPermissionGranted).mUri;
        boolean webpInput = mimeType.contains("webp");
        File cleanedFile = mFileHelper.createTempFile(
                STRIP_FILE_PREFIX + System.currentTimeMillis()
                        + (webpInput ? ".webp" : ".jpg"),
                readableUri);
        try {
            ExifInterface exifInterface =
                    new ExifInterface(cleanedFile.getAbsolutePath());
            int strippedTagCount = 0;
            for (String tagName : STRIP_TAG_NAMES) {
                if (exifInterface.getAttribute(tagName) != null) {
                    exifInterface.setAttribute(tagName, null);
                    strippedTagCount++;
                }
            }
            if (strippedTagCount > 0) {
                // only rewrite the metadata segments of a file that
                // actually carried listed tags, an already-clean file is
                // never rewritten (the byte-exact copy is the export)
                exifInterface.saveAttributes();
            }
            return new StripResult(cleanedFile, strippedTagCount,
                    webpInput ? "image/webp" : "image/jpeg");
        } catch (Exception | OutOfMemoryError e) {
            cleanedFile.delete();
            throw e;
        }
    }

    /**
     * The re-encode strip for every non-JPEG input (androidx ExifInterface
     * cannot WRITE HEIC and friends): the decode applies the EXIF
     * orientation into the pixels, the clean re-encode starts from a bitmap
     * that never carried metadata. Alpha-capable outputs stay PNG, the rest
     * is JPEG at the given quality.
     */
    private StripResult stripByReencode(ContentResolver contentResolver,
                                        Uri uri, boolean locationPermissionGranted,
                                        String mimeType, int jpegQuality) throws IOException {
        Uri readableUri = resolveReadableUri(contentResolver, uri,
                locationPermissionGranted).mUri;
        Bitmap bitmap = null;
        try {
            bitmap = decodeFullBitmap(readableUri);
            // PNG (and a WEBP that carried an alpha channel) is exported as
            // PNG so transparency survives, everything else becomes JPEG (an
            // alpha-carrying bitmap whose MIME stayed unknown is also kept
            // PNG — losing transparency is the worse failure)
            Bitmap.CompressFormat format;
            String outMimeType;
            if ("image/png".equals(mimeType)
                    || (bitmap.hasAlpha()
                    && (mimeType == null || mimeType.contains("webp")))) {
                format = Bitmap.CompressFormat.PNG;
                outMimeType = "image/png";
            } else {
                format = Bitmap.CompressFormat.JPEG;
                outMimeType = "image/jpeg";
            }
            int clampedQuality = Math.max(0, Math.min(100, jpegQuality));
            File cleanedFile = createImageTempFile(
                    STRIP_FILE_PREFIX + System.currentTimeMillis()
                            + (format == Bitmap.CompressFormat.PNG ? ".png" : ".jpg"),
                    bitmap, format, clampedQuality);
            return new StripResult(cleanedFile, 0, outMimeType);
        } catch (IOException e) {
            throw e;
        } catch (Exception | OutOfMemoryError e) {
            // RxJava rethrows fatal throwables (e.g. OutOfMemoryError)
            // instead of delivering them to the error consumer, wrap it
            // into a runtime exception so it is handled as a strip failure
            throw new IOException(e.getMessage(), e);
        } finally {
            if (bitmap != null) {
                bitmap.recycle();
            }
        }
    }

    /**
     * Resolve the given uri to the readable one for the current permission
     * state, so BOTH the summary and the strip copy read the same bytes
     * (the export copies exactly what was summarized):
     * <ul>
     * <li>below Q, or without the location permission, or for a file://
     * uri, the plain uri (a file:// source has NO provider in its path, its
     * bytes are the original by construction — redaction cannot occur)</li>
     * <li>on API 29+ with the permission, the
     * {@link MediaStore#getMediaUri} + {@link MediaStore#setRequireOriginal}
     * bridge with a VERIFIED open of the require-original uri (the grant is
     * only proven by a successful open, "ensured")</li>
     * <li>a system PHOTO-PICKER uri
     * ({@code content://media/picker_get_content/.../media/<id>}) is
     * special: MediaProvider REJECTS it from getMediaUri with an
     * IllegalArgumentException ("Provider for this Uri is not supported",
     * seen live on an API 36 emulator) because the picker serves
     * GPS-REDACTED bytes by default and {@code ACCESS_MEDIA_LOCATION} does
     * NOT un-redact the picker path. The picker uri is therefore bridged
     * BEST-EFFORT through its canonical
     * {@code content://media/external/images/media/<id>} (or the video
     * variant) where the require-original opt-in works; when even that
     * fails, the plain picker read falls back and the caller reports the
     * location as HIDDEN (see {@link #GPS_STATE_HIDDEN}), never as absent.
     * The long-term opt-in for picker location is the androidx photopicker
     * location metadata API, out of scope here (see
     * https://developer.android.com/training/data-storage/shared/photo-picker)</li>
     * </ul>
     */
    private ResolvedUri resolveReadableUri(ContentResolver contentResolver,
                                           Uri uri, boolean locationPermissionGranted) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                || !locationPermissionGranted) {
            // no redaction exists below Q; without the permission the
            // require-original path cannot even be attempted — the GPS
            // mapping in readExifSummary handles the honesty
            return new ResolvedUri(uri, false, false);
        }
        if ("file".equals(uri.getScheme())) {
            // the bytes are the original by construction (no provider, no
            // redaction), the read is certain-unredacted without a bridge
            return new ResolvedUri(uri, true, false);
        }
        ResolvedUri bridged = tryBridge(contentResolver, uri);
        if (bridged != null) {
            return bridged;
        }
        String pickerMediaId = extractPickerMediaId(uri);
        if (pickerMediaId != null) {
            // canonical fallback for the photo-picker uri (best effort:
            // the id maps 1:1 onto the MediaStore id), the video variant is
            // only used when the picker hands out a video mime
            Uri canonicalUri = Uri.parse((isVideoMime(contentResolver, uri)
                    ? CANONICAL_VIDEO_URI
                    : CANONICAL_IMAGES_URI) + pickerMediaId);
            ResolvedUri bridgedCanonical = tryBridge(contentResolver,
                    canonicalUri);
            if (bridgedCanonical != null) {
                return bridgedCanonical;
            }
            // the canonical bridge failed: the plain picker read serves
            // GPS-REDACTED bytes by default, the caller must never treat
            // this as a proven-unredacted read
            mLogger.get().d(TAG,
                    "Canonical picker bridge failed for: " + uri);
            return new ResolvedUri(uri, false, true);
        }
        // a non-bridgeable non-picker source (unknown provider), the plain
        // read is not proven unredacted
        return new ResolvedUri(uri, false, false);
    }

    /**
     * One best-effort unredacted bridge attempt: getMediaUri +
     * setRequireOriginal + a probe open of the require-original uri (the
     * grant is only trusted once the fd actually opened). Any failure — a
     * revoked permission ({@link SecurityException}), MediaProvider
     * rejecting the uri ({@link IllegalArgumentException}, the photo-picker
     * case) or a failed probe open ({@link IOException}) — returns null and
     * the caller falls back. Runs entirely off the main thread (the caller's
     * pipelines are background Rx work).
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private ResolvedUri tryBridge(ContentResolver contentResolver, Uri uri) {
        try {
            Uri mediaUri = MediaStore.getMediaUri(mAppContext, uri);
            if (mediaUri == null) {
                return null;
            }
            // the unredacted variant of the media uri, the require-original
            // request rides as a query parameter (a missing permission only
            // fails the probe open below, never this transform)
            Uri unredactedUri = MediaStore.setRequireOriginal(mediaUri);
            if (unredactedUri == null) {
                return null;
            }
            try (ParcelFileDescriptor probe = contentResolver
                    .openFileDescriptor(unredactedUri, "r")) {
                if (probe == null) {
                    return null;
                }
            }
            return new ResolvedUri(unredactedUri, true, false);
        } catch (SecurityException | IllegalArgumentException | IOException e) {
            mLogger.get().d(TAG,
                    "Unredacted bridge failed for: " + uri + " ("
                            + e.getClass().getSimpleName() + ": " + e.getMessage() + ")");
            return null;
        } catch (RuntimeException e) {
            // a provider may fail the bridge with any runtime exception
            // (e.g. an unsupported call method), the bridge stays strictly
            // best-effort
            mLogger.get().d(TAG,
                    "Unredacted bridge failed for: " + uri + " ("
                            + e.getClass().getSimpleName() + ": " + e.getMessage() + ")");
            return null;
        }
    }

    /**
     * @return true when the given uri carries a video mime (decides between
     * the image and the video canonical MediaStore uri of the picker
     * fallback), a failed mime lookup resolves to the image variant
     */
    private boolean isVideoMime(ContentResolver contentResolver, Uri uri) {
        try {
            String mimeType = contentResolver.getType(uri);
            return mimeType != null && mimeType.contains("video");
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Detect the MIME type of the given image, NEVER from the file
     * extension: the content resolver type first, the decoder's
     * outMimeType as the fallback (a file uri has no resolver type).
     *
     * @return the MIME type, or null when neither source resolves it
     */
    private String detectMimeType(ContentResolver contentResolver, Uri uri)
            throws IOException {
        String mimeType = contentResolver.getType(uri);
        if (mimeType != null) {
            return mimeType;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (ParcelFileDescriptor pfd = contentResolver
                .openFileDescriptor(uri, "r")) {
            BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor(),
                    null, options);
        }
        return options.outMimeType;
    }

    /**
     * Decode the raw pixel dimensions of the given image without loading
     * the bitmap into memory (the EXIF orientation is NOT applied, the
     * dimensions row shows the stored file dimensions)
     *
     * @return int array of the stored {width, height}
     */
    private int[] decodeDimensions(ContentResolver contentResolver, Uri uri)
            throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (ParcelFileDescriptor pfd = contentResolver
                .openFileDescriptor(uri, "r")) {
            BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor(),
                    null, options);
        }
        return new int[]{options.outWidth, options.outHeight};
    }
}
