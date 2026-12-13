package m.co.rh.id.a_jarwis.ml_engine.model;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.Serializable;

/**
 * Specification of the background layer that replaces the removed
 * background of an image: a solid colour, a vertical top-to-bottom
 * gradient, a custom photo, or none (fully transparent background).
 * Optionally draws a soft shadow of the segmented subject onto the
 * background layer.
 * <p>
 * Only holds primitive fields (and a String uri) so it is safe to keep
 * inside the serializable editor state, never hold Bitmap/Rect/Uri here.
 * The photo is referenced by the file uri of its private cache copy
 * (created by the editor before the spec is applied), so the spec
 * survives a process restart together with the snapshot.
 * <p>
 * Spec equality drives the editor preview caches (a changed spec must
 * rebuild the displayed composite), so {@link #equals(Object)} compares
 * every user-visible field including the shadow flag and the photo uri.
 */
public class BackgroundSpec implements Serializable {
    private static final long serialVersionUID = 1L;

    /**
     * No background layer: the removed background stays fully transparent
     * (the transparent PNG export shape)
     */
    public static final int TYPE_NONE = 0;
    /**
     * Solid colour background, the colour is {@link #mColorTop}
     */
    public static final int TYPE_COLOR = 1;
    /**
     * Vertical gradient background from {@link #mColorTop} (top) to
     * {@link #mColorBottom} (bottom)
     */
    public static final int TYPE_GRADIENT = 2;
    /**
     * Custom photo background, the uri is {@link #mPhotoUri}
     */
    public static final int TYPE_PHOTO = 3;

    /**
     * Default ARGB colour of the unused colour fields (white), so two specs
     * of the same type always compare equal on the unused fields too
     */
    private static final int DEFAULT_COLOR = 0xFFFFFFFF;

    /**
     * One of the TYPE_ constants, the background layer kind
     */
    private int mType;
    /**
     * The solid colour (TYPE_COLOR) or the gradient top colour
     * (TYPE_GRADIENT), ARGB int
     */
    private int mColorTop;
    /**
     * The gradient bottom colour (TYPE_GRADIENT), ARGB int
     */
    private int mColorBottom;
    /**
     * File uri of the private cache copy of the background photo
     * (TYPE_PHOTO), null otherwise
     */
    private String mPhotoUri;
    /**
     * true to draw a soft shadow of the segmented subject onto the
     * background layer (never drawn on TYPE_NONE, there is nothing to
     * cast onto)
     */
    private boolean mShadow;

    /**
     * A TYPE_NONE spec (transparent background), the default
     */
    public BackgroundSpec() {
        mType = TYPE_NONE;
        mColorTop = DEFAULT_COLOR;
        mColorBottom = DEFAULT_COLOR;
    }

    /**
     * A TYPE_COLOR spec with the given solid ARGB colour
     */
    public BackgroundSpec(int color) {
        mType = TYPE_COLOR;
        mColorTop = color;
        mColorBottom = DEFAULT_COLOR;
    }

    /**
     * A TYPE_GRADIENT spec from the given top ARGB colour to the given
     * bottom ARGB colour
     */
    public BackgroundSpec(int colorTop, int colorBottom) {
        mType = TYPE_GRADIENT;
        mColorTop = colorTop;
        mColorBottom = colorBottom;
    }

    /**
     * A TYPE_PHOTO spec with the given file uri of the private cache copy
     */
    public BackgroundSpec(String photoUri) {
        mType = TYPE_PHOTO;
        mPhotoUri = photoUri;
        mColorTop = DEFAULT_COLOR;
        mColorBottom = DEFAULT_COLOR;
    }

    /**
     * Copy constructor, each state holder must own its own spec instance
     */
    public BackgroundSpec(BackgroundSpec other) {
        mType = other.mType;
        mColorTop = other.mColorTop;
        mColorBottom = other.mColorBottom;
        mPhotoUri = other.mPhotoUri;
        mShadow = other.mShadow;
    }

    public int getType() {
        return mType;
    }

    public void setType(int type) {
        mType = type;
    }

    public int getColorTop() {
        return mColorTop;
    }

    public void setColorTop(int colorTop) {
        mColorTop = colorTop;
    }

    public int getColorBottom() {
        return mColorBottom;
    }

    public void setColorBottom(int colorBottom) {
        mColorBottom = colorBottom;
    }

    public String getPhotoUri() {
        return mPhotoUri;
    }

    public void setPhotoUri(String photoUri) {
        mPhotoUri = photoUri;
    }

    public boolean isShadow() {
        return mShadow;
    }

    public void setShadow(boolean shadow) {
        mShadow = shadow;
    }

    /**
     * Clamp the fields to the supported values, called after
     * deserialization (and callable on construction) so a corrupted or
     * legacy snapshot never propagates an invalid background kind to the
     * engine: an unknown type falls back to TYPE_NONE and a photo spec
     * without a usable photo uri falls back to TYPE_NONE.
     *
     * @return this
     */
    public BackgroundSpec normalize() {
        if (mType != TYPE_NONE && mType != TYPE_COLOR
                && mType != TYPE_GRADIENT && mType != TYPE_PHOTO) {
            mType = TYPE_NONE;
        }
        if (mType == TYPE_PHOTO
                && (mPhotoUri == null || mPhotoUri.trim().isEmpty())) {
            mType = TYPE_NONE;
        }
        if (mType == TYPE_NONE) {
            // canonicalize the unused fields so any two TYPE_NONE specs
            // compare equal (a raw deserialized snapshot would carry 0
            // colours while a constructed one carries the defaults)
            mColorTop = DEFAULT_COLOR;
            mColorBottom = DEFAULT_COLOR;
            mPhotoUri = null;
        }
        return this;
    }

    /**
     * Normalize right after deserialization so a corrupted or legacy
     * snapshot never propagates an invalid background kind to the engine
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
        if (!(o instanceof BackgroundSpec)) {
            return false;
        }
        BackgroundSpec other = (BackgroundSpec) o;
        return mType == other.mType
                && mColorTop == other.mColorTop
                && mColorBottom == other.mColorBottom
                && mShadow == other.mShadow
                && (mPhotoUri == null
                ? other.mPhotoUri == null : mPhotoUri.equals(other.mPhotoUri));
    }

    @Override
    public int hashCode() {
        int result = mType;
        result = 31 * result + mColorTop;
        result = 31 * result + mColorBottom;
        result = 31 * result + (mShadow ? 1 : 0);
        result = 31 * result + (mPhotoUri == null ? 0 : mPhotoUri.hashCode());
        return result;
    }

    @Override
    public String toString() {
        return "BackgroundSpec{type=" + mType + ", colorTop=" + mColorTop
                + ", colorBottom=" + mColorBottom + ", photoUri=" + mPhotoUri
                + ", shadow=" + mShadow + "}";
    }
}
