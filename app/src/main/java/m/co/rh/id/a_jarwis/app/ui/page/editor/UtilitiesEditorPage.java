package m.co.rh.id.a_jarwis.app.ui.page.editor;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.text.format.Formatter;
import android.util.SparseArray;
import android.view.View;
import android.view.ViewGroup;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.AppCompatEditText;
import androidx.appcompat.widget.AppCompatImageButton;
import androidx.appcompat.widget.AppCompatImageView;
import androidx.appcompat.widget.AppCompatTextView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.slider.Slider;

import java.io.File;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import co.rh.id.lib.rx3_utils.subject.SerialBehaviorSubject;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import m.co.rh.id.a_jarwis.R;
import m.co.rh.id.a_jarwis.app.ui.component.CropOverlayView;
import m.co.rh.id.a_jarwis.app.ui.component.EditorProgressDialog;
import m.co.rh.id.a_jarwis.app.ui.component.UndoRedoStacks;
import m.co.rh.id.a_jarwis.app.ui.page.nav.param.UriList;
import m.co.rh.id.a_jarwis.base.provider.IStatefulViewProvider;
import m.co.rh.id.a_jarwis.base.provider.component.helper.FileHelper;
import m.co.rh.id.a_jarwis.base.provider.component.helper.ImageHelper;
import m.co.rh.id.a_jarwis.base.provider.component.helper.MediaHelper;
import m.co.rh.id.a_jarwis.base.rx.RxDisposer;
import m.co.rh.id.a_jarwis.base.ui.component.ZoomPanController;
import m.co.rh.id.a_jarwis.base.util.UiUtils;
import m.co.rh.id.a_jarwis.ml_engine.model.PipelineCancelledException;
import m.co.rh.id.a_jarwis.settings.provider.component.SettingsSharedPreferences;
import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.anavigator.NavRoute;
import m.co.rh.id.anavigator.StatefulView;
import m.co.rh.id.anavigator.annotation.NavInject;
import m.co.rh.id.anavigator.component.INavigator;
import m.co.rh.id.anavigator.component.NavBackPressResult;
import m.co.rh.id.anavigator.component.NavOnBackPressed;
import m.co.rh.id.anavigator.component.RequireComponent;
import m.co.rh.id.aprovider.Provider;

/**
 * Everyday image utilities editor (issue #42): compress (JPEG quality /
 * WebP), resize (pixels or percent), convert (JPEG/PNG/WebP), crop and
 * rotate/straighten, each working on one or several picked images with a
 * size preview before save. NO model is involved, the whole pipeline runs
 * on the in-box {@link android.graphics} encoders (the photo-filter
 * precedent) and every output goes through the shared save path
 * ({@link MediaHelper#insertImage}) with the correct extension.
 * <p>
 * The CANONICAL pipeline is
 * {@code decode (EXIF baked) -> crop -> rotate -> resize -> encode(format,
 * quality)} and it exists exactly once, as
 * {@link ImageHelper#applyEdits}: BOTH the preview (a downscaled decode)
 * and the save/share (a full decode) compose through it, so the preview
 * cannot diverge from the saved result. The crop rect is ALWAYS defined in
 * the UNROTATED source space (normalized 0..1); while the CROP op is
 * selected the preview shows the unrotated downscaled source with the
 * stored rect, so editing always matches the save-time space. The resize
 * targets apply to the cropped+rotated composite dimensions; in
 * width/height mode the other side derives from the composite's rounded
 * ratio in one computation (no independent rounding drift).
 * <p>
 * Output format and quality are GLOBAL save params (NOT part of the undo
 * history): AUTO resolves per image at save (JPEG source to JPEG, PNG
 * source to PNG keeping alpha, everything else incl. HEIC/AVIF/unknown to
 * JPEG; an alpha-carrying bitmap encoded as JPEG is pre-flattened onto an
 * opaque white canvas — a plain JPEG compress would yield a black
 * background). The REQUIRED size preview runs as a background measure pass
 * (per image: full decode, applyEdits, in-memory encode, byte count) that
 * is debounced after any param change, cached by the full parameter set,
 * memory-bounded to one full bitmap at a time and mutually excluded from
 * the save/share pipelines (the measure key is disposed when save/share
 * starts and re-scheduling is gated on the busy-guard). Sources larger
 * than {@link ImageHelper#MAX_DECODE_DIMENSION} are pre-checked with
 * {@link ImageHelper#decodeImageDimension} before the MEASURE pass's full
 * decode (the decode's 4096 cap is an OOM fallback only) and the "result
 * capped" note stays visible when the decode came back shrunk; the
 * save/share pipelines decode directly (they produce no note).
 * <p>
 * Per image there is an undo/redo stack of {@link UtilityImageEdit}
 * snapshots; crop apply-to-all, rotate apply-to-all and the resize commit
 * push ONE batch id across all per-image stacks so a single undo reverts
 * the whole bulk op (the QR censor editor precedent). Temp copies of the
 * picked content uris are made before any edit can commit so the editor
 * survives a process death.
 */
public class UtilitiesEditorPage extends StatefulView<Activity> implements RequireComponent<Provider>, NavOnBackPressed<Activity>, View.OnClickListener, ZoomPanController.CompareHost {

    private static final String TAG = "UtilitiesEditorPage";

    /**
     * Max dimension (longest side) of the decoded preview bitmap shown on the editor
     */
    private static final int PREVIEW_MAX_DIM = 1280;
    /**
     * File name prefix of the temp file created for sharing an edited image
     */
    private static final String SHARE_FILE_PREFIX = "utilities_share_";
    /**
     * File name prefix of the private cache copy of a picked image, created
     * once per image at preparation time because content uri grants are
     * ephemeral and do not survive a process restart
     */
    private static final String EDITOR_SOURCE_PREFIX = "utilities_editor_source_";
    /**
     * Gallery file title prefix of the saved images
     */
    private static final String SAVED_FILE_PREFIX = "utilities_";

    // RxDisposer keys, one per pipeline so a re-entry replaces (and
    // disposes) the stale in-flight run of that pipeline
    private static final String DISPOSABLE_PREPARATION = "utilities_startPreparation";
    private static final String DISPOSABLE_RENDER = "utilities_renderPreview";
    private static final String DISPOSABLE_MEASURE = "utilities_measureSizes";
    private static final String DISPOSABLE_SAVE = "utilities_saveImages";
    private static final String DISPOSABLE_SHARE = "utilities_shareImage";

    /**
     * Debounce of the background size measure pass: it re-measures after
     * ANY param change (crop/rotate/resize/format/quality) but only once
     * the changes settle
     */
    private static final long MEASURE_DEBOUNCE_MS = 400;
    /**
     * Max entries of the measure result cache keyed by the full parameter
     * set (image index, crop, rotation, resize, format, quality), an LRU
     * bound keeps the map itself tiny
     */
    private static final int MEASURE_CACHE_MAX_ENTRIES = 64;
    /**
     * Valid input range of the resize width/height value in pixels
     */
    private static final int RESIZE_VALUE_MIN = 1;
    private static final int RESIZE_VALUE_MAX = 10000;
    /**
     * Valid input range of the resize percent value in percent
     */
    private static final int RESIZE_PERCENT_MAX = 500;

    // transient op selection (NOT persisted: a restored page opens on Compress)
    private static final int OP_COMPRESS = 0;
    private static final int OP_RESIZE = 1;
    private static final int OP_CONVERT = 2;
    private static final int OP_CROP = 3;
    private static final int OP_ROTATE = 4;

    // transient aspect chip selection
    private static final int ASPECT_FREE = 0;
    private static final int ASPECT_SQUARE = 1;
    private static final int ASPECT_ORIGINAL = 2;

    /**
     * The WORKING display rect pushed to the crop overlay when the CROP op
     * is selected on an image whose state crop is null (never cropped):
     * DISPLAY ONLY, so the frame and the resize handles exist to grab —
     * the state keeps null (no undo entry, no unsaved flag, measure
     * unaffected) until a real commit arrives. Shared constant: the
     * overlay clones every pushed rect and never mutates the array.
     */
    private static final float[] FULL_RECT = {0f, 0f, 1f, 1f};
    /**
     * Epsilon of the no-op-commit guard: a committed rect within this
     * distance of the full frame on every edge cannot change a single
     * saved pixel (a stray tap or handle jitter on the working full rect)
     */
    private static final float FULL_RECT_EPSILON = 0.002f;

    // GLOBAL output formats (persisted as ints in the editor state)
    private static final int FORMAT_AUTO = 0;
    private static final int FORMAT_JPEG = 1;
    private static final int FORMAT_PNG = 2;
    private static final int FORMAT_WEBP = 3;

    /**
     * Serializable editor state of this page,
     * only holds serializable fields (strings, boxed types, primitive
     * arrays), so it survives the navigator snapshot, never hold
     * Uri/Bitmap here
     */
    private static class EditorState implements Serializable {
        private static final long serialVersionUID = 1L;

        private ArrayList<String> mUris;
        private int mCurrentIndex;
        /**
         * Per-image edits (crop rect, rotation, resize spec), aligned with mUris
         */
        private ArrayList<UtilityImageEdit> mEdits;
        private boolean mHasUnsavedChanges;
        /**
         * GLOBAL output format of the whole batch (NOT in the undo
         * history), one of the {@code FORMAT_*} constants of the page
         */
        private int mOutputFormat;
        /**
         * GLOBAL compress quality 1..100 of the whole batch (NOT in the
         * undo history), seeded from the save-quality setting on first open
         */
        private int mQuality;
        /**
         * Per-image undo/redo stacks (one holder per image, aligned with
         * mEdits), persisted so undo/redo survives a process death. Every
         * entry is the deep-copied PRIOR snapshot of one image tagged with
         * the batch id of the committed edit: a single edit pushes a
         * one-image batch, a bulk op pushes the SAME id to EVERY affected
         * image's stack so one undo reverts the whole bulk op
         */
        private ArrayList<UndoRedoStacks<ImageEditEntry>> mUndoRedoStacks;
        /**
         * Monotonic batch id counter of the pushed entries, every committed
         * edit allocates a fresh id so the coordinated undo/redo pop can
         * match a bulk op's sibling entries unambiguously
         */
        private int mNextBatchId;

        private void readObject(ObjectInputStream in) throws IOException,
                ClassNotFoundException {
            in.defaultReadObject();
            // BOTH a field initializer at the declaration AND this guard are
            // required (Java deserialization runs no initializer), and the
            // guard must PAD the list to the image count — a shorter list
            // (legacy/partial snapshot) would IndexOutOfBounds on the first
            // undo/redo instead (the FaceEditorPage precedent)
            int imageCount = mEdits == null ? 0 : mEdits.size();
            if (mUndoRedoStacks == null) {
                mUndoRedoStacks = new ArrayList<>();
            }
            while (mUndoRedoStacks.size() < imageCount) {
                mUndoRedoStacks.add(new UndoRedoStacks<>());
            }
        }
    }

    /**
     * Edit state of a single image in the batch
     */
    private static class UtilityImageEdit implements Serializable {
        private static final long serialVersionUID = 1L;

        /**
         * Crop rect normalized 0..1 {left, top, right, bottom} in the
         * UNROTATED source space (the decoded bitmap space, the EXIF
         * orientation is already baked in), null means no crop
         */
        private float[] mCropRect;
        /**
         * User rotation applied after the crop, one of 0/90/180/270 (degrees, clockwise)
         */
        private int mRotation;
        /**
         * Resize spec applied after the rotation, null means no resize
         */
        private ResizeSpec mResizeSpec;

        /**
         * @return a deep copy of this edit state (the snapshot pushed onto
         * the undo/redo stacks)
         */
        private UtilityImageEdit snapshot() {
            UtilityImageEdit snapshot = new UtilityImageEdit();
            snapshot.mCropRect = mCropRect == null ? null : mCropRect.clone();
            snapshot.mRotation = mRotation;
            snapshot.mResizeSpec = mResizeSpec == null ? null : mResizeSpec.copy();
            return snapshot;
        }
    }

    /**
     * Resize modes of {@link ResizeSpec}
     */
    private enum ResizeMode {
        WIDTH,
        HEIGHT,
        PERCENT
    }

    /**
     * Resize spec of an image: the target is computed against the
     * cropped+rotated composite dimensions — in width/height mode the
     * other side derives from the composite's rounded ratio in one
     * computation, in percent mode both sides scale by the same factor
     */
    private static class ResizeSpec implements Serializable {
        private static final long serialVersionUID = 1L;

        private final ResizeMode mMode;
        private final int mValue;

        private ResizeSpec(ResizeMode mode, int value) {
            mMode = mode;
            mValue = value;
        }

        private ResizeMode getMode() {
            return mMode;
        }

        private int getValue() {
            return mValue;
        }

        private ResizeSpec copy() {
            return new ResizeSpec(mMode, mValue);
        }
    }

    /**
     * One undo/redo entry of a single image: the deep-copied snapshot of
     * the image's whole edit state plus the batch id of the committed edit
     * (the id groups a bulk op's sibling entries across the per-image
     * stacks so a single undo reverts the whole bulk op)
     */
    private static class ImageEditEntry implements Serializable {
        private static final long serialVersionUID = 1L;

        private final int mBatchId;
        private final UtilityImageEdit mSnapshot;

        private ImageEditEntry(int batchId, UtilityImageEdit snapshot) {
            mBatchId = batchId;
            mSnapshot = snapshot;
        }
    }

