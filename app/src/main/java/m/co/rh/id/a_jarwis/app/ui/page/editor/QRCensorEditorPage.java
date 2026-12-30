package m.co.rh.id.a_jarwis.app.ui.page.editor;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.AppCompatImageButton;
import androidx.appcompat.widget.AppCompatImageView;
import androidx.appcompat.widget.AppCompatTextView;
import androidx.core.content.ContextCompat;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.slider.Slider;

import java.io.File;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.Serializable;
import java.util.ArrayList;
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
import m.co.rh.id.a_jarwis.app.ui.component.UndoRedoStacks;
import m.co.rh.id.a_jarwis.app.ui.page.nav.param.UriList;
import m.co.rh.id.a_jarwis.base.provider.IStatefulViewProvider;
import m.co.rh.id.a_jarwis.base.provider.component.helper.FileHelper;
import m.co.rh.id.a_jarwis.base.provider.component.helper.ImageHelper;
import m.co.rh.id.a_jarwis.base.provider.component.helper.MediaHelper;
import m.co.rh.id.a_jarwis.base.rx.RxDisposer;
import m.co.rh.id.a_jarwis.base.ui.component.ZoomPanController;
import m.co.rh.id.a_jarwis.base.util.UiUtils;
import m.co.rh.id.a_jarwis.ml_engine.model.BlurConfig;
import m.co.rh.id.a_jarwis.ml_engine.model.PipelineCancelledException;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.FaceEngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.QREngine;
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
 * Interactive QR code censor editor.
 * Shows each picked image with the detected QR codes outlined on a downscaled preview,
 * tapping a QR code toggles its censoring. The save/share composites the censoring blur
 * at the full resolution before writing the result to the gallery/temp file.
 */
public class QRCensorEditorPage extends StatefulView<Activity> implements RequireComponent<Provider>, NavOnBackPressed<Activity>, View.OnClickListener, ZoomPanController.CompareHost {

    private static final String TAG = "QRCensorEditorPage";

    /**
     * Max dimension (longest side) of the decoded preview bitmap shown on the editor
     */
    private static final int PREVIEW_MAX_DIM = 1280;
    /**
     * Max dimension (longest side) of the decoded bitmap used for the QR detection,
     * higher than the preview so small QR codes are still found
     */
    private static final int DETECT_MAX_DIM = 2048;
    /**
     * QR rect outline stroke width relative to the preview width
     */
    private static final float OUTLINE_WIDTH_SCALE = 0.004f;
    /**
     * File name prefix of the temp file created for sharing a censored image
     */
    private static final String SHARE_FILE_PREFIX = "qrcensor_share_";
    /**
     * File name prefix of the private cache copy of a picked image, created once
     * per image at detection time because content uri grants are ephemeral and
     * do not survive a process restart
     */
    private static final String EDITOR_SOURCE_PREFIX = "qr_editor_source_";

    /**
     * Serializable editor state of this page,
     * only holds serializable fields (strings, boxed types and primitive arrays)
     * so it survives the navigator snapshot, never hold Uri/Rect/Bitmap here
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
         * death. Every entry is the deep-copied PRIOR snapshot of one image
         * tagged with the batch id of the committed edit: a single edit
         * pushes a one-image batch, a bulk op pushes the SAME id to EVERY
         * affected image's stack so one undo reverts the whole bulk op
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
     * One undo/redo entry of a single image: the deep-copied snapshot of
     * the image's whole edit state plus the batch id of the committed edit
     * (the id groups a bulk op's sibling entries across the per-image
     * stacks so a single undo reverts the whole bulk op)
     */
    private static class ImageEditEntry implements Serializable {
        private static final long serialVersionUID = 1L;

        private final int mBatchId;
        private final ImageEditState mSnapshot;

        private ImageEditEntry(int batchId, ImageEditState snapshot) {
            mBatchId = batchId;
            mSnapshot = snapshot;
        }
    }

    /**
     * Edit state of a single image in the batch
     */
    private static class ImageEditState implements Serializable {
        private static final long serialVersionUID = 1L;

        /**
         * Detected QR rects in the detection bitmap coordinate {left, top, right, bottom},
         * null means the QR codes of this image have not been detected yet
         */
        private ArrayList<int[]> mQrRects;
        /**
         * Censor toggle of each detected QR code, aligned with mQrRects
         */
        private ArrayList<Boolean> mCensorQrList;
        /**
         * Detection bitmap dimension, the rects are stored in this coordinate
         * space and scaled to the preview coordinate for display and to the
         * full resolution coordinate for save/share
         */
        private int mDetectWidth;
        private int mDetectHeight;
        /**
         * Blur shape and strength of this image, null means the config is not
         * initialized yet (e.g. a snapshot persisted by the previous build),
         * the read path falls back to the last used config
         */
        private BlurConfig mBlurConfig;

        private ArrayList<int[]> getQrRects() {
            return mQrRects;
        }

        private void setQrRects(ArrayList<int[]> qrRects) {
            mQrRects = qrRects;
        }

        private ArrayList<Boolean> getCensorQrList() {
            return mCensorQrList;
        }

        private void setCensorQrList(ArrayList<Boolean> censorQrList) {
            mCensorQrList = censorQrList;
        }

        private void setDetectSize(int detectWidth, int detectHeight) {
            mDetectWidth = detectWidth;
            mDetectHeight = detectHeight;
        }

        /**
         * Blur shape and strength of this image, null means the config is not
         * initialized yet (e.g. a snapshot persisted by the previous build),
         * the read path falls back to the last used config
         */
        private BlurConfig getBlurConfig() {
            return mBlurConfig;
        }

        private void setBlurConfig(BlurConfig blurConfig) {
            mBlurConfig = blurConfig;
        }

        /**
         * @return a deep copy of this edit state, the rect arrays and the
         * toggle list are copied too (the live state mutates them in place)
         */
        private ImageEditState snapshot() {
            ImageEditState snapshot = new ImageEditState();
            if (mQrRects != null) {
                ArrayList<int[]> qrRects = new ArrayList<>(mQrRects.size());
                for (int[] rectArr : mQrRects) {
                    qrRects.add(new int[]{rectArr[0], rectArr[1],
                            rectArr[2], rectArr[3]});
                }
                snapshot.mQrRects = qrRects;
            }
            if (mCensorQrList != null) {
                snapshot.mCensorQrList = new ArrayList<>(mCensorQrList);
            }
            snapshot.mDetectWidth = mDetectWidth;
            snapshot.mDetectHeight = mDetectHeight;
            if (mBlurConfig != null) {
                snapshot.mBlurConfig = new BlurConfig(mBlurConfig);
            }
            return snapshot;
        }
    }

    /**
     * Runtime preview cache of the currently displayed image,
     * never serialized (bitmaps must not be in the navigator snapshot)
     */
    private static class PreviewCache {
        private final int mImageIndex;
        private final BlurConfig mBlurConfig;
        private final Bitmap mPreview;
        private final ArrayList<Bitmap> mBlurredCrops;

        private PreviewCache(int imageIndex, BlurConfig blurConfig,
                             Bitmap preview, ArrayList<Bitmap> blurredCrops) {
            mImageIndex = imageIndex;
            mBlurConfig = blurConfig;
            mPreview = preview;
            mBlurredCrops = blurredCrops;
        }
    }

    /**
     * Detection result of a single image, used while the detection pipeline is running
     */
    private static class DetectedImage {
        private final int mIndex;
        /**
         * Private cache copy of the source image created during detection when
         * the source uri is not a file uri, null when the source is already a
         * file uri or the copy failed (the original uri keeps being used)
         */
        private File mSourceFile;
        private ArrayList<int[]> mQrRects;
        private ArrayList<Boolean> mCensorQrList;
        private int mDetectWidth;
        private int mDetectHeight;
        private PreviewCache mPreviewCache;

