package m.co.rh.id.a_jarwis.app.ui.component;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.pdf.PdfDocument;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Static helpers of the ID photo (pas-foto) exports: crop the normalized
 * rect out of the full resolution composite, scale it to the exact
 * 300-dpi pixel size of the preset's mm dimensions, and tile it onto a
 * 4×6 inch PDF print sheet the user can hand to any photo printer.
 */
public final class IdPhotoSheetWriter {

    /**
     * Print resolution of the ID photo exports
     */
    public static final int DPI = 300;
    /**
     * Millimetre to inch conversion factor
     */
    private static final float MM_PER_INCH = 25.4f;
    /**
     * PDF page size in POINTS (1 pt = 1/72 in): a 4×6 inch photo sheet is
     * 288×432 pt — POINTS, NOT PIXELS (the PdfDocument canvas unit is the
     * postscript point)
     */
    private static final int PAGE_WIDTH_PT = 288;
    private static final int PAGE_HEIGHT_PT = 432;
    /**
     * Cut margin between and around the tiled copies, in millimetres, so
     * scissors or a guillotine have room
     */
    private static final int CUT_MARGIN_MM = 3;

    private IdPhotoSheetWriter() {
    }

    /**
     * @return the exact pixel height of an ID photo of the given mm
     * dimensions at {@link #DPI} (round the mm to inches and multiply),
     * the pixel width follows from the same formula per axis
     */
    public static int pixelSizeForMm(int mm) {
        return Math.round(mm / MM_PER_INCH * DPI);
    }

    /**
     * Crop the given normalized rect out of the source composite and scale
     * it to the exact 300-dpi pixel size of the preset's mm dimensions.
     * The scaling is STEPPED-HALVING: the crop is repeatedly halved with a
     * filtered downscale while it is still more than twice the target size
     * (each halving passes a proper resampling step), the final step
     * rescales once to the exact pixel size — decimating a huge crop to the
     * small target in one createScaledBitmap call would alias.
     *
     * @param source    the full resolution composite (opaque, ID
     *                  backgrounds are always opaque), not recycled
     * @param cropRect  normalized {left, top, right, bottom} of the crop,
     *                  clamped to the source bounds
     * @param widthMm   preset width in millimetres
     * @param heightMm  preset height in millimetres
     * @return the ID photo bitmap at the exact target pixel size, owned by
     * the caller (the intermediate bitmaps are recycled here)
     */
    public static Bitmap buildIdPhotoBitmap(Bitmap source, float[] cropRect,
                                            int widthMm, int heightMm) {
        int left = Math.max(0, Math.round(cropRect[0] * source.getWidth()));
        int top = Math.max(0, Math.round(cropRect[1] * source.getHeight()));
        int right = Math.min(source.getWidth(),
                Math.round(cropRect[2] * source.getWidth()));
        int bottom = Math.min(source.getHeight(),
                Math.round(cropRect[3] * source.getHeight()));
        int cropWidth = Math.max(1, right - left);
        int cropHeight = Math.max(1, bottom - top);
        Bitmap crop = Bitmap.createBitmap(source, left, top, cropWidth, cropHeight);
        try {
            int targetWidth = pixelSizeForMm(widthMm);
            int targetHeight = pixelSizeForMm(heightMm);
            Bitmap step = crop;
            boolean ownsStep = false;
            try {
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
                Bitmap scaled = Bitmap.createScaledBitmap(step, targetWidth,
                        targetHeight, true);
                return scaled;
            } finally {
                if (ownsStep) {
                    step.recycle();
                }
            }
        } finally {
            crop.recycle();
        }
    }

    /**
     * Tile the ID photo bitmap onto a 4×6 inch PDF sheet (288×432 pt), as
     * many copies as fit with at least a 3 mm cut margin between and around
     * the copies, each copy centered in its grid cell. One page (v1 — the
     * copies count is what fits one sheet, the user prints the PDF twice
     * for more).
     *
     * @param outFile  the PDF file to write, overwritten when it exists
     * @param idPhoto  the ID photo bitmap (any resolution, drawn scaled
     *                 into the grid cells), not recycled
     * @throws IOException when the PDF cannot be written
     */
    public static void writeSheet(File outFile, Bitmap idPhoto) throws IOException {
        PdfDocument document = new PdfDocument();
        try {
            PdfDocument.PageInfo pageInfo = new PdfDocument.PageInfo.Builder(
                    PAGE_WIDTH_PT, PAGE_HEIGHT_PT, 1).create();
            PdfDocument.Page page = document.startPage(pageInfo);
            try {
                Canvas canvas = page.getCanvas();
                // the photo's print size in points (px at DPI -> pt at 72)
                int photoWidthPt = Math.max(1,
                        Math.round(idPhoto.getWidth() * 72f / DPI));
                int photoHeightPt = Math.max(1,
                        Math.round(idPhoto.getHeight() * 72f / DPI));
                int cutMarginPt = Math.round(CUT_MARGIN_MM * 72f / MM_PER_INCH);
                int usableWidth = PAGE_WIDTH_PT - 2 * cutMarginPt;
                int usableHeight = PAGE_HEIGHT_PT - 2 * cutMarginPt;
                // as many copies as fit with a cut margin between them
                int columns = Math.max(1,
                        (usableWidth + cutMarginPt) / (photoWidthPt + cutMarginPt));
                int rows = Math.max(1,
                        (usableHeight + cutMarginPt) / (photoHeightPt + cutMarginPt));
                int gridWidth = columns * photoWidthPt + (columns - 1) * cutMarginPt;
                int gridHeight = rows * photoHeightPt + (rows - 1) * cutMarginPt;
                int startX = Math.max(0, (PAGE_WIDTH_PT - gridWidth) / 2);
                int startY = Math.max(0, (PAGE_HEIGHT_PT - gridHeight) / 2);
                Rect destRect = new Rect();
                for (int row = 0; row < rows; row++) {
                    for (int column = 0; column < columns; column++) {
                        int left = startX
                                + column * (photoWidthPt + cutMarginPt);
                        int top = startY
                                + row * (photoHeightPt + cutMarginPt);
                        destRect.set(left, top, left + photoWidthPt,
                                top + photoHeightPt);
                        canvas.drawBitmap(idPhoto, null, destRect, null);
                    }
                }
            } finally {
                document.finishPage(page);
            }
            try (OutputStream outputStream = new FileOutputStream(outFile)) {
                document.writeTo(outputStream);
            }
        } finally {
            document.close();
        }
    }
}
