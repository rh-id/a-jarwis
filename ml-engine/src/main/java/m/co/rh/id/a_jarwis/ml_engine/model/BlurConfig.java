package m.co.rh.id.a_jarwis.ml_engine.model;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.Serializable;

/**
 * Configuration of a face blur: the feathered shape of the censored area,
 * the censor strength and the censor style (Gaussian blur, opaque black
 * solid or pixelate).
 * Only holds primitive fields so it is safe to keep inside the serializable
 * editor state, never hold Bitmap/Rect/Uri here.
 */
public class BlurConfig implements Serializable {
    private static final long serialVersionUID = 1L;

    /**
     * Feathered ellipse blur shape (default)
     */
    public static final int SHAPE_ELLIPSE = 0;
    /**
     * Feathered rounded square blur shape
     */
    public static final int SHAPE_SQUARE = 1;

    /**
     * Blur censor style (default), the masked area is replaced with a Gaussian
     * blur of the original content. Deliberately 0: legacy released snapshots
     * serialize no style field, a missing int field deserializes as 0, so old
     * saved editor states keep the blur behavior they were saved with.
     */
    public static final int STYLE_BLUR = 0;
    /**
     * Solid censor style, the masked area is covered with an opaque black
     * overlay (strongest protection, see the Proton privacy guidance cited in
     * issue #23)
     */
    public static final int STYLE_SOLID = 1;
    /**
     * Pixelate censor style, the masked area is replaced with a mosaic of the
     * average block colours
     */
    public static final int STYLE_PIXELATE = 2;

    /**
     * Minimum blur strength
     */
    public static final int STRENGTH_MIN = 1;
    /**
     * Maximum blur strength
     */
    public static final int STRENGTH_MAX = 5;
    /**
     * Default blur strength
     */
    public static final int STRENGTH_DEFAULT = 3;

    private int mShape;
    private int mStrength;
    private int mStyle;

    public BlurConfig() {
        this(SHAPE_ELLIPSE, STRENGTH_DEFAULT, STYLE_BLUR);
    }

    public BlurConfig(int shape, int strength) {
        this(shape, strength, STYLE_BLUR);
    }

    public BlurConfig(int shape, int strength, int style) {
        mShape = shape;
        mStrength = strength;
        mStyle = style;
        normalize();
    }

    /**
     * Copy constructor, each state holder must own its own config instance
     */
    public BlurConfig(BlurConfig other) {
        this(other.mShape, other.mStrength, other.mStyle);
    }

    public int getShape() {
        return mShape;
    }

    public void setShape(int shape) {
        mShape = shape;
    }

    public int getStrength() {
        return mStrength;
    }

    public void setStrength(int strength) {
        mStrength = strength;
    }

    public int getStyle() {
        return mStyle;
    }

    public void setStyle(int style) {
        mStyle = style;
    }

    /**
     * Clamp the fields to the supported values, called after deserialization
     * (and on construction) so a corrupted or legacy snapshot without a config
     * never propagates an invalid shape/strength/style to the engine
     *
     * @return this
     */
    public BlurConfig normalize() {
        if (mShape != SHAPE_ELLIPSE && mShape != SHAPE_SQUARE) {
            mShape = SHAPE_ELLIPSE;
        }
        if (mStrength < STRENGTH_MIN || mStrength > STRENGTH_MAX) {
            mStrength = STRENGTH_DEFAULT;
        }
        if (mStyle != STYLE_BLUR && mStyle != STYLE_SOLID && mStyle != STYLE_PIXELATE) {
            mStyle = STYLE_BLUR;
        }
        return this;
    }

    /**
     * Normalize right after deserialization so a corrupted or legacy snapshot
     * never propagates an invalid shape/strength/style to the engine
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
        if (!(o instanceof BlurConfig)) {
            return false;
        }
        BlurConfig other = (BlurConfig) o;
        return mShape == other.mShape && mStrength == other.mStrength
                && mStyle == other.mStyle;
    }

    @Override
    public int hashCode() {
        return 31 * (31 * mShape + mStrength) + mStyle;
    }

    @Override
    public String toString() {
        return "BlurConfig{shape=" + mShape + ", strength=" + mStrength
                + ", style=" + mStyle + "}";
    }
}
