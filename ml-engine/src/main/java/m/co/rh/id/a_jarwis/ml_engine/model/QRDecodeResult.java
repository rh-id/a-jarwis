package m.co.rh.id.a_jarwis.ml_engine.model;

import android.graphics.Rect;

/**
 * Decoded QR code result of the QR engine (extracted from the former nested
 * result class of the pre-refactor engine): the decoded payload text plus
 * the bounding rect
 * of the code, the rect is in the coordinate of the scanned input (the
 * upright camera frame handed to QREngine.decodeFrame or the bitmap
 * handed to QREngine.decodeQrCodes(Bitmap)).
 * <p>
 * Immutable pure-Java data holder: it carries no OpenCV type, so instances
 * cross the ml-engine module boundary freely (the app layer reads them
 * straight off the facade results). Only QRProcessor constructs
 * results, the consumers only read them.
 */
public final class QRDecodeResult {
    private final Rect mRect;
    private final String mText;

    /**
     * Constructor, results are produced by QRProcessor
     */
    public QRDecodeResult(Rect rect, String text) {
        mRect = rect;
        mText = text;
    }

    /**
     * @return the bounding rect of the decoded QR code, in the scanned input
     * coordinate
     */
    public Rect getRect() {
        return mRect;
    }

    /**
     * @return the decoded payload text of the QR code
     */
    public String getText() {
        return mText;
    }
}
