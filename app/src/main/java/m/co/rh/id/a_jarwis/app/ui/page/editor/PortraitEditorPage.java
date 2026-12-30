package m.co.rh.id.a_jarwis.app.ui.page.editor;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.PointF;
import android.graphics.Rect;
import android.util.TypedValue;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.AppCompatImageButton;
import androidx.appcompat.widget.AppCompatImageView;
import androidx.appcompat.widget.AppCompatTextView;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.slider.Slider;

import java.io.File;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import co.rh.id.lib.rx3_utils.subject.SerialBehaviorSubject;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import m.co.rh.id.a_jarwis.R;
import m.co.rh.id.a_jarwis.app.ui.component.EditorProgressDialog;
import m.co.rh.id.a_jarwis.app.ui.component.IdPhotoCustomSizeDialog;
import m.co.rh.id.a_jarwis.app.ui.component.IdPhotoGeometry;
import m.co.rh.id.a_jarwis.app.ui.component.IdPhotoGuideOverlay;
import m.co.rh.id.a_jarwis.app.ui.component.IdPhotoPresets;
import m.co.rh.id.a_jarwis.app.ui.component.IdPhotoSheetWriter;
import m.co.rh.id.a_jarwis.app.ui.component.UndoRedoStacks;
import m.co.rh.id.a_jarwis.app.ui.page.common.ModelDownloadDialog;
import m.co.rh.id.a_jarwis.app.ui.page.nav.param.SelectedChoice;
import m.co.rh.id.a_jarwis.app.ui.page.nav.param.UriList;
import m.co.rh.id.a_jarwis.base.constants.Routes;
import m.co.rh.id.a_jarwis.base.provider.IStatefulViewProvider;
import m.co.rh.id.a_jarwis.base.provider.component.helper.FileHelper;
import m.co.rh.id.a_jarwis.base.provider.component.helper.ImageHelper;
import m.co.rh.id.a_jarwis.base.provider.component.helper.MediaHelper;
import m.co.rh.id.a_jarwis.base.rx.RxDisposer;
import m.co.rh.id.a_jarwis.base.ui.component.ZoomPanController;
import m.co.rh.id.a_jarwis.base.util.UiUtils;
import m.co.rh.id.a_jarwis.ml_engine.model.BackgroundSpec;
import m.co.rh.id.a_jarwis.ml_engine.model.BlurConfig;
import m.co.rh.id.a_jarwis.ml_engine.model.FaceLandmarks;
import m.co.rh.id.a_jarwis.ml_engine.model.PipelineCancelledException;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.FaceEngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.PersonSegEngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.PersonSegMask;
import m.co.rh.id.a_jarwis.settings.provider.component.SettingsSharedPreferences;
import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.anavigator.NavRoute;
import m.co.rh.id.anavigator.StatefulView;
import m.co.rh.id.anavigator.annotation.NavInject;
import m.co.rh.id.anavigator.component.INavigator;
import m.co.rh.id.anavigator.component.NavBackPressResult;
import m.co.rh.id.anavigator.component.NavOnActivityResult;
import m.co.rh.id.anavigator.component.NavOnBackPressed;
import m.co.rh.id.anavigator.component.RequireComponent;
import m.co.rh.id.aprovider.Provider;

/**
 * Interactive portrait mode editor.
 * Segments the person of each picked image, the user toggles per image between
 * blurring the background (JPEG result) and removing the background (a
 * transparent PNG result, or an opaque background from the replace picker —
 * solid colour, gradient, custom photo, optional subject shadow — exported
 * as JPEG, issue #36) with a blur strength slider and a censor style toggle
 * (blur/solid/pixelate, issue #23) for the blur mode.
 * The preview composites run at a downscaled preview resolution, the save/share
 * re-segments at the full resolution before writing the result.
 */
public class PortraitEditorPage extends StatefulView<Activity> implements RequireComponent<Provider>, NavOnBackPressed<Activity>, NavOnActivityResult<Activity>, View.OnClickListener, ZoomPanController.CompareHost {

    private static final String TAG = "PortraitEditorPage";

    /**
     * Portrait edit mode of an image: the background is blurred, the person
     * stays sharp, the result is exported as JPEG
     */
    public static final int MODE_BLUR_BACKGROUND = 0;
    /**
     * Portrait edit mode of an image: the background is removed, the result
     * is exported as PNG (a transparent PNG) or as JPEG when a background
     * replace spec is set on the image (issue #36)
     */
    public static final int MODE_REMOVE_BACKGROUND = 1;

    /**
     * Max dimension (longest side) of the decoded preview bitmap shown on the editor
     */
    private static final int PREVIEW_MAX_DIM = 1280;
    /**
     * File name prefix of the temp file created for sharing an edited image
     */
    private static final String SHARE_FILE_PREFIX = "portraiteditor_share_";
    /**
     * File name prefix of the private cache copy of a picked image, created once
     * per image at segmentation time because content uri grants are ephemeral and
     * do not survive a process restart
     */
    private static final String EDITOR_SOURCE_PREFIX = "portrait_editor_source_";
    /**
     * File name prefix of the private cache copy of a picked background
     * photo (issue #36), created for the same reason as the source copies
     */
    private static final String BACKGROUND_PHOTO_PREFIX = "background_photo_";
    /**
     * Request code of the in-page background photo picker (issue #36),
     * page-local and outside the HomeWorkflow pick codes 1-12
     */
    private static final int REQUEST_PICK_BACKGROUND = 101;
    /**
     * File name prefix of the temp PDF print sheets created by the ID
     * photo (pas-foto) print sheet pipeline (issue #35)
     */
    private static final String ID_PHOTO_SHEET_PREFIX = "idphoto_sheet_";
    /**
     * File name prefix of the temp file created for sharing an ID photo
     */
    private static final String ID_PHOTO_SHARE_PREFIX = "idphoto_share_";

    /**
     * Serializable editor state of this page,
     * only holds serializable fields (strings, boxed types),
     * so it survives the navigator snapshot, never hold Uri/Bitmap here
     */
    private static class EditorState implements Serializable {
        private static final long serialVersionUID = 1L;

        private ArrayList<String> mUris;
        private int mCurrentIndex;
        private ArrayList<ImageEditState> mImageEditStates;
        private boolean mHasUnsavedChanges;
        /**
         * Per-image undo/redo stacks (one holder per image, aligned with
         * mImageEditStates), persisted so undo/redo survives a process
         * death. Every entry is the PRIOR snapshot of that image's edit
         * state (mode, strength, style, background spec, ID photo config —
         * the whole config the recomposite consumes)
         */
        private ArrayList<UndoRedoStacks<ImageEditState>> mUndoRedoStacks;

        private void readObject(ObjectInputStream in) throws IOException,
                ClassNotFoundException {
            in.defaultReadObject();
            if (mUndoRedoStacks == null) {
                // a snapshot saved before the undo/redo stacks existed (Java
                // deserialization does not run the field initializer)
                mUndoRedoStacks = new ArrayList<>();
                int imageCount = mImageEditStates == null
                        ? 0 : mImageEditStates.size();
                for (int i = 0; i < imageCount; i++) {
                    mUndoRedoStacks.add(new UndoRedoStacks<>());
                }
            }
        }
    }

    /**
     * Edit state of a single image in the batch
     */
    private static class ImageEditState implements Serializable {
        private static final long serialVersionUID = 1L;

        /**
         * true when the segmentation found a person, false when it found no
         * person or failed, null means the image has not been segmented yet
         */
        private Boolean mHasPerson;
        /**
         * One of the MODE_ constants of {@link PortraitEditorPage}
         */
        private int mMode;
        /**
         * Blur strength (BlurConfig range), only used by the blur mode
         */
        private int mStrength;
        /**
         * Censor style of the blur mode (BlurConfig STYLE_ constants, issue
         * #23), only used by the blur mode. A legacy snapshot without the
         * field deserializes as 0 which is deliberately STYLE_BLUR, an
         * unknown value falls back to blur through {@link #getImageStyle}
         */
        private int mStyle;
        /**
         * The background replace spec of the remove mode (issue #36), null
         * on a legacy snapshot (restored as the transparent TYPE_NONE
         * default through {@link #getBackgroundSpec})
         */
        private BackgroundSpec mBackgroundSpec;
        /**
         * true while the ID photo (pas-foto) mode of the remove mode is
         * enabled for this image (issue #35)
         */
        private boolean mIdPhotoEnabled;
        /**
         * The ID photo crop rect, normalized {left, top, right, bottom},
         * null when never computed (legacy snapshot or ID never enabled)
         */
        private float[] mCropRect;
        /**
         * The normalized YuNet face landmarks: 10 floats (right eye, left
         * eye, nose tip, right mouth, left mouth — x,y pairs) followed by
         * the face rect as {left, top, right, bottom}, null when no face
         * was detected (a default centered crop is used then)
         */
        private float[] mLandmarks;
        /**
         * The ID photo size {widthMm, heightMm} in effect for this image
         * (a preset chip pick or a Custom… dialog pick), null resolves to
         * the DEFAULT preset (35×45)
         */
        private int[] mCustomSizeMm;

        private Boolean getHasPerson() {
            return mHasPerson;
        }

        private void setHasPerson(Boolean hasPerson) {
            mHasPerson = hasPerson;
        }

        private int getMode() {
            return mMode;
        }

        private void setMode(int mode) {
            mMode = mode;
        }

        private int getStrength() {
            return mStrength;
        }

        private void setStrength(int strength) {
            mStrength = strength;
        }

        private int getStyle() {
            return mStyle;
        }

        private void setStyle(int style) {
            mStyle = style;
        }

        private BackgroundSpec getBackgroundSpec() {
            return mBackgroundSpec;
        }

        private void setBackgroundSpec(BackgroundSpec backgroundSpec) {
            mBackgroundSpec = backgroundSpec;
        }

        private boolean getIdPhotoEnabled() {
            return mIdPhotoEnabled;
        }

        private void setIdPhotoEnabled(boolean idPhotoEnabled) {
            mIdPhotoEnabled = idPhotoEnabled;
        }

        private float[] getCropRect() {
            return mCropRect;
        }

        private void setCropRect(float[] cropRect) {
            mCropRect = cropRect;
        }

        private float[] getLandmarks() {
            return mLandmarks;
        }

        private void setLandmarks(float[] landmarks) {
            mLandmarks = landmarks;
        }

        private int[] getCustomSizeMm() {
            return mCustomSizeMm;
        }

        private void setCustomSizeMm(int[] customSizeMm) {
            mCustomSizeMm = customSizeMm;
        }

        /**
         * @return a deep copy of this edit state, the spec value object and
         * the float/int arrays are copied too (the live state replaces or
         * mutates them between edits)
         */
        private ImageEditState snapshot() {
            ImageEditState snapshot = new ImageEditState();
            snapshot.mHasPerson = mHasPerson;
            snapshot.mMode = mMode;
            snapshot.mStrength = mStrength;
            snapshot.mStyle = mStyle;
            if (mBackgroundSpec != null) {
                snapshot.mBackgroundSpec = new BackgroundSpec(mBackgroundSpec);
            }
            snapshot.mIdPhotoEnabled = mIdPhotoEnabled;
            if (mCropRect != null) {
                snapshot.mCropRect = new float[]{mCropRect[0], mCropRect[1],
                        mCropRect[2], mCropRect[3]};
            }
            if (mLandmarks != null) {
                snapshot.mLandmarks = new float[mLandmarks.length];
                System.arraycopy(mLandmarks, 0, snapshot.mLandmarks, 0,
                        mLandmarks.length);
            }
            if (mCustomSizeMm != null) {
                snapshot.mCustomSizeMm = new int[]{mCustomSizeMm[0],
                        mCustomSizeMm[1]};
            }
            return snapshot;
        }
    }

    /**
     * Display result of the currently displayed image, never serialized
     * (bitmaps must not be in the navigator snapshot)
     */
    private static class ResultCache {
        private final int mImageIndex;
        private final int mMode;
        private final int mStrength;
        private final int mStyle;
        private final BackgroundSpec mBackgroundSpec;
        private final boolean mIdPhotoEnabled;
        /**
         * The ID photo crop rect the result was built with (Arrays.equals
         * staleness term), null when ID was disabled
         */
        private final float[] mCropRect;
        private final Bitmap mResult;
        /**
         * The un-composited base preview this result was built from, the
         * hold-to-compare source, null when no base preview exists (a
         * no-person image displays the original preview itself). The
         * ownership moves to the page compare cache on acceptance.
         */
        private Bitmap mBasePreview;

        private ResultCache(int imageIndex, int mode, int strength, int style,
                            BackgroundSpec backgroundSpec, boolean idPhotoEnabled,
                            float[] cropRect, Bitmap result) {
            mImageIndex = imageIndex;
            mMode = mode;
            mStrength = strength;
            mStyle = style;
            mBackgroundSpec = backgroundSpec;
            mIdPhotoEnabled = idPhotoEnabled;
            mCropRect = cropRect;
            mResult = result;
        }
    }

    /**
     * Segmentation state of a single image, used while the segmentation pipeline is running
     */
    private static class SegmentedImage {
        private final int mIndex;
        /**
         * Private cache copy of the source image created during segmentation when
         * the source uri is not a file uri, null when the source is already a
         * file uri or the copy failed (the original uri keeps being used)
         */
        private File mSourceFile;
        private Boolean mHasPerson;

        private SegmentedImage(int index) {
            mIndex = index;
        }
    }

    /**
     * Save result of a single image, used while the save pipeline is running
     */
    private static class SaveResult {
        private static final int STATUS_SAVED = 1;
        private static final int STATUS_FAILED = 2;
        private static final int STATUS_NO_PERSON = 3;

        private final int mIndex;
        private int mStatus;
        /**
         * true when the saved image was an ID photo export, the save
         * summary notes the disclaimer line for it
         */
        private boolean mIdPhoto;

        private SaveResult(int index) {
            mIndex = index;
        }
    }

    @NavInject
    private transient NavRoute mNavRoute;
    @NavInject
    private transient INavigator mNavigator;

    private final SerialBehaviorSubject<EditorState> mEditorState;

    // component
    private transient Provider mSvProvider;
    private transient ILogger mLogger;
    private transient ExecutorService mExecutorService;
    private transient RxDisposer mRxDisposer;
    private transient PersonSegEngine mPersonSegEngine;
    private transient FaceEngine mFaceEngine;
    private transient FileHelper mFileHelper;
    private transient ImageHelper mImageHelper;
    private transient MediaHelper mMediaHelper;
    private transient SettingsSharedPreferences mSettingsSharedPreferences;

