package m.co.rh.id.a_jarwis.app.ui.component;

import android.graphics.PointF;

/**
 * Pure float math of the ID photo (pas-foto) composer, all inputs and
 * outputs NORMALIZED (0..1 with y pointing down, resolution-independent —
 * the same space the preview landmarks, the crop rect and the guide overlay
 * use).
 * <p>
 * The head extent is estimated from the five YuNet landmarks: the crown is
 * extrapolated ABOVE the eye line and the chin slightly BELOW the mouth
 * line, both relative to the YuNet face box height.
 * <p>
 * CROWN_FACTOR/CHIN_FACTOR are INITIAL anthropometric values (the eyes sit
 * at about half of the head height, the YuNet box spans roughly
 * brow-to-chin), calibrated in the issue-#35 device pass — re-check them
 * against a landmark dump before changing them.
 */
public final class IdPhotoGeometry {

    /**
     * Crown offset above the eye mid line, relative to the YuNet face box
     * height
     */
    public static final float CROWN_FACTOR = 0.75f;
    /**
     * Chin offset below the mouth mid line, relative to the YuNet face box
     * height
     */
    public static final float CHIN_FACTOR = 0.15f;
    /**
     * Head tilt (degrees) beyond which the ID photo warning is shown
     */
    public static final float TILT_MAX_DEGREES = 8f;

    /**
     * Vertical placement of the head center inside the crop, a centered
     * head reads as a standard ID photo composition
     */
    private static final float HEAD_CENTER_RATIO = 0.5f;

    private IdPhotoGeometry() {
    }

    /**
     * @return the normalized y of the estimated crown (top of the head)
     */
    public static float crownY(float eyeMidY, float faceBoxHeight) {
        return eyeMidY - faceBoxHeight * CROWN_FACTOR;
    }

    /**
     * @return the normalized y of the estimated chin (bottom of the head)
     */
    public static float chinY(float mouthMidY, float faceBoxHeight) {
        return mouthMidY + faceBoxHeight * CHIN_FACTOR;
    }

    /**
     * @return the head height (crown to chin) relative to the given crop
     * height, the ID photo composition metric the presets bound
     */
    public static float headRatio(float headY0, float headY1, float cropHeight) {
        if (cropHeight <= 0f) {
            return 0f;
        }
        return (headY1 - headY0) / cropHeight;
    }

    /**
     * @return the signed head tilt in degrees between the two eye points,
     * CONVENTION-INDEPENDENT: the two eyes are sorted by image x first (the
     * YuNet "right eye" is the subject's right = the image's LEFT eye, but
     * callers may pass the pair in either order), so a level head always
     * reads ~0 degrees; 0 for a null pair
     */
    public static float tiltDegrees(PointF eyeA, PointF eyeB) {
        if (eyeA == null || eyeB == null) {
            return 0f;
        }
        PointF imageLeftEye = eyeA.x <= eyeB.x ? eyeA : eyeB;
        PointF imageRightEye = eyeA.x <= eyeB.x ? eyeB : eyeA;
        return (float) Math.toDegrees(Math.atan2(
                imageRightEye.y - imageLeftEye.y,
                imageRightEye.x - imageLeftEye.x));
    }

    /**
     * Largest crop rect of the given aspect containing the full head, with
     * the head height at the mid-point of the preset's accepted head ratio
     * range and the head centered in the crop. Clamped to 0..1 with the
     * preset aspect PRESERVED (the crop size is capped before the bounds
     * clamp, so a huge head or an extreme ratio degrades to a smaller
     * centered crop, never to a distorted export).
     *
     * @param aspectRatio    target crop width / height (the preset's
     *                       wMm/hMm ratio)
     * @param centerX        normalized x the crop centers on (the face box
     *                       center)
     * @param crownY         normalized y of the estimated crown
     * @param chinY          normalized y of the estimated chin
     * @param headRatioMinPct smallest accepted head ratio of the preset,
     *                       in PERCENT (e.g. 70 for 0.70)
     * @param headRatioMaxPct largest accepted head ratio of the preset,
     *                       in PERCENT (e.g. 80 for 0.80)
     * @return the crop rect as {left, top, right, bottom}, normalized
     */
    public static float[] autoCropRect(float aspectRatio, float centerX,
                                       float crownY, float chinY,
                                       float headRatioMinPct,
                                       float headRatioMaxPct) {
        float headHeight = chinY - crownY;
        if (headHeight <= 0f) {
            // degenerate landmarks, fall back to the centered full crop
            return defaultCenteredCropRect(aspectRatio);
        }
        // the presets carry the head range in PERCENT (the callers pass
        // getHeadMinPct/getHeadMaxPct directly), normalized here; the floor
        // keeps a corrupt percentage from collapsing the crop into a sliver
        float targetHeadRatio = Math.max(0.05f,
                ((headRatioMinPct + headRatioMaxPct) / 2f) / 100f);
        float cropHeight = headHeight / targetHeadRatio;
        float cropWidth = cropHeight * aspectRatio;
        // cap the crop by the frame BEFORE the bounds clamp, preserving the
        // preset aspect (a clamped crop must never distort the export)
        cropHeight = Math.min(cropHeight, 1f);
        cropWidth = Math.min(cropWidth, cropHeight * aspectRatio);
        cropWidth = Math.min(cropWidth, 1f);
        cropHeight = Math.min(cropHeight, cropWidth / aspectRatio);
        float headMidY = (crownY + chinY) / 2f;
        float top = clamp(headMidY - cropHeight * HEAD_CENTER_RATIO,
                0f, Math.max(0f, 1f - cropHeight));
        float left = clamp(centerX - cropWidth / 2f,
                0f, Math.max(0f, 1f - cropWidth));
        return new float[]{left, top,
                Math.min(1f, left + cropWidth), Math.min(1f, top + cropHeight)};
    }

    /**
     * Largest centered crop rect of the given aspect, the fallback when no
     * usable landmarks exist (a no-face image proceeds with this default
     * centered crop)
     *
     * @return the crop rect as {left, top, right, bottom}, normalized
     */
    public static float[] defaultCenteredCropRect(float aspectRatio) {
        float cropWidth = Math.min(1f, aspectRatio);
        float left = (1f - cropWidth) / 2f;
        return new float[]{left, 0f, left + cropWidth, 1f};
    }

    /**
     * Clamp the crop translation deltas: translates the given rect by
     * (dx, dy) keeping it inside 0..1
     *
     * @return the translated rect as a new array
     */
    public static float[] translateCropRect(float[] rect, float dx, float dy) {
        float width = rect[2] - rect[0];
        float height = rect[3] - rect[1];
        float left = clamp(rect[0] + dx, 0f, Math.max(0f, 1f - width));
        float top = clamp(rect[1] + dy, 0f, Math.max(0f, 1f - height));
        return new float[]{left, top, left + width, top + height};
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