        private DetectedImage(int index) {
            mIndex = index;
        }
    }

    /**
     * Save result of a single image, used while the save pipeline is running
     */
    private static class SaveResult {
        private static final int STATUS_SAVED = 1;
        private static final int STATUS_FAILED = 2;
        private static final int STATUS_NO_QR = 3;
        private static final int STATUS_NO_QR_SELECTED = 4;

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
    private transient QREngine mQrEngine;
    private transient FaceEngine mFaceEngine;
    private transient FileHelper mFileHelper;
    private transient ImageHelper mImageHelper;
    private transient MediaHelper mMediaHelper;
    private transient SettingsSharedPreferences mSettingsSharedPreferences;

    // view
    private transient AppCompatImageView mImageView;
    /**
     * Pinch-zoom/pan/double-tap/hold-to-compare controller of the preview
     * image view, transient only (never part of the navigator snapshot).
     * The confirmed tap drives the QR toggle (the controller calls
     * performClick), the hold-to-compare peek shows the un-composited
     * preview
     */
    private transient ZoomPanController mZoomPanController;
    private transient View mContainerPager;
    private transient AppCompatTextView mTextImagePager;
    private transient AppCompatImageButton mButtonPrevImage;
    private transient AppCompatImageButton mButtonNextImage;
    private transient MaterialButtonToggleGroup mToggleBlurShape;
    private transient MaterialButtonToggleGroup mToggleCensorStyle;
    private transient Slider mSliderBlurStrength;
    private transient AppCompatTextView mTextNoQr;
    private transient MaterialButton mButtonUndo;
    private transient MaterialButton mButtonRedo;
    /**
     * Busy-guard progress dialog of the editor pipelines (see
     * {@link EditorProgressDialog}), its isWorking is the gate every
     * pipeline relies on
     */
    private transient EditorProgressDialog mProgressDialog;

    // runtime
    private transient PreviewCache mPreviewCache;
    private transient Bitmap mDisplayBitmap;
    private transient boolean mIsDetecting;
    private transient int mDetectionProgressCount;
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
     * Last blur shape/strength used by the user in this session (not persisted),
     * the initial config of each newly detected image
     */
    private transient BlurConfig mLastUsedBlurConfig;
    /**
     * Guard flag while the config controls reflect the current image config
     * programmatically, so the update does not feed back into the change handlers
     */
    private transient boolean mIsUpdatingBlurConfigControls;

    public QRCensorEditorPage() {
        mEditorState = new SerialBehaviorSubject<>();
        mSessionSourceFiles = new ArrayList<>();
    }

    @Override
    public void provideComponent(Provider provider) {
        mSvProvider = provider.get(IStatefulViewProvider.class);
        mLogger = mSvProvider.get(ILogger.class);
        mExecutorService = mSvProvider.get(ExecutorService.class);
        mRxDisposer = mSvProvider.get(RxDisposer.class);
        mQrEngine = mSvProvider.get(QREngine.class);
        mFaceEngine = mSvProvider.get(FaceEngine.class);
        mFileHelper = mSvProvider.get(FileHelper.class);
        mImageHelper = mSvProvider.get(ImageHelper.class);
        mMediaHelper = mSvProvider.get(MediaHelper.class);
        mSettingsSharedPreferences = mSvProvider.get(SettingsSharedPreferences.class);
        // session-level source copy list (not persisted), re-initialized here
        // because Java deserialization does not run the constructor
        mSessionSourceFiles = new ArrayList<>();
        // session-level last used blur config (not persisted), it becomes the
        // initial config of each image detected in this session. Seeded with
        // the square shape at the maximum strength because an ellipse at a low
        // strength leaves the QR finder patterns near the corners readable
        mLastUsedBlurConfig = new BlurConfig(BlurConfig.SHAPE_SQUARE, BlurConfig.STRENGTH_MAX);
    }

