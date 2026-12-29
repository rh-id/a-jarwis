package m.co.rh.id.a_jarwis.ml_engine.model;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.Serializable;

/**
 * Configuration of a photo filter: the whole-image effect the photo module
 * applies (passthrough, pencil sketch, cartoon, smoothing, enhancement,
 * denoising and the color/geometry/tonemap effects of the later batches)
 * and the strength of that effect (the engine interpolates its OpenCV
 * parameters linearly between the strength 1 and strength 5 ends).
 * Only holds primitive fields so it is safe to keep inside the serializable
 * editor state, never hold Bitmap/Rect/Uri here.
 */
public class PhotoFilterConfig implements Serializable {
    private static final long serialVersionUID = 1L;

    /**
     * Passthrough filter (the "Original" tile of the editor strip), the
     * image is returned unmodified — the neutral starting point of the
     * editor
     */
    public static final int FILTER_NONE = 0;
    /**
     * Pencil sketch filter, the image is turned into a grayscale pencil
     * drawing of its content
     */
    public static final int FILTER_SKETCH = 1;
    /**
     * Cartoon filter, the image is stylized into a cartoon look (strong
     * color flattening with sharpened edges)
     */
    public static final int FILTER_CARTOON = 2;
    /**
     * Smooth filter, the image detail is softened while the edges are kept
     * (an edge-preserving smoothing pass)
     */
    public static final int FILTER_SMOOTH = 3;
    /**
     * Enhance filter, the image detail and local contrast are enhanced
     * without overexposing the flat regions
     */
    public static final int FILTER_ENHANCE = 4;
    /**
     * Denoise filter, luminance and color noise are reduced while the
     * details are kept
     */
    public static final int FILTER_DENOISE = 5;
    /**
     * Noir filter, a high-contrast black and white film look (an S-curve
     * contrast boost over the linear grayscale)
     */
    public static final int FILTER_NOIR = 6;
    /**
     * Sepia filter, the image is tinted with the classic warm sepia matrix
     */
    public static final int FILTER_SEPIA = 7;
    /**
     * Posterize filter, the colors are quantized to a small number of
     * levels per channel
     */
    public static final int FILTER_POSTERIZE = 8;
    /**
     * Solarize filter, the values at/above a threshold are inverted (the
     * classic partial tone reversal)
     */
    public static final int FILTER_SOLARIZE = 9;
    /**
     * Auto filter, a gray-world white balance followed by an auto gamma
     * correction
     */
    public static final int FILTER_AUTO = 10;
    /**
     * Sharpen filter, an unsharp mask over a Gaussian of the image
     */
    public static final int FILTER_SHARPEN = 11;
    /**
     * Pixel art filter, the image is blockily downscaled and nearest
     * upscaled into chunky pixels
     */
    public static final int FILTER_PIXEL_ART = 12;
    /**
     * Glow filter, a large-sigma Gaussian bloom is blended over the image
     */
    public static final int FILTER_GLOW = 13;
    /**
     * Punch filter, the L channel of the LAB image gets a contrast-limited
     * adaptive histogram equalization
     */
    public static final int FILTER_PUNCH = 14;
    /**
     * Beauty filter, a bilateral (edge preserving) smoothing of a capped
     * working copy — the soft-skin look
     */
    public static final int FILTER_BEAUTY = 15;
    /**
     * Comic filter, bilateral color flattening combined with adaptive
     * threshold edges (the inked comic look)
     */
    public static final int FILTER_COMIC = 16;
    /**
     * Vintage filter, a warm film-curve LUT over a mildly desaturated image
     */
    public static final int FILTER_VINTAGE = 17;
    /**
     * Motion filter, a horizontal motion blur (a 1/k row kernel convolved
     * with filter2D)
     */
    public static final int FILTER_MOTION = 18;
    /**
     * Tilt shift filter, a sharp center band with blurred ramps above and
     * below (the miniature look)
     */
    public static final int FILTER_TILT_SHIFT = 19;
    /**
     * Thermal filter, the grayscale image is mapped through a false color
     * palette (JET / HOT / OCEAN by strength)
     */
    public static final int FILTER_THERMAL = 20;
    /**
     * VHS filter, a red-channel shift, scanlines and capped grain (the
     * analog tape look)
     */
    public static final int FILTER_VHS = 21;
    /**
     * Anaglyph filter, the red channel is shifted against the cyan mix of
     * the green and blue channels (red/cyan 3D glasses look)
     */
    public static final int FILTER_ANAGLYPH = 22;
    /**
     * Dither filter, an ordered (Bayer matrix) threshold dithering — 1-bit
     * black and white at the lower strengths, a halftone-screen threshold
     * grid at the higher ones
     */
    public static final int FILTER_DITHER = 23;
    /**
     * Fisheye filter, a barrel distortion remap of the image
     */
    public static final int FILTER_FISHEYE = 24;
    /**
     * Kaleido filter, the image is mirrored into wedge sectors through a
     * folded polar angle remap
     */
    public static final int FILTER_KALEIDO = 25;
    /**
     * HDR tone filter, an ACES filmic tone curve over the whole image
     */
    public static final int FILTER_HDR_TONE = 26;
    /**
     * The highest registered filter id, the upper bound of the supported
     * range (extended together with the last filter of a new batch)
     */
    public static final int FILTER_LATEST = FILTER_HDR_TONE;

