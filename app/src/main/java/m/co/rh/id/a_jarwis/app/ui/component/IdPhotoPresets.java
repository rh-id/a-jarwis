package m.co.rh.id.a_jarwis.app.ui.component;

import android.graphics.Color;

import m.co.rh.id.a_jarwis.ml_engine.model.BackgroundSpec;

import java.util.ArrayList;
import java.util.List;

/**
 * Static catalog of the ID photo (pas-foto) size presets. Each preset
 * couples the sheet size (wMm × hMm), the default background colour the
 * preset applies when picked (a TYPE_COLOR {@link BackgroundSpec} — the ID
 * mode is an opaque-background mode) and the accepted head height range
 * (head height relative to the crop height, in percent) the warning
 * thresholds read.
 * <p>
 * The FIRST entry is the DEFAULT preset: an image with no stored size
 * (legacy snapshot or a fresh ID enable) resolves to it.
 */
public final class IdPhotoPresets {

    /**
     * One size preset; identity is the mm pair
     */
    public static final class Preset {
        private final int mWidthMm;
        private final int mHeightMm;
        private final BackgroundSpec mDefaultBackgroundSpec;
        private final float mHeadMinPct;
        private final float mHeadMaxPct;
        private final String mLabel;

        private Preset(int widthMm, int heightMm, int backgroundColor,
                       float headMinPct, float headMaxPct) {
            mWidthMm = widthMm;
            mHeightMm = heightMm;
            mDefaultBackgroundSpec = new BackgroundSpec(backgroundColor);
            mHeadMinPct = headMinPct;
            mHeadMaxPct = headMaxPct;
            mLabel = widthMm + " × " + heightMm + " mm";
        }

        public int getWidthMm() {
            return mWidthMm;
        }

        public int getHeightMm() {
            return mHeightMm;
        }

        public BackgroundSpec getDefaultBackgroundSpec() {
            return mDefaultBackgroundSpec;
        }

        public float getHeadMinPct() {
            return mHeadMinPct;
        }

        public float getHeadMaxPct() {
            return mHeadMaxPct;
        }

        public String getLabel() {
            return mLabel;
        }

        /**
         * @return the target crop aspect ratio (width / height)
         */
        public float getAspectRatio() {
            return (float) mWidthMm / (float) mHeightMm;
        }

        /**
         * @return true when the given mm pair identifies this preset
         */
        public boolean matchesSize(int widthMm, int heightMm) {
            return mWidthMm == widthMm && mHeightMm == heightMm;
        }
    }

    private static final List<Preset> PRESETS = new ArrayList<>();

    static {
        // the first entry is the DEFAULT preset
        PRESETS.add(new Preset(35, 45, Color.WHITE, 70f, 80f));
        PRESETS.add(new Preset(30, 40, Color.RED, 55f, 80f));
        PRESETS.add(new Preset(30, 30, Color.WHITE, 55f, 80f));
        PRESETS.add(new Preset(40, 60, Color.WHITE, 55f, 80f));
        PRESETS.add(new Preset(51, 51, Color.WHITE, 50f, 69f));
        PRESETS.add(new Preset(33, 48, Color.WHITE, 58f, 69f));
        PRESETS.add(new Preset(50, 70, Color.WHITE, 44f, 51f));
        PRESETS.add(new Preset(35, 50, Color.WHITE, 55f, 80f));
    }

    private IdPhotoPresets() {
    }

    /**
     * @return the catalog presets in display order (the default first)
     */
    public static List<Preset> presets() {
        return PRESETS;
    }

    /**
     * @return the mm pair of the DEFAULT preset, the size an image with no
     * stored custom size resolves to
     */
    public static int[] defaultSizeMm() {
        Preset defaultPreset = PRESETS.get(0);
        return new int[]{defaultPreset.mWidthMm, defaultPreset.mHeightMm};
    }

    /**
     * @return the preset with the given mm pair, or null when the pair is
     * not in the catalog (a Custom… size)
     */
    public static Preset forSize(int widthMm, int heightMm) {
        for (Preset preset : PRESETS) {
            if (preset.matchesSize(widthMm, heightMm)) {
                return preset;
            }
        }
        return null;
    }

    /**
     * @return the default background spec of the preset with the given mm
     * pair, falling back to the DEFAULT preset's spec for pairs outside the
     * catalog
     */
    public static BackgroundSpec backgroundFor(int widthMm, int heightMm) {
        Preset preset = forSize(widthMm, heightMm);
        return new BackgroundSpec(
                (preset != null ? preset : PRESETS.get(0))
                        .getDefaultBackgroundSpec());
    }
}