    /**
     * Result of the preview render pipeline: the composited bitmap shown
     * on the editor and the UNEDITED downscaled preview kept as the
     * hold-to-compare source, never serialized
     */
    private static class RenderedPreview {
        private final int mImageIndex;
        private final String mRenderKey;
        /**
         * The op the preview was rendered for (captured at schedule time)
         */
        private final int mOp;
        /**
         * The bitmap to display (the composite, or the raw preview itself
         * while the CROP op is selected — the crop edits the unrotated
         * source space), the raw preview may be the SAME instance
         */
        private final Bitmap mComposite;
        /**
         * The unedited downscaled preview, the hold-to-compare source
         * (same instance as the composite while the CROP op is selected)
         */
        private final Bitmap mRawPreview;

        private RenderedPreview(int imageIndex, String renderKey,
                                Bitmap composite, Bitmap rawPreview, int op) {
            mImageIndex = imageIndex;
            mRenderKey = renderKey;
            mOp = op;
            mComposite = composite;
            mRawPreview = rawPreview;
        }
    }

    /**
     * Result of the background size measure pass for one image (the
     * REQUIRED size preview), never serialized
     */
    private static class MeasureResult {
        private final int mImageIndex;
        private final String mMeasureKey;
        private final boolean mFailed;
        private final long mBytes;
        private final int mWidth;
        private final int mHeight;
        /**
         * The resolved CONCRETE output format of the measurement (an AUTO
         * selection resolved per image from the source mime)
         */
        private final int mFormatOrdinal;
        /**
         * Source dimension read by the oversize pre-check
         * ({@link ImageHelper#decodeImageDimension}), the resize panel's
         * live result text computes from it
         */
        private final int mSourceWidth;
        private final int mSourceHeight;
        /**
         * The source longest side exceeded {@link ImageHelper#MAX_DECODE_DIMENSION}
         */
        private final boolean mOversizeSource;
        /**
         * The full decode came back smaller than the source dimension (the
         * OOM fallback cap engaged), the note stays visible then
         */
        private final boolean mCapped;

        private MeasureResult(int imageIndex, String measureKey, boolean failed,
                              long bytes, int width, int height, int formatOrdinal,
                              int sourceWidth, int sourceHeight,
                              boolean oversizeSource, boolean capped) {
            mImageIndex = imageIndex;
            mMeasureKey = measureKey;
            mFailed = failed;
            mBytes = bytes;
            mWidth = width;
            mHeight = height;
            mFormatOrdinal = formatOrdinal;
            mSourceWidth = sourceWidth;
            mSourceHeight = sourceHeight;
            mOversizeSource = oversizeSource;
            mCapped = capped;
        }
    }

    /**
     * Save result of a single image, used while the save pipeline is running
     */
    private static class SaveResult {
        private static final int STATUS_SAVED = 1;
        private static final int STATUS_FAILED = 2;

        private final int mIndex;
        private int mStatus;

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
    private transient FileHelper mFileHelper;
    private transient ImageHelper mImageHelper;
    private transient MediaHelper mMediaHelper;
    private transient SettingsSharedPreferences mSettingsSharedPreferences;
    /**
     * Content resolver of the editor activity, captured on the main thread
     * in createView so the background tasks never touch the navigator
     */
    private transient ContentResolver mContentResolver;

    // view
    private transient AppCompatImageView mImageView;
    /**
     * Pinch-zoom/pan/double-tap/hold-to-compare controller of the preview
     * image view, transient only (never part of the navigator snapshot)
     */
    private transient ZoomPanController mZoomPanController;
    /**
     * Freeform crop overlay, active (visible) only while the CROP op is
     * selected — a transient view, the committed crop lives in the
     * serializable page state
     */
    private transient CropOverlayView mCropOverlay;
    private transient View mContainerPager;
    private transient AppCompatTextView mTextImagePager;
    private transient AppCompatImageButton mButtonPrevImage;
    private transient AppCompatImageButton mButtonNextImage;
    private transient AppCompatTextView mTextSizeEstimate;
    private transient AppCompatTextView mTextResultDims;
    private transient AppCompatTextView mTextOversize;
    private transient View mTileOpCompress;
    private transient View mTileOpResize;
    private transient View mTileOpConvert;
    private transient View mTileOpCrop;
    private transient View mTileOpRotate;
    private transient View mPanelCompress;
    private transient View mPanelResize;
    private transient View mPanelConvert;
    private transient View mPanelCrop;
    private transient View mPanelRotate;
    private transient Slider mSliderCompressQuality;
    private transient AppCompatTextView mTextFormatLabel;
    private transient RadioGroup mRadioGroupResizeMode;
    private transient RadioButton mRadioResizeWidth;
    private transient RadioButton mRadioResizeHeight;
    private transient RadioButton mRadioResizePercent;
    private transient AppCompatEditText mEditResizeValue;
    private transient AppCompatTextView mTextResizeResult;
    private transient MaterialButton mButtonApplyResize;
    private transient RadioGroup mRadioGroupConvertFormat;
    private transient RadioButton mRadioFormatJpeg;
    private transient RadioButton mRadioFormatPng;
    private transient RadioButton mRadioFormatWebp;
    private transient Slider mSliderConvertQuality;
    private transient MaterialButton mButtonAspectFree;
    private transient MaterialButton mButtonAspectSquare;
    private transient MaterialButton mButtonAspectOriginal;
    private transient MaterialButton mButtonCropReset;
    private transient MaterialButton mButtonCropApplyAll;
    private transient MaterialButton mButtonRotateLeft;
    private transient MaterialButton mButtonRotateRight;
    private transient MaterialCheckBox mCheckRotateApplyAll;
    private transient MaterialButton mButtonUndo;
    private transient MaterialButton mButtonRedo;
    /**
     * Busy-guard progress dialog of the editor pipelines (see
     * {@link EditorProgressDialog}), its isWorking is the gate every
     * pipeline relies on
     */
    private transient EditorProgressDialog mProgressDialog;

    // runtime
    /**
     * Currently selected op (transient UI state), one of the {@code OP_*} constants
     */
    private transient int mCurrentOp;
    /**
     * Currently selected aspect chip of the crop panel (transient), one of
     * the {@code ASPECT_*} constants
     */
    private transient int mSelectedAspect;
    /**
     * The composited bitmap currently shown on mImageView
     */
    private transient Bitmap mDisplayBitmap;
    /**
     * The UNEDITED downscaled preview of the currently displayed image,
     * the hold-to-compare source. Recycled when replaced, never serialized.
     */
    private transient Bitmap mComparePreview;
    /**
     * Render key of the bitmap currently shown (identical key = the cache
     * is current, no re-render)
     */
    private transient String mDisplayKey;
    /**
     * Render key of an in-flight render pipeline, a state emission with the
     * same key never stacks a second render
     */
    private transient String mPendingRenderKey;
    /**
     * Measure results per image (null entry = not measured yet), written on
     * the main thread by the measure deliveries
     */
    private transient ArrayList<MeasureResult> mMeasureResults;
    /**
     * LRU cache of measure results keyed by the full parameter set (image
     * index, crop, rotation, resize, format, quality), so an unchanged
     * param re-schedule never re-decodes
     */
    private transient LinkedHashMap<String, MeasureResult> mMeasureCache;
    /**
     * Source dimensions per image index read by the measure pre-check
     * (also feeds the resize panel's live result text)
     */
    private transient SparseArray<int[]> mFullDims;
    private transient boolean mIsPreparing;
    private transient int mPreparationProgressCount;
    private transient ArrayList<SaveResult> mSaveResults;
    private transient File mLastShareFile;
    /**
     * Private cache copies of the picked images created by this session,
     * never serialized. Deleted on dispose, a process death leaves them in
     * place so the restored snapshot can still read them (stale leftovers
     * are purged by age in a later session)
     */
    private transient ArrayList<File> mSessionSourceFiles;
    /**
     * Guard flag while the op panels reflect the state programmatically,
     * so the update does not feed back into the change handlers
     */
    private transient boolean mIsUpdatingControls;
    /**
     * Debounce handler of the background size measure pass (main looper)
     */
    private transient Handler mDebounceHandler;
    private transient Runnable mMeasureRunnable;

    public UtilitiesEditorPage() {
        mEditorState = new SerialBehaviorSubject<>();
        mSessionSourceFiles = new ArrayList<>();
        mCurrentOp = OP_COMPRESS;
        mSelectedAspect = ASPECT_FREE;
    }

    @Override
    public void provideComponent(Provider provider) {
        mSvProvider = provider.get(IStatefulViewProvider.class);
        mLogger = mSvProvider.get(ILogger.class);
        mExecutorService = mSvProvider.get(ExecutorService.class);
        mRxDisposer = mSvProvider.get(RxDisposer.class);
        mFileHelper = mSvProvider.get(FileHelper.class);
        mImageHelper = mSvProvider.get(ImageHelper.class);
        mMediaHelper = mSvProvider.get(MediaHelper.class);
        mSettingsSharedPreferences = mSvProvider.get(SettingsSharedPreferences.class);
        // session-level runtime collections (not persisted), re-initialized
        // here because Java deserialization does not run the constructor
        mSessionSourceFiles = new ArrayList<>();
        mMeasureResults = new ArrayList<>();
        mMeasureCache = new LinkedHashMap<String, MeasureResult>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(
                    Map.Entry<String, MeasureResult> eldest) {
                return size() > MEASURE_CACHE_MAX_ENTRIES;
            }
        };
        mFullDims = new SparseArray<>();
        mDebounceHandler = new Handler(Looper.getMainLooper());
        mMeasureRunnable = this::runMeasurePass;
        mCurrentOp = OP_COMPRESS;
        mSelectedAspect = ASPECT_FREE;
    }