    // ClickableViewAccessibility is suppressed because the zoom controller
    // calls performClick when the tap is handled
    @SuppressLint("ClickableViewAccessibility")
    @Override
    protected View createView(Activity activity, ViewGroup container) {
        View rootView = activity.getLayoutInflater().inflate(R.layout.page_qr_censor_editor, container, false);
        // the busy-guard progress dialog component is created before the
        // first pipeline can start (the QR detection below shows it)
        mProgressDialog = new EditorProgressDialog(activity, R.string.title_qr_censor);
        MaterialToolbar toolbar = rootView.findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> {
            NavBackPressResult result = handleBack();
            if (result != null && result.shouldPop()) {
                mNavigator.pop();
            }
        });
        mImageView = rootView.findViewById(R.id.imageView);
        // pinch-zoom/pan navigation with the hold-to-compare peek of the
        // un-composited preview, the controller switches the image view to
        // the MATRIX scale type and computes the fit itself. The confirmed
        // tap maps through the inverted image matrix (works at any zoom)
        mZoomPanController = new ZoomPanController(mImageView);
        mZoomPanController.setCompareHost(this);
        mZoomPanController.setTapListener((viewX, viewY) -> toggleQrAt(viewX, viewY));
        mImageView.setOnTouchListener((v, event) -> mZoomPanController.onTouch(event));
        mImageView.setContentDescription(activity.getString(R.string.editor_hold_to_compare));
        mContainerPager = rootView.findViewById(R.id.container_pager);
        mTextImagePager = rootView.findViewById(R.id.text_image_pager);
        mButtonPrevImage = rootView.findViewById(R.id.button_prev_image);
        mButtonPrevImage.setOnClickListener(this);
        mButtonNextImage = rootView.findViewById(R.id.button_next_image);
        mButtonNextImage.setOnClickListener(this);
        mToggleBlurShape = rootView.findViewById(R.id.toggle_blur_shape);
        mToggleBlurShape.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) {
                // only the newly checked button selects the shape
                return;
            }
            if (checkedId == R.id.button_shape_ellipse) {
                changeBlurShape(BlurConfig.SHAPE_ELLIPSE);
            } else if (checkedId == R.id.button_shape_square) {
                changeBlurShape(BlurConfig.SHAPE_SQUARE);
            }
        });
        mToggleCensorStyle = rootView.findViewById(R.id.toggle_censor_style);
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
                // applied on stop tracking so the crops are not rebuilt on every tick
                EditorState editorState = mEditorState.getValue();
                if (editorState == null || editorState.mCurrentIndex != mTrackedImageIndex) {
                    // the user has switched to another image meanwhile, skip the apply
                    return;
                }
                changeBlurStrength(Math.round(slider.getValue()));
            }
        });
        mTextNoQr = rootView.findViewById(R.id.text_no_qr);
        mButtonUndo = rootView.findViewById(R.id.button_undo);
        mButtonUndo.setOnClickListener(this);
        mButtonRedo = rootView.findViewById(R.id.button_redo);
        mButtonRedo.setOnClickListener(this);
        View censorAllButton = rootView.findViewById(R.id.button_censor_all);
        censorAllButton.setOnClickListener(this);
        View clearAllButton = rootView.findViewById(R.id.button_clear_all);
        clearAllButton.setOnClickListener(this);
        View applyAllButton = rootView.findViewById(R.id.button_apply_all);
        applyAllButton.setOnClickListener(this);
        View saveButton = rootView.findViewById(R.id.button_save);
        saveButton.setOnClickListener(this);
        View shareButton = rootView.findViewById(R.id.button_share);
        shareButton.setOnClickListener(this);
        mRxDisposer.add("createView_onEditorStateChanged", mEditorState.getSubject()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::onEditorStateChanged));
        if (mEditorState.getValue() == null) {
            // first open, parse the picked image uris and detect the QR codes of each image
            mEditorState.onNext(parseRouteArgs());
        }
        // detect the images whose QR codes have not been detected yet (mQrRects == null),
        // on restore (e.g. process death in the middle of the detection) only the pending
        // images are re-detected, the detected ones keep their persisted rects and toggles
        // and the subscription above re-decodes their preview without re-detection
        startQrDetection(mEditorState.getValue());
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
        if (mProgressDialog != null) {
            mProgressDialog.dispose();
            mProgressDialog = null;
        }
        if (mZoomPanController != null) {
            // close a pending compare display before any bitmap is recycled
            mZoomPanController.endCompare();
            mZoomPanController.detach();
            mZoomPanController = null;
        }
        recyclePreviewCache();
        if (mDisplayBitmap != null) {
            mDisplayBitmap.recycle();
            mDisplayBitmap = null;
        }
        if (mLastShareFile != null) {
            mLastShareFile.delete();
            mLastShareFile = null;
        }
        if (mSessionSourceFiles != null) {
            // best effort deletion of the source copies owned by this session,
            // nothing reads them once the editor page is popped. The list is kept
            // (cleared only) so a straggling detection emission can never NPE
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
        mToggleBlurShape = null;
        mToggleCensorStyle = null;
        mSliderBlurStrength = null;
        mTextNoQr = null;
        mButtonUndo = null;
        mButtonRedo = null;
        if (mSvProvider != null) {
            mSvProvider.dispose();
            mSvProvider = null;
        }
        mLogger = null;
        mExecutorService = null;
        mRxDisposer = null;
        mQrEngine = null;
        mFaceEngine = null;
        mFileHelper = null;
        mImageHelper = null;
        mMediaHelper = null;
        mLastUsedBlurConfig = null;
    }

    @Override
    public void onClick(View view) {
        int id = view.getId();
        if (id == R.id.button_censor_all) {
            setAllQrCensored(true);
        } else if (id == R.id.button_clear_all) {
            setAllQrCensored(false);
        } else if (id == R.id.button_apply_all) {
            applyBlurConfigToAll();
        } else if (id == R.id.button_undo) {
            undoImageEdit();
        } else if (id == R.id.button_redo) {
            redoImageEdit();
        } else if (id == R.id.button_prev_image) {
            switchImage(-1);
        } else if (id == R.id.button_next_image) {
            switchImage(1);
        } else if (id == R.id.button_save) {
            saveImages();
        } else if (id == R.id.button_share) {
            shareImage();
        }
    }

    @Override
    public void onCompareStart() {
        // hold-to-compare peek: swap the un-composited preview in (the same
        // dimensions as the composited display bitmap), the controller
        // derives the display matrix from its own fit while preserving the
        // current zoom
        PreviewCache previewCache = mPreviewCache;
        if (mZoomPanController != null && previewCache != null) {
            mZoomPanController.startCompare(previewCache.mPreview);
        }
    }

    @Override
    public void onCompareEnd() {
        // the peek reverts to the composited preview, guarded (a no-op when
        // the compare was already ended internally)
        if (mZoomPanController != null) {
            mZoomPanController.endCompare();
        }
    }

    @Override
    public NavBackPressResult onBackPressed(View currentView, Activity activity, INavigator navigator) {
        return handleBack();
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
        updateBlurConfigControls(editorState);
        updateUndoRedoControls();
        if (mIsDetecting) {
            // the detection pipeline builds the preview cache of the displayed image itself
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
        PreviewCache previewCache = mPreviewCache;
        if (previewCache != null
                && previewCache.mImageIndex == editorState.mCurrentIndex
                && previewCache.mBlurConfig.equals(
                getBlurConfig(editorState, editorState.mCurrentIndex))) {
            compositeAndShow(editorState);
        } else {
            preparePreviewCache(editorState);
        }
    }

    /**
     * Detect the QR codes of the images that have not been detected yet,
     * an image is pending when its QR rects are still null
     */
    private void startQrDetection(EditorState editorState) {
        ArrayList<Integer> pendingIndexes = new ArrayList<>();
        for (int i = 0; i < editorState.mUris.size(); i++) {
            if (editorState.mImageEditStates.get(i).getQrRects() == null) {
                pendingIndexes.add(i);
            }
        }
        if (pendingIndexes.isEmpty()) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        int total = pendingIndexes.size();
        mIsDetecting = true;
        mDetectionProgressCount = 0;
        // QR detection is fast local processing with no engine checkpoint,
        // the dialog cancel DISPOSES the pipeline (the checkpoint-less
        // honest cancel, the in-flight task's delivery is cut)
        mProgressDialog.show(true, total,
                activity.getString(R.string.detecting_qr_progress,
                        mDetectionProgressCount, total),
                () -> onDetectionCancelRequested());
        mRxDisposer.add("startQrDetection", Flowable.fromIterable(pendingIndexes)
                .subscribeOn(Schedulers.from(mExecutorService))
                .map(index -> detectImageTask(editorState, index))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        detectedImage -> {
                            onImageDetected(editorState, detectedImage);
                            mDetectionProgressCount++;
                            mProgressDialog.update(mDetectionProgressCount, total,
                                    activity.getString(R.string.detecting_qr_progress,
                                            mDetectionProgressCount, total));
                        },
                        throwable -> {
                            mIsDetecting = false;
                            mProgressDialog.hide();
                            if (throwable instanceof PipelineCancelledException) {
                                // defensive: the detection pipeline carries
                                // no checkpoint today, but a cancel is a
                                // silent abort if one ever lands — never a
                                // failure, and it must never commit the
                                // empty-rects state the task catch produces
                                mRxDisposer.dispose("startQrDetection");
                                displayCurrentImage(mEditorState.getValue());
                                updateUndoRedoControls();
                                return;
                            }
                            // a catastrophic scheduler error must not leave a blank editor,
                            // the preview build degrades gracefully with null rects
                            displayCurrentImage(mEditorState.getValue());
                            updateUndoRedoControls();
                            mLogger.e(TAG, throwable.getMessage(), throwable);
                        },
                        () -> {
                            mIsDetecting = false;
                            mProgressDialog.hide();
                            displayCurrentImage(mEditorState.getValue());
                            updateUndoRedoControls();
                        }
                ));
    }

    /**
     * Cancel click handler of the CHECKPOINT-LESS detection dialog: dispose
     * the running detection (the in-flight task's delivery is cut), reset
     * the detection gate, hide the dialog and show the current image
     * undetected
     */
    private void onDetectionCancelRequested() {
        mRxDisposer.dispose("startQrDetection");
        mIsDetecting = false;
        mProgressDialog.hide();
        displayCurrentImage(mEditorState.getValue());
        updateUndoRedoControls();
    }

    /**
     * Decode the image at the given index for the QR detection and detect its QR codes,
     * then decode the downscaled preview and build the blurred crops of the displayed
     * image. Runs on a background thread.
     */
    private DetectedImage detectImageTask(EditorState editorState, int index) {
        DetectedImage detectedImage = new DetectedImage(index);
        Bitmap detectBitmap = null;
        try {
            Uri sourceUri = Uri.parse(editorState.mUris.get(index));
            // content uri grants are ephemeral and die with the process, copy the
            // image to a private cache file once so the editor still works after a
            // process restart (the snapshot persists the file uri, see onImageDetected)
            if (!"file".equals(sourceUri.getScheme())) {
                detectedImage.mSourceFile = copySourceToTempFile(sourceUri, index);
            }
            Uri uri = detectedImage.mSourceFile != null
                    ? Uri.fromFile(detectedImage.mSourceFile) : sourceUri;
            // the detection runs on a higher resolution decode than the preview
            // so small QR codes are still found, the rects are stored in this
            // detection coordinate and scaled to the preview/full coordinate later
            detectBitmap = mImageHelper.decodeDownscaledBitmap(uri, DETECT_MAX_DIM);
            List<Rect> detectedRects = mQrEngine.detectQrCodes(detectBitmap);
            ArrayList<int[]> qrRects = new ArrayList<>();
            ArrayList<Boolean> censorQrList = new ArrayList<>();
            for (Rect rect : detectedRects) {
                Rect clampedRect = clampRect(rect, detectBitmap.getWidth(), detectBitmap.getHeight());
                qrRects.add(new int[]{clampedRect.left, clampedRect.top,
                        clampedRect.right, clampedRect.bottom});
                censorQrList.add(Boolean.TRUE);
            }
            detectedImage.mQrRects = qrRects;
            detectedImage.mCensorQrList = censorQrList;
            detectedImage.mDetectWidth = detectBitmap.getWidth();
            detectedImage.mDetectHeight = detectBitmap.getHeight();
        } catch (Exception | OutOfMemoryError e) {
            if (e instanceof PipelineCancelledException) {
                // defensive: this detection carries no engine checkpoint
                // today, but a cancel is a silent abort if one ever lands —
                // rethrow it unwrapped so the pipeline error consumer
                // recognizes it, degrading it into the empty-rects state
                // below would COMMIT the cancelled detection
                throw (PipelineCancelledException) e;
            }
            mLogger.e(TAG, e.getMessage(), e);
            // the detection itself failed, keep the editor usable for the
            // remaining images with an empty (no QR) state
            detectedImage.mQrRects = new ArrayList<>();
            detectedImage.mCensorQrList = new ArrayList<>();
        } finally {
            if (detectBitmap != null) {
                detectBitmap.recycle();
            }
        }
        // a preview decode or crop build failure must not discard the already
        // collected rects, the preview cache is rebuilt on the next display
        // pass instead (see preparePreviewCache)
        Bitmap preview = null;
        ArrayList<Bitmap> blurredCrops = null;
        try {
            Uri uri = Uri.parse(editorState.mUris.get(index));
            preview = mImageHelper.decodeDownscaledBitmap(uri, PREVIEW_MAX_DIM);
            if (index == editorState.mCurrentIndex) {
                // build the preview cache of the displayed image while the preview is decoded
                float previewScale = computePreviewScale(uri, preview);
                BlurConfig blurConfig = getBlurConfig(editorState, index);
                blurredCrops = new ArrayList<>();
                ArrayList<int[]> qrRects = detectedImage.mQrRects;
                if (qrRects != null) {
                    for (int[] rectArr : qrRects) {
                        Rect previewRect = scaleRect(rectArr, detectedImage.mDetectWidth,
                                detectedImage.mDetectHeight,
                                preview.getWidth(), preview.getHeight());
                        Bitmap qrCrop = mImageHelper.cropBitmap(preview, previewRect);
                        blurredCrops.add(mFaceEngine.blurFaceCrop(qrCrop, previewScale,
                                blurConfig));
                        qrCrop.recycle();
                    }
                }
                detectedImage.mPreviewCache = new PreviewCache(index,
                        new BlurConfig(blurConfig), preview, blurredCrops);
                preview = null; // the ownership moved to the preview cache
            }
        } catch (Exception | OutOfMemoryError e) {
            mLogger.e(TAG, e.getMessage(), e);
            if (blurredCrops != null) {
                // the preview cache build failed before the cache took ownership,
                // recycle the crops already produced (same pattern as the preview)
                for (Bitmap blurredCrop : blurredCrops) {
                    blurredCrop.recycle();
                }
                blurredCrops.clear();
            }
        } finally {
            if (preview != null) {
                preview.recycle();
            }
        }
        return detectedImage;
    }

    /**
     * Copy the given source image to a private cache temp file, a raw buffered
     * byte copy so the original quality and EXIF stay intact for the save path.
     *
     * @param sourceUri ephemeral source uri of the picked image
     * @param index     image index, used for the temp file name
     * @return the created temp file or null when the copy failed
     * (the original uri keeps being used, same as before the copy existed)
     */
    private File copySourceToTempFile(Uri sourceUri, int index) {
        String fileName = EDITOR_SOURCE_PREFIX + index + ".jpg";
        try {
            String lastSegment = sourceUri.getLastPathSegment();
            if (lastSegment != null) {
                int dotIndex = lastSegment.lastIndexOf('.');
                if (dotIndex >= 0) {
                    String extension = lastSegment.substring(dotIndex + 1);
                    // keep the original extension only when it is a plausible one,
                    // the file name must stay a safe single path segment
                    if (!extension.isEmpty() && extension.length() <= 4
                            && extension.matches("[A-Za-z0-9]+")) {
                        fileName = EDITOR_SOURCE_PREFIX + index + "." + extension;
                    }
                }
            }
            return mFileHelper.createTempFile(fileName, sourceUri);
        } catch (Exception | OutOfMemoryError e) {
            mLogger.e(TAG, e.getMessage(), e);
            return null;
        }
    }

    private void onImageDetected(EditorState editorState, DetectedImage detectedImage) {
        ImageEditState imageEditState = editorState.mImageEditStates.get(detectedImage.mIndex);
        imageEditState.setQrRects(detectedImage.mQrRects);
        imageEditState.setCensorQrList(detectedImage.mCensorQrList);
        imageEditState.setDetectSize(detectedImage.mDetectWidth, detectedImage.mDetectHeight);
        if (detectedImage.mSourceFile != null) {
            // replace the ephemeral content uri with the private copy uri on the
            // main thread before the state emission, so the snapshot persists the
            // file uri and every later step (preview rebuild, save, share, restore)
            // reads the copy
            editorState.mUris.set(detectedImage.mIndex,
                    Uri.fromFile(detectedImage.mSourceFile).toString());
            if (mSessionSourceFiles == null) {
                // belt-and-braces against a deserialized instance (the list is
                // normally re-initialized in provideComponent)
                mSessionSourceFiles = new ArrayList<>();
            }
            mSessionSourceFiles.add(detectedImage.mSourceFile);
        }
        if (detectedImage.mPreviewCache != null) {
            // the replaced preview may be the compare display source, close
            // the compare before recycling it
            if (mZoomPanController != null) {
                mZoomPanController.endCompare();
            }
            recyclePreviewCache();
            mPreviewCache = detectedImage.mPreviewCache;
        }
        mEditorState.onNext(editorState);
    }

    /**
     * Decode the preview of the current image and re-blur its QR crops
     * from the persisted rects, the detection is not re-run
     */
    private void preparePreviewCache(EditorState editorState) {
        int index = editorState.mCurrentIndex;
        Activity activity = mNavigator.getActivity();
        mProgressDialog.show(false, 0, activity.getString(R.string.loading_image),
                () -> onPipelineCancelRequested("preparePreviewCache"));
        mRxDisposer.add("preparePreviewCache", Single.fromCallable(() ->
                        buildPreviewCache(editorState, index))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((previewCache, throwable) -> {
                    mProgressDialog.hide();
                    updateUndoRedoControls();
                    if (throwable != null) {
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        return;
                    }
                    EditorState currentState = mEditorState.getValue();
                    if (previewCache.mImageIndex != currentState.mCurrentIndex
                            || !previewCache.mBlurConfig.equals(
                            getBlurConfig(currentState, currentState.mCurrentIndex))) {
                        // the user has switched to another image or config meanwhile
                        recyclePreviewCache(previewCache);
                        return;
                    }
                    if (mZoomPanController != null) {
                        // the replaced preview may be the compare display
                        // source, close the compare before recycling it
                        mZoomPanController.endCompare();
                    }
                    recyclePreviewCache();
                    mPreviewCache = previewCache;
                    compositeAndShow(mEditorState.getValue());
                }));
    }

    private PreviewCache buildPreviewCache(EditorState editorState, int index) throws IOException {
        Uri uri = Uri.parse(editorState.mUris.get(index));
        ImageEditState imageEditState = editorState.mImageEditStates.get(index);
        Bitmap preview = mImageHelper.decodeDownscaledBitmap(uri, PREVIEW_MAX_DIM);
        ArrayList<Bitmap> blurredCrops = null;
        try {
            float previewScale = computePreviewScale(uri, preview);
            BlurConfig blurConfig = getBlurConfig(editorState, index);
            blurredCrops = new ArrayList<>();
            ArrayList<int[]> qrRects = imageEditState.getQrRects();
            if (qrRects != null) {
                for (int[] rectArr : qrRects) {
                    Rect previewRect = scaleRect(rectArr, imageEditState.mDetectWidth,
                            imageEditState.mDetectHeight,
                            preview.getWidth(), preview.getHeight());
                    Bitmap qrCrop = mImageHelper.cropBitmap(preview, previewRect);
                    blurredCrops.add(mFaceEngine.blurFaceCrop(qrCrop, previewScale,
                            blurConfig));
                    qrCrop.recycle();
                }
            }
            return new PreviewCache(index, new BlurConfig(blurConfig), preview, blurredCrops);
        } catch (Exception | OutOfMemoryError e) {
            if (blurredCrops != null) {
                // the preview cache was never created, recycle the crops already
                // produced before the failure (same pattern as the preview)
                for (Bitmap blurredCrop : blurredCrops) {
                    blurredCrop.recycle();
                }
                blurredCrops.clear();
            }
            preview.recycle();
            if (e instanceof PipelineCancelledException) {
                // a cancel is a silent abort, never a preview build failure:
                // rethrow it unwrapped (after the cleanup above) so the error
                // consumer recognizes it
                throw (PipelineCancelledException) e;
            }
            // RxJava rethrows fatal throwables (e.g. OutOfMemoryError) instead of
            // delivering them to the error consumer, wrap it into a runtime exception
            // so it is handled as a preview build failure
            throw new RuntimeException(e.getMessage(), e);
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
            // without the full resolution dimension the preview crop kernel is
            // computed from the preview QR size, so the relative blur strength
            // can diverge from the saved full resolution result (the kernel
            // clamping applies at different boundaries), it stays usable because
            // the engine clamps the kernel size
            mLogger.e(TAG, "Failed to read the full resolution dimension of " + uri
                    + ", preview " + preview.getWidth() + "x" + preview.getHeight()
                    + " px, falling back to a preview scale factor of 1.0", e);
        }
        return 1f;
    }

    /**
     * Composite the preview and the enabled blurred crops then show it.
     * Runs on the main thread, only bitmap drawing happens here so the
     * bitmap lifetime is never shared with the background threads.
     */
    private void compositeAndShow(EditorState editorState) {
        PreviewCache previewCache = mPreviewCache;
        if (previewCache == null || previewCache.mImageIndex != editorState.mCurrentIndex) {
            return;
        }
        ImageEditState imageEditState = editorState.mImageEditStates.get(editorState.mCurrentIndex);
        ArrayList<int[]> qrRects = imageEditState.getQrRects();
        Bitmap displayBitmap = Bitmap.createBitmap(previewCache.mPreview.getWidth(),
                previewCache.mPreview.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(displayBitmap);
        canvas.drawBitmap(previewCache.mPreview, 0, 0, null);
        ArrayList<int[]> previewRects = scaleRectsToPreview(qrRects, imageEditState,
                previewCache.mPreview.getWidth(), previewCache.mPreview.getHeight());
        if (previewRects != null) {
            for (int i = 0; i < previewRects.size(); i++) {
                if (i >= previewCache.mBlurredCrops.size()) {
                    break;
                }
                if (Boolean.TRUE.equals(imageEditState.getCensorQrList().get(i))) {
                    canvas.drawBitmap(previewCache.mBlurredCrops.get(i),
                            null, toRect(previewRects.get(i)), null);
                }
            }
        }
        drawRectOutlines(canvas, previewCache, previewRects);
        if (mDisplayBitmap != null && mDisplayBitmap != displayBitmap) {
            mDisplayBitmap.recycle();
        }
        mDisplayBitmap = displayBitmap;
        if (mZoomPanController != null) {
            // the controller owns the display swap (fit/zoom matrix), a
            // same-size re-render keeps the zoom state so the QR toggles
            // work at any zoom
            mZoomPanController.onNewBitmap(displayBitmap);
        }
        updateNoQrNote(imageEditState);
    }

    /**
     * Draw a thin accent outline on each QR rect so the codes stay discoverable/tappable
     */
    private void drawRectOutlines(Canvas canvas, PreviewCache previewCache, ArrayList<int[]> qrRects) {
        if (qrRects == null || qrRects.isEmpty()) {
            return;
        }
        Paint paint = new Paint();
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(2f,
                previewCache.mPreview.getWidth() * OUTLINE_WIDTH_SCALE));
        paint.setColor(ContextCompat.getColor(mImageView.getContext(),
                m.co.rh.id.a_jarwis.base.R.color.red_800));
        for (int[] rectArr : qrRects) {
            canvas.drawRect(toRect(rectArr), paint);
        }
    }

    private void updateNoQrNote(ImageEditState imageEditState) {
        ArrayList<int[]> qrRects = imageEditState.getQrRects();
        if (qrRects == null || qrRects.isEmpty()) {
            mTextNoQr.setVisibility(View.VISIBLE);
        } else {
            mTextNoQr.setVisibility(View.GONE);
        }
    }

    private void toggleQrAt(float viewX, float viewY) {
        if (isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        PreviewCache previewCache = mPreviewCache;
        if (editorState == null || previewCache == null
                || previewCache.mImageIndex != editorState.mCurrentIndex) {
            return;
        }
        ImageEditState imageEditState = editorState.mImageEditStates.get(editorState.mCurrentIndex);
        if (imageEditState.getQrRects() == null || imageEditState.getQrRects().isEmpty()) {
            return;
        }
        // map the view coordinate to the preview bitmap coordinate using the image matrix
        Matrix inverseMatrix = new Matrix();
        mImageView.getImageMatrix().invert(inverseMatrix);
        float[] point = new float[]{viewX, viewY};
        inverseMatrix.mapPoints(point);
        // the hit test runs in the preview coordinate, the rects are stored in
        // the detection coordinate so they are scaled for the test
        ArrayList<int[]> previewRects = scaleRectsToPreview(imageEditState.getQrRects(),
                imageEditState, previewCache.mPreview.getWidth(),
                previewCache.mPreview.getHeight());
        int qrIndex = hitTestQr(previewRects, Math.round(point[0]), Math.round(point[1]));
        if (qrIndex < 0) {
            return;
        }
        pushUndoEntries(editorState, new int[]{editorState.mCurrentIndex});
        ArrayList<Boolean> censorQrList = imageEditState.getCensorQrList();
        censorQrList.set(qrIndex, !censorQrList.get(qrIndex));
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
    }

    /**
     * Hit test the given preview bitmap coordinate against the QR rects,
     * each rect is expanded for the test only by 10% of its own width/height
     * (hit slop) so the QR edges are easier to tap, the last drawn (topmost)
     * QR code wins
     */
    private static int hitTestQr(ArrayList<int[]> previewRects, int bitmapX, int bitmapY) {
        for (int i = previewRects.size() - 1; i >= 0; i--) {
            int[] rectArr = previewRects.get(i);
            int slopX = (rectArr[2] - rectArr[0]) / 10;
            int slopY = (rectArr[3] - rectArr[1]) / 10;
            Rect hitRect = new Rect(rectArr[0] - slopX, rectArr[1] - slopY,
                    rectArr[2] + slopX, rectArr[3] + slopY);
            if (hitRect.contains(bitmapX, bitmapY)) {
                return i;
            }
        }
        return -1;
    }

    private void setAllQrCensored(boolean censored) {
        if (isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        PreviewCache previewCache = mPreviewCache;
        if (editorState == null || previewCache == null
                || previewCache.mImageIndex != editorState.mCurrentIndex) {
            return;
        }
        ImageEditState imageEditState = editorState.mImageEditStates.get(editorState.mCurrentIndex);
        if (imageEditState.getQrRects() == null || imageEditState.getQrRects().isEmpty()) {
            return;
        }
        ArrayList<Boolean> censorQrList = imageEditState.getCensorQrList();
        boolean changed = false;
        for (int i = 0; i < censorQrList.size(); i++) {
            if (censorQrList.get(i) != censored) {
                changed = true;
                break;
            }
        }
        if (changed) {
            // one batch entry for the whole sweep of this image, so a
            // single undo reverts every toggle it made
            pushUndoEntries(editorState, new int[]{editorState.mCurrentIndex});
            for (int i = 0; i < censorQrList.size(); i++) {
                censorQrList.set(i, censored);
            }
            editorState.mHasUnsavedChanges = true;
            mEditorState.onNext(editorState);
            updateUndoRedoControls();
        }
    }

    /**
     * Apply the blur shape and strength of the currently displayed image to
     * every image in the batch, each image receives its own copy of the config.
     * The detected QR rects and the per-code censor toggles stay per-image.
     */
    private void applyBlurConfigToAll() {
        if (isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        // materialize the current image's config first (a legacy-null config is
        // initialized from the last used config), the other images must not be
        // routed through getBlurConfig so a legacy-null config on them receives
        // the current config instead of the session default
        BlurConfig currentConfig = getBlurConfig(editorState, editorState.mCurrentIndex);
        ArrayList<Integer> affectedIndexes = new ArrayList<>();
        for (int i = 0; i < editorState.mImageEditStates.size(); i++) {
            BlurConfig blurConfig = editorState.mImageEditStates.get(i).getBlurConfig();
            if (blurConfig == null || !blurConfig.equals(currentConfig)) {
                affectedIndexes.add(i);
            }
        }
        if (!affectedIndexes.isEmpty()) {
            // ONE batch entry covering every affected image (one entry per
            // image under one batch id), so a single undo reverts the whole
            // bulk op
            pushUndoEntries(editorState, affectedIndexes);
            for (int index : affectedIndexes) {
                // each state holder must own its config instance, a shared
                // instance would be aliased across the serialized states
                editorState.mImageEditStates.get(index)
                        .setBlurConfig(new BlurConfig(currentConfig));
            }
            editorState.mHasUnsavedChanges = true;
            mEditorState.onNext(editorState);
            updateUndoRedoControls();
        }
    }

    private void switchImage(int direction) {
        if (isWorking()) {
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
     * @return the blur config of the image at the given index, a missing config
     * (snapshot persisted by the previous build) is initialized from the last
     * used config on first access
     */
    private BlurConfig getBlurConfig(EditorState editorState, int index) {
        ImageEditState imageEditState = editorState.mImageEditStates.get(index);
        BlurConfig blurConfig = imageEditState.getBlurConfig();
        if (blurConfig == null) {
            blurConfig = new BlurConfig(mLastUsedBlurConfig);
            imageEditState.setBlurConfig(blurConfig);
        }
        return blurConfig;
    }

    /**
     * Apply the given shape to the blur config of the currently displayed image,
     * the config is replaced by a new value object (never mutated in place, the
     * old one is still referenced by the preview cache) so the cache becomes
     * stale and the preview rebuild triggers through the editor state emission
     */
    private void changeBlurShape(int shape) {
        if (isWorking() || mIsUpdatingBlurConfigControls) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        BlurConfig currentConfig = getBlurConfig(editorState, editorState.mCurrentIndex);
        if (currentConfig.getShape() == shape) {
            return;
        }
        pushUndoEntries(editorState, new int[]{editorState.mCurrentIndex});
        BlurConfig newConfig = new BlurConfig(currentConfig);
        newConfig.setShape(shape);
        editorState.mImageEditStates.get(editorState.mCurrentIndex).setBlurConfig(newConfig);
        applyBlurConfigChange(editorState, newConfig);
        updateUndoRedoControls();
    }

    /**
     * Apply the given censor style (blur/solid/pixelate) to the blur config of
     * the currently displayed image, the config is replaced by a new value
     * object (never mutated in place, the old one is still referenced by the
     * preview cache) so the cache becomes stale and the preview rebuild
     * triggers through the editor state emission
     */
    private void changeBlurStyle(int style) {
        if (isWorking() || mIsUpdatingBlurConfigControls) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        BlurConfig currentConfig = getBlurConfig(editorState, editorState.mCurrentIndex);
        if (currentConfig.getStyle() == style) {
            return;
        }
        pushUndoEntries(editorState, new int[]{editorState.mCurrentIndex});
        BlurConfig newConfig = new BlurConfig(currentConfig);
        newConfig.setStyle(style);
        editorState.mImageEditStates.get(editorState.mCurrentIndex).setBlurConfig(newConfig);
        applyBlurConfigChange(editorState, newConfig);
        updateUndoRedoControls();
    }

    /**
     * Apply the given strength to the blur config of the currently displayed image,
     * the config is replaced by a new value object (never mutated in place, the
     * old one is still referenced by the preview cache) so the cache becomes
     * stale and the preview rebuild triggers through the editor state emission
     */
    private void changeBlurStrength(int strength) {
        if (isWorking() || mIsUpdatingBlurConfigControls) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        BlurConfig currentConfig = getBlurConfig(editorState, editorState.mCurrentIndex);
        if (currentConfig.getStrength() == strength) {
            return;
        }
        pushUndoEntries(editorState, new int[]{editorState.mCurrentIndex});
        BlurConfig newConfig = new BlurConfig(currentConfig);
        newConfig.setStrength(strength);
        editorState.mImageEditStates.get(editorState.mCurrentIndex).setBlurConfig(newConfig);
        applyBlurConfigChange(editorState, newConfig);
        updateUndoRedoControls();
    }

    /**
     * Common tail of a blur config change: remember the config as the last used
     * one of this session (not persisted) and mark the editor state with
     * unsaved changes so the current image preview cache is rebuilt with the
     * new config
     */
    private void applyBlurConfigChange(EditorState editorState, BlurConfig blurConfig) {
        mLastUsedBlurConfig = new BlurConfig(blurConfig);
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
    }

    /**
     * Reflect the blur config of the currently displayed image in the config controls,
     * the programmatic updates must not feed back into the change handlers
     */
    private void updateBlurConfigControls(EditorState editorState) {
        if (mToggleBlurShape == null || mToggleCensorStyle == null
                || mSliderBlurStrength == null) {
            return;
        }
        BlurConfig blurConfig = getBlurConfig(editorState, editorState.mCurrentIndex);
        mIsUpdatingBlurConfigControls = true;
        try {
            if (blurConfig.getShape() == BlurConfig.SHAPE_SQUARE) {
                mToggleBlurShape.check(R.id.button_shape_square);
            } else {
                mToggleBlurShape.check(R.id.button_shape_ellipse);
            }
            if (blurConfig.getStyle() == BlurConfig.STYLE_SOLID) {
                mToggleCensorStyle.check(R.id.button_style_solid);
            } else if (blurConfig.getStyle() == BlurConfig.STYLE_PIXELATE) {
                mToggleCensorStyle.check(R.id.button_style_pixelate);
            } else {
                // unknown/legacy style falls back to blur
                mToggleCensorStyle.check(R.id.button_style_blur);
            }
            mSliderBlurStrength.setValue(blurConfig.getStrength());
        } finally {
            mIsUpdatingBlurConfigControls = false;
        }
    }

    private NavBackPressResult handleBack() {
        if (isWorking()) {
            // a detection/save/prepare is running, the back press is ignored
            return NavBackPressResult.noPop();
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState != null && editorState.mHasUnsavedChanges) {
            Activity activity = mNavigator.getActivity();
            new AlertDialog.Builder(activity)
                    .setTitle(R.string.title_discard_changes)
                    .setMessage(R.string.msg_discard_qr_changes)
                    .setPositiveButton(android.R.string.ok, (dialog, which) -> mNavigator.pop())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return NavBackPressResult.noPop();
        }
        return NavBackPressResult.pop();
    }

    private void saveImages() {
        if (isWorking()) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        EditorState editorState = mEditorState.getValue();
        int total = editorState.mUris.size();
        mSaveResults = new ArrayList<>();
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
     * Save the image at the given index to the gallery when it has at least one
     * QR code to be censored. Runs on a background thread.
     */
    @SuppressLint("MissingPermission")
    private SaveResult saveImageTask(EditorState editorState, int index) {
        SaveResult saveResult = new SaveResult(index);
        try {
            Uri uri = Uri.parse(editorState.mUris.get(index));
            ImageEditState imageEditState = editorState.mImageEditStates.get(index);
            if (imageEditState.getQrRects() == null || imageEditState.getQrRects().isEmpty()) {
                saveResult.mStatus = SaveResult.STATUS_NO_QR;
                return saveResult;
            }
            ArrayList<Rect> enabledRects = collectEnabledRects(imageEditState);
            if (enabledRects.isEmpty()) {
                saveResult.mStatus = SaveResult.STATUS_NO_QR_SELECTED;
                return saveResult;
            }
            Bitmap fullBitmap = mImageHelper.decodeFullBitmap(uri);
            Bitmap blurredBitmap = null;
            try {
                ArrayList<Rect> fullRects = scaleRectsToFull(enabledRects, imageEditState,
                        fullBitmap.getWidth(), fullBitmap.getHeight());
                blurredBitmap = mFaceEngine.blurFacesAt(fullBitmap, fullRects,
                        getBlurConfig(editorState, index));
                String title = buildSavedImageTitle(index);
                String stringUrl = mMediaHelper.insertImage(blurredBitmap, title, title,
                        Bitmap.CompressFormat.JPEG,
                        mSettingsSharedPreferences.getSaveQuality());
                if (stringUrl == null) {
                    saveResult.mStatus = SaveResult.STATUS_FAILED;
                } else {
                    saveResult.mStatus = SaveResult.STATUS_SAVED;
                }
            } finally {
                fullBitmap.recycle();
                if (blurredBitmap != null) {
                    blurredBitmap.recycle();
                }
            }
        } catch (Exception | OutOfMemoryError e) {
            mLogger.e(TAG, e.getMessage(), e);
            saveResult.mStatus = SaveResult.STATUS_FAILED;
        }
        return saveResult;
    }

    private String buildSavedImageTitle(int index) {
        return "qrcensor_" + (index + 1) + "_" + System.currentTimeMillis() + ".jpg";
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
            String imageLabel = activity.getString(R.string.image_number_, saveResult.mIndex + 1);
            if (saveResult.mStatus == SaveResult.STATUS_FAILED) {
                message.append("\n").append(activity.getString(R.string.failed_to_save_, imageLabel));
            } else if (saveResult.mStatus == SaveResult.STATUS_NO_QR) {
                message.append("\n").append(activity.getString(R.string.no_qr_detected_, imageLabel));
            } else if (saveResult.mStatus == SaveResult.STATUS_NO_QR_SELECTED) {
                message.append("\n").append(activity.getString(R.string.no_qr_selected_, imageLabel));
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
        if (isWorking()) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        EditorState editorState = mEditorState.getValue();
        if (hasNoCensoredQr(editorState.mImageEditStates.get(editorState.mCurrentIndex))) {
            new AlertDialog.Builder(activity)
                    .setTitle(R.string.title_share_no_censor)
                    .setMessage(R.string.msg_share_no_censor)
                    .setPositiveButton(R.string.share, (dialog, which) ->
                            proceedShareImage(activity))
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        } else {
            proceedShareImage(activity);
        }
    }

    /**
     * @return true when the given image edit state has zero detected QR codes
     * or zero QR codes toggled to be censored
     */
    private boolean hasNoCensoredQr(ImageEditState imageEditState) {
        return collectEnabledRects(imageEditState).isEmpty();
    }

    private void proceedShareImage(Activity activity) {
        EditorState editorState = mEditorState.getValue();
        int index = editorState.mCurrentIndex;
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
                                activity.getString(R.string.share), "image/jpeg");
                    }
                }));
    }

    /**
     * Composite the censoring blur of the currently displayed image at the full
     * resolution and write it to a temp JPEG file to be shared.
     * Runs on a background thread.
     */
    private File buildShareFile(EditorState editorState, int index) {
        Uri uri = Uri.parse(editorState.mUris.get(index));
        ImageEditState imageEditState = editorState.mImageEditStates.get(index);
        ArrayList<Rect> enabledRects = collectEnabledRects(imageEditState);
        try {
            Bitmap fullBitmap = mImageHelper.decodeFullBitmap(uri);
            Bitmap blurredBitmap = null;
            try {
                Bitmap bitmapToSave = fullBitmap;
                if (!enabledRects.isEmpty()) {
                    ArrayList<Rect> fullRects = scaleRectsToFull(enabledRects, imageEditState,
                            fullBitmap.getWidth(), fullBitmap.getHeight());
                    blurredBitmap = mFaceEngine.blurFacesAt(fullBitmap, fullRects,
                            getBlurConfig(editorState, index));
                    bitmapToSave = blurredBitmap;
                }
                File outFile = mImageHelper.createImageTempFile(
                        SHARE_FILE_PREFIX + System.currentTimeMillis() + ".jpg", bitmapToSave,
                        Bitmap.CompressFormat.JPEG,
                        mSettingsSharedPreferences.getSaveQuality());
                return outFile;
            } finally {
                fullBitmap.recycle();
                if (blurredBitmap != null) {
                    blurredBitmap.recycle();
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
     * @return the QR rects of the image that are toggled to be censored,
     * in the detection coordinate
     */
    private ArrayList<Rect> collectEnabledRects(ImageEditState imageEditState) {
        ArrayList<Rect> enabledRects = new ArrayList<>();
        ArrayList<int[]> qrRects = imageEditState.getQrRects();
        if (qrRects != null) {
            for (int i = 0; i < qrRects.size(); i++) {
                if (Boolean.TRUE.equals(imageEditState.getCensorQrList().get(i))) {
                    enabledRects.add(toRect(qrRects.get(i)));
                }
            }
        }
        return enabledRects;
    }

    /**
     * Scale the detection coordinate rects to the preview bitmap coordinate,
     * the result rects are clamped to the bitmap bounds so the crop never throws
     *
     * @return null when the given rects is null (not detected yet)
     */
    private static ArrayList<int[]> scaleRectsToPreview(ArrayList<int[]> qrRects,
                                                        ImageEditState imageEditState,
                                                        int previewWidth, int previewHeight) {
        if (qrRects == null) {
            return null;
        }
        ArrayList<int[]> previewRects = new ArrayList<>();
        for (int[] rectArr : qrRects) {
            Rect scaledRect = scaleRect(rectArr, imageEditState.mDetectWidth,
                    imageEditState.mDetectHeight, previewWidth, previewHeight);
            previewRects.add(new int[]{scaledRect.left, scaledRect.top,
                    scaledRect.right, scaledRect.bottom});
        }
        return previewRects;
    }

    /**
     * Scale the detection coordinate rects to the full resolution bitmap coordinate,
     * the result rects are clamped to the bitmap bounds
     * (QR quads can touch the edges, Bitmap.createBitmap throws otherwise)
     */
    private ArrayList<Rect> scaleRectsToFull(ArrayList<Rect> rects, ImageEditState imageEditState,
                                             int fullWidth, int fullHeight) {
        ArrayList<Rect> fullRects = new ArrayList<>();
        for (Rect rect : rects) {
            fullRects.add(scaleRect(new int[]{rect.left, rect.top, rect.right, rect.bottom},
                    imageEditState.mDetectWidth, imageEditState.mDetectHeight,
                    fullWidth, fullHeight));
        }
        return fullRects;
    }

    /**
     * Scale the given rect between two coordinate spaces by the ratio of their
     * dimensions, the result is clamped to the destination bounds so the crop
     * never throws
     */
    private static Rect scaleRect(int[] rectArr, int srcWidth, int srcHeight,
                                  int destWidth, int destHeight) {
        float scaleX = srcWidth > 0 ? destWidth / (float) srcWidth : 1f;
        float scaleY = srcHeight > 0 ? destHeight / (float) srcHeight : 1f;
        Rect scaledRect = new Rect(
                Math.round(rectArr[0] * scaleX),
                Math.round(rectArr[1] * scaleY),
                Math.round(rectArr[2] * scaleX),
                Math.round(rectArr[3] * scaleY));
        return clampRect(scaledRect, destWidth, destHeight);
    }

    private boolean isWorking() {
        return mProgressDialog != null && mProgressDialog.isWorking();
    }

    /**
     * Cancel click handler of a CHECKPOINT-LESS pipeline dialog (every
     * pipeline of this page is checkpoint-less: the QR detection is fast
     * local processing, the preview prepare, the save and the share have no
     * engine checkpoint): dispose the pipeline, hide the dialog and restore
     * the controls
     */
    private void onPipelineCancelRequested(String rxKey) {
        mRxDisposer.dispose(rxKey);
        mProgressDialog.hide();
        updateUndoRedoControls();
    }

    /**
     * Push the PRIOR snapshots of the given images onto their undo stacks
     * as one batch (every entry carries the same fresh batch id, so the
     * coordinated undo/redo pop of a bulk op finds its siblings) and clear
     * the redo branch of each affected image (a newly committed edit
     * invalidates it). Must run BEFORE the edit mutates the image states.
     */
    private void pushUndoEntries(EditorState editorState, List<Integer> affectedIndexes) {
        int batchId = ++editorState.mNextBatchId;
        for (int index : affectedIndexes) {
            ImageEditEntry entry = new ImageEditEntry(batchId,
                    editorState.mImageEditStates.get(index).snapshot());
            UndoRedoStacks<ImageEditEntry> stacks =
                    editorState.mUndoRedoStacks.get(index);
            stacks.pushUndo(entry);
            stacks.clearRedo();
        }
    }

    private void pushUndoEntries(EditorState editorState, int[] affectedIndexes) {
        ArrayList<Integer> indexes = new ArrayList<>(affectedIndexes.length);
        for (int index : affectedIndexes) {
            indexes.add(index);
        }
        pushUndoEntries(editorState, indexes);
    }

    /**
     * Undo the newest edit of the CURRENT image: pop its entry (plus the
     * sibling entries of the same batch from the other affected images'
     * stacks — a bulk op pushed one entry per image under one id) and
     * restore the popped snapshots. The restore runs through the editor
     * state emission: the existing composite/rebuild display path re-renders
     * the current image (no re-detection, no re-inference).
     */
    private void undoImageEdit() {
        if (isWorking()) {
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
     * Redo the newest undone edit of the CURRENT image, the exact mirror of
     * {@link #undoImageEdit()} over the redo stacks
     */
    private void redoImageEdit() {
        if (isWorking()) {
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
     * Pop the newest undo/redo entry of the current image (plus the sibling
     * entries of the same batch from the other images' stacks) and restore
     * the popped snapshots. The displaced state of every affected image is
     * captured FIRST and pushed to the opposite stack under the same batch
     * id, so the redo/undo of this revert pops symmetrically. The restore
     * installs the popped snapshots wholesale (each snapshot is a deep copy
     * owned solely by its entry after the pop).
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
        ArrayList<ImageEditState> restoredStates = new ArrayList<>();
        affectedIndexes.add(editorState.mCurrentIndex);
        restoredStates.add(popped.mSnapshot);
        for (int index = 0; index < editorState.mImageEditStates.size(); index++) {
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
                    editorState.mImageEditStates.get(affectedIndexes.get(i)).snapshot());
            UndoRedoStacks<ImageEditEntry> stacks =
                    editorState.mUndoRedoStacks.get(affectedIndexes.get(i));
            if (undo) {
                stacks.pushRedo(displaced);
            } else {
                stacks.pushUndo(displaced);
            }
        }
        for (int i = 0; i < affectedIndexes.size(); i++) {
            editorState.mImageEditStates.set(affectedIndexes.get(i),
                    restoredStates.get(i));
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
        boolean working = isWorking();
        mButtonUndo.setEnabled(stacks != null && stacks.canUndo() && !working);
        mButtonRedo.setEnabled(stacks != null && stacks.canRedo() && !working);
    }

    private void recyclePreviewCache() {
        if (mPreviewCache != null) {
            recyclePreviewCache(mPreviewCache);
            mPreviewCache = null;
        }
    }

    private void recyclePreviewCache(PreviewCache previewCache) {
        if (previewCache.mPreview != null) {
            previewCache.mPreview.recycle();
        }
        for (Bitmap blurredCrop : previewCache.mBlurredCrops) {
            blurredCrop.recycle();
        }
        previewCache.mBlurredCrops.clear();
    }

    private static Rect toRect(int[] rectArr) {
        return new Rect(rectArr[0], rectArr[1], rectArr[2], rectArr[3]);
    }

    /**
     * Clamp the given rect to the bitmap bounds,
     * a touching edge is kept at least 1 px inside so the crop never throws
     */
    private static Rect clampRect(Rect rect, int width, int height) {
        int left = Math.max(0, Math.min(rect.left, width - 1));
        int top = Math.max(0, Math.min(rect.top, height - 1));
        int right = Math.max(left + 1, Math.min(rect.right, width));
        int bottom = Math.max(top + 1, Math.min(rect.bottom, height));
        return new Rect(left, top, right, bottom);
    }
}
