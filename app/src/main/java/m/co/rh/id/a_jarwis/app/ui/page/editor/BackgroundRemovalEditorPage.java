package m.co.rh.id.a_jarwis.app.ui.page.editor;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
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
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import co.rh.id.lib.rx3_utils.subject.SerialBehaviorSubject;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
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
import m.co.rh.id.a_jarwis.ml_engine.model.BackgroundSpec;
import m.co.rh.id.a_jarwis.ml_engine.model.PipelineCancelledException;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.SubjectSegEngine;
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
 * Interactive background removal editor (a dedicated single-image workflow,
 * opened from its own home tile): segments the salient subject of the picked
 * photo with the IS-Net general-use model ({@link SubjectSegEngine}) and
 * replaces everything else — fully transparent by default (transparent PNG
 * result for the save/share export), or with the background picked in the
 * chip row (solid colour, gradient, custom photo, optional subject shadow,
 * issue #36; opaque backgrounds export as JPEG). No mode toggle and no
 * strength slider (the portrait editor keeps those).
 * <p>
 * The preview segmentation runs at a downscaled preview resolution through
 * the engine's per-key mask cache, the save/share re-segment at the full
 * resolution before writing the result. The engine's subject gate
 * decides the preview verdict: when it reports no subject the preview shows
 * the original with a note and the save/share skip the export (the save
 * with a note, the share with a toast). The gate is the processor's
 * two-step rejection: the raw-signal contrast gate zeroes a shapeless
 * salience map (uniform gray, smooth gradients) BEFORE the min-max
 * normalization can inflate it into a full-contrast mask, then the area
 * check rejects a flat / near-flat model output.
 * <p>
 * MEMORY STRATEGY: the subject net is a SESSION-LIFETIME processor (the
 * issue-#4 spike measured a ~1.04 GB peak native footprint on the 2 GB
 * 32-bit tier and ~1.02 GB on the 3 GB 64-bit tier — OpenCV dnn retains the
 * whole workspace inside the net after its forwards), so this page releases
 * the engine processor on dispose
 * ({@code releaseAllMasks() + releaseProcessor()}) instead of keeping it for
 * the app lifetime, and the next editor session lazily re-parses the model
 * behind the bounded native-heap settle of
 * {@code MLEngineInstance.getSubjectSegProcessor()}. Consequently a
 * segmentation failure that reaches Java (the native dnn "Insufficient
 * memory" CvException, an OutOfMemoryError, the 2 GB tier's
 * reload-under-reclaim failure class) is a CAUGHT, toast-worthy failure —
 * the editor re-enables and stays usable (the MagicEraser self-heal
 * pattern). A native abort that never reaches Java is not covered by this.
 */
public class BackgroundRemovalEditorPage extends StatefulView<Activity> implements RequireComponent<Provider>, NavOnBackPressed<Activity>, NavOnActivityResult<Activity>, View.OnClickListener, ZoomPanController.CompareHost {

    private static final String TAG = "BackgroundRemovalEditorPage";

    /**
     * Max dimension (longest side) of the decoded preview bitmap shown on the editor
     */
    private static final int PREVIEW_MAX_DIM = 1280;
    /**
     * File name prefix of the temp file created for sharing an edited image
     */
    private static final String SHARE_FILE_PREFIX = "bgremoval_share_";
    /**
     * File name prefix of the private cache copy of the picked image, created
     * once at segmentation time because content uri grants are ephemeral and
     * do not survive a process restart
     */
    private static final String EDITOR_SOURCE_PREFIX = "background_removal_source_";
    /**
     * File name prefix of the private cache copy of the picked background
     * photo (issue #36), created for the same reason as the source copy
     */
    private static final String BACKGROUND_PHOTO_PREFIX = "background_photo_";
    /**
     * Request code of the in-page background photo picker (issue #36),
     * page-local and outside the HomeWorkflow pick codes 1-12
     */
    private static final int REQUEST_PICK_BACKGROUND = 101;
    /**
     * The engine mask cache key of the single image (the engine keys its
     * masks per opaque cache key, this editor edits exactly one image)
     */
    private static final int MASK_CACHE_KEY = 0;

    /**
     * Serializable editor state of this page,
     * only holds serializable fields (strings, boxed types),
     * so it survives the navigator snapshot, never hold Uri/Bitmap here
     */
    private static class EditorState implements Serializable {
        private static final long serialVersionUID = 1L;

        private String mSourceUri;
        /**
         * true when the segmentation passed the engine's subject area gate,
         * false when it did not pass it or the segmentation failed, null
         * means the image has not been segmented yet
         */
        private Boolean mHasSubject;
        /**
         * The background replace spec (issue #36), null on a legacy
         * snapshot (restored as the transparent TYPE_NONE default through
         * {@link #getBackgroundSpec})
         */
        private BackgroundSpec mBackgroundSpec;
        private boolean mHasUnsavedChanges;
        /**
         * Undo/redo stacks of the background spec, persisted so undo/redo
         * survives a process death. Every entry is the PRIOR spec snapshot
         * of the committed edit (the subject gate verdict is not editable,
         * the spec is the only user-editable config of this editor)
         */
        private UndoRedoStacks<BackgroundSpec> mUndoRedoStacks = new UndoRedoStacks<>();

        private void readObject(ObjectInputStream in) throws IOException,
                ClassNotFoundException {
            in.defaultReadObject();
            if (mUndoRedoStacks == null) {
                // a snapshot saved before the undo/redo stacks existed (Java
                // deserialization does not run the field initializer)
                mUndoRedoStacks = new UndoRedoStacks<>();
            }
        }
    }

    /**
     * Display result of the editor, never serialized (bitmaps must not be in
     * the navigator snapshot)
     */
    private static class ResultCache {
        private final boolean mHasSubject;
        private final BackgroundSpec mBackgroundSpec;
        private final Bitmap mResult;
        /**
         * The un-composited base preview this result was built from, the
         * hold-to-compare source, null when no base preview exists (a
         * no-subject image displays the original preview itself). The
         * ownership moves to the page compare cache on acceptance.
         */
        private Bitmap mBasePreview;

        private ResultCache(boolean hasSubject, BackgroundSpec backgroundSpec,
                            Bitmap result) {
            mHasSubject = hasSubject;
            mBackgroundSpec = backgroundSpec;
            mResult = result;
        }
    }

    /**
     * Segmentation state, used while the segmentation pipeline is running
     */
    private static class SegmentationResult {
        /**
         * Private cache copy of the source image created during segmentation
         * when the source uri is not a file uri, null when the source is
         * already a file uri or the copy failed (the original uri keeps
         * being used)
         */
        private File mSourceFile;
        private boolean mHasSubject;
    }

    /**
     * Save result of the save pipeline
     */
    private static class SaveResult {
        private static final int STATUS_SAVED = 1;
        private static final int STATUS_FAILED = 2;
        private static final int STATUS_NO_SUBJECT = 3;

        private int mStatus;
    }

    /**
     * Result of the share pipeline: the share temp file, or null when the
     * export was skipped (the image did not pass the subject gate)
     */
    private static class ShareResult {
        private final File mFile;

        private ShareResult(File file) {
            mFile = file;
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
    private transient SubjectSegEngine mSubjectSegEngine;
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
    private transient AppCompatTextView mTextNoSubject;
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
    private transient MaterialButton mButtonUndo;
    private transient MaterialButton mButtonRedo;
    /**
     * Busy-guard progress dialog of the editor pipelines (see
     * {@link EditorProgressDialog}), its isWorking is the gate every
     * pipeline relies on
     */
    private transient EditorProgressDialog mProgressDialog;

    // runtime
    private transient ResultCache mResultCache;
    /**
     * The composited bitmap currently shown on mImageView, may be the
     * ResultCache bitmap or the raw preview of a no-subject image
     */
    private transient Bitmap mDisplayBitmap;
    /**
     * Transient compare cache: the un-composited base preview of the
     * currently displayed result, the hold-to-compare source (null on a
     * no-subject image, nothing was composited away). Recycled when replaced
     * (guarded by the compare end) and on dispose, never serialized.
     */
    private transient Bitmap mComparePreview;
    private transient boolean mIsSegmenting;
    private transient boolean mNoSubjectToastShown;
    /**
     * Guard flag while the background controls reflect the current spec
     * programmatically, so the update does not feed back into the change
     * handlers (the PortraitEditorPage mIsUpdatingModeControls pattern)
     */
    private transient boolean mIsUpdatingBackgroundControls;
    /**
     * true while the inline colour panel was explicitly requested through
     * the More/Gradient chip, so it stays expanded even over a PRESET
     * colour/gradient spec (a preset and a dragged colour of the same
     * value are indistinguishable in the spec) — cleared when a chip that
     * carries no panel is selected
     */
    private transient boolean mColorPanelRequested;
    /**
     * true between a colour slider's start/stop tracking events, so a
     * change callback during that window is a drag tick (live preview)
     * while one outside it is a keyboard change (immediate commit)
     */
    private transient boolean mIsDraggingColorSlider;
    private transient SaveResult mSaveResult;
    private transient File mLastShareFile;
    /**
     * Private cache copies of the picked image created by this session,
     * never serialized. Deleted on dispose, a process death leaves them in
     * place so the restored snapshot can still read them (stale leftovers
     * are purged by age in a later session)
     */
    private transient ArrayList<File> mSessionSourceFiles;

    public BackgroundRemovalEditorPage() {
        mEditorState = new SerialBehaviorSubject<>();
        mSessionSourceFiles = new ArrayList<>();
    }

    @Override
    public void provideComponent(Provider provider) {
        mSvProvider = provider.get(IStatefulViewProvider.class);
        mLogger = mSvProvider.get(ILogger.class);
        mExecutorService = mSvProvider.get(ExecutorService.class);
        mRxDisposer = mSvProvider.get(RxDisposer.class);
        mSubjectSegEngine = mSvProvider.get(SubjectSegEngine.class);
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
        View rootView = activity.getLayoutInflater().inflate(
                R.layout.page_background_removal_editor, container, false);
        // the busy-guard progress dialog component is created before the
        // first pipeline can start (the segmentation below shows it)
        mProgressDialog = new EditorProgressDialog(activity,
                R.string.title_background_removal);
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
        mImageView.setOnTouchListener((v, event) -> mZoomPanController.onTouch(event));
        mImageView.setContentDescription(activity.getString(R.string.editor_hold_to_compare));
        mTextNoSubject = rootView.findViewById(R.id.text_no_subject);
        mButtonUndo = rootView.findViewById(R.id.button_undo);
        mButtonUndo.setOnClickListener(this);
        mButtonRedo = rootView.findViewById(R.id.button_redo);
        mButtonRedo.setOnClickListener(this);
        View saveButton = rootView.findViewById(R.id.button_save);
        saveButton.setOnClickListener(this);
        View shareButton = rootView.findViewById(R.id.button_share);
        shareButton.setOnClickListener(this);
        setupBackgroundPicker(rootView);
        mRxDisposer.add("createView_onEditorStateChanged", mEditorState.getSubject()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::onEditorStateChanged));
        if (mEditorState.getValue() == null) {
            // first open, parse the picked image uri
            mEditorState.onNext(parseRouteArgs());
        }
        // segment when the subject state has not been decided yet
        // (mHasSubject == null), on restore (e.g. process death in the middle
        // of the segmentation) the pending state re-segments, a decided state
        // goes straight to the display pipeline (the engine mask cache is
        // empty then, the display re-segments just in time)
        startSegmentation(mEditorState.getValue());
        // best effort purge of the temp files left over by previous
        // sessions: only files older than the cutoff are deleted AND the
        // live session's own files (the source copy of a restored
        // session) are excluded — a restored session keeps the temp files
        // its snapshot points to even when they are older than the cutoff
        Set<String> protectedPaths =
                collectProtectedPaths(mEditorState.getValue());
        mRxDisposer.add("createView_purgeTempFiles", Single.fromCallable(() -> {
                    long maxAgeMillis = TimeUnit.HOURS.toMillis(1);
                    mFileHelper.deleteTempFiles(EDITOR_SOURCE_PREFIX, maxAgeMillis, protectedPaths);
                    mFileHelper.deleteTempFiles(BACKGROUND_PHOTO_PREFIX, maxAgeMillis, protectedPaths);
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
     * Absolute path of the live session's own temp file (the source copy
     * of the picked image), protected from the aged purge on page creation
     */
    private Set<String> collectProtectedPaths(EditorState editorState) {
        Set<String> protectedPaths = new HashSet<>();
        if (editorState == null || editorState.mSourceUri == null) {
            return protectedPaths;
        }
        Uri sourceUri = Uri.parse(editorState.mSourceUri);
        if ("file".equals(sourceUri.getScheme())) {
            protectedPaths.add(sourceUri.getPath());
        }
        // the background photo's private cache copy is a live session file
        // too (issue #36), a restored session keeps reading it
        BackgroundSpec backgroundSpec = editorState.mBackgroundSpec;
        if (backgroundSpec != null
                && backgroundSpec.getType() == BackgroundSpec.TYPE_PHOTO
                && backgroundSpec.getPhotoUri() != null) {
            Uri photoUri = Uri.parse(backgroundSpec.getPhotoUri());
            if ("file".equals(photoUri.getScheme())) {
                protectedPaths.add(photoUri.getPath());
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
        if (mSubjectSegEngine != null) {
            // the session masks are released so the same keys of a later
            // session never read the masks of this session's image
            mSubjectSegEngine.releaseAllMasks();
            // SESSION-LIFETIME LAW (see the class javadoc): the subject
            // net's ~1 GB dnn workspace must not outlive the editor
            // session, the next session re-parses the model behind the
            // bounded native-heap settle
            mSubjectSegEngine.releaseProcessor();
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
        mTextNoSubject = null;
        mButtonUndo = null;
        mButtonRedo = null;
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
        if (mSvProvider != null) {
            mSvProvider.dispose();
            mSvProvider = null;
        }
        mLogger = null;
        mExecutorService = null;
        mRxDisposer = null;
        mSubjectSegEngine = null;
        mFileHelper = null;
        mImageHelper = null;
        mMediaHelper = null;
    }

    @Override
    public void onClick(View view) {
        int id = view.getId();
        if (id == R.id.button_save) {
            saveImage();
        } else if (id == R.id.button_share) {
            shareImage();
        } else if (id == R.id.button_undo) {
            undoImageEdit();
        } else if (id == R.id.button_redo) {
            redoImageEdit();
        }
    }

    @Override
    public void onCompareStart() {
        // hold-to-compare peek: swap the un-composited base preview in, the
        // controller derives the display matrix from its own fit while
        // preserving the current zoom (unavailable on a no-subject image,
        // nothing was composited away)
        if (mZoomPanController != null && mComparePreview != null) {
            mZoomPanController.startCompare(mComparePreview);
        }
    }

    @Override
    public void onCompareEnd() {
        // the peek reverts to the composited result, guarded (a no-op when
        // the compare was already ended internally)
        if (mZoomPanController != null) {
            mZoomPanController.endCompare();
        }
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
            updateBackgroundControls();
            return;
        }
        Uri pickedUri = firstPickedUri(data);
        if (pickedUri != null) {
            startBackgroundPhotoCopy(activity, pickedUri);
        } else {
            updateBackgroundControls();
        }
    }

    @Override
    public NavBackPressResult onBackPressed(View currentView, Activity activity, INavigator navigator) {
        return handleBack();
    }

    private EditorState parseRouteArgs() {
        EditorState editorState = new EditorState();
        if (mNavRoute != null && mNavRoute.getRouteArgs() instanceof UriList) {
            ArrayList<String> uris = ((UriList) mNavRoute.getRouteArgs()).getUris();
            if (!uris.isEmpty()) {
                // single image flow, only the first picked uri is taken
                editorState.mSourceUri = uris.get(0);
            }
        }
        return editorState;
    }

    /**
     * @return the effective background spec of the editor state, defaulting
     * to a transparent TYPE_NONE spec when the field is null (a legacy
     * snapshot without the spec restored, the getImageMode pattern)
     */
    private BackgroundSpec getBackgroundSpec(EditorState editorState) {
        BackgroundSpec backgroundSpec = editorState.mBackgroundSpec;
        return backgroundSpec == null ? new BackgroundSpec() : backgroundSpec;
    }

    private void onEditorStateChanged(EditorState editorState) {
        // keep the chip row in sync with the current spec on every state
        // emission (guarded, see updateBackgroundControls)
        updateBackgroundControls(editorState);
        updateUndoRedoControls();
        if (mIsSegmenting) {
            // the segmentation pipeline shows the progress dialog and the
            // image is displayed when it finishes
            return;
        }
        displayResult(editorState);
    }

    private void displayResult(EditorState editorState) {
        if (editorState.mSourceUri == null) {
            return;
        }
        Boolean hasSubject = editorState.mHasSubject;
        if (hasSubject == null) {
            // only reachable when the createView segmentation completed
            // without deciding the state, retry the segmentation then
            startSegmentation(editorState);
            return;
        }
        ResultCache resultCache = mResultCache;
        if (resultCache != null && resultCache.mHasSubject == hasSubject
                && resultCache.mBackgroundSpec.equals(getBackgroundSpec(editorState))) {
            showResult(resultCache.mResult);
            updateNoSubjectNote(hasSubject);
            return;
        }
        prepareResult(editorState);
    }

    /**
     * Segment the picked image when its subject state has not been decided
     * yet, runs the ISNet inference at the preview resolution and caches the
     * subject mask in the engine (keyed by {@link #MASK_CACHE_KEY})
     */
    private void startSegmentation(EditorState editorState) {
        if (editorState.mSourceUri == null || editorState.mHasSubject != null) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        mIsSegmenting = true;
        // the segmentation is a checkpoint-less decode + inference pipeline
        // (the SubjectSegEngine facade carries no CancelledCheck), the
        // dialog cancel DISPOSES it (the in-flight task's delivery is cut)
        mProgressDialog.show(false, 0,
                activity.getString(R.string.detecting_subject_progress),
                () -> onSegmentationCancelRequested());
        mRxDisposer.add("startSegmentation", Single.fromCallable(() ->
                        segmentationTask(editorState))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((segmentationResult, throwable) -> {
                    mIsSegmenting = false;
                    mProgressDialog.hide();
                    updateUndoRedoControls();
                    if (throwable != null) {
                        // a failed segmentation (typically the native dnn
                        // "Insufficient memory" CvException on a fragmented
                        // 32-bit address space) must not crash: the editor
                        // stays usable with the original image shown
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        Toast.makeText(activity,
                                R.string.error_insufficient_memory,
                                Toast.LENGTH_LONG).show();
                        displayResult(mEditorState.getValue());
                        return;
                    }
                    onSegmented(mEditorState.getValue(), segmentationResult);
                }));
    }

    /**
     * Cancel click handler of the CHECKPOINT-LESS segmentation dialog:
     * dispose the running segmentation, reset the segmentation gate (the
     * display stays blocked by it otherwise, the cancelled delivery would
     * never clear it) and hide the dialog. The subject verdict stays
     * undecided — a later display pass re-segments, no auto-restart runs
     * here so the cancel actually cancels.
     */
    private void onSegmentationCancelRequested() {
        mRxDisposer.dispose("startSegmentation");
        mIsSegmenting = false;
        mProgressDialog.hide();
        updateBackgroundControls();
        updateUndoRedoControls();
    }

    /**
     * Cancel click handler of a CHECKPOINT-LESS pipeline dialog (the
     * composite, the background photo copy, the save and the share have no
     * engine checkpoint): dispose the pipeline, hide the dialog and
     * re-reflect the background controls (the chips revert to the committed
     * spec, the rejected-tap pattern)
     */
    private void onPipelineCancelRequested(String rxKey) {
        mRxDisposer.dispose(rxKey);
        mProgressDialog.hide();
        updateBackgroundControls();
        updateUndoRedoControls();
    }

    /**
     * Decode the downscaled preview of the picked image and segment its
     * subject. Runs on a background thread.
     */
    private SegmentationResult segmentationTask(EditorState editorState) {
        SegmentationResult segmentationResult = new SegmentationResult();
        Bitmap preview = null;
        try {
            Uri sourceUri = Uri.parse(editorState.mSourceUri);
            // content uri grants are ephemeral and die with the process, copy the
            // image to a private cache file once so the editor still works after a
            // process restart (the snapshot persists the file uri, see onSegmented)
            if (!"file".equals(sourceUri.getScheme())) {
                segmentationResult.mSourceFile = mFileHelper.copySourceToTempFile(
                        EDITOR_SOURCE_PREFIX + System.currentTimeMillis() + ".jpg",
                        sourceUri);
            }
            Uri uri = segmentationResult.mSourceFile != null
                    ? Uri.fromFile(segmentationResult.mSourceFile) : sourceUri;
            preview = mImageHelper.decodeDownscaledBitmap(uri, PREVIEW_MAX_DIM);
            // the mask is cached under MASK_CACHE_KEY inside the engine, the
            // display pipeline reuses it instead of re-running the inference
            segmentationResult.mHasSubject = mSubjectSegEngine.prepareSubject(
                    MASK_CACHE_KEY, preview);
        } catch (Exception | OutOfMemoryError e) {
            // the segmentation failing (e.g. the OOM toast class) must never
            // crash the editor: the persisted hasSubject=false marks the
            // image as below the subject gate so it shows the original and
            // save/share skip the export
            segmentationResult.mHasSubject = Boolean.FALSE;
            mLogger.e(TAG, e.getMessage(), e);
        } finally {
            if (preview != null) {
                preview.recycle();
            }
        }
        return segmentationResult;
    }

    private void onSegmented(EditorState editorState,
                             SegmentationResult segmentationResult) {
        editorState.mHasSubject = segmentationResult.mHasSubject;
        if (segmentationResult.mHasSubject) {
            // the derived transparent result is the unsaved change
            editorState.mHasUnsavedChanges = true;
        } else {
            // surface the no-subject verdict immediately, the persistent
            // note explains it on the display
            if (!mNoSubjectToastShown) {
                mNoSubjectToastShown = true;
                Toast.makeText(mNavigator.getActivity(),
                        R.string.no_subject_detected, Toast.LENGTH_LONG).show();
            }
        }
        if (segmentationResult.mSourceFile != null) {
            // replace the ephemeral content uri with the private copy uri on
            // the main thread before the state emission, so the snapshot
            // persists the file uri and every later step (preview rebuild,
            // save, share, restore) reads the copy
            editorState.mSourceUri = Uri.fromFile(
                    segmentationResult.mSourceFile).toString();
            if (mSessionSourceFiles == null) {
                // belt-and-braces against a deserialized instance (the list
                // is normally re-initialized in provideComponent)
                mSessionSourceFiles = new ArrayList<>();
            }
            mSessionSourceFiles.add(segmentationResult.mSourceFile);
        }
        mEditorState.onNext(editorState);
    }

    /**
     * Composite the displayed image at the preview resolution, a rebuild only
     * re-decodes the preview and re-composites (the mask stays engine-cached,
     * a cache miss — e.g. after a process death restore — re-segments just in
     * time inside the engine), the inference is not re-run for the common path
     */
    private void prepareResult(EditorState editorState) {
        Activity activity = mNavigator.getActivity();
        // the composite is checkpoint-less (the mask is engine-cached, the
        // composite is a pure run), the dialog cancel DISPOSES it and the
        // previous display stays
        mProgressDialog.show(false, 0, activity.getString(R.string.loading_image),
                () -> onPipelineCancelRequested("prepareResult"));
        mRxDisposer.add("prepareResult", Single.fromCallable(() ->
                        buildResult(editorState))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((resultCache, throwable) -> {
                    mProgressDialog.hide();
                    updateUndoRedoControls();
                    if (throwable != null) {
                        // a failed composite (typically the decode of a
                        // source temp file that no longer exists) must not
                        // crash: keep the editor usable (the retry happens
                        // on the next display pass)
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        Toast.makeText(activity,
                                R.string.failed_to_load_image,
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (mResultCache != null && mResultCache.mResult != resultCache.mResult) {
                        mResultCache.mResult.recycle();
                    }
                    recycleComparePreview();
                    // the ownership of the compare source moves from the
                    // result cache to the page compare cache
                    mComparePreview = resultCache.mBasePreview;
                    resultCache.mBasePreview = null;
                    mResultCache = resultCache;
                    showResult(resultCache.mResult);
                    updateNoSubjectNote(resultCache.mHasSubject);
                }));
    }

    /**
     * Build the display result. Runs on a background thread: decodes the
     * preview and composites the subject over the effective background
     * spec's fused base layer through the engine-cached mask (the mask
     * never leaves the engine, it is segmented just in time when the cache
     * has no entry yet; a TYPE_NONE spec composites the transparent PNG
     * result exactly like the old removeBackground path). A no-subject
     * image displays the original untouched preview. A background photo
     * that cannot be decoded surfaces as the load failure of the pipeline
     * (the error consumer of the prepareResult task).
     */
    private ResultCache buildResult(EditorState editorState) throws IOException {
        Uri uri = Uri.parse(editorState.mSourceUri);
        Bitmap preview = mImageHelper.decodeDownscaledBitmap(uri, PREVIEW_MAX_DIM);
        Bitmap basePreview = null;
        try {
            boolean hasSubject = Boolean.TRUE.equals(editorState.mHasSubject);
            Bitmap result;
            if (!hasSubject) {
                // segmented as no-subject (or the segmentation failed), the
                // display shows the original untouched preview, the note
                // explains
                result = preview;
                preview = null; // the ownership moved to the ResultCache
            } else {
                result = mSubjectSegEngine.replaceBackground(
                        MASK_CACHE_KEY, preview, getBackgroundSpec(editorState));
                // the un-composited preview is kept as the hold-to-compare
                // source, its ownership moves into the ResultCache (moved
                // only after the composite succeeded, the catch below
                // recycles it on any failure)
                basePreview = preview;
                preview = null;
            }
            ResultCache resultCache = new ResultCache(hasSubject,
                    getBackgroundSpec(editorState), result);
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

    private void updateNoSubjectNote(Boolean hasSubject) {
        if (mTextNoSubject == null) {
            return;
        }
        if (Boolean.FALSE.equals(hasSubject)) {
            mTextNoSubject.setVisibility(View.VISIBLE);
        } else {
            mTextNoSubject.setVisibility(View.GONE);
        }
    }

    // background replace picker (issue #36)

    /**
     * Wire the included background picker: the single-selection chip group
     * (with the custom colour / custom gradient / photo affordances), the
     * separate shadow toggle and the inline HSV colour panel. Every
     * handler busy-guards on the progress dialog — the executor pool is
     * weight-5, an ungated click could run a second pipeline concurrently
     * and computeMask forbids concurrency.
     */
    private void setupBackgroundPicker(View rootView) {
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
            if (mIsUpdatingBackgroundControls) {
                // programmatic reflection must not feed back into the
                // change handlers
                return;
            }
            if (!isChecked) {
                // a singleSelection re-tap DESELECTS: keep the current
                // spec and re-reflect the chips
                updateBackgroundControls();
                return;
            }
            handleBackgroundChipChecked(checkedId);
        });
        mButtonBackgroundShadow.setOnClickListener(v -> {
            if (mIsUpdatingBackgroundControls) {
                return;
            }
            if (mProgressDialog.isWorking()) {
                updateBackgroundControls();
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
                        // spec (the blur-slider precedent), the standard
                        // cached-mask rebuild runs through the emission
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
        updateBackgroundControls(mEditorState.getValue());
    }

    /**
     * Reflect the current spec in the chip row and the inline colour
     * panel: the checked chip, the shadow toggle state (disabled while
     * the effective spec is TYPE_NONE — nothing to cast onto) and the
     * panel expansion (top group only for a custom colour, both groups
     * for a custom gradient, collapsed otherwise; the More/Gradient
     * request keeps it expanded over a preset colour/gradient). Guarded
     * against feedback loops, the programmatic re-checks must not run
     * the change handlers.
     */
    private void updateBackgroundControls() {
        EditorState editorState = mEditorState.getValue();
        if (editorState != null) {
            updateBackgroundControls(editorState);
        }
    }

    private void updateBackgroundControls(EditorState editorState) {
        if (mToggleBackground == null || mButtonBackgroundShadow == null
                || mContainerColorPanel == null || editorState == null) {
            return;
        }
        mIsUpdatingBackgroundControls = true;
        try {
            BackgroundSpec backgroundSpec = getBackgroundSpec(editorState);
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
                        // a custom colour has no chip of its own, the
                        // panel edits it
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
                // dragged colour of the same value are indistinguishable
                // in the spec, so the request flag keeps the panel open
                // over the preset colours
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
        } finally {
            mIsUpdatingBackgroundControls = false;
        }
    }

    /**
     * Apply the tapped chip to the spec (the More/Gradient chips set or
     * keep a custom spec and expand the inline colour panel; the photo
     * chip opens the picker), busy-guarded: a rejected tap re-reflects
     * the chips
     */
    private void handleBackgroundChipChecked(int checkedId) {
        if (mProgressDialog.isWorking()) {
            updateBackgroundControls();
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            updateBackgroundControls();
            return;
        }
        mColorPanelRequested = checkedId == R.id.button_bg_more
                || checkedId == R.id.button_bg_gradient_custom;
        if (checkedId == R.id.button_bg_none) {
            changeBackgroundSpec(withShadowPreserved(new BackgroundSpec()));
        } else if (checkedId == R.id.button_bg_white) {
            changeBackgroundSpec(withShadowPreserved(
                    new BackgroundSpec(Color.WHITE)));
        } else if (checkedId == R.id.button_bg_red) {
            changeBackgroundSpec(withShadowPreserved(
                    new BackgroundSpec(Color.RED)));
        } else if (checkedId == R.id.button_bg_blue) {
            changeBackgroundSpec(withShadowPreserved(
                    new BackgroundSpec(Color.BLUE)));
        } else if (checkedId == R.id.button_bg_black) {
            changeBackgroundSpec(withShadowPreserved(
                    new BackgroundSpec(Color.BLACK)));
        } else if (checkedId == R.id.button_bg_more) {
            // set/keep a TYPE_COLOR spec, the panel opens with the top
            // group prefilled from the current colour
            int seed = getBackgroundSpec(editorState).getType()
                    == BackgroundSpec.TYPE_COLOR
                    ? getBackgroundSpec(editorState).getColorTop()
                    : Color.WHITE;
            changeBackgroundSpec(withShadowPreserved(
                    new BackgroundSpec(seed)));
        } else if (checkedId == R.id.button_bg_gradient_custom) {
            // set/keep a TYPE_GRADIENT spec, the panel opens with BOTH
            // groups prefilled from the current colours
            BackgroundSpec current = getBackgroundSpec(editorState);
            BackgroundSpec spec = current.getType()
                    == BackgroundSpec.TYPE_GRADIENT
                    ? new BackgroundSpec(current.getColorTop(),
                    current.getColorBottom())
                    : new BackgroundSpec(Color.BLUE, Color.WHITE);
            changeBackgroundSpec(withShadowPreserved(spec));
        } else if (checkedId == R.id.button_bg_photo) {
            pickBackgroundPhoto();
        } else {
            updateBackgroundControls();
        }
    }

    /**
     * @return the given spec with the current spec's shadow flag carried
     * over, switching the background kind never resets the shadow choice
     */
    private BackgroundSpec withShadowPreserved(BackgroundSpec spec) {
        spec.setShadow(getBackgroundSpec(mEditorState.getValue()).isShadow());
        return spec;
    }

    /**
     * Apply the given spec to the editor state so the result cache becomes
     * stale and the preview rebuild triggers through the editor state
     * emission, marking the unsaved change
     */
    private void changeBackgroundSpec(BackgroundSpec spec) {
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        if (getBackgroundSpec(editorState).equals(spec)) {
            // nothing changed (e.g. a re-selected preset), re-reflect only
            updateBackgroundControls(editorState);
            return;
        }
        pushUndoSnapshot(editorState);
        editorState.mBackgroundSpec = spec;
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
    }

    /**
     * Push the PRIOR spec snapshot onto the undo stack and clear the redo
     * branch (a newly committed edit invalidates it). Must run BEFORE the
     * edit swaps the spec.
     */
    private void pushUndoSnapshot(EditorState editorState) {
        editorState.mUndoRedoStacks.pushUndo(
                new BackgroundSpec(getBackgroundSpec(editorState)));
        editorState.mUndoRedoStacks.clearRedo();
    }

    /**
     * Undo the newest background spec change: pop the prior spec snapshot
     * and restore it. The restore runs through the editor state emission:
     * the existing recomposite display path rebuilds the preview with the
     * engine-cached mask (no re-inference).
     */
    private void undoImageEdit() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        popAndRestoreSpec(editorState, true);
    }

    /**
     * Redo the newest undone background spec change, the exact mirror of
     * {@link #undoImageEdit()} over the redo stack
     */
    private void redoImageEdit() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        popAndRestoreSpec(editorState, false);
    }

    /**
     * Pop the newest undo/redo spec snapshot and restore it: the displaced
     * spec is captured FIRST and pushed to the opposite stack (so the
     * redo/undo of this revert pops symmetrically), then the popped snapshot
     * is installed into the state (the stored spec is never mutated in
     * place — every edit swaps in a fresh spec value object, the popped
     * entry owns its copy alone after the pop) and the state emission
     * triggers the existing recomposite display path.
     *
     * @param undo true to pop the undo stack, false to pop the redo stack
     */
    private void popAndRestoreSpec(EditorState editorState, boolean undo) {
        BackgroundSpec popped = undo ? editorState.mUndoRedoStacks.popUndo()
                : editorState.mUndoRedoStacks.popRedo();
        if (popped == null) {
            return;
        }
        BackgroundSpec displaced = new BackgroundSpec(getBackgroundSpec(editorState));
        if (undo) {
            editorState.mUndoRedoStacks.pushRedo(displaced);
        } else {
            editorState.mUndoRedoStacks.pushUndo(displaced);
        }
        editorState.mBackgroundSpec = popped;
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
    }

    /**
     * Reflect the undo/redo stacks in the buttons, disabled while a pipeline
     * runs behind the busy-guard
     */
    private void updateUndoRedoControls() {
        if (mButtonUndo == null || mButtonRedo == null) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        UndoRedoStacks<BackgroundSpec> stacks =
                editorState == null ? null : editorState.mUndoRedoStacks;
        boolean working = mProgressDialog.isWorking();
        mButtonUndo.setEnabled(stacks != null && stacks.canUndo() && !working);
        mButtonRedo.setEnabled(stacks != null && stacks.canRedo() && !working);
    }

    private void toggleBackgroundShadow() {
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        BackgroundSpec spec =
                new BackgroundSpec(getBackgroundSpec(editorState));
        if (spec.getType() == BackgroundSpec.TYPE_NONE) {
            // nothing to cast onto, the toggle is disabled anyway
            updateBackgroundControls(editorState);
            return;
        }
        spec.setShadow(!spec.isShadow());
        changeBackgroundSpec(spec);
    }

    /**
     * Colour slider change callback: every user tick updates the swatches
     * and — during a drag — renders the preview LIVE without the progress
     * dialog (latest-wins through the dedicated RxDisposer key). A change
     * outside a drag is a keyboard change: no tracking events fire, the
     * new colour commits immediately. Programmatic prefill ticks are
     * swallowed by the reflection guard.
     */
    private void onColorSliderChanged(boolean fromUser) {
        if (mIsUpdatingBackgroundControls) {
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
     * Commit the panel's current colour(s) into the spec so the result
     * cache becomes stale and the AUTHORITATIVE rebuild runs through the
     * editor state emission (busy-guarded progress dialog, the standard
     * cached-mask pipeline). A rejected commit re-reflects the sliders
     * from the committed spec.
     */
    private void commitColorSliders() {
        if (mProgressDialog.isWorking()) {
            updateBackgroundControls();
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
     * reads, the smooth sliders carry fractional positions): TYPE_GRADIENT
     * with both colours while the bottom group is visible, TYPE_COLOR with
     * the top colour otherwise. The current spec's shadow flag is carried
     * over.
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
        return withShadowPreserved(spec);
    }

    /**
     * Render the preview LIVE during a colour drag, at the preview
     * resolution WITHOUT the progress dialog: the dedicated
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
        if (editorState == null || editorState.mSourceUri == null
                || !Boolean.TRUE.equals(editorState.mHasSubject)) {
            // no subject: the committed rebuild keeps the original preview
            // too (the buildResult no-subject branch), nothing to recolour
            return;
        }
        Uri uri = Uri.parse(editorState.mSourceUri);
        BackgroundSpec spec = buildSpecFromSliders(editorState);
        mRxDisposer.add("liveBackgroundPreview", Single.fromCallable(() -> {
                    Bitmap preview = mImageHelper.decodeDownscaledBitmap(uri,
                            PREVIEW_MAX_DIM);
                    try {
                        return mSubjectSegEngine.replaceBackground(
                                MASK_CACHE_KEY, preview, spec);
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
            updateBackgroundControls();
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
     * copy succeeded (the onSegmented pattern), a failure keeps the
     * current spec and reverts the chips.
     */
    private void startBackgroundPhotoCopy(Activity activity, Uri pickedUri) {
        if (mProgressDialog.isWorking()) {
            updateBackgroundControls();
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
                    if (mIsUpdatingBackgroundControls) {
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
                        updateBackgroundControls();
                        return;
                    }
                    onBackgroundPhotoCopied(copiedFile);
                }));
    }

    /**
     * Swap the copied background photo file into the spec on the main
     * thread (after the copy succeeded) and re-emit the editor state, the
     * preview rebuild flows through the display pipeline
     */
    private void onBackgroundPhotoCopied(File copiedFile) {
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            copiedFile.delete();
            return;
        }
        BackgroundSpec spec = new BackgroundSpec(
                Uri.fromFile(copiedFile).toString());
        spec.setShadow(getBackgroundSpec(editorState).isShadow());
        pushUndoSnapshot(editorState);
        editorState.mBackgroundSpec = spec;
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
                    .setMessage(R.string.msg_discard_background_removal_changes)
                    .setPositiveButton(android.R.string.ok, (dialog, which) -> mNavigator.pop())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return NavBackPressResult.noPop();
        }
        return NavBackPressResult.pop();
    }

    private void saveImage() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        mSaveResult = new SaveResult();
        // the save is a checkpoint-less decode + full resolution segmentation
        // + insert pipeline, the dialog cancel DISPOSES it
        mProgressDialog.show(false, 0,
                activity.getString(R.string.saving_progress, 1, 1),
                () -> onPipelineCancelRequested("saveImage"));
        mRxDisposer.add("saveImage", Single.fromCallable(this::saveImageTask)
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((saveResult, throwable) -> {
                    mProgressDialog.hide();
                    updateUndoRedoControls();
                    // on a throwable RxJava delivers a null result, so the
                    // field is synced from a real emission only (it keeps
                    // the pre-initialized instance otherwise, the dialog
                    // reads the status through it)
                    if (saveResult != null) {
                        mSaveResult = saveResult;
                    }
                    if (throwable != null) {
                        // a failed save (e.g. the full resolution segmentation
                        // OOM on the memory-constrained tiers) must not crash
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        Toast.makeText(activity,
                                R.string.error_insufficient_memory,
                                Toast.LENGTH_LONG).show();
                        mSaveResult.mStatus = SaveResult.STATUS_FAILED;
                    }
                    if (mSaveResult.mStatus == SaveResult.STATUS_SAVED) {
                        EditorState editorState = mEditorState.getValue();
                        if (editorState != null && editorState.mHasUnsavedChanges) {
                            editorState.mHasUnsavedChanges = false;
                            mEditorState.onNext(editorState);
                        }
                    }
                    showSaveSummary(activity);
                }));
    }

    /**
     * Save the image to the gallery. The subject mask is computed at the
     * full resolution (never serialized, always rebuilt), the subject gate
     * decides between the export and the no-subject skip. The format is
     * keyed on the effective background spec (issue #36): TYPE_NONE saves
     * the transparent PNG, an opaque spec (colour, gradient, photo) saves
     * a JPEG — a failed background photo decode surfaces as the failed
     * save status through the catch below, never as a black image. Runs
     * on a background thread.
     */
    @SuppressLint("MissingPermission")
    private SaveResult saveImageTask() {
        SaveResult saveResult = new SaveResult();
        try {
            EditorState editorState = mEditorState.getValue();
            if (Boolean.FALSE.equals(editorState.mHasSubject)) {
                // the preview already failed the subject gate: the full
                // resolution run would fail it too, or export a cut-out the
                // user never saw, so the heavy inference is skipped
                saveResult.mStatus = SaveResult.STATUS_NO_SUBJECT;
                return saveResult;
            }
            BackgroundSpec backgroundSpec = getBackgroundSpec(editorState);
            boolean isJpeg = backgroundSpec.getType() != BackgroundSpec.TYPE_NONE;
            Uri uri = Uri.parse(editorState.mSourceUri);
            Bitmap fullBitmap = mImageHelper.decodeFullBitmap(uri);
            Bitmap resultBitmap = null;
            try {
                // the full resolution mask is rebuilt (the cached preview
                // mask is the wrong resolution), it is never worth caching
                resultBitmap = mSubjectSegEngine.replaceBackground(
                        fullBitmap, backgroundSpec);
                if (resultBitmap == null) {
                    // the full resolution mask failed the subject gate: no export
                    saveResult.mStatus = SaveResult.STATUS_NO_SUBJECT;
                    return saveResult;
                }
                String title = buildSavedImageTitle(isJpeg);
                String stringUrl = mMediaHelper.insertImage(resultBitmap, title,
                        title, isJpeg ? Bitmap.CompressFormat.JPEG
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
     * follows the effective background spec (PNG so the media store stores
     * the alpha channel for the transparent export, JPEG for an opaque
     * background) with the matching mime
     */
    private String buildSavedImageTitle(boolean isJpeg) {
        return "bgremoval_" + System.currentTimeMillis()
                + (isJpeg ? ".jpg" : ".png");
    }

    private void showSaveSummary(Activity activity) {
        StringBuilder message = new StringBuilder();
        SaveResult saveResult = mSaveResult;
        if (saveResult.mStatus == SaveResult.STATUS_SAVED) {
            message.append(activity.getString(R.string.saved_summary, 1, 1));
            message.append("\n").append(activity.getString(R.string.metadata_removed));
        } else if (saveResult.mStatus == SaveResult.STATUS_NO_SUBJECT) {
            message.append(activity.getString(R.string.no_subject_detected));
        } else {
            message.append(activity.getString(R.string.failed_to_save_,
                    activity.getString(R.string.title_background_removal)));
        }
        new AlertDialog.Builder(activity)
                .setTitle(R.string.title_save_result)
                .setMessage(message.toString())
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    if (saveResult.mStatus == SaveResult.STATUS_SAVED) {
                        // the result is persisted, leave the editor
                        mNavigator.pop();
                    }
                })
                .setCancelable(false)
                .show();
    }

    private void shareImage() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        EditorState editorState = mEditorState.getValue();
        String shareMime = getBackgroundSpec(editorState).getType()
                == BackgroundSpec.TYPE_NONE ? "image/png" : "image/jpeg";
        mProgressDialog.show(false, 0, activity.getString(R.string.preparing_share),
                () -> onPipelineCancelRequested("shareImage"));
        mRxDisposer.add("shareImage", Single.fromCallable(this::buildShareResult)
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((shareResult, throwable) -> {
                    mProgressDialog.hide();
                    updateUndoRedoControls();
                    if (throwable != null) {
                        // a failed share (e.g. the full resolution
                        // segmentation OOM) must not crash
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        Toast.makeText(activity,
                                R.string.error_insufficient_memory,
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    File file = shareResult.mFile;
                    if (file == null) {
                        // the export was skipped: the image did not pass the
                        // subject gate
                        Toast.makeText(activity, R.string.no_subject_detected,
                                Toast.LENGTH_LONG).show();
                        return;
                    }
                    mLastShareFile = file;
                    UiUtils.shareFile(activity, file,
                            activity.getString(R.string.share), shareMime);
                }));
    }

    /**
     * Composite the image at the full resolution and write it to a temp
     * file to be shared, the format keyed on the effective background spec
     * (transparent PNG for TYPE_NONE, JPEG for an opaque background, issue
     * #36).
     *
     * @return the share result, never null: its file is null when the
     * export was skipped (the preview verdict was "no subject", or the full
     * resolution mask failed the subject gate). The outcome travels in a
     * holder because a null Callable result would reach the subscriber as
     * an error, not as the skip outcome. Runs on a background thread.
     */
    private ShareResult buildShareResult() {
        try {
            EditorState editorState = mEditorState.getValue();
            if (Boolean.FALSE.equals(editorState.mHasSubject)) {
                // the preview already failed the subject gate: skip the
                // heavy full resolution run, like the save path does
                return new ShareResult(null);
            }
            BackgroundSpec backgroundSpec = getBackgroundSpec(editorState);
            boolean isPng = backgroundSpec.getType() == BackgroundSpec.TYPE_NONE;
            Uri uri = Uri.parse(editorState.mSourceUri);
            Bitmap fullBitmap = mImageHelper.decodeFullBitmap(uri);
            Bitmap resultBitmap = null;
            try {
                // the full resolution mask is rebuilt for every share
                resultBitmap = mSubjectSegEngine.replaceBackground(
                        fullBitmap, backgroundSpec);
                if (resultBitmap == null) {
                    // the full resolution mask failed the subject gate: no export
                    return new ShareResult(null);
                }
                return new ShareResult(mImageHelper.createImageTempFile(
                        SHARE_FILE_PREFIX + System.currentTimeMillis()
                                + (isPng ? ".png" : ".jpg"),
                        resultBitmap, isPng ? Bitmap.CompressFormat.PNG
                        : Bitmap.CompressFormat.JPEG,
                        mSettingsSharedPreferences.getSaveQuality()));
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
