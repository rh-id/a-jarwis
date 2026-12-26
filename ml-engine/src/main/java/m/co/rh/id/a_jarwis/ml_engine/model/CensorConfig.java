package m.co.rh.id.a_jarwis.ml_engine.model;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.Serializable;

/**
 * Configuration of a manual redaction censor: the style the painted strokes
 * are censored with (solid block, pixelate mosaic or blur) and the strength
 * of the pixelate/blur effect (the solid style ignores the strength).
 * Only holds primitive fields so it is safe to keep inside the serializable
 * editor state, never hold Bitmap/Rect/Uri here.
 */
public class CensorConfig implements Serializable {
    private static final long serialVersionUID = 1L;

    /**
     * Solid black censor style (default), the masked area is covered with an
     * opaque black overlay
     */
    public static final int STYLE_SOLID = 0;
    /**
     * Pixelate censor style, the masked area is replaced with a mosaic of
     * the average block colours
     */
    public static final int STYLE_PIXELATE = 1;
    /**
     * Blur censor style, the masked area is replaced with a strong Gaussian
     * blur of the original content
     */
    public static final int STYLE_BLUR = 2;

    /**
     * Minimum censor strength (a subtle pixelate/blur effect)
     */
    public static final int STRENGTH_MIN = 1;
    /**
     * Maximum censor strength (a heavy pixelate/blur effect)
     */
    public static final int STRENGTH_MAX = 5;
    /**
     * Default censor strength
     */
    public static final int STRENGTH_DEFAULT = 3;

    private int mStyle;
    private int mStrength;

    public CensorConfig() {
        mStyle = STYLE_SOLID;
        mStrength = STRENGTH_DEFAULT;
    }

    public CensorConfig(int style, int strength) {
        mStyle = style;
        mStrength = strength;
        normalize();
    }

    /**
     * Copy constructor, each state holder must own its own config instance
     */
    public CensorConfig(CensorConfig other) {
        mStyle = other.mStyle;
        mStrength = other.mStrength;
    }

    public int getStyle() {
        return mStyle;
    }

    public void setStyle(int style) {
        mStyle = style;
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
     * never propagates an invalid style/strength to the engine
     *
     * @return this
     */
    public CensorConfig normalize() {
        if (mStyle != STYLE_SOLID && mStyle != STYLE_PIXELATE
                && mStyle != STYLE_BLUR) {
            mStyle = STYLE_SOLID;
        }
        if (mStrength < STRENGTH_MIN || mStrength > STRENGTH_MAX) {
            mStrength = STRENGTH_DEFAULT;
        }
        return this;
    }

    /**
     * Normalize right after deserialization so a corrupted or legacy snapshot
     * never propagates an invalid style/strength to the engine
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
        if (!(o instanceof CensorConfig)) {
            return false;
        }
        CensorConfig other = (CensorConfig) o;
        return mStyle == other.mStyle && mStrength == other.mStrength;
    }

    @Override
    public int hashCode() {
        return 31 * mStyle + mStrength;
    }

    @Override
    public String toString() {
        return "CensorConfig{style=" + mStyle + ", strength=" + mStrength + "}";
    }
}
