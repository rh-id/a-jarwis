package m.co.rh.id.a_jarwis.ml_engine.model;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Data-driven preset of the neural sketch renderer
 * ({@code SketchEngine.render}): one immutable row of the 40-preset style
 * table. Every preset describes how the soft edge-strength map produced by
 * {@code SketchEngine.detect} is turned into a finished drawing — the
 * renderer is fully data-driven, a preset only carries parameters, never
 * code.
 * <p>
 * Field semantics:
 * <ul>
 * <li>{@code threshold} (0..255) — the line layer is "map &gt;= threshold
 * rendered dark"; 0 disables the binary line layer (the pure-shading and
 * pure-screen presets). The values are starting points on the normalized
 * map, overridable per render through
 * {@link SketchRenderParams#getThresholdOverride()}.</li>
 * <li>{@code gamma} — exponent applied to the map through a LUT before any
 * consumer (a value &gt; 1 softens faint edges, &lt; 1 hardens them).</li>
 * <li>{@code lineWeight} (0..3) — dilate radius of the line layer (no
 * erode: thinner lines come from a higher threshold), scaled relative to
 * the output dimensions by the renderer.</li>
 * <li>{@code paperColor}/{@code inkColor} — int RGB (0xRRGGBB) of the two
 * colorize endpoints, or -1 for the grayscale default (white paper, black
 * ink).</li>
 * <li>{@code texture} + {@code textureIntensity} — the deterministic
 * texture overlay; the TEXTURE-family screens are edge-masked contour
 * screens driven by the SOFT map (the classical tonal halftone already
 * exists as the classical dither filter, this is deliberately not a
 * duplicate).</li>
 * <li>{@code sourceCombine} — how (and whether) the original photo is
 * woven back into the result, see {@link SourceCombine}; derived
 * {@link #usesSource()}.</li>
 * </ul>
 * The {@code *Override} fields live in {@link SketchRenderParams}, so the
 * same preset renders identical preview and save results at different
 * output dimensions (the px-denominated texture periods are computed
 * relative to the requested dimensions).
 */
public final class SketchStyle implements Serializable {
    private static final long serialVersionUID = 1L;


    /**
     * Preset family, the coarse rendering mode of the style table (the
     * grouping the preset picker shows)
     */
    public enum Family {
        /** Binary ink lines on paper */
        LINE_ART,
        /** Map-driven graphite shading (no binary threshold) */
        PENCIL,
        /** Two-color paper/ink colorize */
        DUOTONE,
        /** Edge-masked contour screens (hatch, dots, weave) */
        TEXTURE,
        /** Original-photo combining modes (need the source photo) */
        SOURCE,
        /** Single colored ink on white */
        INK_COLORS
    }

    /**
     * Deterministic texture overlay of a preset, generated at the render
     * dimensions with seeded randomness only (identical preview and save
     * results)
     */
    public enum Texture {
        /** No texture */
        NONE,
        /** Fine seeded grain, the paper texture of the pencil styles */
        PAPER_GRAIN,
        /** Horizontal + vertical weave */
        CANVAS,
        /** Fine 45-degree hatch lines */
        HATCH45,
        /** 45-degree + 135-degree crosshatch lines */
        CROSSHATCH,
        /** Dot screen */
        HALFTONE_DOTS,
        /** Seeded-stochastic dot cloud */
        STIPPLE,
        /** Soft blotch texture (coarse value noise) */
        WATER_PAPER
    }

    /**
     * How the original photo is woven back into the render (the styles
     * that keep a visible source need the source photo at render time,
     * see {@link #usesSource()})
     */
    public enum SourceCombine {
        /** Pure map render, no source photo */
        NONE,
        /** Blurred color-dodge shading blended under the map shading */
        DODGE_SHADING,
        /** Bilateral-smoothed, posterized source darkened by the map */
        COLOR_PENCIL,
        /** Source darkened only along the edges */
        COLOR_OUTLINE,
        /** Posterized source with a neural ink line layer */
        COMIC_PANEL,
        /** Desaturated source with black lines */
        PHOTO_OVERLAY,
        /** Low-contrast source blended with the soft map */
        FADED
    }

    /**
     * Grayscale sentinel of {@link #getPaperColor()}/{@link #getInkColor()}:
     * paper renders white and ink renders black (the plain pencil look)
     */
    public static final int COLOR_GRAYSCALE = -1;

    private final Family mFamily;
    private final String mKey;
    private final int mThreshold;
    private final double mGamma;
    private final boolean mDefaultInvert;
    private final int mLineWeight;
    private final int mPaperColor;
    private final int mInkColor;
    private final Texture mTexture;
    private final float mTextureIntensity;
    private final SourceCombine mSourceCombine;
    private final boolean mDoubleOutline;
    private final int mDoubleOutlineThreshold;
    private final int mDoubleOutlineWeight;
    private final float mPencilShadeFactor;
    private final float mSourceBlendWeight;
    private final float mSourceBlurScale;
    private final float mGlowStrength;

    private SketchStyle(Family family, String key, int threshold, double gamma,
                        boolean defaultInvert, int lineWeight, int paperColor,
                        int inkColor, Texture texture, float textureIntensity,
                        SourceCombine sourceCombine, boolean doubleOutline,
                        int doubleOutlineThreshold, int doubleOutlineWeight,
                        float pencilShadeFactor, float sourceBlendWeight,
                        float sourceBlurScale, float glowStrength) {
        mFamily = family;
        mKey = key;
        mThreshold = threshold;
        mGamma = gamma;
        mDefaultInvert = defaultInvert;
        mLineWeight = lineWeight;
        mPaperColor = paperColor;
        mInkColor = inkColor;
        mTexture = texture;
        mTextureIntensity = textureIntensity;
        mSourceCombine = sourceCombine;
        mDoubleOutline = doubleOutline;
        mDoubleOutlineThreshold = doubleOutlineThreshold;
        mDoubleOutlineWeight = doubleOutlineWeight;
        mPencilShadeFactor = pencilShadeFactor;
        mSourceBlendWeight = sourceBlendWeight;
        mSourceBlurScale = sourceBlurScale;
        mGlowStrength = glowStrength;
    }

    /**
     * Line-art factory: a binary ink-line preset (optionally tinted or
     * inverted), no texture, no source
     */
    private static SketchStyle lineArt(String key, int threshold,
                                       int lineWeight, int paperColor,
                                       boolean invert) {
        return new SketchStyle(Family.LINE_ART, key, threshold, 1.0, invert,
                lineWeight, paperColor, COLOR_GRAYSCALE, Texture.NONE, 0f,
                SourceCombine.NONE, false, 0, 0, 0f, 0f, 0f, 0f);
    }

    /**
     * Pencil factory: a map-driven graphite shading preset (threshold 0
     * keeps the binary line layer off), grayscale unless tinted
     */
    private static SketchStyle pencil(String key, double gamma,
                                      float pencilShadeFactor, int paperColor,
                                      int inkColor, Texture texture,
                                      float textureIntensity) {
        return new SketchStyle(Family.PENCIL, key, 0, gamma, false, 0,
                paperColor, inkColor, texture, textureIntensity,
                SourceCombine.NONE, false, 0, 0, pencilShadeFactor, 0f, 0f,
                0f);
    }

    /**
     * Duotone factory: a two-color paper/ink colorize preset
     */
    private static SketchStyle duotone(String key, int threshold,
                                       int paperColor, int inkColor,
                                       float glowStrength) {
        return new SketchStyle(Family.DUOTONE, key, threshold, 1.0, false, 0,
                paperColor, inkColor, Texture.NONE, 0f, SourceCombine.NONE,
                false, 0, 0, 0f, 0f, 0f, glowStrength);
    }

    /**
     * Contour-screen factory: an edge-masked texture screen preset, the
     * screen density follows the SOFT map (threshold 0 keeps the binary
     * line layer off unless the preset adds one)
     */
    private static SketchStyle texture(String key, int threshold,
                                       Texture texture, float textureIntensity,
                                       int paperColor) {
        return new SketchStyle(Family.TEXTURE, key, threshold, 1.0, false, 0,
                paperColor, COLOR_GRAYSCALE, texture, textureIntensity,
                SourceCombine.NONE, false, 0, 0, 0f, 0f, 0f, 0f);
    }

    /**
     * Source factory: an original-photo combining preset
     */
    private static SketchStyle source(String key, int threshold,
                                      int lineWeight, SourceCombine combine,
                                      float sourceBlendWeight,
                                      float sourceBlurScale) {
        return new SketchStyle(Family.SOURCE, key, threshold, 1.0, false,
                lineWeight, COLOR_GRAYSCALE, COLOR_GRAYSCALE, Texture.NONE,
                0f, combine, false, 0, 0, 0f, sourceBlendWeight,
                sourceBlurScale, 0f);
    }

    /**
     * Ink factory: a single colored ink on white
     */
    private static SketchStyle ink(String key, int inkColor) {
        return new SketchStyle(Family.INK_COLORS, key, 120, 1.0, false, 0,
                0xFFFFFF, inkColor, Texture.NONE, 0f, SourceCombine.NONE,
                false, 0, 0, 0f, 0f, 0f, 0f);
    }

    /**
     * The 40-preset sketch style table, in the picker order (the ink preset
     * first, it is the default). The threshold values are starting points
     * on the normalized 0..255 edge map; every entry is immutable and the
     * returned list is unmodifiable.
     */
    public static List<SketchStyle> presets() {
        return PRESETS;
    }

    /**
     * The default preset ({@code sketch_style_ink}), what the sketch
     * feature renders before the user picks a style
     */
    public static SketchStyle defaultStyle() {
        return PRESETS.get(0);
    }

    /**
     * Resolves a preset by its string key (see {@link #getKey()}), or null
     * when no preset carries the key
     */
    public static SketchStyle forKey(String key) {
        for (SketchStyle style : PRESETS) {
            if (style.mKey.equals(key)) {
                return style;
            }
        }
        return null;
    }

    private static final List<SketchStyle> PRESETS = buildPresets();

    private static List<SketchStyle> buildPresets() {
        List<SketchStyle> presets = new ArrayList<>();
        // LINE ART (8)
        // the DEFAULT preset
        presets.add(lineArt("sketch_style_ink", 120, 0,
                COLOR_GRAYSCALE, false));
        presets.add(lineArt("sketch_style_fine_liner", 150, 0,
                COLOR_GRAYSCALE, false));
        // DexiNed contours are not guaranteed closed: the coloring page is
        // meant for manual coloring, small gaps in long shared contours are
        // a known property of the model, not a renderer defect
        presets.add(lineArt("sketch_style_coloring_page", 130, 0,
                COLOR_GRAYSCALE, false));
        presets.add(lineArt("sketch_style_marker", 100, 2,
                COLOR_GRAYSCALE, false));
        presets.add(lineArt("sketch_style_stamp", 165, 1,
                COLOR_GRAYSCALE, false));
        presets.add(lineArt("sketch_style_photocopy", 115, 0,
                0xEBEBEB, false));
        presets.add(lineArt("sketch_style_white_on_black", 120, 0,
                COLOR_GRAYSCALE, true));
        presets.add(new SketchStyle(Family.LINE_ART,
                "sketch_style_double_outline", 140, 1.0, false, 0,
                COLOR_GRAYSCALE, COLOR_GRAYSCALE, Texture.NONE, 0f,
                SourceCombine.NONE, true, 105, 2, 0f, 0f, 0f, 0f));
        // PENCIL (7)
        presets.add(pencil("sketch_style_soft_pencil", 1.2, 0.55f,
                COLOR_GRAYSCALE, COLOR_GRAYSCALE, Texture.NONE, 0f));
        presets.add(pencil("sketch_style_hb_pencil", 1.0, 0.8f,
                COLOR_GRAYSCALE, COLOR_GRAYSCALE, Texture.NONE, 0f));
        presets.add(pencil("sketch_style_dark_pencil", 1.0, 1.0f,
                COLOR_GRAYSCALE, COLOR_GRAYSCALE, Texture.NONE, 0f));
        presets.add(new SketchStyle(Family.PENCIL, "sketch_style_charcoal",
                150, 1.0, false, 1, COLOR_GRAYSCALE, COLOR_GRAYSCALE,
                Texture.PAPER_GRAIN, 0.35f, SourceCombine.NONE, false, 0, 0,
                1.0f, 0f, 0f, 0f));
        presets.add(pencil("sketch_style_chalk", 1.0, 0.85f, 0x696969,
                0xFFFFFF, Texture.PAPER_GRAIN, 0.25f));
        presets.add(new SketchStyle(Family.PENCIL,
                "sketch_style_graphite_shading", 0, 1.0, false, 0,
                COLOR_GRAYSCALE, COLOR_GRAYSCALE, Texture.NONE, 0f,
                SourceCombine.DODGE_SHADING, false, 0, 0, 1.0f, 0.40f,
                0.015f, 0f));
        presets.add(new SketchStyle(Family.PENCIL,
                "sketch_style_lead_smudge", 150, 1.0, false, 1,
                COLOR_GRAYSCALE, COLOR_GRAYSCALE, Texture.NONE, 0f,
                SourceCombine.DODGE_SHADING, false, 0, 0, 1.0f, 0.50f,
                0.06f, 0f));
        // DUOTONE (8)
        presets.add(duotone("sketch_style_blueprint", 120, 0x1E3A8A,
                0xFFFFFF, 0f));
        presets.add(duotone("sketch_style_reverse_blueprint", 120, 0xFFFFFF,
                0x1E3A8A, 0f));
        presets.add(duotone("sketch_style_conte_sanguine", 130, 0xFAF0DC,
                0x923A34, 0f));
        // deliberately "Sepia ink", NOT "Sepia": the name must not collide
        // with the existing classical FILTER_SEPIA photo filter
        presets.add(duotone("sketch_style_sepia_ink", 120, 0xFDF6E3,
                0x56341A, 0f));
        presets.add(duotone("sketch_style_terminal_green", 120, 0x000000,
                0x00E676, 0f));
        presets.add(duotone("sketch_style_neon_cyan", 110, 0x050A0F,
                0x00E5FF, 0.35f));
        presets.add(duotone("sketch_style_purple_pencil", 130, 0xFFFFFF,
                0x66288C, 0f));
        presets.add(duotone("sketch_style_red_ink", 120, 0xFFFFFF, 0x96141E,
                0f));
        // TEXTURE (6) — edge-masked contour screens driven by the SOFT map
        // (the classical tonal halftone already exists as the classical
        // dither filter, these presets deliberately do not duplicate it)
        presets.add(texture("sketch_style_crosshatch", 0, Texture.CROSSHATCH,
                0.7f, COLOR_GRAYSCALE));
        presets.add(texture("sketch_style_engraving", 0, Texture.HATCH45,
                0.7f, COLOR_GRAYSCALE));
        presets.add(texture("sketch_style_halftone_dots", 0,
                Texture.HALFTONE_DOTS, 0.9f, COLOR_GRAYSCALE));
        presets.add(texture("sketch_style_stipple", 0, Texture.STIPPLE,
                0.9f, COLOR_GRAYSCALE));
        presets.add(texture("sketch_style_canvas_grain", 140, Texture.CANVAS,
                0.4f, 0xF6F2EA));
        presets.add(texture("sketch_style_water_paper", 135,
                Texture.WATER_PAPER, 0.5f, 0xE4ECF4));
        // SOURCE (5)
        presets.add(source("sketch_style_colored_pencil", 0, 0,
                SourceCombine.COLOR_PENCIL, 1f, 0f));
        presets.add(source("sketch_style_color_outline", 0, 0,
                SourceCombine.COLOR_OUTLINE, 1f, 0f));
        // neural-ink variant of the existing classical FILTER_COMIC: the
        // ink lines come from the DexiNed map instead of a classical edge
        // operator
        presets.add(source("sketch_style_comic_panel", 150, 1,
                SourceCombine.COMIC_PANEL, 1f, 0f));
        presets.add(source("sketch_style_photo_overlay", 120, 0,
                SourceCombine.PHOTO_OVERLAY, 1f, 0f));
        presets.add(source("sketch_style_faded_sketch", 0, 0,
                SourceCombine.FADED, 0.5f, 0f));
        // INK COLORS (6)
        presets.add(ink("sketch_style_ink_royal_blue", 0x143CAA));
        presets.add(ink("sketch_style_ink_emerald", 0x107846));
        presets.add(ink("sketch_style_ink_amber", 0xC8780A));
        presets.add(ink("sketch_style_ink_rose", 0xC83C6E));
        presets.add(ink("sketch_style_ink_slate", 0x5A697D));
        presets.add(ink("sketch_style_ink_burgundy", 0x6E1432));
        return Collections.unmodifiableList(presets);
    }

    /**
     * Preset family, the coarse rendering mode (see {@link Family})
     */
    public Family getFamily() {
        return mFamily;
    }

    /**
     * Stable string key of the preset ({@code sketch_style_*}), the
     * resource-name suffix of the preset's localized display name and the
     * identity used to persist the user's selection
     */
    public String getKey() {
        return mKey;
    }

    /**
     * Line-layer threshold on the normalized 0..255 edge map ("map &gt;=
     * threshold rendered dark"); 0 disables the binary line layer
     */
    public int getThreshold() {
        return mThreshold;
    }

    /**
     * Curve exponent applied to the map through a LUT before any consumer
     * (1.0 = the raw map)
     */
    public double getGamma() {
        return mGamma;
    }

    /**
     * Whether the preset renders inverted by default (white lines on dark
     * paper); the render call can override through
     * {@link SketchRenderParams#getInvertOverride()}
     */
    public boolean isDefaultInvert() {
        return mDefaultInvert;
    }

    /**
     * Dilate radius (0..3) of the binary line layer, no erode — thinner
     * lines come from a higher threshold
     */
    public int getLineWeight() {
        return mLineWeight;
    }

    /**
     * Paper color as int RGB (0xRRGGBB), or {@link #COLOR_GRAYSCALE} for
     * the grayscale white paper
     */
    public int getPaperColor() {
        return mPaperColor;
    }

    /**
     * Ink color as int RGB (0xRRGGBB), or {@link #COLOR_GRAYSCALE} for the
     * grayscale black ink
     */
    public int getInkColor() {
        return mInkColor;
    }

    /**
     * Deterministic texture overlay (see {@link Texture})
     */
    public Texture getTexture() {
        return mTexture;
    }

    /**
     * Strength of the texture overlay, 0 disables it
     */
    public float getTextureIntensity() {
        return mTextureIntensity;
    }

    /**
     * How the original photo is woven back into the render
     * (see {@link SourceCombine})
     */
    public SourceCombine getSourceCombine() {
        return mSourceCombine;
    }

    /**
     * Whether the preset composites a second, lighter outline layer (the
     * double-outline look), see
     * {@link #getDoubleOutlineThreshold()}/{@link #getDoubleOutlineWeight()}
     */
    public boolean isDoubleOutline() {
        return mDoubleOutline;
    }

    /**
     * Threshold of the second (wider, lighter) outline layer of a
     * {@link #isDoubleOutline()} preset
     */
    public int getDoubleOutlineThreshold() {
        return mDoubleOutlineThreshold;
    }

    /**
     * Dilate radius of the second outline layer of a
     * {@link #isDoubleOutline()} preset
     */
    public int getDoubleOutlineWeight() {
        return mDoubleOutlineWeight;
    }

    /**
     * Shading strength of the PENCIL family (0..1): the stroke coverage is
     * {@code pencilShadeFactor * map}, 0 keeps the paper clean. Only
     * meaningful for PENCIL presets (the soft 255 - 0.55*map look is
     * factor 0.55, the full-dark 255 - map look is factor 1.0)
     */
    public float getPencilShadeFactor() {
        return mPencilShadeFactor;
    }

    /**
     * Blend weight of the source-photo layer for the
     * {@link SourceCombine#DODGE_SHADING}/{@link SourceCombine#FADED}
     * presets (e.g. 0.40 = 40% dodge under the map shading); 1 for the
     * modes where the source IS the base layer. The renderer keeps the
     * neural lines load-bearing: the dodge is never allowed to dominate
     * (that would duplicate the existing classical sketch filter)
     */
    public float getSourceBlendWeight() {
        return mSourceBlendWeight;
    }

    /**
     * Gaussian blur radius of the source layer, as a fraction of the output
     * min dimension (e.g. 0.06 = the heavy lead-smudge blur); 0 = no blur
     */
    public float getSourceBlurScale() {
        return mSourceBlurScale;
    }

    /**
     * Strength of the soft ink-glow halo (a blurred soft map added to the
     * ink coverage before the colorize), 0 disables it (the neon presets)
     */
    public float getGlowStrength() {
        return mGlowStrength;
    }

    /**
     * Derived convenience: true when the preset needs the original photo at
     * render time (a non-NONE source combine), so the caller must pass it
     * to {@code SketchEngine.render}
     */
    public boolean usesSource() {
        return mSourceCombine != SourceCombine.NONE;
    }
}
