package m.co.rh.id.a_jarwis.ml_engine.model;

import java.io.Serializable;

/**
 * Per-render parameters of {@code SketchEngine.render}: optional overrides
 * of the preset's own values (the interactive preview sliders) plus the
 * output dimensions the render is built at. The px-denominated periods of
 * the generated textures and the line dilation are computed RELATIVE to
 * {@link #getOutputWidth()}/{@link #getOutputHeight()}, so the same
 * parameters produce a geometrically identical preview and save result —
 * only the resolution differs.
 * <p>
 * Immutable; a null override means "use the preset default".
 */
public final class SketchRenderParams implements Serializable {
    private static final long serialVersionUID = 1L;


    /**
     * Lower bound of the validated output dimensions, tiny renders would
     * make the texture periods collapse
     */
    public static final int MIN_OUTPUT_DIM = 16;
    /**
     * Upper bound of the validated output dimensions (the save/share
     * ceiling of the renderer)
     */
    public static final int MAX_OUTPUT_DIM = 4096;

    private final Integer mThresholdOverride;
    private final Integer mLineWeightOverride;
    private final Boolean mInvertOverride;
    private final int mOutputWidth;
    private final int mOutputHeight;

    /**
     * @param thresholdOverride  line-layer threshold override on the
     *                           normalized 0..255 map, null = preset
     *                           default
     * @param lineWeightOverride dilate radius (0..3) override, null =
     *                           preset default
     * @param invertOverride     invert override, null = preset default
     * @param outputWidth        render width in px, validated to
     *                           {@link #MIN_OUTPUT_DIM}..{@link
     *                           #MAX_OUTPUT_DIM}
     * @param outputHeight       render height in px, validated like the
     *                           width
     * @throws IllegalArgumentException on an out-of-range output dimension
     */
    public SketchRenderParams(Integer thresholdOverride,
                              Integer lineWeightOverride,
                              Boolean invertOverride,
                              int outputWidth, int outputHeight) {
        if (outputWidth < MIN_OUTPUT_DIM || outputWidth > MAX_OUTPUT_DIM
                || outputHeight < MIN_OUTPUT_DIM
                || outputHeight > MAX_OUTPUT_DIM) {
            throw new IllegalArgumentException(
                    "Output dimensions out of range [" + MIN_OUTPUT_DIM
                            + ".." + MAX_OUTPUT_DIM + "]: " + outputWidth
                            + "x" + outputHeight);
        }
        mThresholdOverride = thresholdOverride;
        mLineWeightOverride = lineWeightOverride;
        mInvertOverride = invertOverride;
        mOutputWidth = outputWidth;
        mOutputHeight = outputHeight;
    }

    /**
     * Line-layer threshold override on the normalized 0..255 edge map, or
     * null for the preset default
     */
    public Integer getThresholdOverride() {
        return mThresholdOverride;
    }

    /**
     * Dilate radius (0..3) override of the line layer, or null for the
     * preset default
     */
    public Integer getLineWeightOverride() {
        return mLineWeightOverride;
    }

    /**
     * Invert override, or null for the preset default
     */
    public Boolean getInvertOverride() {
        return mInvertOverride;
    }

    /**
     * Render width in px (the map and the source are resized to it, the
     * texture periods are computed relative to it)
     */
    public int getOutputWidth() {
        return mOutputWidth;
    }

    /**
     * Render height in px (the map and the source are resized to it, the
     * texture periods are computed relative to it)
     */
    public int getOutputHeight() {
        return mOutputHeight;
    }
}
