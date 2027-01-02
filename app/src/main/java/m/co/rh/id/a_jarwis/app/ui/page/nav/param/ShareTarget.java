package m.co.rh.id.a_jarwis.app.ui.page.nav.param;

import androidx.annotation.DrawableRes;
import androidx.annotation.StringRes;

import java.util.ArrayList;
import java.util.List;

import m.co.rh.id.a_jarwis.R;

/**
 * Result of the {@link m.co.rh.id.a_jarwis.app.ui.page.common.ShareTargetChooserDialog}:
 * the editor tool the user picked as the target of the images shared into
 * the app (issue #25). Enum constants serialize by name so the selected
 * choice survives a process death while the chooser is open (the icon is
 * a plain drawable resource id int, equally serializable). The live QR
 * scanner is deliberately NOT a share target (the camera scanner has no
 * use for an incoming image).
 */
public enum ShareTarget {
    // the icon of every constant is the SAME drawable its home tile uses
    // (page_home.xml), so the chooser rows are visually identical to the
    // tiles the user knows
    BLUR_FACE(R.string.title_blur_face, R.drawable.ic_face_black),
    NST(R.string.title_nst_apply_image, R.drawable.ic_palette_black),
    QR_CENSOR(R.string.title_qr_censor, R.drawable.ic_qr_code_black),
    PORTRAIT(R.string.title_portrait_mode, R.drawable.ic_portrait_black),
    LENS_BLUR(R.string.title_lens_blur, R.drawable.ic_lens_blur),
    MAGIC_ERASER(R.string.title_magic_eraser, R.drawable.ic_magic_eraser_black),
    REDACT(R.string.title_redact, R.drawable.ic_redact_black),
    PHOTO_FILTER(R.string.title_photo_filter, R.drawable.ic_photo_filter_black),
    SKETCH(R.string.title_sketch, R.drawable.ic_draw),
    AI_DETECT(R.string.title_ai_detect, R.drawable.ic_ai_detect_black),
    PHOTO_RESTORE(R.string.photo_restore_title, R.drawable.ic_photo_restore_black),
    BACKGROUND_REMOVAL(R.string.title_background_removal, R.drawable.ic_background_removal_black),
    METADATA_CLEANER(R.string.title_metadata_cleaner, R.drawable.ic_metadata_cleaner_black),
    UTILITIES(R.string.title_image_utilities, R.drawable.ic_image_utilities_black);

    @StringRes
    private final int mTitleRes;

    @DrawableRes
    private final int mIconRes;

    ShareTarget(@StringRes int titleRes, @DrawableRes int iconRes) {
        mTitleRes = titleRes;
        mIconRes = iconRes;
    }

    @StringRes
    public int getTitleRes() {
        return mTitleRes;
    }

    @DrawableRes
    public int getIconRes() {
        return mIconRes;
    }

    /**
     * @return true when the tool's editor accepts multiple images at once
     * (face blur, style transfer, QR censor, portrait mode, lens blur and
     * the image utilities are multi-image editors, the remaining tools
     * work on a single image)
     */
    public boolean supportsMultipleImages() {
        return this == BLUR_FACE || this == NST || this == QR_CENSOR
                || this == PORTRAIT || this == LENS_BLUR || this == UTILITIES;
    }

    /**
     * The tools applicable for the given shared image count: a single image
     * can go to every editor, multiple images only to the multi-image
     * editors (the single-image tools are simply not listed instead of
     * being shown as disabled).
     *
     * @param imageCount number of images in the share
     * @return the applicable targets in the chooser display order
     */
    public static List<ShareTarget> applicableTargets(int imageCount) {
        List<ShareTarget> targets = new ArrayList<>();
        for (ShareTarget target : values()) {
            if (imageCount > 1 && !target.supportsMultipleImages()) {
                continue;
            }
            targets.add(target);
        }
        return targets;
    }
}