    // ClickableViewAccessibility is suppressed because the zoom controller
    // calls performClick when a tap is handled
    @SuppressLint("ClickableViewAccessibility")
    @Override
    protected View createView(Activity activity, ViewGroup container) {
        View rootView = activity.getLayoutInflater()
                .inflate(R.layout.page_image_utilities, container, false);
        mContentResolver = activity.getContentResolver();
        // the busy-guard progress dialog component is created before the
        // first pipeline can start (the preparation below shows it)
        mProgressDialog = new EditorProgressDialog(activity, R.string.title_image_utilities);
        MaterialToolbar toolbar = rootView.findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> {
            NavBackPressResult result = handleBack();
            if (result != null && result.shouldPop()) {
                mNavigator.pop();
            }
        });
        mImageView = rootView.findViewById(R.id.imageView);
        // pinch-zoom/pan navigation with the hold-to-compare peek of the
        // unedited preview, the controller switches the image view to the
        // MATRIX scale type and computes the fit itself
        mZoomPanController = new ZoomPanController(mImageView);
        mZoomPanController.setCompareHost(this);
        mZoomPanController.setOnMatrixChangeListener(matrix -> pushOverlayMatrix());
        mImageView.setOnTouchListener((v, event) -> mZoomPanController.onTouch(event));
        // the crop overlay maps touches and draws through the image view's
        // display matrix, every view geometry change (rotation, split
        // screen, first layout) invalidates that matrix and must re-push it
        mImageView.addOnLayoutChangeListener(
                (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                        pushOverlayMatrix());
        mImageView.setContentDescription(activity.getString(R.string.editor_hold_to_compare));
        mCropOverlay = rootView.findViewById(R.id.crop_overlay);
        mCropOverlay.setOnCropCommittedListener(this::onCropCommitted);
        mCropOverlay.setOnNavigationForwardListener(event ->
                mZoomPanController != null && mZoomPanController.onTouch(event));
        mCropOverlay.setOnCompareHoldListener(new CropOverlayView.OnCompareHoldListener() {
            @Override
            public void onCompareHoldStart() {
                peekOriginal();
            }

            @Override
            public void onCompareHoldEnd() {
                endPeek();
            }
        });
        mCropOverlay.setBusyGuard(() -> mProgressDialog != null && mProgressDialog.isWorking());
        mContainerPager = rootView.findViewById(R.id.container_pager);
        mTextImagePager = rootView.findViewById(R.id.text_image_pager);
        mButtonPrevImage = rootView.findViewById(R.id.button_prev_image);
        mButtonPrevImage.setOnClickListener(this);
        mButtonNextImage = rootView.findViewById(R.id.button_next_image);
        mButtonNextImage.setOnClickListener(this);
        mTextSizeEstimate = rootView.findViewById(R.id.text_size_estimate);
        mTextResultDims = rootView.findViewById(R.id.text_result_dims);
        mTextOversize = rootView.findViewById(R.id.text_oversize);
        mTileOpCompress = rootView.findViewById(R.id.button_op_compress);
        mTileOpResize = rootView.findViewById(R.id.button_op_resize);
        mTileOpConvert = rootView.findViewById(R.id.button_op_convert);
        mTileOpCrop = rootView.findViewById(R.id.button_op_crop);
        mTileOpRotate = rootView.findViewById(R.id.button_op_rotate);
        mTileOpCompress.setOnClickListener(this);
        mTileOpResize.setOnClickListener(this);
        mTileOpConvert.setOnClickListener(this);
        mTileOpCrop.setOnClickListener(this);
        mTileOpRotate.setOnClickListener(this);
        mPanelCompress = rootView.findViewById(R.id.panel_compress);
        mPanelResize = rootView.findViewById(R.id.panel_resize);
        mPanelConvert = rootView.findViewById(R.id.panel_convert);
        mPanelCrop = rootView.findViewById(R.id.panel_crop);
        mPanelRotate = rootView.findViewById(R.id.panel_rotate);
        mSliderCompressQuality = rootView.findViewById(R.id.slider_compress_quality);
        mSliderCompressQuality.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override
            public void onStartTrackingTouch(Slider slider) {
                // nothing to track, the quality is applied on stop tracking
                // so the measure pass runs once per adjustment
            }

            @Override
            public void onStopTrackingTouch(Slider slider) {
                changeQuality(Math.round(slider.getValue()));
            }
        });
        mTextFormatLabel = rootView.findViewById(R.id.text_format_label);
        mRadioGroupResizeMode = rootView.findViewById(R.id.radio_group_resize_mode);
        mRadioResizeWidth = rootView.findViewById(R.id.radio_resize_width);
        mRadioResizeHeight = rootView.findViewById(R.id.radio_resize_height);
        mRadioResizePercent = rootView.findViewById(R.id.radio_resize_percent);
        mEditResizeValue = rootView.findViewById(R.id.edit_resize_value);
        mTextResizeResult = rootView.findViewById(R.id.text_resize_result);
        mButtonApplyResize = rootView.findViewById(R.id.button_apply_resize);
        mButtonApplyResize.setOnClickListener(this);
        mRadioGroupResizeMode.setOnCheckedChangeListener((group, checkedId) -> {
            if (!mIsUpdatingControls) {
                updateResizeResultText();
            }
        });
        mEditResizeValue.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                // not needed, the result text only recomputes after the change
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                // not needed, the result text only recomputes after the change
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                updateResizeResultText();
            }
        });
        mRadioGroupConvertFormat = rootView.findViewById(R.id.radio_group_convert_format);
        mRadioFormatJpeg = rootView.findViewById(R.id.radio_format_jpeg);
        mRadioFormatPng = rootView.findViewById(R.id.radio_format_png);
        mRadioFormatWebp = rootView.findViewById(R.id.radio_format_webp);
        mRadioGroupConvertFormat.setOnCheckedChangeListener((group, checkedId) -> {
            if (!mIsUpdatingControls) {
                changeOutputFormat(checkedIdToFormat(checkedId));
            }
        });
        mSliderConvertQuality = rootView.findViewById(R.id.slider_convert_quality);
        mSliderConvertQuality.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override
            public void onStartTrackingTouch(Slider slider) {
                // nothing to track, the quality is applied on stop tracking
            }

            @Override
            public void onStopTrackingTouch(Slider slider) {
                changeQuality(Math.round(slider.getValue()));
            }
        });
        mButtonAspectFree = rootView.findViewById(R.id.button_aspect_free);
        mButtonAspectSquare = rootView.findViewById(R.id.button_aspect_square);
        mButtonAspectOriginal = rootView.findViewById(R.id.button_aspect_original);
        applyOpSelectionTint(mButtonAspectFree);
        applyOpSelectionTint(mButtonAspectSquare);
        applyOpSelectionTint(mButtonAspectOriginal);
        // Free is the initial selection, the tint's selected state must be
        // synced at creation (the chips otherwise never re-render until
        // the first tap)
        syncAspectSelectionViews();
        mButtonAspectFree.setOnClickListener(this);
        mButtonAspectSquare.setOnClickListener(this);
        mButtonAspectOriginal.setOnClickListener(this);
        mButtonCropReset = rootView.findViewById(R.id.button_crop_reset);
        mButtonCropReset.setOnClickListener(this);
        mButtonCropApplyAll = rootView.findViewById(R.id.button_crop_apply_all);
        mButtonCropApplyAll.setOnClickListener(this);
        mButtonRotateLeft = rootView.findViewById(R.id.button_rotate_left);
        mButtonRotateLeft.setOnClickListener(this);
        mButtonRotateRight = rootView.findViewById(R.id.button_rotate_right);
        mButtonRotateRight.setOnClickListener(this);
        mCheckRotateApplyAll = rootView.findViewById(R.id.check_rotate_apply_all);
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
            // first open, parse the picked image uris (this seeds the global
            // quality from the save setting and starts the first render
            // through the state emission)
            mEditorState.onNext(parseRouteArgs());
        }
        EditorState editorState = mEditorState.getValue();
        // copy every picked content uri to a private cache file BEFORE any
        // edit can commit (process-death restore + stable mime detection),
        // on restore the uris are already file uris and this is a no-op
        startPreparation(editorState);
        if (!mIsPreparing) {
            displayCurrentImage(editorState);
            updateCropOverlay(editorState);
        }
        updateOpControls(editorState);
        updateUndoRedoControls();
        // best effort purge of the temp files left over by previous
        // sessions: only files older than the cutoff are deleted AND the
        // live session's own files (the source copies of a restored
        // session) are excluded — a restored session keeps the temp files
        // its snapshot points to even when they are older than the cutoff
        Set<String> protectedPaths = collectProtectedPaths(editorState);
        mRxDisposer.add("createView_purgeTempFiles", Single.fromCallable(() -> {
                    long maxAgeMillis = TimeUnit.HOURS.toMillis(1);
                    mFileHelper.deleteTempFiles(EDITOR_SOURCE_PREFIX, maxAgeMillis, protectedPaths);
                    mFileHelper.deleteTempFiles(SHARE_FILE_PREFIX, maxAgeMillis, protectedPaths);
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
        for (String uri : editorState.mUris) {
            if (uri == null) {
                continue;
            }
            Uri parsed = Uri.parse(uri);
            if ("file".equals(parsed.getScheme())) {
                protectedPaths.add(parsed.getPath());
            }
        }
        return protectedPaths;
    }

    @Override
    public void dispose(Activity activity) {
        super.dispose(activity);
        if (mDebounceHandler != null) {
            mDebounceHandler.removeCallbacks(mMeasureRunnable);
            mDebounceHandler = null;
        }
        mMeasureRunnable = null;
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
        if (mComparePreview != null && mComparePreview != mDisplayBitmap) {
            mComparePreview.recycle();
        }
        mComparePreview = null;
        if (mDisplayBitmap != null) {
            mDisplayBitmap.recycle();
            mDisplayBitmap = null;
        }
        mDisplayKey = null;
        mPendingRenderKey = null;
        if (mLastShareFile != null) {
            mLastShareFile.delete();
            mLastShareFile = null;
        }
        if (mSessionSourceFiles != null) {
            // best effort deletion of the source copies owned by this session,
            // nothing reads them once the editor page is popped. The list is kept
            // (cleared only) so a straggling preparation emission can never NPE
            for (File sourceFile : mSessionSourceFiles) {
                sourceFile.delete();
            }
            mSessionSourceFiles.clear();
        }
        if (mMeasureResults != null) {
            mMeasureResults.clear();
            mMeasureResults = null;
        }
        if (mMeasureCache != null) {
            mMeasureCache.clear();
            mMeasureCache = null;
        }
        if (mFullDims != null) {
            mFullDims.clear();
            mFullDims = null;
        }
        mCropOverlay = null;
        mImageView = null;
        mContainerPager = null;
        mTextImagePager = null;
        mButtonPrevImage = null;
        mButtonNextImage = null;
        mTextSizeEstimate = null;
        mTextResultDims = null;
        mTextOversize = null;
        mTileOpCompress = null;
        mTileOpResize = null;
        mTileOpConvert = null;
        mTileOpCrop = null;
        mTileOpRotate = null;
        mPanelCompress = null;
        mPanelResize = null;
        mPanelConvert = null;
        mPanelCrop = null;
        mPanelRotate = null;
        mSliderCompressQuality = null;
        mTextFormatLabel = null;
        mRadioGroupResizeMode = null;
        mRadioResizeWidth = null;
        mRadioResizeHeight = null;
        mRadioResizePercent = null;
        mEditResizeValue = null;
        mTextResizeResult = null;
        mButtonApplyResize = null;
        mRadioGroupConvertFormat = null;
        mRadioFormatJpeg = null;
        mRadioFormatPng = null;
        mRadioFormatWebp = null;
        mSliderConvertQuality = null;
        mButtonAspectFree = null;
        mButtonAspectSquare = null;
        mButtonAspectOriginal = null;
        mButtonCropReset = null;
        mButtonCropApplyAll = null;
        mButtonRotateLeft = null;
        mButtonRotateRight = null;
        mCheckRotateApplyAll = null;
        mButtonUndo = null;
        mButtonRedo = null;
        mContentResolver = null;
        if (mSvProvider != null) {
            mSvProvider.dispose();
            mSvProvider = null;
        }
        mLogger = null;
        mExecutorService = null;
        mRxDisposer = null;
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
        } else if (id == R.id.button_op_compress) {
            selectOp(OP_COMPRESS);
        } else if (id == R.id.button_op_resize) {
            selectOp(OP_RESIZE);
        } else if (id == R.id.button_op_convert) {
            selectOp(OP_CONVERT);
        } else if (id == R.id.button_op_crop) {
            selectOp(OP_CROP);
        } else if (id == R.id.button_op_rotate) {
            selectOp(OP_ROTATE);
        } else if (id == R.id.button_aspect_free) {
            selectAspect(ASPECT_FREE);
        } else if (id == R.id.button_aspect_square) {
            selectAspect(ASPECT_SQUARE);
        } else if (id == R.id.button_aspect_original) {
            selectAspect(ASPECT_ORIGINAL);
        } else if (id == R.id.button_crop_reset) {
            resetCrop();
        } else if (id == R.id.button_crop_apply_all) {
            applyCropToAll();
        } else if (id == R.id.button_rotate_left) {
            rotateImages(270);
        } else if (id == R.id.button_rotate_right) {
            rotateImages(90);
        } else if (id == R.id.button_apply_resize) {
            applyResizeToAll();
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
        peekOriginal();
    }

    @Override
    public void onCompareEnd() {
        endPeek();
    }

    /**
     * Hold-to-compare peek: swap the UNEDITED downscaled preview in (the
     * controller derives the display matrix from its own fit while
     * preserving the current zoom) and hide the crop overlay for the peek
     */
    private void peekOriginal() {
        if (mCropOverlay != null) {
            mCropOverlay.setHidden(true);
        }
        if (mZoomPanController != null && mComparePreview != null) {
            mZoomPanController.startCompare(mComparePreview);
        }
    }

    /**
     * The peek reverts to the edited display, the crop overlay restores
     * through the shared {@link #updateCropOverlay} (visibility, working
     * rect and a fresh matrix push for the ended compare)
     */
    private void endPeek() {
        if (mZoomPanController != null) {
            mZoomPanController.endCompare();
        }
        updateCropOverlay(mEditorState.getValue());
    }

    @Override
    public NavBackPressResult onBackPressed(View currentView, Activity activity, INavigator navigator) {
        return handleBack();
    }

    private EditorState parseRouteArgs() {
        EditorState editorState = new EditorState();
        editorState.mUris = new ArrayList<>();
        editorState.mEdits = new ArrayList<>();
        editorState.mUndoRedoStacks = new ArrayList<>();
        editorState.mOutputFormat = FORMAT_AUTO;
        // the page quality is a page param SEEDED from the save setting
        // (the user can override it per session on the Compress/Convert panels)
        editorState.mQuality = mSettingsSharedPreferences.getSaveQuality();
        if (mNavRoute != null && mNavRoute.getRouteArgs() instanceof UriList) {
            editorState.mUris.addAll(((UriList) mNavRoute.getRouteArgs()).getUris());
        }
        for (int i = 0; i < editorState.mUris.size(); i++) {
            editorState.mEdits.add(new UtilityImageEdit());
            editorState.mUndoRedoStacks.add(new UndoRedoStacks<>());
        }
        return editorState;
    }

    private void onEditorStateChanged(EditorState editorState) {
        Activity activity = mNavigator.getActivity();
        updatePager(activity, editorState);
        updateOpControls(editorState);
        updateUndoRedoControls();
        // every state change (crop/rotate/resize commits, format/quality,
        // image switch) re-schedules the debounced size measure; the keyed
        // cache makes an unchanged param set a no-op
        scheduleSizeMeasure();
        if (mIsPreparing) {
            // the preparation pipeline shows the progress dialog and the
            // image is displayed when it finishes
            return;
        }
        displayCurrentImage(editorState);
        updateCropOverlay(editorState);
        updateSizeInfo();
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
        mEditorState.onNext(editorState);
    }

    /**
     * Select one of the five ops (Compress/Resize/Convert/Crop/Rotate): the
     * op row highlights it, the matching parameter panel shows and the
     * CROP op swaps the preview to the UNROTATED downscaled source with the
     * crop overlay (editing always matches the save-time space)
     */
    private void selectOp(int op) {
        if (mProgressDialog.isWorking() || mCurrentOp == op) {
            return;
        }
        mCurrentOp = op;
        EditorState editorState = mEditorState.getValue();
        updateOpSelectionViews();
        if (editorState != null) {
            // the render key contains the op (the CROP op displays the raw
            // source), so the display re-renders through the emission path
            mEditorState.onNext(editorState);
        }
    }

    /**
     * Copy every picked content uri to a private cache file (content uri
     * grants are ephemeral and die with the process), the state uri is
     * rewritten with the copy BEFORE any edit can commit. A restored
     * session reads file uris only and this pipeline does not start.
     */
    private void startPreparation(EditorState editorState) {
        ArrayList<Integer> pendingIndexes = new ArrayList<>();
        for (int i = 0; i < editorState.mUris.size(); i++) {
            Uri sourceUri = Uri.parse(editorState.mUris.get(i));
            if (!"file".equals(sourceUri.getScheme())) {
                pendingIndexes.add(i);
            }
        }
        if (pendingIndexes.isEmpty()) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        int total = pendingIndexes.size();
        mIsPreparing = true;
        mPreparationProgressCount = 0;
        // the preparation is a checkpoint-less copy pipeline, the dialog
        // cancel DISPOSES it (the in-flight task's delivery is cut)
        mProgressDialog.show(true, total,
                activity.getString(R.string.loading_images_progress,
                        mPreparationProgressCount, total),
                () -> onPipelineCancelRequested(DISPOSABLE_PREPARATION));
        mRxDisposer.add(DISPOSABLE_PREPARATION, Flowable.fromIterable(pendingIndexes)
                .subscribeOn(Schedulers.from(mExecutorService))
                .map(index -> prepareImageTask(editorState, index))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        preparedImage -> {
                            onImagePrepared(editorState, preparedImage);
                            mPreparationProgressCount++;
                            mProgressDialog.update(mPreparationProgressCount, total,
                                    activity.getString(R.string.loading_images_progress,
                                            mPreparationProgressCount, total));
                        },
                        throwable -> {
                            mIsPreparing = false;
                            mProgressDialog.hide();
                            updateUndoRedoControls();
                            // a catastrophic scheduler error must not leave a blank
                            // editor, the remaining images keep their states untouched
                            displayCurrentImage(mEditorState.getValue());
                            updateCropOverlay(mEditorState.getValue());
                            mLogger.e(TAG, throwable.getMessage(), throwable);
                        },
                        () -> {
                            mIsPreparing = false;
                            mProgressDialog.hide();
                            displayCurrentImage(mEditorState.getValue());
                            updateCropOverlay(mEditorState.getValue());
                            updateUndoRedoControls();
                        }
                ));
    }

    /**
     * Prepare the source of the image at the given index: re-adopt this
     * session's own earlier temp copy when one exists (the restore rescue,
     * see {@link #sourceTempBaseName}), else copy the source to a private
     * cache temp file. The result is delivered on the main thread right
     * after this single image finished, where the state uri is rewritten
     * BEFORE the first preview renders. Runs on a background thread.
     */
    private PreparedCopy prepareImageTask(EditorState editorState, int index) {
        PreparedCopy preparedCopy = new PreparedCopy(index);
        Uri sourceUri = Uri.parse(editorState.mUris.get(index));
        String baseName = sourceTempBaseName(index, editorState.mUris.get(index));
        // RESTORE RESCUE: a snapshot restored after a process kill may
        // still hold the ephemeral picker uris (a kill skips the graceful
        // state save that would persist the rewritten file uris) while the
        // copy made from the SAME source still sits on disk — the source
        // uri hash in the file name proves it is this state's own copy.
        // Re-adopt it instead of failing a fresh copy on the dead grant.
        File existingCopy = mFileHelper.findTempFile(baseName + ".");
        if (existingCopy != null) {
            mLogger.d(TAG, "Re-adopted the existing temp copy of image "
                    + index + ": " + existingCopy.getName());
            preparedCopy.mSourceFile = existingCopy;
            return preparedCopy;
        }
        // the file name MUST contain a dot, copySourceToTempFile cuts the
        // extension at the last dot and keeps a plausible original one
        preparedCopy.mSourceFile = mFileHelper.copySourceToTempFile(
                baseName + ".jpg", sourceUri);
        return preparedCopy;
    }

    /**
     * @return the temp file BASE name (without extension) of the picked
     * source at the given index. The source uri string hash
     * (String.hashCode, spec-stable across processes) disambiguates
     * sessions over different images: a restored session whose snapshot
     * still holds the ephemeral picker uris can re-adopt its own earlier
     * copy by this exact name, while another session's copies over other
     * images never match it.
     */
    private static String sourceTempBaseName(int index, String uriString) {
        return EDITOR_SOURCE_PREFIX + index + "_"
                + Integer.toHexString(uriString.hashCode());
    }

    /**
     * Preparation state of a single image, used while the preparation pipeline is running
     */
    private static class PreparedCopy {
        private final int mIndex;
        /**
         * Private cache copy of the source image, null when the copy failed
         * (the original uri keeps being used)
         */
        private File mSourceFile;

        private PreparedCopy(int index) {
            mIndex = index;
        }
    }

    private void onImagePrepared(EditorState editorState, PreparedCopy preparedCopy) {
        if (preparedCopy.mSourceFile != null) {
            // replace the ephemeral content uri with the private copy uri on
            // the main thread BEFORE any edit can commit, so the snapshot
            // persists the file uri and every later step (preview rebuild,
            // save, share, restore) reads the copy
            editorState.mUris.set(preparedCopy.mIndex,
                    Uri.fromFile(preparedCopy.mSourceFile).toString());
            if (mSessionSourceFiles == null) {
                // belt-and-braces against a deserialized instance (the list is
                // normally re-initialized in provideComponent)
                mSessionSourceFiles = new ArrayList<>();
            }
            mSessionSourceFiles.add(preparedCopy.mSourceFile);
        }
        mEditorState.onNext(editorState);
    }

    /**
     * Display the current image: while the CROP op is selected the display
     * is the UNROTATED downscaled source (the crop overlay space), every
     * other op displays the composited preview built through the canonical
     * {@link ImageHelper#applyEdits}. A cached render with the same key is
     * re-shown without a pipeline.
     */
    private void displayCurrentImage(EditorState editorState) {
        if (editorState == null || editorState.mUris.isEmpty()) {
            return;
        }
        int index = editorState.mCurrentIndex;
        // capture the transient op on the main thread, the background task
        // works on the captured value only
        int op = mCurrentOp;
        String renderKey = buildRenderKey(editorState, index, op);
        if (renderKey.equals(mDisplayKey)) {
            // the cache is current (e.g. a format change re-emission)
            return;
        }
        if (renderKey.equals(mPendingRenderKey)) {
            // the same render is already in flight
            return;
        }
        mPendingRenderKey = renderKey;
        Activity activity = mNavigator.getActivity();
        // the render is a checkpoint-less decode + compose pipeline, the
        // dialog cancel DISPOSES it and the previous display stays
        mProgressDialog.show(false, 0, activity.getString(R.string.loading_image),
                () -> onPipelineCancelRequested(DISPOSABLE_RENDER));
        mRxDisposer.add(DISPOSABLE_RENDER, Single.fromCallable(() ->
                        renderPreviewTask(editorState, index, renderKey, op))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((renderedPreview, throwable) -> {
                    mProgressDialog.hide();
                    updateUndoRedoControls();
                    mPendingRenderKey = null;
                    // the initial measure may have been skipped while this
                    // render held the busy-guard at its debounce fire time,
                    // re-schedule so the first load always measures (the
                    // keyed cache makes a redundant schedule a no-op)
                    scheduleSizeMeasure();
                    if (throwable != null) {
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        return;
                    }
                    EditorState currentState = mEditorState.getValue();
                    if (currentState == null
                            || renderedPreview.mImageIndex != currentState.mCurrentIndex
                            || !renderedPreview.mRenderKey.equals(
                            buildRenderKey(currentState, renderedPreview.mImageIndex,
                                    renderedPreview.mOp))) {
                        // the user has moved to another image or config meanwhile
                        recycleRendered(renderedPreview);
                        return;
                    }
                    acceptRendered(renderedPreview, renderedPreview.mRenderKey);
                }));
    }

    /**
     * Render the display bitmap of the image at the given index. Runs on a
     * background thread: decodes the downscaled preview and — except on the
     * CROP op — composites it through the canonical
     * {@link ImageHelper#applyEdits} at the preview resolution. The
     * unedited preview is always kept as the hold-to-compare source.
     */
    private RenderedPreview renderPreviewTask(EditorState editorState, int index,
                                              String renderKey, int op) throws IOException {
        Uri uri = Uri.parse(editorState.mUris.get(index));
        Bitmap rawPreview = mImageHelper.decodeDownscaledBitmap(uri, PREVIEW_MAX_DIM);
        if (op == OP_CROP) {
            // the crop edits the UNROTATED source space: the display IS the
            // raw preview, the overlay draws the stored rect on it
            return new RenderedPreview(index, renderKey, rawPreview, rawPreview, op);
        }
        UtilityImageEdit edit = editorState.mEdits.get(index);
        Rect cropRect = toPixelRect(edit.mCropRect,
                rawPreview.getWidth(), rawPreview.getHeight());
        int[] compositeDims = computeCompositeDims(edit.mCropRect, edit.mRotation,
                rawPreview.getWidth(), rawPreview.getHeight());
        int[] resizeTarget = computeResizeTarget(edit.mResizeSpec,
                compositeDims[0], compositeDims[1]);
        Bitmap composite;
        try {
            composite = mImageHelper.applyEdits(rawPreview, cropRect, edit.mRotation,
                    resizeTarget[0], resizeTarget[1]);
        } catch (Exception | OutOfMemoryError error) {
            rawPreview.recycle();
            throw error;
        }
        if (composite == rawPreview) {
            // applyEdits skipped every step (identity edit): the raw preview
            // doubles as the composite, one instance serves both fields
            return new RenderedPreview(index, renderKey, rawPreview, rawPreview, op);
        }
        return new RenderedPreview(index, renderKey, composite, rawPreview, op);
    }

    /**
     * Swap the freshly rendered bitmap into the display: the replaced
     * display and compare bitmaps are recycled (an active compare display
     * is closed first), then the zoom controller applies the fit.
     */
    private void acceptRendered(RenderedPreview renderedPreview, String renderKey) {
        mDisplayKey = renderKey;
        setDisplayAndCompare(renderedPreview.mComposite, renderedPreview.mRawPreview);
        EditorState editorState = mEditorState.getValue();
        if (editorState != null) {
            updateCropOverlay(editorState);
        }
    }

    /**
     * Swap the display and the compare source bitmaps, recycling every
     * replaced bitmap exactly once (the two fields may reference the SAME
     * instance on an identity edit)
     */
    private void setDisplayAndCompare(Bitmap display, Bitmap compare) {
        if (mZoomPanController != null) {
            // the replaced display/compare may be the compare display source,
            // close the compare before recycling anything
            mZoomPanController.endCompare();
        }
        Bitmap oldDisplay = mDisplayBitmap;
        Bitmap oldCompare = mComparePreview;
        mDisplayBitmap = display;
        mComparePreview = compare;
        if (oldDisplay != null && oldDisplay != display && oldDisplay != compare) {
            oldDisplay.recycle();
        }
        if (oldCompare != null && oldCompare != display && oldCompare != compare
                && oldCompare != oldDisplay) {
            oldCompare.recycle();
        }
        if (mZoomPanController != null) {
            // the controller owns the display swap (fit/zoom matrix), a
            // same-size re-render keeps the zoom state
            mZoomPanController.onNewBitmap(display);
        }
    }

    /**
     * Recycle a rendered preview that lost the race (the user moved on
     * before its delivery), both bitmaps may be the same instance
     */
    private void recycleRendered(RenderedPreview renderedPreview) {
        Bitmap composite = renderedPreview.mComposite;
        Bitmap raw = renderedPreview.mRawPreview;
        if (composite != null && composite != mDisplayBitmap && composite != mComparePreview) {
            composite.recycle();
        }
        if (raw != null && raw != composite && raw != mDisplayBitmap
                && raw != mComparePreview) {
            raw.recycle();
        }
    }

    /**
     * (Re-)push the crop overlay's normalized-to-overlay-canvas matrix,
     * always computed from the CURRENT view state (never a cached matrix):
     * the image view's live display matrix (the zoom controller's fit),
     * scaled from the normalized image space through the CURRENT display
     * bitmap dimensions and translated out of the image view's own
     * coordinate space into the overlay's canvas space — the overlay is a
     * SIBLING that fills the whole container while the image view is
     * inset by its layout margin, omitting that translation drew the crop
     * frame offset by exactly the margin (the live-test P1).
     * <p>
     * Pushed on EVERY relevant invalidation so the overlay never draws or
     * maps touches through a stale matrix: zoom/pan/fit matrix changes
     * (the controller listener), image view layout changes (the layout
     * change listener), display bitmap changes and overlay visibility
     * changes (both via {@link #updateCropOverlay}). Skipped while the
     * controller has no fit for the current layout or a compare peek is
     * showing its own matrix — the next fit notification re-pushes the
     * current generation.
     */
    private void pushOverlayMatrix() {
        if (mCropOverlay == null || mImageView == null || mDisplayBitmap == null
                || mImageView.getWidth() <= 0 || mImageView.getHeight() <= 0
                || mZoomPanController == null
                || !mZoomPanController.isFitCurrent()
                || mZoomPanController.isComparing()) {
            // nothing displayable yet, the view has not settled its fit or
            // a compare matrix is showing — never push a mismatched
            // generation, the next invalidation re-pushes
            return;
        }
        android.graphics.Matrix overlayMatrix =
                new android.graphics.Matrix(mImageView.getImageMatrix());
        overlayMatrix.preScale(mDisplayBitmap.getWidth(), mDisplayBitmap.getHeight());
        // the translate out of the image view's coordinate space must apply
        // LAST (outermost): pre* concats prepend on the point's side, a
        // preTranslate here would shift the NORMALIZED point before the
        // scale and throw the whole mapping off-screen (the live-tested
        // invisible-frame / missed-handle-hit P1)
        overlayMatrix.postTranslate(mImageView.getLeft(), mImageView.getTop());
        mCropOverlay.setMatrix(overlayMatrix);
    }

    private void updateCropOverlay(EditorState editorState) {
        if (mCropOverlay == null) {
            return;
        }
        boolean cropOp = mCurrentOp == OP_CROP;
        mCropOverlay.setVisibility(cropOp ? View.VISIBLE : View.GONE);
        boolean hidden = !cropOp
                || (mZoomPanController != null && mZoomPanController.isComparing());
        mCropOverlay.setHidden(hidden);
        if (editorState != null
                && editorState.mCurrentIndex < editorState.mEdits.size()) {
            // on a never-cropped image the state rect stays null: push the
            // WORKING full rect for DISPLAY only so the frame and the
            // handles exist to grab (freehand cropping must not require a
            // chip commit first); a real drag on it commits a genuine
            // sub-rect into the state via onCropCommitted
            float[] stateRect =
                    editorState.mEdits.get(editorState.mCurrentIndex).mCropRect;
            mCropOverlay.setCropRect(cropOp
                    ? (stateRect != null ? stateRect : FULL_RECT)
                    : null);
        }
        if (cropOp) {
            // the overlay just became (or stays) visible against a fresh
            // display/layout generation: re-push the matrix computed from
            // the CURRENT view state so the frame and the touch mapping
            // never run against a stale fit
            pushOverlayMatrix();
        }
    }

    // ------------------------------------------------------------------
    // op panels and commits
    // ------------------------------------------------------------------

    /**
     * Apply the op selection to the op row highlight and the parameter
     * panels (exactly one panel visible)
     */
    private void updateOpSelectionViews() {
        if (mTileOpCompress == null) {
            return;
        }
        setTileSelected(mTileOpCompress, mCurrentOp == OP_COMPRESS);
        setTileSelected(mTileOpResize, mCurrentOp == OP_RESIZE);
        setTileSelected(mTileOpConvert, mCurrentOp == OP_CONVERT);
        setTileSelected(mTileOpCrop, mCurrentOp == OP_CROP);
        setTileSelected(mTileOpRotate, mCurrentOp == OP_ROTATE);
        mPanelCompress.setVisibility(mCurrentOp == OP_COMPRESS
                ? View.VISIBLE : View.GONE);
        mPanelResize.setVisibility(mCurrentOp == OP_RESIZE
                ? View.VISIBLE : View.GONE);
        mPanelConvert.setVisibility(mCurrentOp == OP_CONVERT
                ? View.VISIBLE : View.GONE);
        mPanelCrop.setVisibility(mCurrentOp == OP_CROP ? View.VISIBLE : View.GONE);
        mPanelRotate.setVisibility(mCurrentOp == OP_ROTATE
                ? View.VISIBLE : View.GONE);
    }

    /**
     * Apply the op-picker tile look: the accent background with the
     * on-primary icon and label when selected, the surface background with
     * the on-surface icon and label when not. Resolved imperatively from
     * the theme in code (the photo-filter tile precedent — "?attr" colors
     * are not reliably resolved from XML drawables); the icon vectors ship
     * without a baked tint so this tint fully drives their color.
     */
    private void setTileSelected(View tile, boolean selected) {
        tile.setSelected(selected);
        AppCompatImageView icon = tile.findViewById(R.id.icon_op);
        AppCompatTextView label = tile.findViewById(R.id.label_op);
        int backgroundColor = MaterialColors.getColor(tile, selected
                ? androidx.appcompat.R.attr.colorPrimary
                : com.google.android.material.R.attr.colorSurface);
        tile.setBackground(new android.graphics.drawable.ColorDrawable(
                backgroundColor));
        int contentColor = MaterialColors.getColor(tile, selected
                ? com.google.android.material.R.attr.colorOnPrimary
                : com.google.android.material.R.attr.colorOnSurface);
        if (icon != null) {
            androidx.core.widget.ImageViewCompat.setImageTintList(icon,
                    android.content.res.ColorStateList.valueOf(contentColor));
        }
        if (label != null) {
            label.setTextColor(contentColor);
        }
    }

    /**
     * Reflect the state in the op panels: the global quality sliders, the
     * global output format radio, the current image's resize spec and the
     * resolved format label. The programmatic updates never feed back into
     * the change handlers.
     */
    private void updateOpControls(EditorState editorState) {
        if (mSliderCompressQuality == null || editorState == null) {
            return;
        }
        updateOpSelectionViews();
        mIsUpdatingControls = true;
        try {
            int quality = Math.max(1, Math.min(100, editorState.mQuality));
            mSliderCompressQuality.setValue(quality);
            mSliderConvertQuality.setValue(quality);
            // an AUTO selection checks no explicit radio
            mRadioGroupConvertFormat.clearCheck();
            if (editorState.mOutputFormat == FORMAT_JPEG) {
                mRadioGroupConvertFormat.check(R.id.radio_format_jpeg);
            } else if (editorState.mOutputFormat == FORMAT_PNG) {
                mRadioGroupConvertFormat.check(R.id.radio_format_png);
            } else if (editorState.mOutputFormat == FORMAT_WEBP) {
                mRadioGroupConvertFormat.check(R.id.radio_format_webp);
            }
            // the PNG encoder ignores the quality, the slider disables
            boolean qualityRelevant = editorState.mOutputFormat != FORMAT_PNG;
            mSliderConvertQuality.setEnabled(qualityRelevant);
            // the resize panel reflects the CURRENT image's spec (all specs
            // are committed in batches, they read the same unless an undo
            // diverged them); a null spec falls back to the WIDTH mode with
            // an empty value (a mode is always checked so the Apply commit
            // always has a mode)
            UtilityImageEdit edit =
                    editorState.mEdits.get(editorState.mCurrentIndex);
            ResizeSpec spec = edit.mResizeSpec;
            if (spec == null) {
                mRadioGroupResizeMode.check(R.id.radio_resize_width);
                mEditResizeValue.setText("");
            } else {
                if (spec.getMode() == ResizeMode.WIDTH) {
                    mRadioGroupResizeMode.check(R.id.radio_resize_width);
                } else if (spec.getMode() == ResizeMode.HEIGHT) {
                    mRadioGroupResizeMode.check(R.id.radio_resize_height);
                } else {
                    mRadioGroupResizeMode.check(R.id.radio_resize_percent);
                }
                mEditResizeValue.setText(String.valueOf(spec.getValue()));
            }
        } finally {
            mIsUpdatingControls = false;
        }
        updateResizeResultText();
        updateFormatLabel();
    }

    /**
     * Commit the GLOBAL compress quality (a save param, NO undo history)
     */
    private void changeQuality(int quality) {
        if (mProgressDialog.isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        int clamped = Math.max(1, Math.min(100, quality));
        if (editorState.mQuality == clamped) {
            return;
        }
        editorState.mQuality = clamped;
        // the re-emission re-syncs the sibling slider and re-schedules the
        // debounced measure; the display does not re-render (the render key
        // carries no quality)
        mEditorState.onNext(editorState);
    }

    /**
     * Commit the GLOBAL output format from the convert radio group (a save
     * param, NO undo history)
     */
    private void changeOutputFormat(int format) {
        if (mProgressDialog.isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null || editorState.mOutputFormat == format) {
            return;
        }
        editorState.mOutputFormat = format;
        mEditorState.onNext(editorState);
    }

    /**
     * @return the {@code FORMAT_*} constant of the given convert radio id
     */
    private static int checkedIdToFormat(int checkedId) {
        if (checkedId == R.id.radio_format_jpeg) {
            return FORMAT_JPEG;
        }
        if (checkedId == R.id.radio_format_png) {
            return FORMAT_PNG;
        }
        if (checkedId == R.id.radio_format_webp) {
            return FORMAT_WEBP;
        }
        return FORMAT_AUTO;
    }

    /**
     * Reflect the resolved output format of the CURRENT image (an AUTO
     * selection resolves per image from the source mime) in the compress
     * panel's format label
     */
    private void updateFormatLabel() {
        if (mTextFormatLabel == null) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        EditorState editorState = mEditorState.getValue();
        int resolved = FORMAT_JPEG;
        if (editorState != null) {
            if (editorState.mOutputFormat != FORMAT_AUTO) {
                resolved = editorState.mOutputFormat;
            } else {
                MeasureResult result = currentMeasureResult();
                if (result != null) {
                    resolved = result.mFormatOrdinal;
                }
            }
        }
        mTextFormatLabel.setText(activity.getString(R.string.utilities_format_label,
                activity.getString(formatLabelRes(resolved))));
    }

    /**
     * @return the label resource of the given {@code FORMAT_*} constant
     * (an AUTO selection is labeled as Auto, the resolved concrete label
     * comes from the measure result)
     */
    private static int formatLabelRes(int format) {
        if (format == FORMAT_PNG) {
            return R.string.utilities_format_png;
        }
        if (format == FORMAT_WEBP) {
            return R.string.utilities_format_webp;
        }
        if (format == FORMAT_AUTO) {
            return R.string.utilities_format_auto;
        }
        return R.string.utilities_format_jpeg;
    }

    /**
     * Update the REQUIRED size preview row (estimated bytes + result
     * dimension + oversize note) of the CURRENT image from the measure cache
     */
    private void updateSizeInfo() {
        if (mTextSizeEstimate == null) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        MeasureResult result = currentMeasureResult();
        if (result == null || result.mFailed) {
            mTextSizeEstimate.setText("");
            mTextResultDims.setText("");
            mTextOversize.setVisibility(View.GONE);
            return;
        }
        mTextSizeEstimate.setText(activity.getString(R.string.utilities_estimated_size,
                Formatter.formatFileSize(activity, result.mBytes)));
        mTextResultDims.setText(activity.getString(R.string.utilities_result_dims,
                result.mWidth, result.mHeight));
        if (result.mCapped) {
            mTextOversize.setText(R.string.utilities_result_capped);
            mTextOversize.setVisibility(View.VISIBLE);
        } else if (result.mOversizeSource) {
            mTextOversize.setText(R.string.utilities_oversize_warning);
            mTextOversize.setVisibility(View.VISIBLE);
        } else {
            mTextOversize.setVisibility(View.GONE);
        }
    }

    /**
     * @return the latest measure result of the CURRENT image, null when
     * none was measured yet
     */
    private MeasureResult currentMeasureResult() {
        EditorState editorState = mEditorState.getValue();
        if (editorState == null || mMeasureResults == null
                || editorState.mCurrentIndex >= mMeasureResults.size()) {
            return null;
        }
        return mMeasureResults.get(editorState.mCurrentIndex);
    }

    // ------------------------------------------------------------------
    // crop commits
    // ------------------------------------------------------------------

    /**
     * Crop drag committed on the overlay: store the rect on the CURRENT
     * image's edit as one batch commit and re-emit. No-op commits (a stray
     * tap or handle jitter reproducing the current crop state — null and a
     * full-frame rect count as the same no-crop state) are skipped by the
     * {@link #commitCropRects} equivalence guard: the state keeps null, no
     * undo entry, no unsaved flag, no re-emission.
     */
    private void onCropCommitted(float[] cropRect) {
        if (mProgressDialog.isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        commitCropRects(editorState,
                java.util.Collections.singletonList(editorState.mCurrentIndex),
                cropRect);
    }

    /**
     * @return true when every edge of the given normalized rect lies
     * within {@link #FULL_RECT_EPSILON} of the full frame
     */
    private static boolean isFullRect(float[] rect) {
        return rect != null
                && Math.abs(rect[0]) <= FULL_RECT_EPSILON
                && Math.abs(rect[1]) <= FULL_RECT_EPSILON
                && Math.abs(rect[2] - 1f) <= FULL_RECT_EPSILON
                && Math.abs(rect[3] - 1f) <= FULL_RECT_EPSILON;
    }

    /**
     * @return true when the two crop rects represent the SAME crop state:
     * both null, or both within {@link #FULL_RECT_EPSILON} of the full
     * frame (null and a full-frame rect both save as "no crop"), or every
     * edge within {@link #FULL_RECT_EPSILON} of each other (the no-op
     * commit guard's equality family)
     */
    private static boolean cropRectsEquivalent(float[] existing, float[] incoming) {
        boolean existingNoCrop = existing == null || isFullRect(existing);
        boolean incomingNoCrop = incoming == null || isFullRect(incoming);
        if (existingNoCrop || incomingNoCrop) {
            return existingNoCrop && incomingNoCrop;
        }
        for (int i = 0; i < 4; i++) {
            if (Math.abs(existing[i] - incoming[i]) > FULL_RECT_EPSILON) {
                return false;
            }
        }
        return true;
    }

    /**
     * Reflect the transient aspect selection on the three crop chips. Free
     * is the initial selection but the chips only re-render on a later tap
     * unless the state is synced at view creation — without this the Free
     * chip never shows its selected tint on entry.
     */
    private void syncAspectSelectionViews() {
        if (mButtonAspectFree == null) {
            return;
        }
        mButtonAspectFree.setSelected(mSelectedAspect == ASPECT_FREE);
        mButtonAspectSquare.setSelected(mSelectedAspect == ASPECT_SQUARE);
        mButtonAspectOriginal.setSelected(mSelectedAspect == ASPECT_ORIGINAL);
    }

    /**
     * Aspect chip selected on the crop panel: a Free selection only moves
     * the highlight, 1:1 and Original compute a constrained centered rect
     * from the CURRENT rect in the SOURCE space and commit it (Original
     * uses the unrotated source dimension ratio)
     */
    private void selectAspect(int aspect) {
        if (mProgressDialog.isWorking()) {
            return;
        }
        mSelectedAspect = aspect;
        syncAspectSelectionViews();
        if (aspect == ASPECT_FREE) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        float aspectRatio;
        if (aspect == ASPECT_SQUARE) {
            aspectRatio = 1f;
        } else {
            int[] dims = sourceDimsOf(editorState);
            if (dims == null || dims[0] <= 0 || dims[1] <= 0) {
                // no dimension known yet (the measure pass did not run),
                // the displayed raw preview carries the same unrotated ratio
                if (mDisplayBitmap != null) {
                    aspectRatio = (float) mDisplayBitmap.getWidth()
                            / mDisplayBitmap.getHeight();
                } else {
                    aspectRatio = 1f;
                }
            } else {
                aspectRatio = (float) dims[0] / dims[1];
            }
        }
        UtilityImageEdit edit = editorState.mEdits.get(editorState.mCurrentIndex);
        float[] currentRect = edit.mCropRect == null
                ? new float[]{0f, 0f, 1f, 1f} : edit.mCropRect;
        float[] constrained = constrainToAspect(currentRect, aspectRatio);
        commitCropRects(editorState,
                java.util.Collections.singletonList(editorState.mCurrentIndex),
                constrained);
    }

    /**
     * @return the unrotated source dimension of the current image from the
     * measure pre-check cache, null when not measured yet
     */
    private int[] sourceDimsOf(EditorState editorState) {
        if (mFullDims == null) {
            return null;
        }
        return mFullDims.get(editorState.mCurrentIndex);
    }

    /**
     * @return the largest rect of the given aspect (width / height) that
     * fits INSIDE the given rect, centered on its center — sized down from
     * the current rect (never up to the full frame, a 1:1 chip on a
     * landscape source must VISIBLY square the dragged rect, not silently
     * expand it back to the full frame), then clamped into 0..1
     */
    private static float[] constrainToAspect(float[] rect, float aspectRatio) {
        float centerX = (rect[0] + rect[2]) / 2f;
        float centerY = (rect[1] + rect[3]) / 2f;
        float maxWidth = rect[2] - rect[0];
        float maxHeight = rect[3] - rect[1];
        float width;
        float height;
        if (maxWidth <= 0f || maxHeight <= 0f || aspectRatio <= 0f) {
            return rect.clone();
        }
        if (aspectRatio >= maxWidth / maxHeight) {
            // the width is the limiting side
            width = maxWidth;
            height = width / aspectRatio;
        } else {
            height = maxHeight;
            width = height * aspectRatio;
        }
        float left = Math.max(0f, Math.min(centerX - width / 2f,
                Math.min(rect[0], 1f - width)));
        float top = Math.max(0f, Math.min(centerY - height / 2f,
                Math.min(rect[1], 1f - height)));
        return new float[]{left, top, left + width, top + height};
    }

    /**
     * Reset the crop rect of the current image to the full frame
     */
    private void resetCrop() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        commitCropRects(editorState,
                java.util.Collections.singletonList(editorState.mCurrentIndex),
                new float[]{0f, 0f, 1f, 1f});
    }

    /**
     * Broadcast the current crop rect to EVERY image as one batch commit
     * (the acceptance criterion: crop works on several images at once)
     */
    private void applyCropToAll() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        UtilityImageEdit edit = editorState.mEdits.get(editorState.mCurrentIndex);
        float[] rect = edit.mCropRect == null
                ? new float[]{0f, 0f, 1f, 1f} : edit.mCropRect.clone();
        ArrayList<Integer> allIndexes = new ArrayList<>();
        for (int i = 0; i < editorState.mEdits.size(); i++) {
            allIndexes.add(i);
        }
        commitCropRects(editorState, allIndexes, rect);
    }

    /**
     * Commit the given normalized crop rect on the given images as ONE
     * batch (one batch id across all per-image undo stacks). NO-OP GUARD:
     * when EVERY affected image already holds the incoming crop state the
     * commit cannot change a single saved pixel and is skipped entirely —
     * no undo entry, no unsaved flag, no emission (a Reset on a
     * never-cropped image, an apply-to-all over already-identical rects or
     * a clamped drag that reproduced the committed rect would otherwise
     * dirty the history and cause a spurious discard prompt on back).
     */
    private void commitCropRects(EditorState editorState, List<Integer> indexes,
                                 float[] cropRect) {
        boolean allEquivalent = true;
        for (int index : indexes) {
            if (!cropRectsEquivalent(
                    editorState.mEdits.get(index).mCropRect, cropRect)) {
                allEquivalent = false;
                break;
            }
        }
        if (allEquivalent) {
            return;
        }
        pushUndoEntries(editorState, indexes);
        float[] stored = cropRect == null ? null : cropRect.clone();
        for (int index : indexes) {
            editorState.mEdits.get(index).mCropRect = stored;
        }
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
    }

    // ------------------------------------------------------------------
    // rotate commits
    // ------------------------------------------------------------------

    /**
     * Rotate by the given degrees (270 = 90 CCW): with the apply-to-all
     * checkbox checked EVERY image rotates as one batch commit, otherwise
     * only the current image
     */
    private void rotateImages(int degrees) {
        if (mProgressDialog.isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        ArrayList<Integer> indexes = new ArrayList<>();
        if (mCheckRotateApplyAll != null && mCheckRotateApplyAll.isChecked()) {
            for (int i = 0; i < editorState.mEdits.size(); i++) {
                indexes.add(i);
            }
        } else {
            indexes.add(editorState.mCurrentIndex);
        }
        pushUndoEntries(editorState, indexes);
        for (int index : indexes) {
            UtilityImageEdit edit = editorState.mEdits.get(index);
            edit.mRotation = ((edit.mRotation + degrees) % 360 + 360) % 360;
        }
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
    }

    // ------------------------------------------------------------------
    // resize commits
    // ------------------------------------------------------------------

    /**
     * Commit the panel's resize spec to EVERY image as one batch op (the
     * resize edits the whole batch by design)
     */
    private void applyResizeToAll() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        ResizeMode mode = checkedIdToResizeMode(
                mRadioGroupResizeMode.getCheckedRadioButtonId());
        if (mode == null) {
            // no mode checked (never the case with the WIDTH default), nothing to commit
            return;
        }
        int value = parseResizeValue();
        if (value < RESIZE_VALUE_MIN
                || (mode == ResizeMode.PERCENT && value > RESIZE_PERCENT_MAX)
                || (mode != ResizeMode.PERCENT && value > RESIZE_VALUE_MAX)) {
            int max = mode == ResizeMode.PERCENT ? RESIZE_PERCENT_MAX : RESIZE_VALUE_MAX;
            Toast.makeText(mNavigator.getActivity(),
                    activity().getString(R.string.utilities_resize_invalid,
                            RESIZE_VALUE_MIN, max),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        ArrayList<Integer> allIndexes = new ArrayList<>();
        for (int i = 0; i < editorState.mEdits.size(); i++) {
            allIndexes.add(i);
        }
        pushUndoEntries(editorState, allIndexes);
        ResizeSpec spec = new ResizeSpec(mode, value);
        for (int index : allIndexes) {
            editorState.mEdits.get(index).mResizeSpec = spec.copy();
        }
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
    }

    private Activity activity() {
        return mNavigator.getActivity();
    }

    /**
     * @return the resize mode of the checked radio, null when none is
     * checked
     */
    private static ResizeMode checkedIdToResizeMode(int checkedId) {
        if (checkedId == R.id.radio_resize_width) {
            return ResizeMode.WIDTH;
        }
        if (checkedId == R.id.radio_resize_height) {
            return ResizeMode.HEIGHT;
        }
        if (checkedId == R.id.radio_resize_percent) {
            return ResizeMode.PERCENT;
        }
        return null;
    }

    /**
     * @return the resize value parsed from the panel's input, 0 when the
     * input is not a number
     */
    private int parseResizeValue() {
        if (mEditResizeValue == null) {
            return 0;
        }
        android.text.Editable text = mEditResizeValue.getText();
        if (text == null) {
            return 0;
        }
        try {
            return Integer.parseInt(text.toString().trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * Recompute the resize panel's live "result: WxH" text from the panel
     * input (possibly uncommitted) against the CURRENT image's composite
     * dimensions — pure arithmetic on the cached source dims, no I/O
     */
    private void updateResizeResultText() {
        if (mTextResizeResult == null) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        int[] dims = editorState == null ? null : sourceDimsOf(editorState);
        ResizeMode mode = editorState == null ? null : checkedIdToResizeMode(
                mRadioGroupResizeMode.getCheckedRadioButtonId());
        int value = parseResizeValue();
        if (dims == null || dims[0] <= 0 || dims[1] <= 0 || mode == null
                || value < RESIZE_VALUE_MIN) {
            mTextResizeResult.setText("");
            return;
        }
        UtilityImageEdit edit = editorState.mEdits.get(editorState.mCurrentIndex);
        int[] compositeDims = computeCompositeDims(edit.mCropRect, edit.mRotation,
                dims[0], dims[1]);
        int[] target = computeResizeTarget(new ResizeSpec(mode, value),
                compositeDims[0], compositeDims[1]);
        if (target[0] <= 0 || target[1] <= 0) {
            mTextResizeResult.setText("");
            return;
        }
        mTextResizeResult.setText(activity().getString(R.string.utilities_result_dims,
                target[0], target[1]));
    }

    // ------------------------------------------------------------------
    // undo/redo
    // ------------------------------------------------------------------

    /**
     * Push the PRIOR snapshot of every given image onto its undo stack
     * under ONE fresh batch id and clear the redo branch (a newly committed
     * edit invalidates it). Must run BEFORE the edits mutate.
     */
    private void pushUndoEntries(EditorState editorState, List<Integer> indexes) {
        int batchId = editorState.mNextBatchId++;
        for (int index : indexes) {
            ImageEditEntry entry = new ImageEditEntry(batchId,
                    editorState.mEdits.get(index).snapshot());
            UndoRedoStacks<ImageEditEntry> stacks =
                    editorState.mUndoRedoStacks.get(index);
            stacks.pushUndo(entry);
            stacks.clearRedo();
        }
    }

    /**
     * Undo the newest edit of the CURRENT image: pop its entry (plus the
     * sibling entries of the same batch from the other affected images'
     * stacks — a bulk op pushed one entry per image under one id) and
     * restore the popped snapshots. The restore runs through the editor
     * state emission: the existing render path rebuilds the preview.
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
        popAndRestoreBatch(editorState, true);
    }

    /**
     * Redo the newest undone edit of the CURRENT image, the exact mirror
     * of {@link #undoImageEdit()} over the redo stacks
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
        popAndRestoreBatch(editorState, false);
    }

    /**
     * Pop the newest undo/redo entry of the current image (plus the
     * sibling entries of the same batch from the other images' stacks) and
     * restore the popped snapshots. The displaced state of every affected
     * image is captured FIRST and pushed to the opposite stack under the
     * same batch id, so the redo/undo of this revert pops symmetrically.
     *
     * @param undo true to pop the undo stack, false to pop the redo stack
     */
    private void popAndRestoreBatch(EditorState editorState, boolean undo) {
        UndoRedoStacks<ImageEditEntry> currentStacks =
                editorState.mUndoRedoStacks.get(editorState.mCurrentIndex);
        ImageEditEntry popped = undo ? currentStacks.popUndo()
                : currentStacks.popRedo();
        if (popped == null) {
            return;
        }
        // collect the same batch's sibling entries from the other images'
        // stacks (an entry sits on top when its batch is the image's newest
        // committed edit — the strictly chronological per-image order), the
        // displaced states are captured before anything is restored
        ArrayList<Integer> affectedIndexes = new ArrayList<>();
        ArrayList<UtilityImageEdit> restoredStates = new ArrayList<>();
        affectedIndexes.add(editorState.mCurrentIndex);
        restoredStates.add(popped.mSnapshot);
        for (int index = 0; index < editorState.mEdits.size(); index++) {
            if (index == editorState.mCurrentIndex) {
                continue;
            }
            UndoRedoStacks<ImageEditEntry> stacks =
                    editorState.mUndoRedoStacks.get(index);
            ImageEditEntry sibling = undo ? stacks.peekUndo() : stacks.peekRedo();
            if (sibling == null || sibling.mBatchId != popped.mBatchId) {
                continue;
            }
            if (undo) {
                stacks.popUndo();
            } else {
                stacks.popRedo();
            }
            affectedIndexes.add(index);
            restoredStates.add(sibling.mSnapshot);
        }
        // the displaced state of every affected image becomes the opposite
        // stack's entry (under the same batch id, so this revert's own
        // undo/redo pops symmetrically)
        for (int i = 0; i < affectedIndexes.size(); i++) {
            ImageEditEntry displaced = new ImageEditEntry(popped.mBatchId,
                    editorState.mEdits.get(affectedIndexes.get(i)).snapshot());
            UndoRedoStacks<ImageEditEntry> stacks =
                    editorState.mUndoRedoStacks.get(affectedIndexes.get(i));
            if (undo) {
                stacks.pushRedo(displaced);
            } else {
                stacks.pushUndo(displaced);
            }
        }
        for (int i = 0; i < affectedIndexes.size(); i++) {
            editorState.mEdits.set(affectedIndexes.get(i), restoredStates.get(i));
        }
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
        UndoRedoStacks<ImageEditEntry> stacks = editorState == null
                || editorState.mCurrentIndex >= editorState.mUndoRedoStacks.size()
                ? null
                : editorState.mUndoRedoStacks.get(editorState.mCurrentIndex);
        boolean working = mProgressDialog.isWorking();
        mButtonUndo.setEnabled(stacks != null && stacks.canUndo() && !working);
        mButtonRedo.setEnabled(stacks != null && stacks.canRedo() && !working);
    }

    // ------------------------------------------------------------------
    // size measure pass (the REQUIRED size preview)
    // ------------------------------------------------------------------

    /**
     * Schedule the debounced background size measure pass: any param change
     * (crop/rotate/resize/format/quality) restarts the 400 ms window, only
     * the last schedule survives
     */
    private void scheduleSizeMeasure() {
        if (mDebounceHandler == null || mMeasureRunnable == null) {
            // the page is not wired yet (or already disposed)
            return;
        }
        mDebounceHandler.removeCallbacks(mMeasureRunnable);
        mDebounceHandler.postDelayed(mMeasureRunnable, MEASURE_DEBOUNCE_MS);
    }

    /**
     * The debounce window elapsed: start the serialized background measure
     * pass over ALL images, gated on the busy-guard so it never runs
     * concurrent with a render/preparation/save/share pipeline
     */
    private void runMeasurePass() {
        EditorState editorState = mEditorState.getValue();
        if (editorState == null || mRxDisposer == null || mProgressDialog == null
                || mProgressDialog.isWorking()) {
            // not wired (or already disposed), or a pipeline is holding the
            // busy-guard — a later schedule re-runs the measure
            return;
        }
        mRxDisposer.add(DISPOSABLE_MEASURE, Flowable.range(0, editorState.mUris.size())
                .subscribeOn(Schedulers.from(mExecutorService))
                .map(index -> measureImageTask(editorState, index))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::onImageMeasured,
                        throwable -> mLogger.e(TAG, throwable.getMessage(), throwable)));
    }

    /**
     * Measure the encoded byte size and result dimension of the image at
     * the given index: oversize pre-check (dimension read BEFORE the full
     * decode), full decode, the canonical applyEdits, the AUTO format
     * resolution, the alpha flattening and the in-memory encode. One full
     * bitmap at a time; a cache hit for the exact same parameter set
     * returns the cached result without any decode. Runs on a background
     * thread.
     */
    private MeasureResult measureImageTask(EditorState editorState, int index) {
        String measureKey = buildMeasureKey(editorState, index);
        synchronized (this) {
            MeasureResult cached = mMeasureCache == null ? null
                    : mMeasureCache.get(measureKey);
            if (cached != null) {
                return cached;
            }
        }
        try {
            Uri uri = Uri.parse(editorState.mUris.get(index));
            // OVERSIZE PRE-CHECK: the source dimension is read BEFORE the
            // full decode (the decode's 4096 cap is an OOM fallback only)
            int[] dims = mImageHelper.decodeImageDimension(uri);
            int sourceMaxSide = Math.max(dims[0], dims[1]);
            boolean oversizeSource = sourceMaxSide > ImageHelper.MAX_DECODE_DIMENSION;
            Bitmap fullBitmap = mImageHelper.decodeFullBitmap(uri);
            try {
                boolean capped = oversizeSource
                        && Math.max(fullBitmap.getWidth(), fullBitmap.getHeight())
                        < sourceMaxSide;
                UtilityImageEdit edit = editorState.mEdits.get(index);
                Rect cropRect = toPixelRect(edit.mCropRect,
                        fullBitmap.getWidth(), fullBitmap.getHeight());
                int[] compositeDims = computeCompositeDims(edit.mCropRect,
                        edit.mRotation, fullBitmap.getWidth(), fullBitmap.getHeight());
                int[] resizeTarget = computeResizeTarget(edit.mResizeSpec,
                        compositeDims[0], compositeDims[1]);
                Bitmap result = mImageHelper.applyEdits(fullBitmap, cropRect,
                        edit.mRotation, resizeTarget[0], resizeTarget[1]);
                try {
                    // the result dimensions are captured BEFORE the alpha
                    // flattening (the flatten recycles the input when it
                    // produces a white-canvas copy)
                    int resultWidth = result.getWidth();
                    int resultHeight = result.getHeight();
                    Bitmap.CompressFormat format = resolveOutputFormat(
                            editorState.mOutputFormat, detectSourceMime(uri));
                    Bitmap encodedInput = flattenAlphaIfNeeded(result, format);
                    try {
                        long bytes = mImageHelper.measureEncodedSize(encodedInput,
                                format, editorState.mQuality);
                        int formatOrdinal = compressFormatToOrdinal(format);
                        MeasureResult measureResult = new MeasureResult(index,
                                measureKey, false, bytes, resultWidth,
                                resultHeight, formatOrdinal,
                                dims[0], dims[1], oversizeSource, capped);
                        synchronized (this) {
                            if (mMeasureCache != null) {
                                mMeasureCache.put(measureKey, measureResult);
                            }
                        }
                        return measureResult;
                    } finally {
                        if (encodedInput != result) {
                            encodedInput.recycle();
                        }
                    }
                } finally {
                    if (result != fullBitmap) {
                        result.recycle();
                    }
                }
            } finally {
                fullBitmap.recycle();
            }
        } catch (Exception | OutOfMemoryError e) {
            // one failing image must not kill the measure pass over the
            // remaining images
            mLogger.e(TAG, "Failed to measure image " + index + ": "
                    + e.getMessage(), e);
            return new MeasureResult(index, measureKey, true, 0, 0, 0,
                    FORMAT_JPEG, 0, 0, false, false);
        }
    }

    /**
     * Deliver a measure result on the main thread: refresh the per-image
     * slot, the source dims cache, the format label, the resize panel's
     * result text and — for the current image — the size preview row
     */
    private void onImageMeasured(MeasureResult measureResult) {
        if (mMeasureResults == null) {
            return;
        }
        while (mMeasureResults.size() <= measureResult.mImageIndex) {
            mMeasureResults.add(null);
        }
        mMeasureResults.set(measureResult.mImageIndex, measureResult);
        if (mFullDims != null && measureResult.mSourceWidth > 0) {
            mFullDims.put(measureResult.mImageIndex, new int[]{
                    measureResult.mSourceWidth, measureResult.mSourceHeight});
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState != null
                && measureResult.mImageIndex == editorState.mCurrentIndex) {
            updateSizeInfo();
            updateFormatLabel();
            updateResizeResultText();
        }
    }

    /**
     * @return the cache key covering ALL SIX measure parameters: image
     * index, crop rect, rotation, resize spec, output format and quality
     * (the selected op is display-only state, the measure is op-independent)
     */
    private static String buildMeasureKey(EditorState editorState, int index) {
        UtilityImageEdit edit = editorState.mEdits.get(index);
        return index
                + "|c" + (edit.mCropRect == null
                ? "none" : java.util.Arrays.toString(edit.mCropRect))
                + "|r" + edit.mRotation
                + "|s" + (edit.mResizeSpec == null
                ? "none" : edit.mResizeSpec.getMode().name()
                + ":" + edit.mResizeSpec.getValue())
                + "|f" + editorState.mOutputFormat
                + "|q" + editorState.mQuality;
    }

    /**
     * @return the render key of the image at the given index: image index,
     * selected op (the CROP op displays the raw source) and — except on
     * the CROP op, whose display ignores the rect — the crop rect,
     * rotation and resize spec. The op is captured by the caller on the
     * main thread (a background task never reads the transient field).
     */
    private static String buildRenderKey(EditorState editorState, int index, int op) {
        UtilityImageEdit edit = editorState.mEdits.get(index);
        StringBuilder key = new StringBuilder()
                .append(index)
                .append("|op").append(op);
        if (op != OP_CROP) {
            key.append("|c").append(edit.mCropRect == null
                    ? "none" : java.util.Arrays.toString(edit.mCropRect))
                    .append("|r").append(edit.mRotation)
                    .append("|s").append(edit.mResizeSpec == null
                            ? "none" : edit.mResizeSpec.getMode().name()
                            + ":" + edit.mResizeSpec.getValue());
        }
        return key.toString();
    }

    // ------------------------------------------------------------------
    // pipeline mapping helpers (page side of the canonical applyEdits)
    // ------------------------------------------------------------------

    /**
     * Map the normalized 0..1 crop rect onto the pixel rect of a bitmap
     * with the given dimensions (clamped into the bounds, ints at least 1)
     *
     * @return the pixel crop rect, null when there is no usable crop
     */
    private static Rect toPixelRect(float[] cropRect, int bitmapWidth, int bitmapHeight) {
        if (cropRect == null || bitmapWidth <= 0 || bitmapHeight <= 0) {
            return null;
        }
        int left = Math.max(0, Math.round(cropRect[0] * bitmapWidth));
        int top = Math.max(0, Math.round(cropRect[1] * bitmapHeight));
        int right = Math.min(bitmapWidth, Math.round(cropRect[2] * bitmapWidth));
        int bottom = Math.min(bitmapHeight, Math.round(cropRect[3] * bitmapHeight));
        if (right - left < 1 || bottom - top < 1) {
            return null;
        }
        return new Rect(left, top, right, bottom);
    }

    /**
     * @return the cropped+rotated composite dimensions of a source with
     * the given dimensions and edit (the resize targets apply to THESE
     * dims), {width, height}
     */
    private static int[] computeCompositeDims(float[] cropRect, int rotation,
                                              int sourceWidth, int sourceHeight) {
        int width = sourceWidth;
        int height = sourceHeight;
        if (cropRect != null) {
            int left = Math.max(0, Math.round(cropRect[0] * sourceWidth));
            int top = Math.max(0, Math.round(cropRect[1] * sourceHeight));
            int right = Math.min(sourceWidth, Math.round(cropRect[2] * sourceWidth));
            int bottom = Math.min(sourceHeight, Math.round(cropRect[3] * sourceHeight));
            if (right - left >= 1 && bottom - top >= 1) {
                width = right - left;
                height = bottom - top;
            }
        }
        int normalizedRotation = ((rotation % 360) + 360) % 360;
        if (normalizedRotation == 90 || normalizedRotation == 270) {
            int temp = width;
            width = height;
            height = temp;
        }
        return new int[]{width, height};
    }

    /**
     * Compute the resize target from the given spec against the given
     * composite dimensions: in width/height mode the OTHER side derives
     * from the composite's rounded ratio in ONE computation (no independent
     * rounding drift), in percent mode both sides scale by the same factor
     *
     * @return {width, height}, {0, 0} for a null spec
     */
    private static int[] computeResizeTarget(ResizeSpec spec, int compositeWidth,
                                             int compositeHeight) {
        if (spec == null || compositeWidth <= 0 || compositeHeight <= 0) {
            return new int[]{0, 0};
        }
        int targetWidth;
        int targetHeight;
        switch (spec.getMode()) {
            case WIDTH:
                targetWidth = Math.max(1, spec.getValue());
                targetHeight = Math.max(1,
                        Math.round((float) targetWidth * compositeHeight / compositeWidth));
                break;
            case HEIGHT:
                targetHeight = Math.max(1, spec.getValue());
                targetWidth = Math.max(1,
                        Math.round((float) targetHeight * compositeWidth / compositeHeight));
                break;
            case PERCENT:
                float factor = Math.max(1, spec.getValue()) / 100f;
                targetWidth = Math.max(1, Math.round(compositeWidth * factor));
                targetHeight = Math.max(1, Math.round(compositeHeight * factor));
                break;
            default:
                return new int[]{0, 0};
        }
        return new int[]{targetWidth, targetHeight};
    }

    // ------------------------------------------------------------------
    // format resolution and alpha flattening
    // ------------------------------------------------------------------

    /**
     * Resolve the CONCRETE compress format of an image: an explicit
     * selection passes through (the classic WEBP constant only — the
     * WEBP_LOSSY/WEBP_LOSSLESS constants are never referenced, their lazy
     * field resolution crashes below API 30), an AUTO selection resolves
     * per image from the source mime: JPEG source to JPEG, PNG source to
     * PNG (alpha kept), everything else incl. HEIC/AVIF/unknown to JPEG.
     *
     * @param formatOrdinal the global {@code FORMAT_*} selection
     * @param sourceMime    the source mime type, may be null
     */
    private static Bitmap.CompressFormat resolveOutputFormat(int formatOrdinal,
                                                             String sourceMime) {
        switch (formatOrdinal) {
            case FORMAT_JPEG:
                return Bitmap.CompressFormat.JPEG;
            case FORMAT_PNG:
                return Bitmap.CompressFormat.PNG;
            case FORMAT_WEBP:
                // classic WEBP only, see the MediaHelper mime invariant
                return Bitmap.CompressFormat.WEBP;
            default:
                if (sourceMime != null && sourceMime.contains("png")) {
                    return Bitmap.CompressFormat.PNG;
                }
                return Bitmap.CompressFormat.JPEG;
        }
    }

    /**
     * @return the {@code FORMAT_*} ordinal of the given compress format
     */
    private static int compressFormatToOrdinal(Bitmap.CompressFormat format) {
        if (format == Bitmap.CompressFormat.PNG) {
            return FORMAT_PNG;
        }
        if (format == Bitmap.CompressFormat.WEBP) {
            return FORMAT_WEBP;
        }
        return FORMAT_JPEG;
    }

    /**
     * Detect the MIME type of the given source image, never from the file
     * extension: the content resolver type first, the decoder's
     * outMimeType as the fallback (a file uri has no resolver type). Runs
     * on a background thread.
     *
     * @return the MIME type, or null when neither source resolves it
     */
    private String detectSourceMime(Uri uri) {
        try {
            String mimeType = mContentResolver.getType(uri);
            if (mimeType != null) {
                return mimeType;
            }
        } catch (Exception e) {
            mLogger.d(TAG, "Failed to read the resolver mime of " + uri
                    + ": " + e.getMessage());
        }
        try (ParcelFileDescriptor pfd = mContentResolver.openFileDescriptor(uri, "r")) {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFileDescriptor(pfd.getFileDescriptor(), null, options);
            return options.outMimeType;
        } catch (Exception e) {
            mLogger.d(TAG, "Failed to read the decoder mime of " + uri
                    + ": " + e.getMessage());
            return null;
        }
    }

    /**
     * Flatten an alpha-carrying bitmap onto an opaque WHITE canvas before a
     * JPEG encode: a plain compress(JPEG) of an alpha bitmap yields a
     * BLACK background. An opaque bitmap passes through unchanged.
     */
    private static Bitmap flattenAlphaIfNeeded(Bitmap bitmap,
                                               Bitmap.CompressFormat format) {
        if (format != Bitmap.CompressFormat.JPEG || !bitmap.hasAlpha()) {
            return bitmap;
        }
        Bitmap flattened = Bitmap.createBitmap(bitmap.getWidth(),
                bitmap.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(flattened);
        canvas.drawColor(android.graphics.Color.WHITE);
        canvas.drawBitmap(bitmap, 0, 0, null);
        bitmap.recycle();
        return flattened;
    }

    // ------------------------------------------------------------------
    // save
    // ------------------------------------------------------------------

    /**
     * Save every image of the batch through the shared gallery path
     * (LensBlurEditorPage.saveImages shape): determinate busy-guard
     * progress, per-index results on the app executor, a save summary
     * dialog at completion and the unsaved-changes state cleared only when
     * nothing failed. The measure pass is disposed first (mutual
     * exclusion).
     */
    private void saveImages() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        int total = editorState.mUris.size();
        mSaveResults = new ArrayList<>();
        // dispose the running size measure first: save and measure are
        // mutually exclusive pipelines
        mRxDisposer.dispose(DISPOSABLE_MEASURE);
        // the save is a checkpoint-less decode + compose + insert pipeline,
        // the dialog cancel DISPOSES it (the in-flight task's delivery is cut)
        mProgressDialog.show(true, total,
                activity.getString(R.string.saving_progress, 1, total),
                () -> onPipelineCancelRequested(DISPOSABLE_SAVE));
        mRxDisposer.add(DISPOSABLE_SAVE, Flowable.range(0, total)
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
     * Cancel click handler of a CHECKPOINT-LESS pipeline dialog: dispose
     * the pipeline, hide the dialog and restore the controls
     */
    private void onPipelineCancelRequested(String rxKey) {
        mRxDisposer.dispose(rxKey);
        mProgressDialog.hide();
        updateUndoRedoControls();
        if (DISPOSABLE_RENDER.equals(rxKey)) {
            mPendingRenderKey = null;
        }
    }

    /**
     * Clear the unsaved-changes state through the editor state subject when
     * the whole batch finished without any failure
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
     * Save the image at the given index to the gallery: full decode, the
     * canonical applyEdits at the full resolution, the AUTO format
     * resolution, the alpha flattening and the shared
     * {@link MediaHelper#insertImage} with the format-matching extension.
     * Runs on a background thread.
     */
    @SuppressLint("MissingPermission")
    private SaveResult saveImageTask(EditorState editorState, int index) {
        SaveResult saveResult = new SaveResult(index);
        try {
            Uri uri = Uri.parse(editorState.mUris.get(index));
            Bitmap fullBitmap = mImageHelper.decodeFullBitmap(uri);
            Bitmap resultBitmap = null;
            try {
                UtilityImageEdit edit = editorState.mEdits.get(index);
                Rect cropRect = toPixelRect(edit.mCropRect,
                        fullBitmap.getWidth(), fullBitmap.getHeight());
                int[] compositeDims = computeCompositeDims(edit.mCropRect,
                        edit.mRotation, fullBitmap.getWidth(), fullBitmap.getHeight());
                int[] resizeTarget = computeResizeTarget(edit.mResizeSpec,
                        compositeDims[0], compositeDims[1]);
                resultBitmap = mImageHelper.applyEdits(fullBitmap, cropRect,
                        edit.mRotation, resizeTarget[0], resizeTarget[1]);
                Bitmap.CompressFormat format = resolveOutputFormat(
                        editorState.mOutputFormat, detectSourceMime(uri));
                Bitmap encodedBitmap = flattenAlphaIfNeeded(resultBitmap, format);
                try {
                    String title = SAVED_FILE_PREFIX + (index + 1) + "_"
                            + System.currentTimeMillis()
                            + extensionForFormat(format);
                    String stringUrl = mMediaHelper.insertImage(encodedBitmap,
                            title, title, format, editorState.mQuality);
                    if (stringUrl == null) {
                        saveResult.mStatus = SaveResult.STATUS_FAILED;
                    } else {
                        saveResult.mStatus = SaveResult.STATUS_SAVED;
                    }
                } finally {
                    if (encodedBitmap != resultBitmap) {
                        encodedBitmap.recycle();
                    }
                }
            } finally {
                fullBitmap.recycle();
                if (resultBitmap != null && resultBitmap != fullBitmap) {
                    resultBitmap.recycle();
                }
            }
        } catch (Exception | OutOfMemoryError e) {
            mLogger.e(TAG, e.getMessage(), e);
            saveResult.mStatus = SaveResult.STATUS_FAILED;
        }
        return saveResult;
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
            // every utility output is a re-encode, the embedded metadata
            // (EXIF) never survives it — the privacy-positive note
            message.append("\n").append(activity.getString(R.string.metadata_removed));
        }
        for (SaveResult saveResult : mSaveResults) {
            String imageLabel = activity.getString(R.string.image_number_, saveResult.mIndex + 1);
            if (saveResult.mStatus == SaveResult.STATUS_FAILED) {
                message.append("\n").append(activity.getString(R.string.failed_to_save_, imageLabel));
            }
        }
        new AlertDialog.Builder(activity)
                .setTitle(R.string.title_save_result)
                .setMessage(message.toString())
                // OK only dismisses: the editor STAYS OPEN after a batch
                // save (the Lens Blur / Face editor product decision) — the
                // user can keep editing; a later back-press pops normally
                // (unsaved-changes was already cleared on zero failures)
                .setPositiveButton(android.R.string.ok, null)
                .setCancelable(false)
                .show();
    }

    // ------------------------------------------------------------------
    // share
    // ------------------------------------------------------------------

    /**
     * Share the CURRENT image at the full resolution: the canonical
     * applyEdits, the AUTO format resolution, the alpha flattening and a
     * temp file written with the format-matching extension and mime. The
     * resolved format travels out of the background task inside the
     * {@link ShareFileResult} — the main-thread consumer never resolves it
     * itself (a mime detection here would run ContentResolver + decoder
     * I/O on the main thread).
     */
    private void shareImage() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        int index = editorState.mCurrentIndex;
        // dispose the running size measure first: share and measure are
        // mutually exclusive pipelines
        mRxDisposer.dispose(DISPOSABLE_MEASURE);
        mProgressDialog.show(false, 0, activity.getString(R.string.preparing_share),
                () -> onPipelineCancelRequested(DISPOSABLE_SHARE));
        mRxDisposer.add(DISPOSABLE_SHARE, Single.fromCallable(() ->
                        buildShareFile(editorState, index))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((shareResult, throwable) -> {
                    mProgressDialog.hide();
                    updateUndoRedoControls();
                    if (throwable != null) {
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        mLogger.i(TAG, activity.getString(R.string.share_failed));
                    } else {
                        // a previous share file is deleted before the new one
                        // replaces it (the page holds only the latest file)
                        if (mLastShareFile != null) {
                            mLastShareFile.delete();
                        }
                        mLastShareFile = shareResult.mFile;
                        UiUtils.shareFile(activity, shareResult.mFile,
                                activity.getString(R.string.share),
                                mimeForFormat(shareResult.mFormat));
                    }
                }));
    }

    /**
     * Result of the share file build: the temp file AND the compress
     * format it was written with, so the main-thread consumer derives the
     * share mime without any I/O (the format was already resolved on the
     * background thread), never serialized
     */
    private static class ShareFileResult {
        private final File mFile;
        private final Bitmap.CompressFormat mFormat;

        private ShareFileResult(File file, Bitmap.CompressFormat format) {
            mFile = file;
            mFormat = format;
        }
    }

    /**
     * Composite the currently displayed image at the full resolution and
     * write it to a temp file to be shared, carrying the resolved compress
     * format out for the consumer. Runs on a background thread.
     */
    private ShareFileResult buildShareFile(EditorState editorState, int index) {
        try {
            Uri uri = Uri.parse(editorState.mUris.get(index));
            Bitmap fullBitmap = mImageHelper.decodeFullBitmap(uri);
            Bitmap resultBitmap = null;
            try {
                UtilityImageEdit edit = editorState.mEdits.get(index);
                Rect cropRect = toPixelRect(edit.mCropRect,
                        fullBitmap.getWidth(), fullBitmap.getHeight());
                int[] compositeDims = computeCompositeDims(edit.mCropRect,
                        edit.mRotation, fullBitmap.getWidth(), fullBitmap.getHeight());
                int[] resizeTarget = computeResizeTarget(edit.mResizeSpec,
                        compositeDims[0], compositeDims[1]);
                resultBitmap = mImageHelper.applyEdits(fullBitmap, cropRect,
                        edit.mRotation, resizeTarget[0], resizeTarget[1]);
                Bitmap.CompressFormat format = resolveOutputFormat(
                        editorState.mOutputFormat, detectSourceMime(uri));
                Bitmap encodedBitmap = flattenAlphaIfNeeded(resultBitmap, format);
                try {
                    File shareFile = mImageHelper.createImageTempFile(
                            SHARE_FILE_PREFIX + System.currentTimeMillis()
                                    + extensionForFormat(format),
                            encodedBitmap, format, editorState.mQuality);
                    return new ShareFileResult(shareFile, format);
                } finally {
                    if (encodedBitmap != resultBitmap) {
                        encodedBitmap.recycle();
                    }
                }
            } finally {
                fullBitmap.recycle();
                if (resultBitmap != null && resultBitmap != fullBitmap) {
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

    /**
     * @return the file extension of the given compress format
     */
    private static String extensionForFormat(Bitmap.CompressFormat format) {
        if (format == Bitmap.CompressFormat.PNG) {
            return ".png";
        }
        if (format == Bitmap.CompressFormat.WEBP) {
            return ".webp";
        }
        return ".jpg";
    }

    /**
     * @return the mime type of the given compress format (the classic WEBP
     * constant maps to image/webp)
     */
    private static String mimeForFormat(Bitmap.CompressFormat format) {
        if (format == Bitmap.CompressFormat.PNG) {
            return "image/png";
        }
        if (format == Bitmap.CompressFormat.WEBP) {
            return "image/webp";
        }
        return "image/jpeg";
    }

    // ------------------------------------------------------------------
    // back press
    // ------------------------------------------------------------------

    private NavBackPressResult handleBack() {
        if (mProgressDialog.isWorking()) {
            // a preparation/render/measure-cancel/save/share is running,
            // the back press is ignored
            return NavBackPressResult.noPop();
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState != null && editorState.mHasUnsavedChanges) {
            Activity activity = mNavigator.getActivity();
            new AlertDialog.Builder(activity)
                    .setTitle(R.string.title_discard_changes)
                    .setMessage(R.string.msg_discard_utilities_changes)
                    .setPositiveButton(android.R.string.ok, (dialog, which) -> mNavigator.pop())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return NavBackPressResult.noPop();
        }
        return NavBackPressResult.pop();
    }

    // ------------------------------------------------------------------
    // view helpers
    // ------------------------------------------------------------------

    /**
     * Give an op/aspect toggle button a runtime-resolved selected-state
     * background AND text tint (a "?attr" ColorStateList in XML is not
     * reliably resolved on a MaterialButton background, the photo-filter
     * tile precedent resolves the theme colors in code). The text tint is
     * required because the filled MaterialButton style draws its label in
     * colorOnPrimary — white on the surface-colored unselected background
     * of a light theme renders the label invisible.
     */
    private static void applyOpSelectionTint(MaterialButton button) {
        int primaryColor = MaterialColors.getColor(button,
                androidx.appcompat.R.attr.colorPrimary);
        int surfaceColor = MaterialColors.getColor(button,
                com.google.android.material.R.attr.colorSurface);
        int onPrimaryColor = MaterialColors.getColor(button,
                com.google.android.material.R.attr.colorOnPrimary);
        int onSurfaceColor = MaterialColors.getColor(button,
                com.google.android.material.R.attr.colorOnSurface);
        button.setBackgroundTintList(new android.content.res.ColorStateList(
                new int[][]{
                        {android.R.attr.state_selected},
                        {-android.R.attr.state_selected}
                },
                new int[]{primaryColor, surfaceColor}));
        button.setTextColor(new android.content.res.ColorStateList(
                new int[][]{
                        {android.R.attr.state_selected},
                        {-android.R.attr.state_selected}
                },
                new int[]{onPrimaryColor, onSurfaceColor}));
    }
}