    // view
    private transient AppCompatImageView mImageView;
    /**
     * Pinch-zoom/pan/double-tap/hold-to-compare controller of the preview
     * image view, transient only (never part of the navigator snapshot)
     */
    private transient ZoomPanController mZoomPanController;
    private transient View mContainerPager;
    private transient AppCompatTextView mTextImagePager;
    private transient AppCompatImageButton mButtonPrevImage;
    private transient AppCompatImageButton mButtonNextImage;
    private transient MaterialButtonToggleGroup mTogglePortraitMode;
    /**
     * The censor style toggle of the blur mode (issue #23), visible only
     * while the blur mode is active
     */
    private transient MaterialButtonToggleGroup mToggleCensorStyle;
    /**
     * The censor style row container, hidden together with the strength
     * slider while the remove mode is active
     */
    private transient View mContainerCensorStyle;
    private transient Slider mSliderBlurStrength;
    /**
     * The background picker include's root (issue #36), its visibility
     * follows the remove mode
     */
    private transient View mContainerBackgroundPicker;
    /**
     * Background replace chip row (issue #36), the single-selection toggle
     * group of the included picker layout
     */
    private transient MaterialButtonToggleGroup mToggleBackground;
    /**
     * Background shadow toggle of the included picker layout, OUTSIDE the
     * toggle group (independent of the background kind)
     */
    private transient View mButtonBackgroundShadow;
    /**
     * The inline HSV colour panel of the included picker layout (issue
     * #36), expanded below the chip row while a custom colour / custom
     * gradient is edited so the preview recolours live during the drag
     */
    private transient View mContainerColorPanel;
    private transient View mSwatchColorTop;
    private transient Slider mHueTop;
    private transient Slider mSaturationTop;
    private transient Slider mBrightnessTop;
    /**
     * The bottom-colour group of the panel, visible only while a custom
     * gradient is edited
     */
    private transient View mContainerColorBottom;
    private transient View mSwatchColorBottom;
    private transient Slider mHueBottom;
    private transient Slider mSaturationBottom;
    private transient Slider mBrightnessBottom;
    /**
     * The ID photo (pas-foto) section of the remove mode (issue #35),
     * visible only while the remove mode is active
     */
    private transient View mContainerIdPhoto;
    /**
     * ID photo enable/disable toggle chip (checkable MaterialButton)
     */
    private transient MaterialButton mButtonIdPhotoToggle;
    /**
     * The size label + preset chip row + Custom… chip, visible only while
     * the ID mode is enabled
     */
    private transient AppCompatTextView mTextIdPhotoSizeLabel;
    private transient HorizontalScrollView mScrollIdPhotoSize;
    private transient MaterialButtonToggleGroup mToggleIdPhotoSize;
    private transient MaterialButton mButtonIdPhotoSizeCustom;
    /**
     * Advisory warning of the active ID photo composition (head too
     * small/large, tilted, no face), hidden when the composition passes
     */
    private transient AppCompatTextView mTextIdPhotoWarning;
    /**
     * Print sheet button of the ID photo mode, tiles the ID photo onto a
     * 4x6 inch PDF sheet and shares it
     */
    private transient MaterialButton mButtonIdPhotoPrintSheet;
    private transient MaterialButton mButtonUndo;
    private transient MaterialButton mButtonRedo;
    /**
     * The crop/landmark guide overlay drawn over the preview while the ID
     * mode is enabled
     */
    private transient IdPhotoGuideOverlay mIdPhotoGuideOverlay;
    /**
     * The custom ID photo size dialog, created per show and disposed with
     * the page
     */
    private transient IdPhotoCustomSizeDialog mIdPhotoCustomSizeDialog;
    private transient AppCompatTextView mTextNoPerson;
    /**
     * Busy-guard progress dialog of the editor pipelines (see
     * {@link EditorProgressDialog}), its isWorking is the gate every
     * pipeline relies on
     */
    private transient EditorProgressDialog mProgressDialog;

    // runtime
    private transient ResultCache mResultCache;
    /**
     * The composited bitmap currently shown on mImageView,
     * may be the ResultCache bitmap or the raw preview of a no-person image
     */
    private transient Bitmap mDisplayBitmap;
    /**
     * Transient compare cache: the un-composited base preview of the
     * currently displayed result, the hold-to-compare source (null on a
     * no-person image, nothing was composited away). Recycled when replaced
     * (guarded by the compare end) and on dispose, never serialized.
     */
    private transient Bitmap mComparePreview;
    private transient boolean mIsSegmenting;
    private transient int mSegmentationProgressCount;
    private transient ArrayList<SaveResult> mSaveResults;
    private transient File mLastShareFile;
    /**
     * Private cache copies of the picked images created by this session,
     * never serialized. Deleted on dispose, a process death leaves them in
     * place so the restored snapshot can still read them (stale leftovers are
     * purged by age in a later session)
     */
    private transient ArrayList<File> mSessionSourceFiles;
    /**
     * Guard flag while the mode controls reflect the current image mode
     * programmatically, so the update does not feed back into the change handlers
     */
    private transient boolean mIsUpdatingModeControls;
    /**
     * true while the inline colour panel was explicitly requested through
     * the More/Gradient chip, so it stays expanded even over a PRESET
     * colour/gradient spec (a preset and a dragged colour of the same
     * value are indistinguishable in the spec) — cleared when a chip that
     * carries no panel is selected and on every image switch
     */
    private transient boolean mColorPanelRequested;
    /**
     * true between a colour slider's start/stop tracking events, so a
     * change callback during that window is a drag tick (live preview)
     * while one outside it is a keyboard change (immediate commit)
     */
    private transient boolean mIsDraggingColorSlider;

    public PortraitEditorPage() {
        mEditorState = new SerialBehaviorSubject<>();
        mSessionSourceFiles = new ArrayList<>();
    }

    @Override
    public void provideComponent(Provider provider) {
        mSvProvider = provider.get(IStatefulViewProvider.class);
        mLogger = mSvProvider.get(ILogger.class);
        mExecutorService = mSvProvider.get(ExecutorService.class);
        mRxDisposer = mSvProvider.get(RxDisposer.class);
        mPersonSegEngine = mSvProvider.get(PersonSegEngine.class);
        mFaceEngine = mSvProvider.get(FaceEngine.class);
        mFileHelper = mSvProvider.get(FileHelper.class);
        mImageHelper = mSvProvider.get(ImageHelper.class);
        mMediaHelper = mSvProvider.get(MediaHelper.class);
        mSettingsSharedPreferences = mSvProvider.get(SettingsSharedPreferences.class);
        // session-level source copy list (not persisted), re-initialized here
        // because Java deserialization does not run the constructor
        mSessionSourceFiles = new ArrayList<>();
    }