    /**
     * Minimum filter strength (a subtle effect)
     */
    public static final int STRENGTH_MIN = 1;
    /**
     * Maximum filter strength (a heavy effect)
     */
    public static final int STRENGTH_MAX = 5;
    /**
     * Default filter strength
     */
    public static final int STRENGTH_DEFAULT = 3;

    private int mFilter;
    private int mStrength;

    public PhotoFilterConfig() {
        this(FILTER_NONE, STRENGTH_DEFAULT);
    }

    public PhotoFilterConfig(int filter, int strength) {
        mFilter = filter;
        mStrength = strength;
        normalize();
    }

    /**
     * Copy constructor, each state holder must own its own config instance
     */
    public PhotoFilterConfig(PhotoFilterConfig other) {
        this(other.mFilter, other.mStrength);
    }

    public int getFilter() {
        return mFilter;
    }

    public void setFilter(int filter) {
        mFilter = filter;
    }

    public int getStrength() {
        return mStrength;
    }

    public void setStrength(int strength) {
        mStrength = strength;
    }

    /**
     * Clamp the fields to the supported values, called after deserialization
     * (and on construction) so a corrupted or legacy snapshot without a config
     * never propagates an invalid filter/strength to the engine. An
     * out-of-range filter id falls back to the passthrough (the safest
     * restore), the engine validates the RAW id of a LIVE config before this
     * clamp so an unknown id still fails loudly there
     *
     * @return this
     */
    public PhotoFilterConfig normalize() {
        if (mFilter < FILTER_NONE || mFilter > FILTER_LATEST) {
            mFilter = FILTER_NONE;
        }
        if (mStrength < STRENGTH_MIN || mStrength > STRENGTH_MAX) {
            mStrength = STRENGTH_DEFAULT;
        }
        return this;
    }

    /**
     * Normalize right after deserialization so a corrupted or legacy snapshot
     * never propagates an invalid filter/strength to the engine
     */
    private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
        in.defaultReadObject();
        normalize();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof PhotoFilterConfig)) {
            return false;
        }
        PhotoFilterConfig other = (PhotoFilterConfig) o;
        return mFilter == other.mFilter && mStrength == other.mStrength;
    }

    @Override
    public int hashCode() {
        return 31 * mFilter + mStrength;
    }

    @Override
    public String toString() {
        return "PhotoFilterConfig{filter=" + mFilter + ", strength=" + mStrength + "}";
    }
}