    // ClickableViewAccessibility is suppressed because the zoom controller
    // calls performClick when a tap is handled
    @SuppressLint("ClickableViewAccessibility")
    @Override
    protected View createView(Activity activity, ViewGroup container) {
        View rootView = activity.getLayoutInflater().inflate(R.layout.page_portrait_editor, container, false);
        // the busy-guard progress dialog component is created before the
        // first pipeline can start (the segmentation below shows it)
        mProgressDialog = new EditorProgressDialog(activity, R.string.title_portrait_mode);
        MaterialToolbar toolbar = rootView.findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> {
            NavBackPressResult result = handleBack();
            if (result != null && result.shouldPop()) {
                mNavigator.pop();
            }
        });
        mImageView = rootView.findViewById(R.id.imageView);
        // pinch-zoom/pan navigation with the hold-to-compare peek of the
        // original preview, the controller switches the image view to the
        // MATRIX scale type and computes the fit itself
        mZoomPanController = new ZoomPanController(mImageView);
        mZoomPanController.setCompareHost(this);
        // the ID photo guide overlay tracks the displayed image position
        // (the MagicEraser overlay sync pattern), the listener fires on
        // every fit/zoom/compare matrix change
        mZoomPanController.setOnMatrixChangeListener(
                matrix -> syncIdPhotoOverlay());
        mImageView.setOnTouchListener((v, event) -> mZoomPanController.onTouch(event));
        mImageView.setContentDescription(activity.getString(R.string.editor_hold_to_compare));
        mContainerPager = rootView.findViewById(R.id.container_pager);
        mTextImagePager = rootView.findViewById(R.id.text_image_pager);
        mButtonPrevImage = rootView.findViewById(R.id.button_prev_image);
        mButtonPrevImage.setOnClickListener(this);
        mButtonNextImage = rootView.findViewById(R.id.button_next_image);
        mButtonNextImage.setOnClickListener(this);
        mTogglePortraitMode = rootView.findViewById(R.id.toggle_portrait_mode);
        mTogglePortraitMode.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) {
                // only the newly checked button selects the mode
                return;
            }
            if (checkedId == R.id.button_mode_blur) {
                changeMode(MODE_BLUR_BACKGROUND);
            } else if (checkedId == R.id.button_mode_remove) {
                changeMode(MODE_REMOVE_BACKGROUND);
            }
        });
        mToggleCensorStyle = rootView.findViewById(R.id.toggle_censor_style);
        mContainerCensorStyle = rootView.findViewById(R.id.container_censor_style);
        mToggleCensorStyle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) {
                // only the newly checked button selects the style
                return;
            }
            if (checkedId == R.id.button_style_solid) {
                changeBlurStyle(BlurConfig.STYLE_SOLID);
            } else if (checkedId == R.id.button_style_pixelate) {
                changeBlurStyle(BlurConfig.STYLE_PIXELATE);
            } else if (checkedId == R.id.button_style_blur) {
                changeBlurStyle(BlurConfig.STYLE_BLUR);
            }
        });
        setupBackgroundPicker(rootView);
        setupIdPhotoPicker(rootView);
        mSliderBlurStrength = rootView.findViewById(R.id.slider_blur_strength);
        mSliderBlurStrength.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            /**
             * Image index when the tracking started, the change is skipped when
             * the current image changed meanwhile (e.g. a second finger on the pager)
             */
            private int mTrackedImageIndex;

            @Override
            public void onStartTrackingTouch(Slider slider) {
                EditorState editorState = mEditorState.getValue();
                mTrackedImageIndex = editorState == null ? -1 : editorState.mCurrentIndex;
            }

            @Override
            public void onStopTrackingTouch(Slider slider) {
                // applied on stop tracking so the blurred background is not
                // rebuilt on every tick
                EditorState editorState = mEditorState.getValue();
                if (editorState == null || editorState.mCurrentIndex != mTrackedImageIndex) {
                    // the user switched to another image meanwhile, skip the apply
                    return;
                }
                changeBlurStrength(Math.round(slider.getValue()));
            }
        });
        mTextNoPerson = rootView.findViewById(R.id.text_no_person);
        mButtonUndo = rootView.findViewById(R.id.button_undo);
        mButtonUndo.setOnClickListener(this);
        mButtonRedo = rootView.findViewById(R.id.button_redo);
        mButtonRedo.setOnClickListener(this);
        View saveButton = rootView.findViewById(R.id.button_save);
        saveButton.setOnClickListener(this);
        View shareButton = rootView.findViewById(R.id.button_share);
        shareButton.setOnClickListener(this);
        mRxDisposer.add("createView_onEditorStateChanged", mEditorState.getSubject()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::onEditorStateChanged));
        if (mEditorState.getValue() == null) {
            // first open, parse the picked image uris and segment each image
            mEditorState.onNext(parseRouteArgs());
        }
        // segment the images whose person state has not been decided yet
        // (mHasPerson == null), on restore (e.g. process death in the middle of
        // the segmentation) only the pending images are re-segmented, the
        // segmented ones keep their persisted states
        startSegmentation(mEditorState.getValue());
        // best effort purge of the temp files left over by previous
        // sessions: only files older than the cutoff are deleted AND the
        // live session's own files (the source copies of a restored
        // session) are excluded — a restored session keeps the temp files
        // its snapshot points to even when they are older than the cutoff
        Set<String> protectedPaths =
                collectProtectedPaths(mEditorState.getValue());
        mRxDisposer.add("createView_purgeTempFiles", Single.fromCallable(() -> {
                    long maxAgeMillis = TimeUnit.HOURS.toMillis(1);
                    mFileHelper.deleteTempFiles(EDITOR_SOURCE_PREFIX, maxAgeMillis, protectedPaths);
                    mFileHelper.deleteTempFiles(BACKGROUND_PHOTO_PREFIX, maxAgeMillis, protectedPaths);
                    mFileHelper.deleteTempFiles(SHARE_FILE_PREFIX, maxAgeMillis, protectedPaths);
                    mFileHelper.deleteTempFiles(ID_PHOTO_SHEET_PREFIX, maxAgeMillis, protectedPaths);
                    mFileHelper.deleteTempFiles(ID_PHOTO_SHARE_PREFIX, maxAgeMillis, protectedPaths);
                    return true;
                })
                .subscribeOn(Schedulers.from(mExecutorService))
                .subscribe((aBoolean, throwable) -> {
                    // any failure is ignored
                }));
        return rootView;
    }

    /**
     * Absolute paths of the live session's own temp files (the source
     * copies of the picked images), protected from the aged purge on
     * page creation
     */
    private Set<String> collectProtectedPaths(EditorState editorState) {
        Set<String> protectedPaths = new HashSet<>();
        if (editorState == null) {
            return protectedPaths;
        }
        for (int i = 0; i < editorState.mUris.size(); i++) {
            String uri = editorState.mUris.get(i);
            if (uri == null) {
                continue;
            }
            Uri parsed = Uri.parse(uri);
            if ("file".equals(parsed.getScheme())) {
                protectedPaths.add(parsed.getPath());
            }
            // the background photo's private cache copy of each image is a
            // live session file too (issue #36), a restored session keeps
            // reading it
            BackgroundSpec backgroundSpec =
                    editorState.mImageEditStates.get(i).getBackgroundSpec();
            if (backgroundSpec != null
                    && backgroundSpec.getType() == BackgroundSpec.TYPE_PHOTO
                    && backgroundSpec.getPhotoUri() != null) {
                Uri photoUri = Uri.parse(backgroundSpec.getPhotoUri());
                if ("file".equals(photoUri.getScheme())) {
                    protectedPaths.add(photoUri.getPath());
                }
            }
        }
        return protectedPaths;
    }

    @Override
    public void dispose(Activity activity) {
        super.dispose(activity);
        if (mZoomPanController != null) {
            // close a pending compare display before any bitmap is recycled
            mZoomPanController.endCompare();
            mZoomPanController.detach();
            mZoomPanController = null;
        }
        if (mProgressDialog != null) {
            mProgressDialog.dispose();
            mProgressDialog = null;
        }
        if (mIdPhotoCustomSizeDialog != null) {
            mIdPhotoCustomSizeDialog.dispose();
            mIdPhotoCustomSizeDialog = null;
        }
        if (mResultCache != null && mResultCache.mResult != null
                && mResultCache.mResult != mDisplayBitmap) {
            mResultCache.mResult.recycle();
        }
        mResultCache = null;
        recycleComparePreview();
        if (mDisplayBitmap != null) {
            mDisplayBitmap.recycle();
            mDisplayBitmap = null;
        }
        if (mPersonSegEngine != null) {
            // the session masks are released so the same keys of a later
            // session never read the masks of this session's images
            mPersonSegEngine.releaseAllMasks();
        }
        if (mLastShareFile != null) {
            mLastShareFile.delete();
            mLastShareFile = null;
        }
        if (mSessionSourceFiles != null) {
            // best effort deletion of the source copies owned by this session,
            // nothing reads them once the editor page is popped. The list is kept
            // (cleared only) so a straggling segmentation emission can never NPE
            for (File sourceFile : mSessionSourceFiles) {
                sourceFile.delete();
            }
            mSessionSourceFiles.clear();
        }
        mImageView = null;
        mContainerPager = null;
        mTextImagePager = null;
        mButtonPrevImage = null;
        mButtonNextImage = null;
        mTogglePortraitMode = null;
        mToggleCensorStyle = null;
        mContainerCensorStyle = null;
        mSliderBlurStrength = null;
        mContainerBackgroundPicker = null;
        mToggleBackground = null;
        mButtonBackgroundShadow = null;
        mContainerColorPanel = null;
        mSwatchColorTop = null;
        mHueTop = null;
        mSaturationTop = null;
        mBrightnessTop = null;
        mContainerColorBottom = null;
        mSwatchColorBottom = null;
        mHueBottom = null;
        mSaturationBottom = null;
        mBrightnessBottom = null;
        mContainerIdPhoto = null;
        mButtonIdPhotoToggle = null;
        mTextIdPhotoSizeLabel = null;
        mScrollIdPhotoSize = null;
        mToggleIdPhotoSize = null;
        mButtonIdPhotoSizeCustom = null;
        mTextIdPhotoWarning = null;
        mButtonIdPhotoPrintSheet = null;
        mButtonUndo = null;
        mButtonRedo = null;
        // the overlay holds no native resources, its
        // onDetachedFromWindow cancels the pending hold callbacks
        mIdPhotoGuideOverlay = null;
        mTextNoPerson = null;
        if (mSvProvider != null) {
            mSvProvider.dispose();
            mSvProvider = null;
        }
        mLogger = null;
        mExecutorService = null;
        mRxDisposer = null;
        mPersonSegEngine = null;
        mFileHelper = null;
        mImageHelper = null;
        mMediaHelper = null;
    }

    @Override
    public void onClick(View view) {
        int id = view.getId();
        if (id == R.id.button_prev_image) {
            switchImage(-1);
        } else if (id == R.id.button_next_image) {
            switchImage(1);
        } else if (id == R.id.button_undo) {
            undoImageEdit();
        } else if (id == R.id.button_redo) {
            redoImageEdit();
        } else if (id == R.id.button_save) {
            saveImages();
        } else if (id == R.id.button_share) {
            shareImage();
        }
    }

    @Override
    public void onCompareStart() {
        // hold-to-compare peek: swap the un-composited base preview in, the
        // controller derives the display matrix from its own fit while
        // preserving the current zoom (unavailable on a no-person image,
        // nothing was composited away); a hold during an ACTIVE compare is
        // a re-entry no-op (the overlay's hold fires per stationary press)
        if (mZoomPanController != null && mComparePreview != null
                && !mZoomPanController.isComparing()) {
            mZoomPanController.startCompare(mComparePreview);
        }
        // the guide overlay draws over the ORIGINAL image during the peek,
        // the crop frame of the composited result would mislead
        syncIdPhotoOverlayHidden();
    }

    @Override
    public void onCompareEnd() {
        // the peek reverts to the composited result, guarded (a no-op when
        // the compare was already ended internally)
        if (mZoomPanController != null) {
            mZoomPanController.endCompare();
        }
        syncIdPhotoOverlayHidden();
    }

    @Override
    public NavBackPressResult onBackPressed(View currentView, Activity activity, INavigator navigator) {
        return handleBack();
    }

    @Override
    public void onActivityResult(View currentView, Activity activity,
                                 INavigator INavigator, int requestCode,
                                 int resultCode, Intent data) {
        if (requestCode != REQUEST_PICK_BACKGROUND) {
            return;
        }
        if (resultCode != Activity.RESULT_OK) {
            // a cancelled pick keeps the current spec, the chip selection
            // reverts to it
            updateModeControls(mEditorState.getValue());
            return;
        }
        Uri pickedUri = firstPickedUri(data);
        if (pickedUri != null) {
            startBackgroundPhotoCopy(activity, pickedUri);
        } else {
            updateModeControls(mEditorState.getValue());
        }
    }

    private EditorState parseRouteArgs() {
        EditorState editorState = new EditorState();
        editorState.mUris = new ArrayList<>();
        editorState.mImageEditStates = new ArrayList<>();
        editorState.mUndoRedoStacks = new ArrayList<>();
        if (mNavRoute != null && mNavRoute.getRouteArgs() instanceof UriList) {
            editorState.mUris.addAll(((UriList) mNavRoute.getRouteArgs()).getUris());
        }
        for (int i = 0; i < editorState.mUris.size(); i++) {
            editorState.mImageEditStates.add(new ImageEditState());
            editorState.mUndoRedoStacks.add(new UndoRedoStacks<>());
        }
        return editorState;
    }

    private void onEditorStateChanged(EditorState editorState) {
        Activity activity = mNavigator.getActivity();
        updatePager(activity, editorState);
        updateModeControls(editorState);
        updateUndoRedoControls();
        if (mIsSegmenting) {
            // the segmentation pipeline shows the progress dialog and the image
            // is displayed when it finishes
            return;
        }
        displayCurrentImage(editorState);
    }

    private void updatePager(Activity activity, EditorState editorState) {
        int total = editorState.mUris.size();
        if (total > 1) {
            mContainerPager.setVisibility(View.VISIBLE);
            mTextImagePager.setText(activity.getString(R.string.image_pager_,
                    editorState.mCurrentIndex + 1, total));
            mButtonPrevImage.setEnabled(editorState.mCurrentIndex > 0);
            mButtonNextImage.setEnabled(editorState.mCurrentIndex < total - 1);
        } else {
            mContainerPager.setVisibility(View.GONE);
        }
    }

    private void displayCurrentImage(EditorState editorState) {
        int index = editorState.mCurrentIndex;
        int mode = getImageMode(editorState, index);
        int strength = getImageStrength(editorState, index);
        int style = getImageStyle(editorState, index);
        ResultCache resultCache = mResultCache;
        if (resultCache != null && resultCache.mImageIndex == index
                && resultCache.mMode == mode && resultCache.mStrength == strength
                && resultCache.mStyle == style
                && resultCache.mBackgroundSpec.equals(
                getBackgroundSpec(editorState, index))
                && resultCache.mIdPhotoEnabled == isIdPhotoEnabled(editorState, index)
                && Arrays.equals(resultCache.mCropRect,
                getCropRect(editorState, index))) {
            showResult(resultCache.mResult);
            updateNoPersonNote(editorState);
            return;
        }
        if (editorState.mImageEditStates.get(index).getHasPerson() != null) {
            // segmented already (a switch back or a snapshot restore), the
            // mask is either cached or the image was marked without a person
            prepareResult(editorState, index, mode, strength, style);
        } else {
            // only reachable when the createView segmentation completed without
            // covering this image, retry the segmentation then
            startSegmentation(editorState);
        }
    }

    /**
     * Segment the images that have not been segmented yet (hasPerson == null),
     * runs the PP-HumanSeg inference at the preview resolution of each image
     * and caches its person mask
     */
    private void startSegmentation(EditorState editorState) {
        ArrayList<Integer> pendingIndexes = new ArrayList<>();
        for (int i = 0; i < editorState.mUris.size(); i++) {
            if (editorState.mImageEditStates.get(i).getHasPerson() == null) {
                pendingIndexes.add(i);
            }
        }
        if (pendingIndexes.isEmpty()) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        int total = pendingIndexes.size();
        mIsSegmenting = true;
        mSegmentationProgressCount = 0;
        // the segmentation is a checkpoint-less decode + inference pipeline
        // (the PersonSegEngine facade carries no CancelledCheck), the dialog
        // cancel DISPOSES it (the in-flight task's delivery is cut)
        mProgressDialog.show(true, total,
                activity.getString(R.string.detecting_people_progress,
                        mSegmentationProgressCount, total),
                () -> onSegmentationCancelRequested());
        mRxDisposer.add("startSegmentation", Flowable.fromIterable(pendingIndexes)
                .subscribeOn(Schedulers.from(mExecutorService))
                .map(index -> segmentImageTask(editorState, index))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        segmentedImage -> {
                            onImageSegmented(editorState, segmentedImage);
                            mSegmentationProgressCount++;
                            mProgressDialog.update(mSegmentationProgressCount, total,
                                    activity.getString(R.string.detecting_people_progress,
                                            mSegmentationProgressCount, total));
                        },
                        throwable -> {
                            mIsSegmenting = false;
                            mProgressDialog.hide();
                            updateUndoRedoControls();
                            // a catastrophic scheduler error must not leave a blank editor,
                            // the remaining images keep their states untouched
                            displayCurrentImage(mEditorState.getValue());
                            mLogger.e(TAG, throwable.getMessage(), throwable);
                        },
                        () -> {
                            mIsSegmenting = false;
                            mProgressDialog.hide();
                            displayCurrentImage(mEditorState.getValue());
                            updateUndoRedoControls();
                        }
                ));
    }

    /**
     * Cancel click handler of the CHECKPOINT-LESS segmentation dialog:
     * dispose the running segmentation, reset the segmentation gate (the
     * display stays blocked by it otherwise, the cancelled delivery would
     * never clear it) and hide the dialog. The pending images stay
     * un-segmented — a later display pass re-segments them, no auto-restart
     * runs here so the cancel actually cancels.
     */
    private void onSegmentationCancelRequested() {
        mRxDisposer.dispose("startSegmentation");
        mIsSegmenting = false;
        mProgressDialog.hide();
        updateModeControls(mEditorState.getValue());
        updateUndoRedoControls();
    }

    /**
     * Cancel click handler of a CHECKPOINT-LESS pipeline dialog (the
     * composite, the landmark detection, the background photo copy, the
     * print sheet, the save and the share have no engine checkpoint):
     * dispose the pipeline, hide the dialog and re-reflect the mode
     * controls (the chips revert to the committed spec, the rejected-tap
     * pattern)
     */
    private void onPipelineCancelRequested(String rxKey) {
        mRxDisposer.dispose(rxKey);
        mProgressDialog.hide();
        updateModeControls(mEditorState.getValue());
        updateUndoRedoControls();
    }

    /**
     * Decode the downscaled preview of the image at the given index and segment
     * its person. Runs on a background thread.
     */
    private SegmentedImage segmentImageTask(EditorState editorState, int index) {
        SegmentedImage segmentedImage = new SegmentedImage(index);
        Bitmap preview = null;
        try {
            Uri sourceUri = Uri.parse(editorState.mUris.get(index));
            // content uri grants are ephemeral and die with the process, copy the
            // image to a private cache file once so the editor still works after a
            // process restart (the snapshot persists the file uri, see onImageSegmented)
            if (!"file".equals(sourceUri.getScheme())) {
                segmentedImage.mSourceFile = mFileHelper.copySourceToTempFile(
                        EDITOR_SOURCE_PREFIX + index + ".jpg", sourceUri);
            }
            Uri uri = segmentedImage.mSourceFile != null
                    ? Uri.fromFile(segmentedImage.mSourceFile) : sourceUri;
            preview = mImageHelper.decodeDownscaledBitmap(uri, PREVIEW_MAX_DIM);
            // the mask is cached by the image index inside the engine, the
            // display and the config toggles reuse it instead of re-running
            // the inference
            PersonSegMask mask = mPersonSegEngine.getMask(index, preview);
            segmentedImage.mHasPerson = mPersonSegEngine.hasPerson(mask);
        } catch (Exception | OutOfMemoryError e) {
            // keep the editor usable for the remaining images, the persisted
            // hasPerson=false marks the image as segmented-without-person so it
            // shows the original and is noted at save/share
            segmentedImage.mHasPerson = Boolean.FALSE;
            mLogger.e(TAG, e.getMessage(), e);
        } finally {
            if (preview != null) {
                preview.recycle();
            }
        }
        return segmentedImage;
    }

    private void onImageSegmented(EditorState editorState, SegmentedImage segmentedImage) {
        ImageEditState imageEditState = editorState.mImageEditStates.get(segmentedImage.mIndex);
        imageEditState.setHasPerson(segmentedImage.mHasPerson);
        if (segmentedImage.mSourceFile != null) {
            // replace the ephemeral content uri with the private copy uri on the
            // main thread before the state emission, so the snapshot persists the
            // file uri and every later step (preview rebuild, save, share, restore)
            // reads the copy
            editorState.mUris.set(segmentedImage.mIndex,
                    Uri.fromFile(segmentedImage.mSourceFile).toString());
            if (mSessionSourceFiles == null) {
                // belt-and-braces against a deserialized instance (the list is
                // normally re-initialized in provideComponent)
                mSessionSourceFiles = new ArrayList<>();
            }
            mSessionSourceFiles.add(segmentedImage.mSourceFile);
        }
        mEditorState.onNext(editorState);
    }

    /**
     * Composite the displayed image at the preview resolution, a rebuild only
     * re-decodes the preview and re-composites (the mask stays cached), the
     * inference is not re-run
     */
    private void prepareResult(EditorState editorState, int index, int mode,
                               int strength, int style) {
        Activity activity = mNavigator.getActivity();
        // the composite is checkpoint-less (the mask is engine-cached by the
        // image index, the composite is a pure run), the dialog cancel
        // DISPOSES it and the previous display stays
        mProgressDialog.show(false, 0, activity.getString(R.string.loading_image),
                () -> onPipelineCancelRequested("prepareResult"));
        mRxDisposer.add("prepareResult", Single.fromCallable(() ->
                        buildResult(editorState, index, mode, strength, style))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((resultCache, throwable) -> {
                    mProgressDialog.hide();
                    updateUndoRedoControls();
                    if (throwable != null) {
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        return;
                    }
                    EditorState currentState = mEditorState.getValue();
                    if (resultCache.mImageIndex != currentState.mCurrentIndex
                            || resultCache.mMode != getImageMode(currentState, resultCache.mImageIndex)
                            || resultCache.mStrength != getImageStrength(currentState, resultCache.mImageIndex)
                            || resultCache.mStyle != getImageStyle(currentState, resultCache.mImageIndex)
                            || !resultCache.mBackgroundSpec.equals(
                            getBackgroundSpec(currentState, resultCache.mImageIndex))
                            || resultCache.mIdPhotoEnabled != isIdPhotoEnabled(
                            currentState, resultCache.mImageIndex)
                            || !Arrays.equals(resultCache.mCropRect,
                            getCropRect(currentState, resultCache.mImageIndex))) {
                        // the user has switched to another image or config meanwhile
                        if (resultCache.mResult != null) {
                            resultCache.mResult.recycle();
                        }
                        if (resultCache.mBasePreview != null) {
                            // never delivered, recycle the compare source with it
                            resultCache.mBasePreview.recycle();
                        }
                        return;
                    }
                    recycleComparePreview();
                    if (mResultCache != null && mResultCache.mResult != resultCache.mResult) {
                        mResultCache.mResult.recycle();
                    }
                    // the ownership of the compare source moves from the
                    // result cache to the page compare cache
                    mComparePreview = resultCache.mBasePreview;
                    resultCache.mBasePreview = null;
                    mResultCache = resultCache;
                    showResult(resultCache.mResult);
                    updateNoPersonNote(currentState);
                }));
    }

    /**
     * Build the display result of the image at the given index. Runs on a
     * background thread: decodes the preview, reads the cached mask (segmented
     * just in time when the cache has no entry yet) and composites the mode.
     * The remove mode composites over the effective background spec's fused
     * base layer when one is set (issue #36), a photo decode failure
     * propagates to the prepareResult error consumer.
     */
    private ResultCache buildResult(EditorState editorState, int index, int mode,
                                    int strength, int style)
            throws IOException {
        Uri uri = Uri.parse(editorState.mUris.get(index));
        Bitmap preview = mImageHelper.decodeDownscaledBitmap(uri, PREVIEW_MAX_DIM);
        Bitmap basePreview = null;
        Boolean hasPerson = editorState.mImageEditStates.get(index).getHasPerson();
        try {
            float previewScale = computePreviewScale(uri, preview);
            Bitmap result;
            if (Boolean.FALSE.equals(hasPerson)) {
                // segmented as no-person (or the segmentation failed), the
                // display shows the original untouched preview, the note explains
                result = preview;
                preview = null; // the ownership moved to the ResultCache
            } else {
                PersonSegMask mask = mPersonSegEngine.getMask(index, preview);
                if (mode == MODE_REMOVE_BACKGROUND) {
                    BackgroundSpec backgroundSpec = getBackgroundSpec(editorState, index);
                    boolean idEnabled = isIdPhotoEnabled(editorState, index);
                    if (idEnabled && backgroundSpec.getType()
                            == BackgroundSpec.TYPE_NONE) {
                        // the ID mode is an opaque-background mode: the
                        // DISPLAY shows the uncropped composite over the
                        // active preset's opaque default (the overlay draws
                        // the crop frame, the export crops)
                        backgroundSpec = getIdPhotoExportSpec(editorState, index);
                    }
                    result = backgroundSpec.getType() == BackgroundSpec.TYPE_NONE
                            ? mPersonSegEngine.removeBackground(preview, mask)
                            : mPersonSegEngine.replaceBackground(preview, mask,
                            backgroundSpec);
                } else {
                    result = mPersonSegEngine.blurBackground(preview, mask,
                            new BlurConfig(BlurConfig.SHAPE_ELLIPSE, strength, style),
                            previewScale);
                }
                // the un-composited preview is kept as the hold-to-compare
                // source, its ownership moves into the ResultCache (moved
                // only after the composite succeeded, the catch below
                // recycles it on any failure)
                basePreview = preview;
                preview = null;
            }
            ResultCache resultCache = new ResultCache(index, mode, strength, style,
                    getBackgroundSpec(editorState, index),
                    isIdPhotoEnabled(editorState, index),
                    getCropRect(editorState, index), result);
            resultCache.mBasePreview = basePreview;
            return resultCache;
        } catch (Exception | OutOfMemoryError e) {
            if (preview != null) {
                preview.recycle();
            }
            throw e;
        }
    }

    /**
     * @return the preview to full resolution scale factor of the given image,
     * 1.0 as the fallback when the full resolution dimension cannot be read
     */
    private float computePreviewScale(Uri uri, Bitmap preview) {
        try {
            int[] fullDimension = mImageHelper.decodeImageDimension(uri);
            int fullMaxDim = Math.max(fullDimension[0], fullDimension[1]);
            int previewMaxDim = Math.max(preview.getWidth(), preview.getHeight());
            if (fullMaxDim > 0) {
                return (float) previewMaxDim / fullMaxDim;
            }
        } catch (Exception e) {
            // without the full resolution dimension the preview blur kernel is
            // computed from the preview size, so the relative blur strength can
            // diverge from the saved full resolution result (the kernel clamping
            // applies at different boundaries), it stays usable because the
            // engine clamps the kernel size
            mLogger.e(TAG, "Failed to read the full resolution dimension of " + uri
                    + ", preview " + preview.getWidth() + "x" + preview.getHeight()
                    + " px, falling back to a preview scale factor of 1.0", e);
        }
        return 1f;
    }

    /**
     * Swap the bitmap currently shown on the image view.
     * Runs on the main thread, the bitmap lifetime is never shared with the
     * background threads.
     */
    private void showResult(Bitmap result) {
        if (mDisplayBitmap != null && mDisplayBitmap != result) {
            mDisplayBitmap.recycle();
        }
        mDisplayBitmap = result;
        if (mZoomPanController != null) {
            // the controller owns the display swap (fit/zoom matrix), a
            // same-size re-render keeps the zoom state
            mZoomPanController.onNewBitmap(result);
        }
    }

    /**
     * Recycle the current compare source: the compare display is closed
     * first (the source may be the displayed compare bitmap) then the
     * bitmap is recycled
     */
    private void recycleComparePreview() {
        if (mZoomPanController != null) {
            mZoomPanController.endCompare();
        }
        if (mComparePreview != null) {
            mComparePreview.recycle();
            mComparePreview = null;
        }
    }

    private void updateNoPersonNote(EditorState editorState) {
        ImageEditState imageEditState =
                editorState.mImageEditStates.get(editorState.mCurrentIndex);
        if (Boolean.FALSE.equals(imageEditState.getHasPerson())) {
            mTextNoPerson.setVisibility(View.VISIBLE);
        } else {
            mTextNoPerson.setVisibility(View.GONE);
        }
    }

    /**
     * Push the PRIOR snapshot of the given image onto its undo stack and
     * clear its redo branch (a newly committed edit invalidates it). Must
     * run BEFORE the edit mutates the image state.
     */
    private void pushUndoSnapshot(EditorState editorState, int index) {
        UndoRedoStacks<ImageEditState> stacks =
                editorState.mUndoRedoStacks.get(index);
        stacks.pushUndo(editorState.mImageEditStates.get(index).snapshot());
        stacks.clearRedo();
    }

    /**
     * Undo the newest config change of the CURRENT image: pop its prior
     * snapshot and restore it. The restore runs through the editor state
     * emission: the existing recomposite display path rebuilds the preview
     * with the engine-cached mask (no re-inference).
     */
    private void undoImageEdit() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null
                || editorState.mCurrentIndex >= editorState.mUndoRedoStacks.size()) {
            return;
        }
        popAndRestoreSnapshot(editorState, true);
    }

    /**
     * Redo the newest undone config change of the CURRENT image, the exact
     * mirror of {@link #undoImageEdit()} over the redo stack
     */
    private void redoImageEdit() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null
                || editorState.mCurrentIndex >= editorState.mUndoRedoStacks.size()) {
            return;
        }
        popAndRestoreSnapshot(editorState, false);
    }

    /**
     * Pop the newest undo/redo snapshot of the current image and restore it:
     * the displaced state is captured FIRST and pushed to the opposite stack
     * (so the redo/undo of this revert pops symmetrically), then the popped
     * snapshot is installed wholesale (it is a deep copy owned solely by its
     * entry after the pop) and the state emission triggers the existing
     * recomposite display path.
     *
     * @param undo true to pop the undo stack, false to pop the redo stack
     */
    private void popAndRestoreSnapshot(EditorState editorState, boolean undo) {
        UndoRedoStacks<ImageEditState> stacks =
                editorState.mUndoRedoStacks.get(editorState.mCurrentIndex);
        ImageEditState popped = undo ? stacks.popUndo() : stacks.popRedo();
        if (popped == null) {
            return;
        }
        ImageEditState displaced =
                editorState.mImageEditStates.get(editorState.mCurrentIndex).snapshot();
        if (undo) {
            stacks.pushRedo(displaced);
        } else {
            stacks.pushUndo(displaced);
        }
        editorState.mImageEditStates.set(editorState.mCurrentIndex, popped);
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
    }

    /**
     * Reflect the CURRENT image's stacks in the undo/redo buttons, disabled
     * while a pipeline runs behind the busy-guard
     */
    private void updateUndoRedoControls() {
        if (mButtonUndo == null || mButtonRedo == null) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        UndoRedoStacks<ImageEditState> stacks = editorState == null
                || editorState.mCurrentIndex >= editorState.mUndoRedoStacks.size()
                ? null
                : editorState.mUndoRedoStacks.get(editorState.mCurrentIndex);
        boolean working = mProgressDialog.isWorking();
        mButtonUndo.setEnabled(stacks != null && stacks.canUndo() && !working);
        mButtonRedo.setEnabled(stacks != null && stacks.canRedo() && !working);
    }

    private void switchImage(int direction) {
        if (mProgressDialog.isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        int nextIndex = editorState.mCurrentIndex + direction;
        if (nextIndex < 0 || nextIndex >= editorState.mUris.size()) {
            return;
        }
        editorState.mCurrentIndex = nextIndex;
        // the panel request belongs to the previous image, the reflection
        // re-derives the panel from THIS image's own spec
        mColorPanelRequested = false;
        mEditorState.onNext(editorState);
    }

    /**
     * @return the mode of the image at the given index, an unknown mode
     * (snapshot persisted by the previous build) falls back to the blur mode
     */
    private int getImageMode(EditorState editorState, int index) {
        int mode = editorState.mImageEditStates.get(index).getMode();
        if (mode != MODE_BLUR_BACKGROUND && mode != MODE_REMOVE_BACKGROUND) {
            mode = MODE_BLUR_BACKGROUND;
        }
        return mode;
    }

    /**
     * @return the blur strength of the image at the given index, an out of
     * range value falls back to the default strength
     */
    private int getImageStrength(EditorState editorState, int index) {
        int strength = editorState.mImageEditStates.get(index).getStrength();
        if (strength < BlurConfig.STRENGTH_MIN || strength > BlurConfig.STRENGTH_MAX) {
            strength = BlurConfig.STRENGTH_DEFAULT;
        }
        return strength;
    }

    /**
     * @return the censor style of the image at the given index, an unknown
     * style (snapshot persisted by the previous build) falls back to the
     * blur style
     */
    private int getImageStyle(EditorState editorState, int index) {
        int style = editorState.mImageEditStates.get(index).getStyle();
        if (style != BlurConfig.STYLE_BLUR && style != BlurConfig.STYLE_SOLID
                && style != BlurConfig.STYLE_PIXELATE) {
            style = BlurConfig.STYLE_BLUR;
        }
        return style;
    }

    /**
     * @return the effective background spec of the image at the given
     * index, defaulting to a transparent TYPE_NONE spec when the stored
     * one is null (a legacy snapshot without the spec restored, the
     * getImageMode pattern)
     */
    private BackgroundSpec getBackgroundSpec(EditorState editorState, int index) {
        BackgroundSpec backgroundSpec =
                editorState.mImageEditStates.get(index).getBackgroundSpec();
        return backgroundSpec == null ? new BackgroundSpec() : backgroundSpec;
    }

    /**
     * @return the ID photo (pas-foto) enabled state of the image at the
     * given index, false when the field is absent (a legacy snapshot
     * without the field restored)
     */
    private boolean isIdPhotoEnabled(EditorState editorState, int index) {
        return editorState.mImageEditStates.get(index).getIdPhotoEnabled();
    }

    /**
     * @return the ID photo crop rect of the image at the given index,
     * normalized {left, top, right, bottom}, null when never computed (the
     * field is absent on a legacy snapshot or ID was never enabled)
     */
    private float[] getCropRect(EditorState editorState, int index) {
        return editorState.mImageEditStates.get(index).getCropRect();
    }

    /**
     * @return the normalized face landmarks of the image at the given
     * index (10 landmark floats + 4 face rect floats), null when no face
     * was detected or the field is absent on a legacy snapshot
     */
    private float[] getLandmarks(EditorState editorState, int index) {
        return editorState.mImageEditStates.get(index).getLandmarks();
    }

    /**
     * @return the ID photo size {widthMm, heightMm} in effect for the
     * image at the given index: the stored preset/custom pair, or the
     * DEFAULT preset pair (35×45) when none is stored
     */
    private int[] resolveIdPhotoSizeMm(EditorState editorState, int index) {
        int[] customSizeMm =
                editorState.mImageEditStates.get(index).getCustomSizeMm();
        return customSizeMm != null ? customSizeMm : IdPhotoPresets.defaultSizeMm();
    }

    /**
     * @return the background spec the ID photo export composites over: the
     * effective spec, substituted by the active preset's opaque default
     * when the effective spec is TYPE_NONE — the ID mode is an
     * opaque-background mode, a transparent export would be a black JPEG
     */
    private BackgroundSpec getIdPhotoExportSpec(EditorState editorState,
                                                int index) {
        BackgroundSpec backgroundSpec = getBackgroundSpec(editorState, index);
        if (backgroundSpec.getType() == BackgroundSpec.TYPE_NONE) {
            int[] sizeMm = resolveIdPhotoSizeMm(editorState, index);
            return IdPhotoPresets.backgroundFor(sizeMm[0], sizeMm[1]);
        }
        return backgroundSpec;
    }

    /**
     * @return the string resource of the first applicable ID photo
     * composition warning (no face / head too small / too large / tilted),
     * or 0 when the composition passes (advisory only). A no-face image
     * proceeds with a default centered crop, the warning explains it.
     */
    private int resolveIdPhotoWarning(EditorState editorState, int index) {
        float[] landmarks = getLandmarks(editorState, index);
        if (landmarks == null || landmarks.length < 14) {
            return R.string.id_photo_warning_no_face;
        }
        int[] sizeMm = resolveIdPhotoSizeMm(editorState, index);
        IdPhotoPresets.Preset preset =
                IdPhotoPresets.forSize(sizeMm[0], sizeMm[1]);
        // a Custom… mm pair outside the catalog composes against the
        // DEFAULT preset's accepted head range
        IdPhotoPresets.Preset effectivePreset = preset != null
                ? preset : IdPhotoPresets.presets().get(0);
        float faceBoxHeight = landmarks[13] - landmarks[11];
        float eyeMidY = (landmarks[1] + landmarks[3]) / 2f;
        float mouthMidY = (landmarks[7] + landmarks[9]) / 2f;
        float crownY = IdPhotoGeometry.crownY(eyeMidY, faceBoxHeight);
        float chinY = IdPhotoGeometry.chinY(mouthMidY, faceBoxHeight);
        float[] cropRect = getCropRect(editorState, index);
        float cropHeight = cropRect == null ? 1f : cropRect[3] - cropRect[1];
        float headRatio = IdPhotoGeometry.headRatio(crownY, chinY, cropHeight);
        if (headRatio < effectivePreset.getHeadMinPct() / 100f) {
            return R.string.id_photo_warning_head_too_small;
        }
        if (headRatio > effectivePreset.getHeadMaxPct() / 100f) {
            return R.string.id_photo_warning_head_too_large;
        }
        PointF leftEye = new PointF(landmarks[2], landmarks[3]);
        PointF rightEye = new PointF(landmarks[0], landmarks[1]);
        if (Math.abs(IdPhotoGeometry.tiltDegrees(leftEye, rightEye))
                > IdPhotoGeometry.TILT_MAX_DEGREES) {
            return R.string.id_photo_warning_tilted;
        }
        return 0;
    }

    /**
     * Apply the given mode to the currently displayed image so the result
     * cache becomes stale and the preview rebuild triggers through the editor
     * state emission
     */
    private void changeMode(int mode) {
        if (mProgressDialog.isWorking() || mIsUpdatingModeControls) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        int index = editorState.mCurrentIndex;
        if (getImageMode(editorState, index) == mode) {
            return;
        }
        pushUndoSnapshot(editorState, index);
        editorState.mImageEditStates.get(index).setMode(mode);
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
    }

    /**
     * Apply the given strength to the currently displayed image so the result
     * cache becomes stale and the preview rebuild triggers through the editor
     * state emission
     */
    private void changeBlurStrength(int strength) {
        if (mProgressDialog.isWorking() || mIsUpdatingModeControls) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        int index = editorState.mCurrentIndex;
        if (getImageStrength(editorState, index) == strength) {
            return;
        }
        pushUndoSnapshot(editorState, index);
        editorState.mImageEditStates.get(index).setStrength(strength);
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
    }

    /**
     * Apply the given censor style to the currently displayed image so the
     * result cache becomes stale and the preview rebuild triggers through the
     * editor state emission
     */
    private void changeBlurStyle(int style) {
        if (mProgressDialog.isWorking() || mIsUpdatingModeControls) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        int index = editorState.mCurrentIndex;
        if (getImageStyle(editorState, index) == style) {
            return;
        }
        pushUndoSnapshot(editorState, index);
        editorState.mImageEditStates.get(index).setStyle(style);
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
    }

    /**
     * Reflect the mode of the currently displayed image in the mode
     * controls (the background picker include follows the remove mode and
     * its chips re-reflect the current image's spec), the programmatic
     * updates must not feed back into the change handlers
     */
    private void updateModeControls(EditorState editorState) {
        if (mTogglePortraitMode == null || mToggleCensorStyle == null
                || mSliderBlurStrength == null || editorState == null) {
            return;
        }
        int mode = getImageMode(editorState, editorState.mCurrentIndex);
        int strength = getImageStrength(editorState, editorState.mCurrentIndex);
        int style = getImageStyle(editorState, editorState.mCurrentIndex);
        mIsUpdatingModeControls = true;
        try {
            if (mode == MODE_REMOVE_BACKGROUND) {
                mTogglePortraitMode.check(R.id.button_mode_remove);
            } else {
                mTogglePortraitMode.check(R.id.button_mode_blur);
            }
            // the strength config is useless for the remove mode
            mSliderBlurStrength.setVisibility(mode == MODE_BLUR_BACKGROUND
                    ? View.VISIBLE : View.GONE);
            mSliderBlurStrength.setValue(strength);
            // the censor style row follows the blur mode the same way
            mContainerCensorStyle.setVisibility(mode == MODE_BLUR_BACKGROUND
                    ? View.VISIBLE : View.GONE);
            if (style == BlurConfig.STYLE_SOLID) {
                mToggleCensorStyle.check(R.id.button_style_solid);
            } else if (style == BlurConfig.STYLE_PIXELATE) {
                mToggleCensorStyle.check(R.id.button_style_pixelate);
            } else {
                // unknown/legacy style falls back to blur
                mToggleCensorStyle.check(R.id.button_style_blur);
            }
            // the background picker (issue #36) only makes sense in the
            // remove mode, and its chips reflect the CURRENT image's spec
            // on every image switch
            mContainerBackgroundPicker.setVisibility(
                    mode == MODE_REMOVE_BACKGROUND
                            ? View.VISIBLE : View.GONE);
            updateBackgroundControls(editorState);
            // the ID photo section (issue #35) follows the remove mode the
            // same way, its pieces re-reflect the CURRENT image's ID state
            updateIdPhotoControls(editorState);
        } finally {
            mIsUpdatingModeControls = false;
        }
    }

    // background replace picker (issue #36), remove mode only

    /**
     * Wire the included background picker: the single-selection chip group
     * (with the custom colour / custom gradient / photo affordances), the
     * separate shadow toggle and the inline HSV colour panel. Every
     * handler busy-guards on the progress dialog AND the mode-controls
     * reflection flag — the executor pool is weight-5, an ungated click
     * could run a second pipeline concurrently and computeMask forbids
     * concurrency.
     */
    private void setupBackgroundPicker(View rootView) {
        mContainerBackgroundPicker =
                rootView.findViewById(R.id.container_background_picker);
        mToggleBackground = rootView.findViewById(R.id.toggle_background);
        mButtonBackgroundShadow =
                rootView.findViewById(R.id.button_bg_shadow);
        mContainerColorPanel =
                rootView.findViewById(R.id.container_color_panel);
        mSwatchColorTop = rootView.findViewById(R.id.swatch_color_top);
        mHueTop = rootView.findViewById(R.id.slider_hue_top);
        mSaturationTop = rootView.findViewById(R.id.slider_saturation_top);
        mBrightnessTop =
                rootView.findViewById(R.id.slider_brightness_top);
        mContainerColorBottom =
                rootView.findViewById(R.id.container_color_bottom);
        mSwatchColorBottom = rootView.findViewById(R.id.swatch_color_bottom);
        mHueBottom = rootView.findViewById(R.id.slider_hue_bottom);
        mSaturationBottom =
                rootView.findViewById(R.id.slider_saturation_bottom);
        mBrightnessBottom =
                rootView.findViewById(R.id.slider_brightness_bottom);
        mToggleBackground.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (mIsUpdatingModeControls) {
                // programmatic reflection must not feed back into the
                // change handlers
                return;
            }
            if (!isChecked) {
                // a singleSelection re-tap DESELECTS: keep the current
                // spec and re-reflect the chips
                updateModeControls(mEditorState.getValue());
                return;
            }
            handleBackgroundChipChecked(checkedId);
        });
        mButtonBackgroundShadow.setOnClickListener(v -> {
            if (mIsUpdatingModeControls) {
                return;
            }
            toggleBackgroundShadow();
        });
        Slider.OnSliderTouchListener trackingListener =
                new Slider.OnSliderTouchListener() {
                    @Override
                    public void onStartTrackingTouch(Slider slider) {
                        mIsDraggingColorSlider = true;
                    }

                    @Override
                    public void onStopTrackingTouch(Slider slider) {
                        mIsDraggingColorSlider = false;
                        // the drag ends: commit the new colour into the
                        // CURRENT image's spec (the blur-slider
                        // precedent), the standard cached-mask rebuild
                        // runs through the emission
                        commitColorSliders();
                    }
                };
        mHueTop.addOnSliderTouchListener(trackingListener);
        mSaturationTop.addOnSliderTouchListener(trackingListener);
        mBrightnessTop.addOnSliderTouchListener(trackingListener);
        mHueBottom.addOnSliderTouchListener(trackingListener);
        mSaturationBottom.addOnSliderTouchListener(trackingListener);
        mBrightnessBottom.addOnSliderTouchListener(trackingListener);
        Slider.OnChangeListener changeListener =
                (slider, value, fromUser) -> onColorSliderChanged(fromUser);
        mHueTop.addOnChangeListener(changeListener);
        mSaturationTop.addOnChangeListener(changeListener);
        mBrightnessTop.addOnChangeListener(changeListener);
        mHueBottom.addOnChangeListener(changeListener);
        mSaturationBottom.addOnChangeListener(changeListener);
        mBrightnessBottom.addOnChangeListener(changeListener);
        updateModeControls(mEditorState.getValue());
    }

    /**
     * Reflect the CURRENT image's spec in the chip row and the inline
     * colour panel: the checked chip, the shadow toggle state (disabled
     * while the effective spec is TYPE_NONE — nothing to cast onto) and
     * the panel expansion with that image's own colours (top group only
     * for a custom colour, both groups for a custom gradient, collapsed
     * otherwise; the More/Gradient request keeps it expanded over a
     * preset colour/gradient). Only reached with mIsUpdatingModeControls
     * held by the caller, so the programmatic re-checks never run the
     * change handlers.
     */
    private void updateBackgroundControls(EditorState editorState) {
        if (mToggleBackground == null || mButtonBackgroundShadow == null
                || mContainerColorPanel == null || editorState == null) {
            return;
        }
        BackgroundSpec backgroundSpec =
                getBackgroundSpec(editorState, editorState.mCurrentIndex);
        int type = backgroundSpec.getType();
        boolean panelVisible = false;
        boolean bottomVisible = false;
        switch (type) {
            case BackgroundSpec.TYPE_COLOR:
                int top = backgroundSpec.getColorTop();
                if (top == Color.WHITE) {
                    mToggleBackground.check(R.id.button_bg_white);
                } else if (top == Color.RED) {
                    mToggleBackground.check(R.id.button_bg_red);
                } else if (top == Color.BLUE) {
                    mToggleBackground.check(R.id.button_bg_blue);
                } else if (top == Color.BLACK) {
                    mToggleBackground.check(R.id.button_bg_black);
                } else {
                    // a custom colour has no chip of its own, the panel
                    // edits it
                    mToggleBackground.clearChecked();
                    panelVisible = true;
                }
                break;
            case BackgroundSpec.TYPE_GRADIENT:
                // a gradient has no chip of its own, the panel edits
                // BOTH colours (any gradient spec, preset-valued or
                // custom, opens it)
                mToggleBackground.clearChecked();
                panelVisible = true;
                bottomVisible = true;
                break;
            case BackgroundSpec.TYPE_PHOTO:
                mToggleBackground.check(R.id.button_bg_photo);
                break;
            default:
                mToggleBackground.check(R.id.button_bg_none);
                break;
        }
        if (!panelVisible && mColorPanelRequested
                && (type == BackgroundSpec.TYPE_COLOR
                || type == BackgroundSpec.TYPE_GRADIENT)) {
            // the panel was explicitly requested (More/Gradient chip)
            // while a PRESET colour/gradient is active: a preset and a
            // dragged colour of the same value are indistinguishable in
            // the spec, so the request flag keeps the panel open over the
            // preset colours
            panelVisible = true;
            bottomVisible = type == BackgroundSpec.TYPE_GRADIENT;
        }
        if (type == BackgroundSpec.TYPE_NONE
                || type == BackgroundSpec.TYPE_PHOTO) {
            // a panel request makes no sense without a colour spec
            mColorPanelRequested = false;
        }
        mButtonBackgroundShadow.setEnabled(type != BackgroundSpec.TYPE_NONE);
        ((MaterialButton) mButtonBackgroundShadow)
                .setChecked(backgroundSpec.isShadow()
                        && type != BackgroundSpec.TYPE_NONE);
        mContainerColorPanel.setVisibility(panelVisible
                ? View.VISIBLE : View.GONE);
        mContainerColorBottom.setVisibility(bottomVisible
                ? View.VISIBLE : View.GONE);
        if (panelVisible) {
            prefillColorPanel(backgroundSpec);
            updateLiveSwatches();
        }
    }

    /**
     * Apply the tapped chip to the current image's spec (the More/Gradient
     * chips set or keep a custom spec and expand the inline colour panel;
     * the photo chip opens the picker), busy-guarded: a rejected tap
     * re-reflects the chips
     */
    private void handleBackgroundChipChecked(int checkedId) {
        if (mProgressDialog.isWorking()) {
            updateModeControls(mEditorState.getValue());
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            updateModeControls(editorState);
            return;
        }
        int index = editorState.mCurrentIndex;
        mColorPanelRequested = checkedId == R.id.button_bg_more
                || checkedId == R.id.button_bg_gradient_custom;
        if (checkedId == R.id.button_bg_none) {
            if (isIdPhotoEnabled(editorState, index)) {
                // INVARIANT: the ID mode is an opaque-background mode — a
                // TYPE_NONE spec would make the UI claim a transparent
                // background while the export pipeline renders the opaque
                // substitute. Apply the active preset's default background
                // instead (mirroring onIdPhotoLandmarksDetected) and
                // re-reflect.
                int[] sizeMm = resolveIdPhotoSizeMm(editorState, index);
                changeBackgroundSpec(IdPhotoPresets.backgroundFor(
                        sizeMm[0], sizeMm[1]));
                return;
            }
            changeBackgroundSpec(withShadowPreserved(editorState, index,
                    new BackgroundSpec()));
        } else if (checkedId == R.id.button_bg_white) {
            changeBackgroundSpec(withShadowPreserved(editorState, index,
                    new BackgroundSpec(Color.WHITE)));
        } else if (checkedId == R.id.button_bg_red) {
            changeBackgroundSpec(withShadowPreserved(editorState, index,
                    new BackgroundSpec(Color.RED)));
        } else if (checkedId == R.id.button_bg_blue) {
            changeBackgroundSpec(withShadowPreserved(editorState, index,
                    new BackgroundSpec(Color.BLUE)));
        } else if (checkedId == R.id.button_bg_black) {
            changeBackgroundSpec(withShadowPreserved(editorState, index,
                    new BackgroundSpec(Color.BLACK)));
        } else if (checkedId == R.id.button_bg_more) {
            // set/keep a TYPE_COLOR spec, the panel opens with the top
            // group prefilled from this image's current colour
            int seed = getBackgroundSpec(editorState, index).getType()
                    == BackgroundSpec.TYPE_COLOR
                    ? getBackgroundSpec(editorState, index).getColorTop()
                    : Color.WHITE;
            changeBackgroundSpec(withShadowPreserved(editorState, index,
                    new BackgroundSpec(seed)));
        } else if (checkedId == R.id.button_bg_gradient_custom) {
            // set/keep a TYPE_GRADIENT spec, the panel opens with BOTH
            // groups prefilled from this image's current colours
            BackgroundSpec current = getBackgroundSpec(editorState, index);
            BackgroundSpec spec = current.getType()
                    == BackgroundSpec.TYPE_GRADIENT
                    ? new BackgroundSpec(current.getColorTop(),
                    current.getColorBottom())
                    : new BackgroundSpec(Color.BLUE, Color.WHITE);
            changeBackgroundSpec(withShadowPreserved(editorState, index, spec));
        } else if (checkedId == R.id.button_bg_photo) {
            pickBackgroundPhoto();
        } else {
            updateModeControls(editorState);
        }
    }

    /**
     * @return the given spec with the image's current shadow flag carried
     * over, switching the background kind never resets the shadow choice
     */
    private BackgroundSpec withShadowPreserved(EditorState editorState,
                                               int index, BackgroundSpec spec) {
        spec.setShadow(getBackgroundSpec(editorState, index).isShadow());
        return spec;
    }

    /**
     * Apply the given spec to the currently displayed image so the result
     * cache becomes stale and the preview rebuild triggers through the
     * editor state emission, marking the unsaved change
     */
    private void changeBackgroundSpec(BackgroundSpec spec) {
        if (mProgressDialog.isWorking() || mIsUpdatingModeControls) {
            updateModeControls(mEditorState.getValue());
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        int index = editorState.mCurrentIndex;
        if (getBackgroundSpec(editorState, index).equals(spec)) {
            // nothing changed (e.g. a re-selected preset), re-reflect only
            updateModeControls(editorState);
            return;
        }
        pushUndoSnapshot(editorState, index);
        editorState.mImageEditStates.get(index).setBackgroundSpec(spec);
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
    }

    private void toggleBackgroundShadow() {
        if (mProgressDialog.isWorking() || mIsUpdatingModeControls) {
            updateModeControls(mEditorState.getValue());
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        int index = editorState.mCurrentIndex;
        BackgroundSpec spec =
                new BackgroundSpec(getBackgroundSpec(editorState, index));
        if (spec.getType() == BackgroundSpec.TYPE_NONE) {
            // nothing to cast onto, the toggle is disabled anyway
            updateModeControls(editorState);
            return;
        }
        spec.setShadow(!spec.isShadow());
        changeBackgroundSpec(spec);
    }

    /**
     * Colour slider change callback: every user tick updates the swatches
     * and — during a drag — renders the CURRENT image's preview LIVE
     * without the progress dialog (latest-wins through the dedicated
     * RxDisposer key). A change outside a drag is a keyboard change: no
     * tracking events fire, the new colour commits immediately.
     * Programmatic prefill ticks are swallowed by the reflection guard.
     */
    private void onColorSliderChanged(boolean fromUser) {
        if (mIsUpdatingModeControls) {
            return;
        }
        updateLiveSwatches();
        if (!fromUser) {
            return;
        }
        if (mIsDraggingColorSlider) {
            renderLiveBackgroundPreview();
        } else {
            commitColorSliders();
        }
    }

    /**
     * Commit the panel's current colour(s) into the CURRENT image's spec
     * so the result cache becomes stale and the AUTHORITATIVE rebuild runs
     * through the editor state emission (busy-guarded progress dialog, the
     * standard cached-mask pipeline). A rejected commit re-reflects the
     * sliders from the committed spec.
     */
    private void commitColorSliders() {
        if (mProgressDialog.isWorking() || mIsUpdatingModeControls) {
            updateModeControls(mEditorState.getValue());
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        changeBackgroundSpec(buildSpecFromSliders(editorState));
    }

    /**
     * Build the spec from the panel's current slider positions (rounded
     * reads, the smooth sliders carry fractional positions) for the
     * CURRENTLY displayed image: TYPE_GRADIENT with both colours while the
     * bottom group is visible, TYPE_COLOR with the top colour otherwise.
     * The image's current shadow flag is carried over.
     */
    private BackgroundSpec buildSpecFromSliders(EditorState editorState) {
        int top = toArgb(mHueTop, mSaturationTop, mBrightnessTop);
        BackgroundSpec spec;
        if (mContainerColorBottom != null
                && mContainerColorBottom.getVisibility() == View.VISIBLE) {
            int bottom = toArgb(mHueBottom, mSaturationBottom,
                    mBrightnessBottom);
            spec = new BackgroundSpec(top, bottom);
        } else {
            spec = new BackgroundSpec(top);
        }
        return withShadowPreserved(editorState, editorState.mCurrentIndex, spec);
    }

    /**
     * Render the CURRENT image's preview LIVE during a colour drag, at the
     * preview resolution WITHOUT the progress dialog: the dedicated
     * "liveBackgroundPreview" RxDisposer key disposes the in-flight render
     * on the next tick (latest-wins throttling for free, at most one
     * render running plus one queued on the weight-5 pool). Ticks arriving
     * while another pipeline is busy are skipped silently. The live path
     * ONLY swaps the displayed bitmap — the ResultCache and the compare
     * source keep their ownership, the stop-tracking commit supersedes the
     * live bitmap through the existing cache-miss prepareResult path. A
     * failed live render is swallowed and logged (a background photo
     * decode failure for example), the commit surfaces real errors
     * through the normal path.
     */
    private void renderLiveBackgroundPreview() {
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        int index = editorState.mCurrentIndex;
        if (index >= editorState.mUris.size()
                || !Boolean.TRUE.equals(
                editorState.mImageEditStates.get(index).getHasPerson())) {
            // no person on this image: the committed rebuild keeps the
            // original preview too (the buildResult no-person branch),
            // nothing to recolour
            return;
        }
        Uri uri = Uri.parse(editorState.mUris.get(index));
        BackgroundSpec spec = buildSpecFromSliders(editorState);
        mRxDisposer.add("liveBackgroundPreview", Single.fromCallable(() -> {
                    Bitmap preview = mImageHelper.decodeDownscaledBitmap(uri,
                            PREVIEW_MAX_DIM);
                    try {
                        // the mask is engine-cached by the image index, the
                        // live ticks reuse it instead of re-running the
                        // inference
                        PersonSegMask mask = mPersonSegEngine.getMask(index,
                                preview);
                        return mPersonSegEngine.replaceBackground(preview,
                                mask, spec);
                    } finally {
                        preview.recycle();
                    }
                })
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((result, throwable) -> {
                    if (mProgressDialog.isWorking()) {
                        // a real pipeline started meanwhile (the stop
                        // commit or a save): the live result is stale
                        if (result != null) {
                            result.recycle();
                        }
                        return;
                    }
                    if (throwable != null || result == null) {
                        // swallow + log, the commit surfaces real errors
                        if (throwable != null) {
                            mLogger.e(TAG, "Live background preview failed: "
                                    + throwable.getMessage(), throwable);
                        }
                        return;
                    }
                    swapLiveDisplay(result);
                }));
    }

    /**
     * Swap the displayed bitmap for the live-rendered one, recycling the
     * replaced bitmap exactly like {@link #showResult(Bitmap)} does. The
     * ResultCache and the compare source are NOT touched: their bitmaps
     * stay owned where they are, the next prepareResult delivery
     * supersedes the live bitmap through showResult's recycle path.
     */
    private void swapLiveDisplay(Bitmap result) {
        if (mDisplayBitmap != null && mDisplayBitmap != result) {
            mDisplayBitmap.recycle();
        }
        mDisplayBitmap = result;
        if (mZoomPanController != null) {
            // the controller owns the display swap (fit/zoom matrix)
            mZoomPanController.onNewBitmap(result);
        }
    }

    /**
     * Paint the panel swatches from the sliders' current positions
     * (rounded reads) so they show the live colour(s) during the drag
     */
    private void updateLiveSwatches() {
        if (mSwatchColorTop == null) {
            return;
        }
        mSwatchColorTop.setBackgroundColor(
                toArgb(mHueTop, mSaturationTop, mBrightnessTop));
        if (mContainerColorBottom != null
                && mContainerColorBottom.getVisibility() == View.VISIBLE) {
            mSwatchColorBottom.setBackgroundColor(
                    toArgb(mHueBottom, mSaturationBottom, mBrightnessBottom));
        }
    }

    /**
     * Seed the panel sliders from the given spec: the top group always,
     * the bottom group's sliders are set regardless of the group's
     * visibility (a no-op while hidden, correct the moment the gradient
     * group expands)
     */
    private void prefillColorPanel(BackgroundSpec backgroundSpec) {
        prefillSlider(backgroundSpec.getColorTop(),
                mHueTop, mSaturationTop, mBrightnessTop);
        prefillSlider(backgroundSpec.getColorBottom(),
                mHueBottom, mSaturationBottom, mBrightnessBottom);
    }

    /**
     * Set one colour's sliders from the given ARGB colour, the fractional
     * HSV positions are set as-is (fine on the continuous sliders), the
     * rounding happens on read
     */
    private static void prefillSlider(int color, Slider hue,
                                      Slider saturation, Slider brightness) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hue.setValue(hsv[0]);
        saturation.setValue(hsv[1] * 100f);
        brightness.setValue(hsv[2] * 100f);
    }

    /**
     * Convert one colour's slider positions (continuous, fractional) into
     * an ARGB int, the positions are rounded HERE so the produced colour
     * stays integer and deterministic (the live swatches, the live preview
     * and the committed spec all read the same values)
     */
    private static int toArgb(Slider hue, Slider saturation,
                              Slider brightness) {
        float[] hsv = new float[3];
        hsv[0] = Math.round(hue.getValue());
        hsv[1] = Math.round(saturation.getValue()) / 100f;
        hsv[2] = Math.round(brightness.getValue()) / 100f;
        return Color.HSVToColor(hsv);
    }

    /**
     * Open the system image picker for the background photo (single pick,
     * the AIDetectPage in-page picker pattern), a busy-guarded no-op while
     * a pipeline is running
     */
    private void pickBackgroundPhoto() {
        if (mProgressDialog.isWorking()) {
            updateModeControls(mEditorState.getValue());
            return;
        }
        Activity activity = mNavigator.getActivity();
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("image/*");
        activity.startActivityForResult(intent, REQUEST_PICK_BACKGROUND);
    }

    /**
     * @return the first picked uri of the picker result, or null when the
     * pick yielded nothing
     */
    private static Uri firstPickedUri(Intent data) {
        if (data == null) {
            return null;
        }
        ClipData clipData = data.getClipData();
        if (clipData != null && clipData.getItemCount() > 0) {
            return clipData.getItemAt(0).getUri();
        }
        return data.getData();
    }

    /**
     * Copy the picked background photo to a private cache file ON THE
     * EXECUTOR (the content uri grant is ephemeral), the copy is a cheap
     * byte copy so the busy-guard progress dialog stays for its whole
     * lifetime. The spec swap happens on the MAIN thread only after the
     * copy succeeded (the onImageSegmented pattern), a failure keeps the
     * current spec and reverts the chips.
     */
    private void startBackgroundPhotoCopy(Activity activity, Uri pickedUri) {
        if (mProgressDialog.isWorking()) {
            updateModeControls(mEditorState.getValue());
            return;
        }
        mProgressDialog.show(false, 0,
                activity.getString(R.string.loading_image),
                () -> onPipelineCancelRequested("pickBackgroundPhoto"));
        mRxDisposer.add("pickBackgroundPhoto", Single.fromCallable(() ->
                        mFileHelper.copySourceToTempFile(
                                BACKGROUND_PHOTO_PREFIX
                                        + System.currentTimeMillis() + ".jpg",
                                pickedUri))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((copiedFile, throwable) -> {
                    mProgressDialog.hide();
                    updateUndoRedoControls();
                    if (mIsUpdatingModeControls) {
                        return;
                    }
                    if (throwable != null || copiedFile == null) {
                        // a failed copy must not crash: keep the current
                        // spec, the chips revert to it
                        if (throwable != null) {
                            mLogger.e(TAG, throwable.getMessage(), throwable);
                        }
                        Toast.makeText(activity,
                                R.string.failed_to_load_image,
                                Toast.LENGTH_LONG).show();
                        updateModeControls(mEditorState.getValue());
                        return;
                    }
                    onBackgroundPhotoCopied(copiedFile);
                }));
    }

    /**
     * Swap the copied background photo file into the CURRENT image's spec
     * on the main thread (after the copy succeeded) and re-emit the editor
     * state, the preview rebuild flows through the display pipeline
     */
    private void onBackgroundPhotoCopied(File copiedFile) {
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            copiedFile.delete();
            return;
        }
        int index = editorState.mCurrentIndex;
        BackgroundSpec spec = new BackgroundSpec(
                Uri.fromFile(copiedFile).toString());
        spec.setShadow(getBackgroundSpec(editorState, index).isShadow());
        pushUndoSnapshot(editorState, index);
        editorState.mImageEditStates.get(index).setBackgroundSpec(spec);
        editorState.mHasUnsavedChanges = true;
        if (mSessionSourceFiles == null) {
            // belt-and-braces against a deserialized instance (the list
            // is normally re-initialized in provideComponent)
            mSessionSourceFiles = new ArrayList<>();
        }
        mSessionSourceFiles.add(copiedFile);
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
    }

    // ID photo mode (pas-foto, issue #35), remove mode only

    /**
     * Wire the ID photo section: the enable/disable toggle chip, the size
     * preset chips (built from the {@link IdPhotoPresets} catalog) with the
     * Custom… chip, the advisory warning line, the print sheet button and
     * the guide overlay. Every handler busy-guards on the progress dialog
     * AND the mode-controls reflection flag — the executor pool is
     * weight-5, an ungated click could run a second pipeline concurrently
     * and the face/seg detectors forbid concurrency.
     */
    private void setupIdPhotoPicker(View rootView) {
        mContainerIdPhoto = rootView.findViewById(R.id.container_id_photo);
        mButtonIdPhotoToggle = rootView.findViewById(R.id.button_id_photo_toggle);
        mTextIdPhotoSizeLabel =
                rootView.findViewById(R.id.text_id_photo_size_label);
        mScrollIdPhotoSize = rootView.findViewById(R.id.scroll_id_photo_size);
        mToggleIdPhotoSize = rootView.findViewById(R.id.toggle_id_photo_size);
        mButtonIdPhotoSizeCustom =
                rootView.findViewById(R.id.button_id_photo_size_custom);
        mTextIdPhotoWarning = rootView.findViewById(R.id.text_id_photo_warning);
        mButtonIdPhotoPrintSheet =
                rootView.findViewById(R.id.button_id_photo_print_sheet);
        mIdPhotoGuideOverlay =
                rootView.findViewById(R.id.id_photo_guide_overlay);
        // the preset chips are built from the code catalog, each button
        // carries its Preset in the view tag
        for (IdPhotoPresets.Preset preset : IdPhotoPresets.presets()) {
            MaterialButton button = new MaterialButton(rootView.getContext());
            button.setText(preset.getLabel());
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            button.setMinimumWidth(0);
            button.setTag(preset);
            mToggleIdPhotoSize.addView(button);
        }
        mButtonIdPhotoToggle.setOnClickListener(v -> {
            if (mIsUpdatingModeControls) {
                return;
            }
            EditorState editorState = mEditorState.getValue();
            if (editorState == null) {
                return;
            }
            toggleIdPhoto(!isIdPhotoEnabled(editorState,
                    editorState.mCurrentIndex));
        });
        mToggleIdPhotoSize.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (mIsUpdatingModeControls || !isChecked) {
                // only the newly checked button applies its preset
                return;
            }
            if (mProgressDialog.isWorking()) {
                updateModeControls(mEditorState.getValue());
                return;
            }
            View checkedButton = group.findViewById(checkedId);
            if (checkedButton != null
                    && checkedButton.getTag() instanceof IdPhotoPresets.Preset) {
                applyIdPhotoPreset(
                        (IdPhotoPresets.Preset) checkedButton.getTag());
            } else {
                updateModeControls(mEditorState.getValue());
            }
        });
        mButtonIdPhotoSizeCustom.setOnClickListener(v -> {
            if (mIsUpdatingModeControls) {
                return;
            }
            if (mProgressDialog.isWorking()) {
                updateModeControls(mEditorState.getValue());
                return;
            }
            showIdPhotoCustomSizeDialog();
        });
        mButtonIdPhotoPrintSheet.setOnClickListener(v -> {
            if (mIsUpdatingModeControls) {
                return;
            }
            printIdPhotoSheet();
        });
        mIdPhotoGuideOverlay.setBusyGuard(() -> mProgressDialog == null
                || mProgressDialog.isWorking() || mIsUpdatingModeControls);
        mIdPhotoGuideOverlay.setOnNavigationForwardListener(
                event -> mZoomPanController.onTouch(event));
        mIdPhotoGuideOverlay.setOnCompareHoldListener(
                new IdPhotoGuideOverlay.OnCompareHoldListener() {
                    @Override
                    public void onCompareHoldStart() {
                        onCompareStart();
                    }

                    @Override
                    public void onCompareHoldEnd() {
                        onCompareEnd();
                    }
                });
        mIdPhotoGuideOverlay.setOnCropCommittedListener(
                this::onIdPhotoCropCommitted);
        updateModeControls(mEditorState.getValue());
    }

    /**
     * Enable or disable the ID photo mode of the CURRENT image. Enabling
     * runs the YuNet landmark detection at the preview resolution first
     * (gated on the FACE_DETECT model with the HomeWorkflow-style download
     * prompt, retried on success), stores the normalized landmarks of the
     * LARGEST face, computes the auto crop rect of the active preset and
     * flips the mode on. A no-face image still enables (the default
     * centered crop is used, the advisory no-face warning explains it).
     * Disabling only flips the flag (the stored landmarks/crop/spec stay
     * for a later re-enable).
     */
    private void toggleIdPhoto(boolean enable) {
        if (mProgressDialog.isWorking() || mIsUpdatingModeControls) {
            updateModeControls(mEditorState.getValue());
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        if (!enable) {
            ImageEditState imageEditState =
                    editorState.mImageEditStates.get(editorState.mCurrentIndex);
            pushUndoSnapshot(editorState, editorState.mCurrentIndex);
            imageEditState.setIdPhotoEnabled(false);
            editorState.mHasUnsavedChanges = true;
            mEditorState.onNext(editorState);
            updateUndoRedoControls();
            return;
        }
        // the lazy YuNet gate: prompt the FACE_DETECT model download (the
        // PhotoRestoreEditorPage pushUpscaleModelDownload pattern) and
        // retry on success
        if (!mFaceEngine.isFaceDetectAvailable()) {
            pushIdPhotoModelDownload();
            return;
        }
        Activity activity = mNavigator.getActivity();
        // the landmark detection is a checkpoint-less decode + YuNet run,
        // the dialog cancel DISPOSES it (the in-flight task's delivery is
        // cut, the ID mode stays off)
        mProgressDialog.show(false, 0,
                activity.getString(R.string.detecting_subject_progress),
                () -> onPipelineCancelRequested("idPhotoEnable"));
        int index = editorState.mCurrentIndex;
        mRxDisposer.add("idPhotoEnable", Single.fromCallable(() -> {
                    Uri uri = Uri.parse(editorState.mUris.get(index));
                    Bitmap preview = mImageHelper.decodeDownscaledBitmap(uri,
                            PREVIEW_MAX_DIM);
                    try {
                        // Single rejects null callables: NO_FACE (empty) is
                        // the no-face marker, mapped back to null on delivery
                        float[] landmarks = detectIdPhotoLandmarks(preview);
                        return landmarks != null ? landmarks : new float[0];
                    } finally {
                        preview.recycle();
                    }
                })
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((landmarks, throwable) -> {
                    mProgressDialog.hide();
                    updateUndoRedoControls();
                    if (mIsUpdatingModeControls) {
                        return;
                    }
                    EditorState currentState = mEditorState.getValue();
                    if (currentState == null) {
                        return;
                    }
                    if (throwable != null) {
                        // a failed detection (e.g. the native CvException on
                        // a fragmented 32-bit address space) must not crash:
                        // the editor stays usable, the toggle stays off
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        Toast.makeText(activity,
                                R.string.error_insufficient_memory,
                                Toast.LENGTH_LONG).show();
                        updateModeControls(currentState);
                        return;
                    }
                    // the empty marker maps back to "no face detected"
                    onIdPhotoLandmarksDetected(currentState, index,
                            landmarks.length > 0 ? landmarks : null);
                }));
    }

    /**
     * Prompt the FACE_DETECT model download, on success the ID enable is
     * retried (the HomeWorkflow gate pattern, scoped to this page's face
     * model — the PhotoRestoreEditorPage pushUpscaleModelDownload pattern)
     */
    private void pushIdPhotoModelDownload() {
        ArrayList<String> missingModels = new ArrayList<>();
        missingModels.add(mFaceEngine.faceDetectModelId());
        mNavigator.push(Routes.MODEL_DOWNLOAD_PAGE,
                new ModelDownloadDialog.ModelList(missingModels),
                (navigator, navRoute, activity, currentView) -> {
                    Serializable serializable = navRoute.getRouteResult();
                    if (serializable instanceof SelectedChoice
                            && ((SelectedChoice) serializable).getSelectedChoice()
                            == SelectedChoice.POSITIVE) {
                        toggleIdPhoto(true);
                    }
                });
    }

    /**
     * Detect the face landmarks of the given preview bitmap and return
     * them normalized to 0..1 for the LARGEST face (max face rect area),
     * or null when the detector found no face. The normalized layout: 10
     * floats (right eye, left eye, nose tip, right mouth, left mouth —
     * x,y pairs) followed by the face rect as {left, top, right, bottom}.
     */
    private float[] detectIdPhotoLandmarks(Bitmap preview) {
        List<FaceLandmarks> faces = mFaceEngine.detectFaceLandmarks(preview);
        FaceLandmarks largest = null;
        for (FaceLandmarks face : faces) {
            if (largest == null
                    || face.getFaceRect().width() * (long) face.getFaceRect().height()
                    > largest.getFaceRect().width() * (long) largest.getFaceRect().height()) {
                largest = face;
            }
        }
        if (largest == null) {
            return null;
        }
        float width = preview.getWidth();
        float height = preview.getHeight();
        Rect faceRect = largest.getFaceRect();
        return new float[]{
                largest.getRightEye().x / width, largest.getRightEye().y / height,
                largest.getLeftEye().x / width, largest.getLeftEye().y / height,
                largest.getNoseTip().x / width, largest.getNoseTip().y / height,
                largest.getRightMouth().x / width, largest.getRightMouth().y / height,
                largest.getLeftMouth().x / width, largest.getLeftMouth().y / height,
                faceRect.left / width, faceRect.top / height,
                faceRect.right / width, faceRect.bottom / height};
    }

    /**
     * The YuNet detection delivered: store the normalized landmarks,
     * compute the auto crop rect of the active preset (a no-face image
     * proceeds with the default centered crop — the advisory warning
     * explains it), apply the preset's opaque default background when the
     * effective spec is TYPE_NONE (the ID mode is an opaque-background
     * mode) and flip the ID mode on through one state emission
     */
    private void onIdPhotoLandmarksDetected(EditorState editorState, int index,
                                            float[] landmarks) {
        ImageEditState imageEditState =
                editorState.mImageEditStates.get(index);
        pushUndoSnapshot(editorState, index);
        int[] sizeMm = resolveIdPhotoSizeMm(editorState, index);
        float aspectRatio = (float) sizeMm[0] / (float) sizeMm[1];
        imageEditState.setLandmarks(landmarks);
        if (landmarks != null) {
            float faceBoxHeight = landmarks[13] - landmarks[11];
            float eyeMidY = (landmarks[1] + landmarks[3]) / 2f;
            float mouthMidY = (landmarks[7] + landmarks[9]) / 2f;
            float crownY = IdPhotoGeometry.crownY(eyeMidY, faceBoxHeight);
            float chinY = IdPhotoGeometry.chinY(mouthMidY, faceBoxHeight);
            float centerX = (landmarks[10] + landmarks[12]) / 2f;
            imageEditState.setCropRect(IdPhotoGeometry.autoCropRect(aspectRatio,
                    centerX, crownY, chinY,
                    effectiveHeadMinPct(editorState, index, sizeMm),
                    effectiveHeadMaxPct(editorState, index, sizeMm)));
        } else {
            // no face: proceed with the default centered crop
            imageEditState.setCropRect(
                    IdPhotoGeometry.defaultCenteredCropRect(aspectRatio));
        }
        imageEditState.setIdPhotoEnabled(true);
        if (getBackgroundSpec(editorState, index).getType()
                == BackgroundSpec.TYPE_NONE) {
            // the ID mode is an opaque-background mode
            imageEditState.setBackgroundSpec(
                    IdPhotoPresets.backgroundFor(sizeMm[0], sizeMm[1]));
        }
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
    }

    /**
     * @return the accepted head ratio range minimum in effect for the
     * image: the matched preset's, the DEFAULT preset's for a Custom… mm
     * pair outside the catalog
     */
    private float effectiveHeadMinPct(EditorState editorState, int index,
                                      int[] sizeMm) {
        IdPhotoPresets.Preset preset =
                IdPhotoPresets.forSize(sizeMm[0], sizeMm[1]);
        return (preset != null ? preset
                : IdPhotoPresets.presets().get(0)).getHeadMinPct();
    }

    /**
     * @return the accepted head ratio range maximum in effect for the
     * image: the matched preset's, the DEFAULT preset's for a Custom… mm
     * pair outside the catalog
     */
    private float effectiveHeadMaxPct(EditorState editorState, int index,
                                      int[] sizeMm) {
        IdPhotoPresets.Preset preset =
                IdPhotoPresets.forSize(sizeMm[0], sizeMm[1]);
        return (preset != null ? preset
                : IdPhotoPresets.presets().get(0)).getHeadMaxPct();
    }

    /**
     * Apply the given size preset to the CURRENT image: recompute the auto
     * crop rect from the stored landmarks and the preset's aspect + head
     * range, store the preset's mm pair (clearing a Custom… size) and
     * apply the preset's opaque default background through the background
     * spec (the ID mode is an opaque-background mode — the INVARIANT: ID
     * mode never composites over TYPE_NONE). One state emission; the
     * staleness key (crop + spec) rebuilds only what changed.
     */
    private void applyIdPhotoPreset(IdPhotoPresets.Preset preset) {
        if (mProgressDialog.isWorking() || mIsUpdatingModeControls) {
            updateModeControls(mEditorState.getValue());
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        int index = editorState.mCurrentIndex;
        ImageEditState imageEditState =
                editorState.mImageEditStates.get(index);
        pushUndoSnapshot(editorState, index);
        float aspectRatio = preset.getAspectRatio();
        float[] landmarks = getLandmarks(editorState, index);
        if (landmarks != null && landmarks.length >= 14) {
            float faceBoxHeight = landmarks[13] - landmarks[11];
            float eyeMidY = (landmarks[1] + landmarks[3]) / 2f;
            float mouthMidY = (landmarks[7] + landmarks[9]) / 2f;
            float crownY = IdPhotoGeometry.crownY(eyeMidY, faceBoxHeight);
            float chinY = IdPhotoGeometry.chinY(mouthMidY, faceBoxHeight);
            float centerX = (landmarks[10] + landmarks[12]) / 2f;
            imageEditState.setCropRect(IdPhotoGeometry.autoCropRect(aspectRatio,
                    centerX, crownY, chinY,
                    preset.getHeadMinPct(), preset.getHeadMaxPct()));
        } else {
            // no face: keep the default centered crop of the new aspect
            imageEditState.setCropRect(
                    IdPhotoGeometry.defaultCenteredCropRect(aspectRatio));
        }
        imageEditState.setCustomSizeMm(
                new int[]{preset.getWidthMm(), preset.getHeightMm()});
        editorState.mHasUnsavedChanges = true;
        // the preset's default background via the existing #36 spec change
        // (the emission re-reflects the chips; when the spec is already
        // equal the emission still rebuilds a changed crop through the
        // staleness key)
        imageEditState.setBackgroundSpec(
                new BackgroundSpec(preset.getDefaultBackgroundSpec()));
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
    }

    /**
     * Open the custom size dialog, prefilled from the image's stored mm
     * pair (0 when none). A cancelled pick re-reflects the section; an OK
     * stores the clamped mm pair per image and treats it as a preset
     * (recomputed crop + unsaved change) — for a pair outside the catalog
     * the DEFAULT preset's head range composes the crop.
     */
    private void showIdPhotoCustomSizeDialog() {
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        int index = editorState.mCurrentIndex;
        int[] sizeMm = editorState.mImageEditStates.get(index).getCustomSizeMm();
        if (mIdPhotoCustomSizeDialog == null) {
            mIdPhotoCustomSizeDialog =
                    new IdPhotoCustomSizeDialog(activity);
        }
        mIdPhotoCustomSizeDialog.show(
                sizeMm != null ? sizeMm[0] : 0,
                sizeMm != null ? sizeMm[1] : 0,
                new IdPhotoCustomSizeDialog.OnCustomSizePickedListener() {
                    @Override
                    public void onCustomSizePicked(int widthMm, int heightMm) {
                        if (mIsUpdatingModeControls
                                || mProgressDialog.isWorking()) {
                            updateModeControls(mEditorState.getValue());
                            return;
                        }
                        EditorState editorState = mEditorState.getValue();
                        if (editorState == null) {
                            return;
                        }
                        int index = editorState.mCurrentIndex;
                        ImageEditState imageEditState =
                                editorState.mImageEditStates.get(index);
                        pushUndoSnapshot(editorState, index);
                        float aspectRatio = (float) widthMm / (float) heightMm;
                        float[] landmarks = getLandmarks(editorState, index);
                        if (landmarks != null && landmarks.length >= 14) {
                            float faceBoxHeight = landmarks[13] - landmarks[11];
                            float eyeMidY = (landmarks[1] + landmarks[3]) / 2f;
                            float mouthMidY = (landmarks[7] + landmarks[9]) / 2f;
                            float crownY = IdPhotoGeometry.crownY(eyeMidY, faceBoxHeight);
                            float chinY = IdPhotoGeometry.chinY(mouthMidY, faceBoxHeight);
                            float centerX = (landmarks[10] + landmarks[12]) / 2f;
                            // a Custom… mm pair outside the catalog composes
                            // against the DEFAULT preset's head range
                            IdPhotoPresets.Preset defaultPreset =
                                    IdPhotoPresets.presets().get(0);
                            imageEditState.setCropRect(IdPhotoGeometry.autoCropRect(
                                    aspectRatio, centerX, crownY, chinY,
                                    defaultPreset.getHeadMinPct(),
                                    defaultPreset.getHeadMaxPct()));
                        } else {
                            imageEditState.setCropRect(
                                    IdPhotoGeometry.defaultCenteredCropRect(aspectRatio));
                        }
                        imageEditState.setCustomSizeMm(
                                new int[]{widthMm, heightMm});
                        editorState.mHasUnsavedChanges = true;
                        mEditorState.onNext(editorState);
                        updateUndoRedoControls();
                    }

                    @Override
                    public void onPickCancelled() {
                        // revert the chip selection to the stored state
                        updateModeControls(mEditorState.getValue());
                    }
                });
    }

    /**
     * Crop-drag commit from the guide overlay: store the translated
     * normalized rect in the CURRENT image's state so the result cache
     * becomes stale (the crop is part of the staleness key) and the
     * authoritative rebuild triggers through the editor state emission
     */
    private void onIdPhotoCropCommitted(float[] cropRect) {
        if (mProgressDialog.isWorking() || mIsUpdatingModeControls) {
            updateModeControls(mEditorState.getValue());
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        pushUndoSnapshot(editorState, editorState.mCurrentIndex);
        editorState.mImageEditStates.get(editorState.mCurrentIndex)
                .setCropRect(cropRect);
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
    }

    /**
     * Print sheet pipeline: composite the CURRENT image at the full
     * resolution, crop + scale it to the active preset's 300-dpi pixel
     * size, tile it onto a 4×6 inch PDF sheet and share the PDF (the
     * sheet temp file is tracked in mLastShareFile and purged by age).
     * A no-person image reports the no-person note instead.
     */
    private void printIdPhotoSheet() {
        if (mProgressDialog.isWorking() || mIsUpdatingModeControls) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        int index = editorState.mCurrentIndex;
        if (!isIdPhotoEnabled(editorState, index)) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        // the sheet build is a checkpoint-less decode + composite + PDF write
        // pipeline, the dialog cancel DISPOSES it
        mProgressDialog.show(false, 0,
                activity.getString(R.string.id_photo_preparing_sheet),
                () -> onPipelineCancelRequested("printIdPhotoSheet"));
        mRxDisposer.add("printIdPhotoSheet", Single.fromCallable(() ->
                        buildIdPhotoSheet(editorState, index))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((sheetFile, throwable) -> {
                    mProgressDialog.hide();
                    updateUndoRedoControls();
                    if (throwable != null) {
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        Toast.makeText(activity,
                                R.string.failed_to_load_image,
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (sheetFile == null) {
                        // the no-person guard of the sheet pipeline
                        Toast.makeText(activity, R.string.no_person_detected,
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    mLastShareFile = sheetFile;
                    UiUtils.shareFile(activity, sheetFile,
                            activity.getString(R.string.id_photo_print_sheet),
                            "application/pdf");
                }));
    }

    /**
     * Build the print sheet of the image at the given index. Runs on a
     * background thread: the full resolution composite over the effective
     * (ID-opaque) background spec, cropped and scaled to the active
     * preset's exact pixel size, tiled onto the PDF sheet.
     *
     * @return the written PDF sheet file, or null when the image has no
     * person (the caller reports the no-person note)
     * @throws IOException when the PDF write fails
     */
    @SuppressLint("MissingPermission")
    private File buildIdPhotoSheet(EditorState editorState, int index)
            throws IOException {
        Uri uri = Uri.parse(editorState.mUris.get(index));
        Bitmap fullBitmap = mImageHelper.decodeFullBitmap(uri);
        Bitmap idPhoto = null;
        try {
            PersonSegMask mask = mPersonSegEngine.computeMask(fullBitmap);
            try {
                if (!mPersonSegEngine.hasPerson(mask)) {
                    // the no-person guard: null returns to the caller which
                    // reports the no-person note (distinct from a real
                    // write failure)
                    return null;
                }
                Bitmap composite = mPersonSegEngine.replaceBackground(fullBitmap,
                        mask, getIdPhotoExportSpec(editorState, index));
                try {
                    int[] sizeMm = resolveIdPhotoSizeMm(editorState, index);
                    float[] cropRect = getCropRect(editorState, index);
                    if (cropRect == null) {
                        cropRect = IdPhotoGeometry.defaultCenteredCropRect(
                                (float) sizeMm[0] / (float) sizeMm[1]);
                    }
                    idPhoto = IdPhotoSheetWriter.buildIdPhotoBitmap(composite,
                            cropRect, sizeMm[0], sizeMm[1]);
                } finally {
                    composite.recycle();
                }
            } finally {
                mask.release();
            }
            File outFile = mFileHelper.createTempFile(
                    ID_PHOTO_SHEET_PREFIX + System.currentTimeMillis() + ".pdf");
            IdPhotoSheetWriter.writeSheet(outFile, idPhoto);
            return outFile;
        } finally {
            fullBitmap.recycle();
            if (idPhoto != null) {
                idPhoto.recycle();
            }
        }
    }

    /**
     * Reflect the CURRENT image's ID photo state in the section: the
     * section follows the remove mode, the toggle chip the enabled state,
     * the size chip row the stored mm pair (the DEFAULT preset chip when
     * none is stored, the Custom… chip when the pair is outside the
     * catalog), the warning line the first applicable composition warning
     * and the guide overlay the crop + landmarks + hidden state. Only
     * reached with mIsUpdatingModeControls held by the caller, so the
     * programmatic re-checks never run the change handlers.
     */
    private void updateIdPhotoControls(EditorState editorState) {
        if (mContainerIdPhoto == null || mIdPhotoGuideOverlay == null
                || editorState == null) {
            return;
        }
        int index = editorState.mCurrentIndex;
        boolean removeMode =
                getImageMode(editorState, index) == MODE_REMOVE_BACKGROUND;
        boolean idEnabled = isIdPhotoEnabled(editorState, index);
        mContainerIdPhoto.setVisibility(removeMode
                ? View.VISIBLE : View.GONE);
        mButtonIdPhotoToggle.setChecked(idEnabled);
        boolean showSizeControls = removeMode && idEnabled;
        mTextIdPhotoSizeLabel.setVisibility(showSizeControls
                ? View.VISIBLE : View.GONE);
        mScrollIdPhotoSize.setVisibility(showSizeControls
                ? View.VISIBLE : View.GONE);
        mButtonIdPhotoPrintSheet.setVisibility(idEnabled
                ? View.VISIBLE : View.GONE);
        int[] sizeMm = resolveIdPhotoSizeMm(editorState, index);
        boolean presetChipMatched = false;
        for (int i = 0; i < mToggleIdPhotoSize.getChildCount(); i++) {
            View child = mToggleIdPhotoSize.getChildAt(i);
            if (child instanceof MaterialButton) {
                IdPhotoPresets.Preset preset =
                        (IdPhotoPresets.Preset) child.getTag();
                boolean matches = preset != null
                        && preset.matchesSize(sizeMm[0], sizeMm[1]);
                if (matches) {
                    mToggleIdPhotoSize.check(child.getId());
                    presetChipMatched = true;
                }
            }
        }
        if (!presetChipMatched) {
            mToggleIdPhotoSize.clearChecked();
        }
        mButtonIdPhotoSizeCustom.setChecked(
                editorState.mImageEditStates.get(index).getCustomSizeMm() != null
                        && !presetChipMatched);
        int warningRes = idEnabled
                ? resolveIdPhotoWarning(editorState, index) : 0;
        mTextIdPhotoWarning.setVisibility(warningRes != 0
                ? View.VISIBLE : View.GONE);
        if (warningRes != 0) {
            mTextIdPhotoWarning.setText(warningRes);
        }
        // the overlay: visible only in the remove mode with the ID mode
        // enabled AND on a person image (on a no-person image the dim would
        // cover the no-person note); the compare peek hides it at the
        // drawing level (the crop frame of the composited result would
        // mislead over the original)
        boolean showOverlay = showSizeControls && !Boolean.FALSE.equals(
                editorState.mImageEditStates.get(index).getHasPerson());
        mIdPhotoGuideOverlay.setVisibility(showOverlay
                ? View.VISIBLE : View.GONE);
        if (showOverlay) {
            mIdPhotoGuideOverlay.setCropRect(getCropRect(editorState, index));
            mIdPhotoGuideOverlay.setFaceLandmarks(
                    getLandmarks(editorState, index));
            mIdPhotoGuideOverlay.setHidden(
                    mZoomPanController.isComparing());
            syncIdPhotoOverlay();
        }
    }

    /**
     * Push the image view's current matrix to the guide overlay
     * (normalized image space -> view space via
     * {@code new Matrix(imageMatrix).preScale(bitmapW, bitmapH)}, the
     * MagicEraser overlay sync pattern), no-op when the page or the
     * displayed bitmap is gone
     */
    private void syncIdPhotoOverlay() {
        if (mImageView == null || mIdPhotoGuideOverlay == null
                || mDisplayBitmap == null) {
            return;
        }
        Matrix matrix = new Matrix(mImageView.getImageMatrix());
        matrix.preScale(mDisplayBitmap.getWidth(), mDisplayBitmap.getHeight());
        mIdPhotoGuideOverlay.setMatrix(matrix);
    }

    /**
     * The guide overlay hidden state from the page context: hidden while
     * the compare peek is active (the overlay draws over the composited
     * result, not the compare source), or when the CURRENT image is not in
     * the remove mode with the ID mode enabled
     */
    private void syncIdPhotoOverlayHidden() {
        if (mIdPhotoGuideOverlay == null || mEditorState == null) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        boolean visible =
                getImageMode(editorState, editorState.mCurrentIndex)
                        == MODE_REMOVE_BACKGROUND
                        && isIdPhotoEnabled(editorState, editorState.mCurrentIndex)
                        && !Boolean.FALSE.equals(
                        editorState.mImageEditStates.get(editorState.mCurrentIndex)
                                .getHasPerson());
        mIdPhotoGuideOverlay.setVisibility(visible
                ? View.VISIBLE : View.GONE);
        mIdPhotoGuideOverlay.setHidden(!visible
                || (mZoomPanController != null && mZoomPanController.isComparing()));
    }

    private NavBackPressResult handleBack() {
        if (mProgressDialog.isWorking()) {
            // a segmentation/prepare/save is running, the back press is ignored
            return NavBackPressResult.noPop();
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState != null && editorState.mHasUnsavedChanges) {
            Activity activity = mNavigator.getActivity();
            new AlertDialog.Builder(activity)
                    .setTitle(R.string.title_discard_changes)
                    .setMessage(R.string.msg_discard_portrait_changes)
                    .setPositiveButton(android.R.string.ok, (dialog, which) -> mNavigator.pop())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return NavBackPressResult.noPop();
        }
        return NavBackPressResult.pop();
    }

    private void saveImages() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        EditorState editorState = mEditorState.getValue();
        int total = editorState.mUris.size();
        mSaveResults = new ArrayList<>();
        // the save is a checkpoint-less decode + full resolution mask +
        // insert pipeline, the dialog cancel DISPOSES it
        mProgressDialog.show(true, total,
                activity.getString(R.string.saving_progress, 1, total),
                () -> onPipelineCancelRequested("saveImages"));
        mRxDisposer.add("saveImages", Flowable.range(0, total)
                .subscribeOn(Schedulers.from(mExecutorService))
                .map(index -> saveImageTask(editorState, index))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        saveResult -> {
                            mSaveResults.add(saveResult);
                            mProgressDialog.update(saveResult.mIndex + 1, total,
                                    activity.getString(R.string.saving_progress,
                                            saveResult.mIndex + 1, total));
                        },
                        throwable -> {
                            mProgressDialog.hide();
                            updateUndoRedoControls();
                            mLogger.e(TAG, throwable.getMessage(), throwable);
                        },
                        () -> {
                            mProgressDialog.hide();
                            updateUndoRedoControls();
                            updateUnsavedChangesState(editorState);
                            showSaveSummary(activity, total);
                        }
                ));
    }

    /**
     * Clear the unsaved-changes state through the editor state subject when the
     * whole batch finished without any failure, a saved or skipped-with-note
     * image counts as a non-failure
     */
    private void updateUnsavedChangesState(EditorState editorState) {
        boolean hasFailed = false;
        for (SaveResult saveResult : mSaveResults) {
            if (saveResult.mStatus == SaveResult.STATUS_FAILED) {
                hasFailed = true;
                break;
            }
        }
        if (!hasFailed && editorState.mHasUnsavedChanges) {
            editorState.mHasUnsavedChanges = false;
            mEditorState.onNext(editorState);
        }
    }

    /**
     * Save the image at the given index to the gallery in the configured
     * mode. The person mask is computed at the full resolution (never
     * serialized, always rebuilt). The remove mode saves a transparent PNG
     * only when the effective background spec is TYPE_NONE, an opaque
     * background (colour, gradient, photo, issue #36) saves a JPEG — a
     * failed background photo decode surfaces as the failed save status
     * through the catch below, never as a black image. Runs on a
     * background thread.
     */
    @SuppressLint("MissingPermission")
    private SaveResult saveImageTask(EditorState editorState, int index) {
        SaveResult saveResult = new SaveResult(index);
        try {
            Uri uri = Uri.parse(editorState.mUris.get(index));
            ImageEditState imageEditState = editorState.mImageEditStates.get(index);
            if (Boolean.FALSE.equals(imageEditState.getHasPerson())) {
                saveResult.mStatus = SaveResult.STATUS_NO_PERSON;
                return saveResult;
            }
            int mode = getImageMode(editorState, index);
            BackgroundSpec backgroundSpec = getBackgroundSpec(editorState, index);
            boolean idEnabled = mode == MODE_REMOVE_BACKGROUND
                    && isIdPhotoEnabled(editorState, index);
            boolean isPng = mode == MODE_REMOVE_BACKGROUND
                    && backgroundSpec.getType() == BackgroundSpec.TYPE_NONE
                    && !idEnabled;
            Bitmap fullBitmap = mImageHelper.decodeFullBitmap(uri);
            Bitmap resultBitmap = null;
            try {
                // the full resolution mask is rebuilt (the cached preview masks
                // are the wrong resolution), it is never worth caching
                PersonSegMask mask = mPersonSegEngine.computeMask(fullBitmap);
                try {
                    if (!mPersonSegEngine.hasPerson(mask)) {
                        saveResult.mStatus = SaveResult.STATUS_NO_PERSON;
                        return saveResult;
                    }
                    if (mode == MODE_REMOVE_BACKGROUND) {
                        // the ID mode is an opaque-background mode: the
                        // export substitutes the active preset's opaque
                        // default for a TYPE_NONE spec (never a black JPEG)
                        BackgroundSpec exportSpec = idEnabled
                                ? getIdPhotoExportSpec(editorState, index)
                                : backgroundSpec;
                        resultBitmap = exportSpec.getType()
                                == BackgroundSpec.TYPE_NONE
                                ? mPersonSegEngine.removeBackground(fullBitmap, mask)
                                : mPersonSegEngine.replaceBackground(fullBitmap,
                                mask, exportSpec);
                        if (idEnabled) {
                            // the ID export CROPS: the normalized crop rect
                            // at the exact 300-dpi pixel size of the active
                            // preset's mm dimensions
                            int[] sizeMm = resolveIdPhotoSizeMm(editorState, index);
                            float[] cropRect = getCropRect(editorState, index);
                            if (cropRect == null) {
                                // no usable landmarks ever: the default
                                // centered crop of the size's aspect
                                cropRect = IdPhotoGeometry.defaultCenteredCropRect(
                                        (float) sizeMm[0] / (float) sizeMm[1]);
                            }
                            Bitmap idPhoto = IdPhotoSheetWriter.buildIdPhotoBitmap(
                                    resultBitmap, cropRect, sizeMm[0], sizeMm[1]);
                            resultBitmap.recycle();
                            resultBitmap = idPhoto;
                            saveResult.mIdPhoto = true;
                        }
                    } else {
                        resultBitmap = mPersonSegEngine.blurBackground(fullBitmap,
                                mask, new BlurConfig(BlurConfig.SHAPE_ELLIPSE,
                                        getImageStrength(editorState, index),
                                        getImageStyle(editorState, index)), 1f);
                    }
                } finally {
                    mask.release();
                }
                String title = idEnabled
                        ? "idphoto_" + System.currentTimeMillis() + ".jpg"
                        : buildSavedImageTitle(index, isPng);
                String stringUrl = mMediaHelper.insertImage(resultBitmap, title, title,
                        idEnabled || !isPng ? Bitmap.CompressFormat.JPEG
                                : Bitmap.CompressFormat.PNG,
                        mSettingsSharedPreferences.getSaveQuality());
                if (stringUrl == null) {
                    saveResult.mStatus = SaveResult.STATUS_FAILED;
                } else {
                    saveResult.mStatus = SaveResult.STATUS_SAVED;
                }
            } finally {
                fullBitmap.recycle();
                if (resultBitmap != null) {
                    resultBitmap.recycle();
                }
            }
        } catch (Exception | OutOfMemoryError e) {
            mLogger.e(TAG, e.getMessage(), e);
            saveResult.mStatus = SaveResult.STATUS_FAILED;
        }
        return saveResult;
    }

    /**
     * @return the gallery file title of the saved image, the extension
     * follows the mode AND the effective background spec (transparent PNG
     * only for the remove mode over TYPE_NONE, JPEG otherwise) so the
     * media store stores the alpha channel with the matching mime
     */
    private String buildSavedImageTitle(int index, boolean isPng) {
        return "portrait_" + (index + 1) + "_" + System.currentTimeMillis()
                + (isPng ? ".png" : ".jpg");
    }

    private void showSaveSummary(Activity activity, int total) {
        StringBuilder message = new StringBuilder();
        int savedCount = 0;
        for (SaveResult saveResult : mSaveResults) {
            if (saveResult.mStatus == SaveResult.STATUS_SAVED) {
                savedCount++;
            }
        }
        message.append(activity.getString(R.string.saved_summary, savedCount, total));
        if (savedCount > 0) {
            message.append("\n").append(activity.getString(R.string.metadata_removed));
        }
        for (SaveResult saveResult : mSaveResults) {
            // the ID photo export notes the disclaimer line, only for a
            // SAVED export (a failed save has no artifact to disclaim)
            if (saveResult.mIdPhoto
                    && saveResult.mStatus == SaveResult.STATUS_SAVED) {
                message.append("\n").append(
                        activity.getString(R.string.id_photo_disclaimer));
                break;
            }
        }
        for (SaveResult saveResult : mSaveResults) {
            String imageLabel = activity.getString(R.string.image_number_, saveResult.mIndex + 1);
            if (saveResult.mStatus == SaveResult.STATUS_FAILED) {
                message.append("\n").append(activity.getString(R.string.failed_to_save_, imageLabel));
            } else if (saveResult.mStatus == SaveResult.STATUS_NO_PERSON) {
                message.append("\n").append(activity.getString(
                        R.string.no_person_detected_, imageLabel));
            }
        }
        new AlertDialog.Builder(activity)
                .setTitle(R.string.title_save_result)
                .setMessage(message.toString())
                .setPositiveButton(android.R.string.ok, (dialog, which) -> mNavigator.pop())
                .setCancelable(false)
                .show();
    }

    private void shareImage() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        EditorState editorState = mEditorState.getValue();
        ImageEditState imageEditState =
                editorState.mImageEditStates.get(editorState.mCurrentIndex);
        if (Boolean.FALSE.equals(imageEditState.getHasPerson())) {
            new AlertDialog.Builder(activity)
                    .setTitle(R.string.title_share_no_portrait)
                    .setMessage(R.string.msg_share_no_portrait)
                    .setPositiveButton(R.string.share, (dialog, which) ->
                            proceedShareImage(activity))
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        } else {
            proceedShareImage(activity);
        }
    }

    private void proceedShareImage(Activity activity) {
        EditorState editorState = mEditorState.getValue();
        int index = editorState.mCurrentIndex;
        boolean idEnabled = getImageMode(editorState, index) == MODE_REMOVE_BACKGROUND
                && isIdPhotoEnabled(editorState, index);
        boolean isPng = !idEnabled && isTransparentRemoveMode(editorState, index);
        mProgressDialog.show(false, 0, activity.getString(R.string.preparing_share),
                () -> onPipelineCancelRequested("shareImage"));
        mRxDisposer.add("shareImage", Single.fromCallable(() ->
                        buildShareFile(editorState, index))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((file, throwable) -> {
                    mProgressDialog.hide();
                    updateUndoRedoControls();
                    if (throwable != null) {
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        mLogger.i(TAG, activity.getString(R.string.share_failed));
                    } else {
                        mLastShareFile = file;
                        UiUtils.shareFile(activity, file,
                                activity.getString(R.string.share),
                                idEnabled ? "image/jpeg"
                                        : isPng ? "image/png" : "image/jpeg");
                    }
                }));
    }

    /**
     * @return true when the remove mode of the image at the given index
     * stays fully transparent (no opaque background spec set, issue #36),
     * i.e. the export format is the transparent PNG
     */
    private boolean isTransparentRemoveMode(EditorState editorState, int index) {
        return getImageMode(editorState, index) == MODE_REMOVE_BACKGROUND
                && getBackgroundSpec(editorState, index).getType()
                == BackgroundSpec.TYPE_NONE;
    }

    /**
     * Composite the currently displayed image at the full resolution and write
     * it to a temp file to be shared (JPEG in the blur mode, transparent PNG in
     * the remove mode over TYPE_NONE, JPEG over an opaque background — issue
     * #36). A no-person image shares the original. Runs on a background
     * thread.
     */
    private File buildShareFile(EditorState editorState, int index) {
        Uri uri = Uri.parse(editorState.mUris.get(index));
        ImageEditState imageEditState = editorState.mImageEditStates.get(index);
        int mode = getImageMode(editorState, index);
        BackgroundSpec backgroundSpec = getBackgroundSpec(editorState, index);
        boolean idEnabled = mode == MODE_REMOVE_BACKGROUND
                && isIdPhotoEnabled(editorState, index);
        boolean isPng = !idEnabled && mode == MODE_REMOVE_BACKGROUND
                && backgroundSpec.getType() == BackgroundSpec.TYPE_NONE;
        try {
            Bitmap fullBitmap = mImageHelper.decodeFullBitmap(uri);
            Bitmap resultBitmap = null;
            try {
                Bitmap bitmapToShare = fullBitmap;
                if (!Boolean.FALSE.equals(imageEditState.getHasPerson())) {
                    // the full resolution mask is rebuilt for every share
                    PersonSegMask mask = mPersonSegEngine.computeMask(fullBitmap);
                    try {
                        if (mPersonSegEngine.hasPerson(mask)) {
                            if (mode == MODE_REMOVE_BACKGROUND) {
                                // the ID mode is an opaque-background mode:
                                // the export substitutes the active preset's
                                // opaque default for a TYPE_NONE spec
                                BackgroundSpec exportSpec = idEnabled
                                        ? getIdPhotoExportSpec(editorState, index)
                                        : backgroundSpec;
                                resultBitmap = exportSpec.getType()
                                        == BackgroundSpec.TYPE_NONE
                                        ? mPersonSegEngine.removeBackground(fullBitmap, mask)
                                        : mPersonSegEngine.replaceBackground(fullBitmap,
                                        mask, exportSpec);
                                if (idEnabled) {
                                    // the ID share CROPS like the save path
                                    int[] sizeMm = resolveIdPhotoSizeMm(editorState, index);
                                    float[] cropRect = getCropRect(editorState, index);
                                    if (cropRect == null) {
                                        cropRect = IdPhotoGeometry.defaultCenteredCropRect(
                                                (float) sizeMm[0] / (float) sizeMm[1]);
                                    }
                                    Bitmap idPhoto = IdPhotoSheetWriter.buildIdPhotoBitmap(
                                            resultBitmap, cropRect, sizeMm[0], sizeMm[1]);
                                    resultBitmap.recycle();
                                    resultBitmap = idPhoto;
                                    isPng = false;
                                }
                            } else {
                                resultBitmap = mPersonSegEngine.blurBackground(fullBitmap,
                                        mask, new BlurConfig(BlurConfig.SHAPE_ELLIPSE,
                                                getImageStrength(editorState, index),
                                                getImageStyle(editorState, index)), 1f);
                            }
                            bitmapToShare = resultBitmap;
                        }
                    } finally {
                        mask.release();
                    }
                }
                File outFile = mImageHelper.createImageTempFile(
                        (idEnabled ? ID_PHOTO_SHARE_PREFIX : SHARE_FILE_PREFIX)
                                + System.currentTimeMillis()
                                + (isPng ? ".png" : ".jpg"), bitmapToShare,
                        isPng ? Bitmap.CompressFormat.PNG
                                : Bitmap.CompressFormat.JPEG,
                        mSettingsSharedPreferences.getSaveQuality());
                return outFile;
            } finally {
                fullBitmap.recycle();
                if (resultBitmap != null) {
                    resultBitmap.recycle();
                }
            }
        } catch (Exception | OutOfMemoryError e) {
            if (e instanceof PipelineCancelledException) {
                // a cancel is a silent abort, never a share failure: rethrow
                // it unwrapped so the error consumer recognizes it
                throw (PipelineCancelledException) e;
            }
            // RxJava rethrows fatal throwables (e.g. OutOfMemoryError) instead of
            // delivering them to the error consumer, wrap it into a runtime exception
            // so it is handled as a share failure
            throw new RuntimeException(e.getMessage(), e);
        }
    }
}
