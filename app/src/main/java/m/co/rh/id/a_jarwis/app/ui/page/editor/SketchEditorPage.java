package m.co.rh.id.a_jarwis.app.ui.page.editor;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.AppCompatImageView;
import androidx.appcompat.widget.AppCompatTextView;
import androidx.core.content.ContextCompat;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.slider.Slider;

import java.io.File;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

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
import m.co.rh.id.a_jarwis.ml_engine.model.CancelledCheck;
import m.co.rh.id.a_jarwis.ml_engine.model.PipelineCancelledException;
import m.co.rh.id.a_jarwis.ml_engine.model.SketchRenderParams;
import m.co.rh.id.a_jarwis.ml_engine.model.SketchStyle;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.SketchEngine;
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
 * Interactive neural sketch editor (the DexiNed edge detection model via
 * {@link SketchEngine}): the user picks one of the 40 data-driven sketch
 * presets ({@link SketchStyle#presets()}) and dials the threshold, the line
 * weight and the invert toggle. The edit works on a single image, only the
 * first picked uri is taken (the photo filter single-image shape).
 * <p>
 * The editor OPENS ON THE ORIGINAL PHOTO (the leading Original pseudo-style
 * chip, the photo filter FILTER_NONE parity): the downscaled preview shows
 * instantly after the decode and NO model forward runs on entry. Detection
 * is LAZY: it runs once, just in time, when the user selects a real sketch
 * preset (the cached soft edge map then feeds every later render; the map
 * is a transient field rebuilt by re-running the detect from the private
 * source copy after a process death), while the POST-PROCESSING stage
 * ({@code render}) is a cheap CPU-only run from the cached map — a preset
 * tap, a slider move or the invert toggle never re-run the model, they only
 * re-render behind the single-flight coalescing (the photo filter
 * recomposite pattern). The save/share renders at the output dimensions
 * straight from the CACHED map (the map is resolution-independent, the
 * renderer resizes it); the full-resolution source is decoded only when the
 * selected preset needs it ({@link SketchStyle#usesSource()}) — and the
 * Original pseudo-style saves/shares the untouched source directly.
 * <p>
 * The model download gate lives in {@code HomeWorkflow} before this page is
 * pushed, so the page can assume the sketch model is present and the preset
 * strip needs no download badges (the photo filter precedent — there is
 * exactly one model, gated at entry).
 */
public class SketchEditorPage extends StatefulView<Activity> implements RequireComponent<Provider>, NavOnBackPressed<Activity>, View.OnClickListener, ZoomPanController.CompareHost {

    private static final String TAG = "SketchEditorPage";

    /**
     * Max dimension (longest side) of the decoded preview bitmap shown on the editor
     */
    private static final int PREVIEW_MAX_DIM = 1280;
    /**
     * File name prefix of the temp file created for sharing an edited image
     */
    private static final String SHARE_FILE_PREFIX = "sketch_share_";
    /**
     * File name prefix of the private cache copy of a picked image, created
     * up-front BEFORE the preview is shown because content uri grants are
     * ephemeral and do not survive a process restart — a process death right
     * after a detect must still be able to restore (and re-detect) from the
     * cached file
     */
    private static final String EDITOR_SOURCE_PREFIX = "sketch_editor_source_";
    /**
     * Size (in dip) of a style chip's paper/ink swatch
     */
    private static final int STYLE_SWATCH_DIP = 32;
    /**
     * RxDisposer key of the edge detection pipeline, the ONE neural run of
     * the session: a re-entry (a just-in-time re-detect after a cancelled
     * one) replaces and disposes the stale in-flight detect
     */
    private static final String DISPOSABLE_DETECT = "sketch_detect";
    /**
     * RxDisposer key of the preview re-render, single-flight: a newer run
     * replaces and disposes the older one, so only the newest config reaches
     * the display
     */
    private static final String DISPOSABLE_RENDER = "sketch_render";
    /**
     * Prefix of every sketch preset key, stripped for the saved/shared file
     * title token
     */
    private static final String STYLE_KEY_PREFIX = "sketch_style_";
    /**
     * Style key of the leading "Original" pseudo-style chip: shows the
     * untouched source photo (no edge-map render, no SketchEngine.render
     * call). A pseudo-style — deliberately NOT part of
     * {@link SketchStyle#presets()}, it only participates in the persisted
     * style key (a String, so snapshots and undo/redo work unchanged)
     */
    private static final String ORIGINAL_STYLE_KEY = "original";

    /**
     * Serializable editor state of this page,
     * only holds serializable fields (strings, boxed types),
     * so it survives the navigator snapshot, never hold Uri/Bitmap here
     */
    private static class EditorState implements Serializable {
        private static final long serialVersionUID = 1L;

        /**
         * The picked image uri, replaced with the private cache FILE uri
         * before the preview is shown (see {@link #loadPreview(EditorState)})
         */
        private String mSourceUri;
        /**
         * The selected style key, persisted with this editor: the leading
         * Original pseudo-style ({@link SketchEditorPage#ORIGINAL_STYLE_KEY},
         * the untouched photo, no detect) on first open, or a
         * {@code sketch_style_*} preset key, resolved through
         * {@link SketchStyle#forKey(String)} with the default preset as the
         * fallback so an unknown restored key can never crash the editor
         */
        private String mStyleKey;
        /**
         * Threshold override (0..255) of the line layer, null = the preset
         * default (the slider is untouched)
         */
        private Integer mThresholdOverride;
        /**
         * Line weight override (0..3) of the line layer, null = the preset
         * default (the slider is untouched)
         */
        private Integer mLineWeightOverride;
        /**
         * Invert override, null = the preset default (the toggle is
         * untouched)
         */
        private Boolean mInvertOverride;
        private boolean mHasUnsavedChanges;
        /**
         * Undo/redo stacks of the parameter snapshots, persisted so
         * undo/redo survives a process death. Every entry is the PRIOR
         * snapshot of the committed edit (this editor edits a single image,
         * so one stack pair covers its whole edit history)
         */
        private UndoRedoStacks<Snapshot> mUndoRedoStacks = new UndoRedoStacks<>();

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
     * Immutable snapshot of the persisted edit (the style key plus the
     * optional overrides), one undo/redo stack entry. The plain value copy
     * is the deep copy (strings and boxed types only)
     */
    private static class Snapshot implements Serializable {
        private static final long serialVersionUID = 1L;

        private final String mStyleKey;
        private final Integer mThresholdOverride;
        private final Integer mLineWeightOverride;
        private final Boolean mInvertOverride;

        private Snapshot(String styleKey, Integer thresholdOverride,
                         Integer lineWeightOverride, Boolean invertOverride) {
            mStyleKey = styleKey;
            mThresholdOverride = thresholdOverride;
            mLineWeightOverride = lineWeightOverride;
            mInvertOverride = invertOverride;
        }
    }

    /**
     * Result of the preview load pipeline: the decoded downscaled preview
     * and the private cache copy created for it (null when the source was
     * already a file uri or the copy failed)
     */
    private static class PreviewLoadResult {
        private File mSourceFile;
        private Bitmap mPreview;
    }

    /**
     * A single preset chip of the bottom style strip: the preset key it
     * selects and its root view (the selection highlight is the view's
     * selected state)
     */
    private static class StyleChip {
        private final String mStyleKey;
        private final View mRoot;

        private StyleChip(String styleKey, View root) {
            mStyleKey = styleKey;
            mRoot = root;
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
    private transient SketchEngine mSketchEngine;
    private transient FileHelper mFileHelper;
    private transient ImageHelper mImageHelper;
    private transient MediaHelper mMediaHelper;
    private transient SettingsSharedPreferences mSettingsSharedPreferences;
    /**
     * Abort hook handed to the engine's detect: flags true once the page is
     * disposed, so a cancelled detect stops before its native forward (the
     * silent-abort contract of {@link PipelineCancelledException})
     */
    private transient CancelledCheck mCancelledCheck;

    // view
    private transient AppCompatImageView mImageView;
    /**
     * Pinch-zoom/pan/double-tap/hold-to-compare controller of the preview
     * image view, transient only (never part of the navigator snapshot)
     */
    private transient ZoomPanController mZoomPanController;
    private transient LinearLayout mContainerStyleTiles;
    private transient Slider mSliderThreshold;
    private transient Slider mSliderLineWeight;
    private transient MaterialButton mButtonInvert;
    private transient MaterialButton mButtonUndo;
    private transient MaterialButton mButtonRedo;
    /**
     * Unobtrusive inline progress of the re-render pipeline, the sketch
     * re-render runs WITHOUT the modal busy-guard dialog (a slider drag must
     * stay possible, the coalescing below keeps the pipeline sane) and it is
     * reported by a small centered spinner (the photo filter precedent)
     */
    private transient ProgressBar mProgressRender;
    /**
     * Busy-guard progress dialog of the load/detect/save/share pipelines
     * (see {@link EditorProgressDialog}), its isWorking is the gate every
     * re-entrant path relies on. The re-render deliberately runs WITHOUT it
     * (a slider drag must stay possible), its single-flight discipline is
     * the Rx unique key plus the coalescing, reported by the inline progress
     */
    private transient EditorProgressDialog mProgressDialog;

    // runtime
    /**
     * The ORIGINAL preview bitmap: kept untouched for the whole session (the
     * engine never consumes its inputs), it is the hold-to-compare source
     * and the source-photo input of every preview render that needs one
     * ({@link SketchStyle#usesSource()} presets)
     */
    private transient Bitmap mPreviewSource;
    /**
     * The cached soft edge map of the ONE detect run, at the preview
     * dimensions. TRANSIENT: rebuilt by re-running the detect from the
     * private source copy after a process death restore. Every render reads
     * it (through a per-run copy, see {@link #scheduleRender()})
     */
    private transient Bitmap mEdgeMap;
    /**
     * The bitmap currently shown on mImageView: the unfiltered preview while
     * the first render is still pending, else the latest sketch render. The
     * preview source is never recycled through this field's recycle path
     * (see {@link #setDisplayBitmap(Bitmap)})
     */
    private transient Bitmap mDisplayBitmap;
    private transient ArrayList<StyleChip> mStyleChips;
    private transient File mLastShareFile;
    /**
     * Private cache copies of the picked image created by this session,
     * never serialized. Deleted on dispose, a process death leaves them in
     * place so the restored snapshot can still read them (stale leftovers
     * are purged by age in a later session). A synchronized list: the load
     * task registers its copy from the executor thread while the main thread
     * can add/dispose concurrently
     */
    private transient List<File> mSessionSourceFiles;
    /**
     * Guard flag while the sketch controls reflect the state
     * programmatically, so the update does not feed back into the change
     * handlers
     */
    private transient boolean mIsUpdatingSketchControls;
    /**
     * The PRIOR snapshot captured at a slider tracking start, pushed to the
     * undo stack at the tracking stop so ONE drag produces ONE undo entry no
     * matter how many change events fired during it. Null outside a gesture
     */
    private transient Snapshot mGestureSnapshot;
    /**
     * Skip-if-busy guard of the re-render: true while a run is in flight,
     * changes arriving meanwhile only set {@link #mRenderPending} and the
     * running completion re-schedules once with the newest config (the
     * photo filter recomposite pattern). Transient + re-initialized in
     * provideComponent: a process death mid-run must never restore a stale
     * busy flag
     */
    private transient AtomicBoolean mRendering;
    private transient AtomicBoolean mRenderPending;
    /**
     * Set as the very first step of {@link #dispose(Activity)}: the load
     * task checks it under the mSessionSourceFiles monitor before
     * registering its source copy, so a copy created while the page is being
     * disposed is deleted by the task itself instead of being stranded in
     * the already-cleared session list
     */
    private transient volatile boolean mIsDisposed;

    public SketchEditorPage() {
        mEditorState = new SerialBehaviorSubject<>();
        mSessionSourceFiles = Collections.synchronizedList(new ArrayList<>());
    }

    @Override
    public void provideComponent(Provider provider) {
        mSvProvider = provider.get(IStatefulViewProvider.class);
        mLogger = mSvProvider.get(ILogger.class);
        mExecutorService = mSvProvider.get(ExecutorService.class);
        mRxDisposer = mSvProvider.get(RxDisposer.class);
        mSketchEngine = mSvProvider.get(SketchEngine.class);
        mFileHelper = mSvProvider.get(FileHelper.class);
        mImageHelper = mSvProvider.get(ImageHelper.class);
        mMediaHelper = mSvProvider.get(MediaHelper.class);
        mSettingsSharedPreferences = mSvProvider.get(SettingsSharedPreferences.class);
        // session-level source copy list (not persisted), re-initialized here
        // because Java deserialization does not run the constructor
        mSessionSourceFiles = Collections.synchronizedList(new ArrayList<>());
        // the skip-if-busy guards are runtime-only, see the field javadoc
        mRendering = new AtomicBoolean();
        mRenderPending = new AtomicBoolean();
        // the detect abort hook reads the dispose flag (set before any other
        // dispose cleanup), so a disposed page stops the native forward
        mCancelledCheck = () -> mIsDisposed;
    }

    // ClickableViewAccessibility is suppressed because the zoom controller
    // calls performClick when a tap is handled
    @SuppressLint("ClickableViewAccessibility")
    @Override
    protected View createView(Activity activity, ViewGroup container) {
        View rootView = activity.getLayoutInflater().inflate(R.layout.page_sketch_editor, container, false);
        // the busy-guard progress dialog component is created before the
        // first pipeline can start (the preview load below shows it)
        mProgressDialog = new EditorProgressDialog(activity, R.string.title_sketch);
        MaterialToolbar toolbar = rootView.findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> {
            NavBackPressResult result = handleBack();
            if (result != null && result.shouldPop()) {
                mNavigator.pop();
            }
        });
        mImageView = rootView.findViewById(R.id.imageView);
        // pinch-zoom/pan navigation with the hold-to-compare peek of the
        // unedited original, the controller switches the image view to the
        // MATRIX scale type and computes the fit itself
        mZoomPanController = new ZoomPanController(mImageView);
        mZoomPanController.setCompareHost(this);
        mImageView.setOnTouchListener((v, event) -> mZoomPanController.onTouch(event));
        mImageView.setContentDescription(activity.getString(R.string.editor_hold_to_compare));
        mProgressRender = rootView.findViewById(R.id.progress_render);
        mContainerStyleTiles = rootView.findViewById(R.id.container_sketch_style_tiles);
        buildStyleChips(activity);
        mSliderThreshold = rootView.findViewById(R.id.slider_sketch_threshold);
        mSliderThreshold.addOnChangeListener((slider, value, fromUser) -> {
            if (!fromUser || mIsUpdatingSketchControls) {
                return;
            }
            changeThresholdOverride(Math.round(value));
        });
        mSliderThreshold.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override
            public void onStartTrackingTouch(Slider slider) {
                captureGestureSnapshot();
            }

            @Override
            public void onStopTrackingTouch(Slider slider) {
                commitGestureSnapshot();
            }
        });
        mSliderLineWeight = rootView.findViewById(R.id.slider_sketch_line_weight);
        mSliderLineWeight.addOnChangeListener((slider, value, fromUser) -> {
            if (!fromUser || mIsUpdatingSketchControls) {
                return;
            }
            changeLineWeightOverride(Math.round(value));
        });
        mSliderLineWeight.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override
            public void onStartTrackingTouch(Slider slider) {
                captureGestureSnapshot();
            }

            @Override
            public void onStopTrackingTouch(Slider slider) {
                commitGestureSnapshot();
            }
        });
        mButtonInvert = rootView.findViewById(R.id.button_sketch_invert);
        mButtonInvert.setOnClickListener(this);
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
            // first open, parse the picked image uri
            mEditorState.onNext(parseRouteArgs());
        }
        EditorState editorState = mEditorState.getValue();
        // decode the preview of the current source uri (first open or
        // process-death restore: the state's source uri is already the
        // private cache file path after a restore) — the style-driven
        // pipeline is scheduled once the preview is loaded: the initial
        // Original style only shows it, a restored sketch style lazily
        // re-runs the detect (the map is transient) and renders on its
        // completion (see scheduleRender)
        loadPreview(editorState);
        // the controls reflect the restored state directly, the state
        // emission (which normally syncs them) only runs on a state change
        updateSketchControls(editorState);
        updateUndoRedoControls();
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
        return protectedPaths;
    }

    @Override
    public void dispose(Activity activity) {
        super.dispose(activity);
        // flagged before any cleanup: the load task registers its source
        // copy under the same monitor this flag is checked with (see
        // registerSessionSourceFile), the detect/render tasks read it as
        // their abort hook, so nothing created from here on can outlive the
        // session cleanup below
        mIsDisposed = true;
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
        mProgressRender = null;
        if (mDisplayBitmap != null) {
            // the display is either the preview source itself (owned by
            // mPreviewSource below) or a sketch render owned only by this
            // field; the engine pipelines work on per-run copies and never
            // touch these bitmaps off-thread (see scheduleRender)
            if (mDisplayBitmap != mPreviewSource) {
                mDisplayBitmap.recycle();
            }
            mDisplayBitmap = null;
        }
        if (mPreviewSource != null) {
            mPreviewSource.recycle();
            mPreviewSource = null;
        }
        if (mEdgeMap != null) {
            mEdgeMap.recycle();
            mEdgeMap = null;
        }
        if (mLastShareFile != null) {
            mLastShareFile.delete();
            mLastShareFile = null;
        }
        if (mSessionSourceFiles != null) {
            // best effort deletion of the source copies owned by this
            // session, nothing reads them once the editor page is popped.
            // The list is kept (cleared only) so a straggling emission can
            // never NPE
            synchronized (mSessionSourceFiles) {
                for (File sourceFile : mSessionSourceFiles) {
                    sourceFile.delete();
                }
                mSessionSourceFiles.clear();
            }
        }
        mImageView = null;
        mContainerStyleTiles = null;
        if (mStyleChips != null) {
            mStyleChips.clear();
            mStyleChips = null;
        }
        mSliderThreshold = null;
        mSliderLineWeight = null;
        mButtonInvert = null;
        mButtonUndo = null;
        mButtonRedo = null;
        // no native dnn state to drain at session end: detect() parses the
        // model per call in a method body and the net is finalizer-reclaimed
        // at return (opencv/opencv#32197 — constructor/field-parsed nets
        // break on the Android AAR, so nothing is cached across sessions)
        if (mSvProvider != null) {
            mSvProvider.dispose();
            mSvProvider = null;
        }
        mLogger = null;
        mExecutorService = null;
        mRxDisposer = null;
        mSketchEngine = null;
        mFileHelper = null;
        mImageHelper = null;
        mMediaHelper = null;
        mCancelledCheck = null;
        mRendering = null;
        mRenderPending = null;
    }

    /**
     * Register a created source copy into the session list under the same
     * monitor the dispose cleanup holds, so a copy created while the page is
     * being disposed can never be stranded in the already-cleared list.
     *
     * @return false when the page is already disposing (or its components
     * are gone): the copy was deleted here and the caller must keep using
     * the original uri, nothing else would delete the file
     */
    private boolean registerSessionSourceFile(File sourceFile) {
        if (mSessionSourceFiles == null) {
            sourceFile.delete();
            return false;
        }
        synchronized (mSessionSourceFiles) {
            if (mIsDisposed) {
                sourceFile.delete();
                return false;
            }
            mSessionSourceFiles.add(sourceFile);
            return true;
        }
    }

    @Override
    public void onClick(View view) {
        int id = view.getId();
        if (id == R.id.button_sketch_invert) {
            changeInvertOverride();
        } else if (id == R.id.button_save) {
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
        // hold-to-compare peek: swap the unedited original preview in,
        // the controller derives the display matrix from its own fit while
        // preserving the current zoom (skipped before the preview exists)
        if (mZoomPanController != null && mPreviewSource != null) {
            mZoomPanController.startCompare(mPreviewSource);
        }
    }

    @Override
    public void onCompareEnd() {
        // the peek ends: restore the sketch display, guarded (a no-op when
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
        // the editor opens on the Original pseudo-style (the untouched
        // photo, no detect — the photo filter FILTER_NONE parity), the
        // detection runs lazily on the first real style selection
        editorState.mStyleKey = ORIGINAL_STYLE_KEY;
        if (mNavRoute != null && mNavRoute.getRouteArgs() instanceof UriList) {
            ArrayList<String> uris = ((UriList) mNavRoute.getRouteArgs()).getUris();
            if (!uris.isEmpty()) {
                // the sketch editor edits a single image, only the first
                // picked uri is used
                editorState.mSourceUri = uris.get(0);
            }
        }
        return editorState;
    }

    private void onEditorStateChanged(EditorState editorState) {
        updateSketchControls(editorState);
    }

    // ------------------------------------------------------------------
    // preview load (copy + decode) pipeline
    // ------------------------------------------------------------------

    /**
     * Decode the downscaled preview of the source image and display it.
     * The load task ALSO copies a non-file (ephemeral picker) source to a
     * private cache file and the delivery REWRITES the state source uri with
     * the cache path BEFORE the preview becomes visible: no edit state can
     * ever be committed while the snapshot still points at the ephemeral
     * grant — a process death right after a detect restores from the cached
     * file and re-detects.
     */
    private void loadPreview(EditorState editorState) {
        Activity activity = mNavigator.getActivity();
        // the load is a checkpoint-less copy + decode pipeline, the dialog
        // cancel DISPOSES it (the in-flight task's delivery is cut)
        mProgressDialog.show(false, 0, activity.getString(R.string.loading_image),
                () -> onPipelineCancelRequested("loadPreview"));
        mRxDisposer.add("loadPreview", Single.fromCallable(() ->
                        loadPreviewTask(editorState.mSourceUri))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((loadedPreview, throwable) -> {
                    mProgressDialog.hide();
                    updateUndoRedoControls();
                    if (throwable != null) {
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        if (mPreviewSource == null) {
                            // no preview was ever shown: the stale-restore
                            // dead end (the restored snapshot points at a
                            // temp file or grant the editor can never read
                            // again), the session is unrecoverable — the
                            // PhotoRestoreEditorPage precedent toasts and
                            // returns home instead of staring at a dead
                            // editor
                            Toast.makeText(activity,
                                    R.string.failed_to_load_image,
                                    Toast.LENGTH_LONG).show();
                            mNavigator.pop();
                            return;
                        }
                        // a later transient failure keeps the current
                        // display, log only
                        mLogger.i(TAG, activity.getString(R.string.failed_to_load_image));
                        return;
                    }
                    if (loadedPreview.mSourceFile != null) {
                        // replace the ephemeral content uri with the private
                        // copy uri before the state emission, so the snapshot
                        // persists the file uri and every later step
                        // (detect, render, save, share, restore) reads the
                        // copy (the copy is already registered in
                        // mSessionSourceFiles by the load task, immediately
                        // after its creation)
                        editorState.mSourceUri =
                                Uri.fromFile(loadedPreview.mSourceFile).toString();
                        mEditorState.onNext(editorState);
                    }
                    if (mPreviewSource != null
                            && mPreviewSource != loadedPreview.mPreview) {
                        // the replaced preview may be the compare display
                        // source, close the compare before recycling it
                        if (mZoomPanController != null) {
                            mZoomPanController.endCompare();
                        }
                        if (mDisplayBitmap == mPreviewSource) {
                            mDisplayBitmap = null;
                        }
                        mPreviewSource.recycle();
                    }
                    mPreviewSource = loadedPreview.mPreview;
                    showUnfilteredPreview();
                    // the lazy pipeline entry: NO forward runs on open (the
                    // initial Original style shows the untouched photo, the
                    // photo filter FILTER_NONE parity) — scheduling the
                    // style-driven pipeline here covers the restored
                    // sketch-style case too, whose absent transient map
                    // kicks off the just-in-time detect (see scheduleRender)
                    scheduleRender();
                }));
    }

    /**
     * Run the preview load on a background thread: copy a non-file source
     * to a private cache file (registered immediately, see
     * {@link #registerSessionSourceFile(File)}) and decode the downscaled
     * preview from the (possibly rewritten) uri.
     */
    private PreviewLoadResult loadPreviewTask(String sourceUri) throws IOException {
        PreviewLoadResult loadResult = new PreviewLoadResult();
        Uri uri = Uri.parse(sourceUri);
        // content uri grants are ephemeral and die with the process, copy
        // the image to a private cache file up-front (BEFORE the preview is
        // shown) so the editor still works after a process restart
        // (the snapshot persists the file uri, see loadPreview)
        if (!"file".equals(uri.getScheme())) {
            loadResult.mSourceFile = mFileHelper.copySourceToTempFile(
                    EDITOR_SOURCE_PREFIX + 0 + ".jpg", uri);
            if (loadResult.mSourceFile != null) {
                if (registerSessionSourceFile(loadResult.mSourceFile)) {
                    uri = Uri.fromFile(loadResult.mSourceFile);
                } else {
                    loadResult.mSourceFile = null;
                }
            }
        }
        loadResult.mPreview = mImageHelper.decodeDownscaledBitmap(uri, PREVIEW_MAX_DIM);
        return loadResult;
    }

    /**
     * Show the unfiltered preview as the display bitmap (shown while the
     * edge detection and the first render are still pending)
     */
    private void showUnfilteredPreview() {
        if (mPreviewSource == null) {
            return;
        }
        setDisplayBitmap(mPreviewSource);
        showResult(mPreviewSource);
    }

    // ------------------------------------------------------------------
    // edge detection pipeline (the LAZY neural run: once per session, on
    // the first sketch-style selection / save / share that needs the map)
    // ------------------------------------------------------------------

    /**
     * Run the edge detection of the preview behind the busy-guard dialog
     * ({@link #DISPOSABLE_DETECT}) and cache the produced soft edge map.
     * The detection is LAZY — it does NOT run on editor open (the Original
     * pseudo-style opens first, the photo filter FILTER_NONE parity): it
     * runs on the FIRST sketch-style selection (or a save/share that needs
     * the map) and the cached map then feeds every later render; after a
     * cancel or a failure the map stays absent and the next request re-runs
     * it just in time (the lens blur preparation precedent: no
     * auto-restart, so the cancel actually cancels). Runs the detection on
     * a main-thread COPY of the preview with the single-owner handoff, so a
     * dispose racing the task can neither read a recycled bitmap nor leak
     * the copy.
     */
    private void startDetect() {
        if (mProgressDialog.isWorking()) {
            // a load/save/share (or another detect) is running behind the
            // busy-guard, its own completion drives the flow
            return;
        }
        if (mPreviewSource == null || mEdgeMap != null) {
            // no preview to detect from, or the map is already cached
            // (nothing to run)
            return;
        }
        Activity activity = mNavigator.getActivity();
        // the detection is a checkpoint-less native run, the dialog cancel
        // DISPOSES it (the in-flight task's delivery is cut) and the
        // CancelledCheck passed into the engine stops the forward itself
        mProgressDialog.show(false, 0,
                activity.getString(R.string.sketch_detecting_progress),
                () -> onPipelineCancelRequested(DISPOSABLE_DETECT));
        Bitmap inputCopy = copyForTask(mPreviewSource);
        if (inputCopy == null) {
            // the per-run copy failed (a rare OOM), nothing to detect from
            mProgressDialog.hide();
            updateUndoRedoControls();
            return;
        }
        AtomicReference<Bitmap> inputHolder = new AtomicReference<>(inputCopy);
        mRxDisposer.add(DISPOSABLE_DETECT, Single.fromCallable(() ->
                        detectTask(inputHolder))
                .doOnDispose(() -> {
                    // the page was disposed (or the detect was replaced)
                    // before the result reached the UI: drain the preview
                    // copy (a task that never started would otherwise never
                    // take it), nothing else would free it
                    Bitmap claimedCopy = inputHolder.getAndSet(null);
                    if (claimedCopy != null) {
                        claimedCopy.recycle();
                    }
                })
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((edgeMap, throwable) -> {
                    mProgressDialog.hide();
                    updateUndoRedoControls();
                    if (throwable != null) {
                        if (throwable instanceof PipelineCancelledException) {
                            // a cancel is a silent abort, never a detection
                            // failure (no toast, no retry): the editor keeps
                            // showing the unfiltered preview and the next
                            // render request re-runs the detect just in time
                            return;
                        }
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        return;
                    }
                    if (edgeMap == null) {
                        // the run was dropped (disposed or a dead page), the
                        // caller-side cleanup already handled everything
                        return;
                    }
                    if (mEdgeMap != null && mEdgeMap != edgeMap) {
                        mEdgeMap.recycle();
                    }
                    mEdgeMap = edgeMap;
                    // the cached map feeds the first (and every later)
                    // render of the session
                    scheduleRender();
                }));
    }

    /**
     * Run the edge detection on a background thread: take the preview copy
     * handed over by {@link #startDetect()} and run the neural stage. The
     * engine never consumes its input, the copy is recycled here on every
     * path; the produced soft edge map ownership moves to the caller (the
     * Rx delivery caches it, a superseded/disposed run drops it).
     */
    private Bitmap detectTask(AtomicReference<Bitmap> inputHolder) {
        Bitmap input = inputHolder.getAndSet(null);
        if (input == null) {
            // the dispose cleanup claimed the copy first (the page was
            // disposed before this task could take it), the run is dropped
            return null;
        }
        try {
            if (mIsDisposed) {
                // the page was disposed while this detect was queued or
                // starting: drop the run (the finally below recycles the
                // preview copy; the disposed Rx chain never delivers the
                // result to the dead page)
                return null;
            }
            return mSketchEngine.detect(input, mCancelledCheck);
        } catch (Exception | OutOfMemoryError e) {
            if (e instanceof PipelineCancelledException) {
                // a cancel is a silent abort, never a detection failure:
                // rethrow it unwrapped so the error consumer recognizes it
                throw (PipelineCancelledException) e;
            }
            // RxJava rethrows fatal throwables (e.g. OutOfMemoryError) instead of
            // delivering them to the error consumer, wrap it into a runtime exception
            // so it is handled as a detection failure
            throw new RuntimeException(e.getMessage(), e);
        } finally {
            input.recycle();
        }
    }

    // ------------------------------------------------------------------
    // preview re-render pipeline (single-flight with coalescing)
    // ------------------------------------------------------------------

    /**
     * Build the per-render parameters of the current state: the optional
     * overrides (null = the preset default) plus the render target
     * dimensions (the preview dimensions, where the cached map lives)
     */
    private SketchRenderParams buildRenderParams(EditorState editorState,
                                                 int width, int height) {
        return new SketchRenderParams(editorState.mThresholdOverride,
                editorState.mLineWeightOverride, editorState.mInvertOverride,
                width, height);
    }

    /**
     * Re-render the preview with the current sketch config behind the
     * single-flight Rx key ({@link #DISPOSABLE_RENDER}): a newer run
     * replaces and disposes the older one. The config is snapshotted per
     * run and BOTH engine inputs (the cached map and, for the presets that
     * need one, the source preview) are handed to the task as main-thread
     * copies: the engine never mutates its inputs, but a dispose on the
     * main thread would recycle the cached bitmaps while a background run
     * reads them — the per-run copies with the single-owner handoff close
     * exactly that race.
     * <p>
     * Skip-if-busy: while a run is in flight no second pipeline is started,
     * the newest request is coalesced (a pending flag) and the running
     * completion re-schedules it — a slider drag would otherwise queue one
     * pipeline per detent. The run is reported by the unobtrusive
     * {@link #mProgressRender}, never the modal dialog. NO render runs
     * without the cached map: an absent map (never detected on the lazy
     * open, or a cancelled/failed detection) triggers the just-in-time
     * detect first ({@link #startDetect()}) and the render follows on its
     * completion; the Original pseudo-style short-circuits before all of
     * it (the source preview IS the output).
     */
    private void scheduleRender() {
        if (mRxDisposer == null || mRendering == null) {
            // the page is already disposed (or not yet wired), nothing to
            // schedule
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null || mPreviewSource == null) {
            // no state or the initial load is still running (its completion
            // detects and renders), nothing to do yet
            return;
        }
        if (isOriginalStyle(editorState.mStyleKey)) {
            // the Original pseudo-style: the output IS the untouched source
            // preview — no edge map and no render. An in-flight render of
            // the style the user just left is DISPOSED (its doOnDispose
            // drains the input copies and recycles the pending result), so
            // its late delivery can never overwrite the Original display;
            // the single-flight flags are reset with it
            mRxDisposer.dispose(DISPOSABLE_RENDER);
            mRendering.set(false);
            mRenderPending.set(false);
            hideRenderProgress();
            setDisplayBitmap(mPreviewSource);
            showResult(mPreviewSource);
            return;
        }
        if (mEdgeMap == null) {
            // the cached map is gone (a cancelled or failed detection):
            // re-run the detect just in time, the render follows on its
            // completion (no render can be built without the map)
            startDetect();
            return;
        }
        SketchStyle style = resolveStyle(editorState.mStyleKey);
        if (style.usesSource() && mPreviewSource == null) {
            // unreachable in practice (the source preview always exists
            // once a render can be scheduled), guarded for safety
            return;
        }
        if (!mRendering.compareAndSet(false, true)) {
            // a render is running, coalesce this request: the running
            // completion re-runs once with the state's then-current config
            mRenderPending.set(true);
            showRenderProgress();
            return;
        }
        showRenderProgress();
        SketchRenderParams params = buildRenderParams(editorState,
                mEdgeMap.getWidth(), mEdgeMap.getHeight());
        Bitmap mapCopy = copyForTask(mEdgeMap);
        Bitmap sourceCopy = style.usesSource() ? copyForTask(mPreviewSource) : null;
        if (mapCopy == null || (style.usesSource() && sourceCopy == null)) {
            // the per-run copy failed (a rare OOM), drop the run
            recycleCopy(mapCopy);
            recycleCopy(sourceCopy);
            mRendering.set(false);
            hideRenderProgress();
            return;
        }
        // single-owner handoff: the task takes each copy out of its holder
        // when it starts (and recycles it in its finally), the dispose
        // cleanup takes it when the task never started — a dispose racing
        // the task start can neither double-recycle nor leak a copy
        AtomicReference<Bitmap> mapHolder = new AtomicReference<>(mapCopy);
        AtomicReference<Bitmap> sourceHolder = new AtomicReference<>(sourceCopy);
        // delivered/pending dispose protection: the result is parked the
        // moment the task produced it, a dispose before the delivery
        // recycles it instead of leaking it
        AtomicBoolean delivered = new AtomicBoolean(false);
        AtomicBoolean disposed = new AtomicBoolean(false);
        AtomicReference<Bitmap> pendingResult = new AtomicReference<>();
        mRxDisposer.add(DISPOSABLE_RENDER, Single.fromCallable(() -> {
                    Bitmap rendered = renderTask(style, params, mapHolder,
                            sourceHolder);
                    if (rendered == null) {
                        // the run was dropped (disposed or no inputs), the
                        // caller-side cleanup already handled everything
                        return null;
                    }
                    pendingResult.set(rendered);
                    if (disposed.get()
                            && pendingResult.compareAndSet(rendered, null)) {
                        // the dispose taker ran while the result was still
                        // being produced (its getAndSet found the empty
                        // holder): self-release here instead, the CAS
                        // against the taker's getAndSet keeps the release
                        // exactly-once
                        rendered.recycle();
                    }
                    return rendered;
                })
                .doOnDispose(() -> {
                    // the page was disposed (or a newer render replaced
                    // this one) before the result reached the UI: flag the
                    // disposal for the callable's self-release above, drain
                    // the input copies (a task that never started would
                    // otherwise never take them) and recycle the produced
                    // result the same way a replaced display bitmap is
                    // recycled, nothing else would free them
                    disposed.set(true);
                    Bitmap claimedMap = mapHolder.getAndSet(null);
                    if (claimedMap != null) {
                        claimedMap.recycle();
                    }
                    Bitmap claimedSource = sourceHolder.getAndSet(null);
                    if (claimedSource != null) {
                        claimedSource.recycle();
                    }
                    if (!delivered.get()) {
                        Bitmap pending = pendingResult.getAndSet(null);
                        if (pending != null) {
                            pending.recycle();
                        }
                    }
                })
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((rendered, throwable) -> {
                    delivered.set(true);
                    pendingResult.set(null);
                    if (throwable != null) {
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                    } else if (rendered != null) {
                        setDisplayBitmap(rendered);
                        showResult(rendered);
                    }
                    // the run is over: release the busy flag FIRST, then
                    // pick up a coalesced request (it re-reads the state's
                    // newest config) or close the inline progress
                    mRendering.set(false);
                    if (mRenderPending.getAndSet(false)) {
                        scheduleRender();
                    } else {
                        hideRenderProgress();
                    }
                }));
    }

    /**
     * Run the re-render on a background thread: take the input copies
     * handed over by {@link #scheduleRender()} and run the pure
     * post-processing stage (no model involved). The engine never consumes
     * its inputs, the copies are recycled here on every path; the rendered
     * bitmap ownership moves to the caller (the Rx delivery shows it — or
     * recycles it when the run was superseded/disposed).
     */
    private Bitmap renderTask(SketchStyle style, SketchRenderParams params,
                              AtomicReference<Bitmap> mapHolder,
                              AtomicReference<Bitmap> sourceHolder) {
        Bitmap map = mapHolder.getAndSet(null);
        if (map == null) {
            // the dispose cleanup claimed the map copy first, the run is
            // dropped
            return null;
        }
        Bitmap source = sourceHolder.getAndSet(null);
        try {
            if (mIsDisposed) {
                // the page was disposed while this render was queued or
                // starting: drop the run (the finally below recycles the
                // copies; the disposed Rx chain never delivers the result
                // to the dead page)
                return null;
            }
            return mSketchEngine.render(map, style, params, source);
        } catch (Exception | OutOfMemoryError e) {
            if (e instanceof PipelineCancelledException) {
                // a cancel is a silent abort, never a render failure:
                // rethrow it unwrapped so the error consumer recognizes it
                throw (PipelineCancelledException) e;
            }
            // RxJava rethrows fatal throwables (e.g. OutOfMemoryError) instead of
            // delivering them to the error consumer, wrap it into a runtime exception
            // so it is handled as a render failure
            throw new RuntimeException(e.getMessage(), e);
        } finally {
            map.recycle();
            if (source != null) {
                source.recycle();
            }
        }
    }

    /**
     * Main-thread copy of the given bitmap for a background task (the
     * single-owner handoff discipline, see {@link #scheduleRender()}).
     *
     * @return the copy or null when the copy failed (a rare OOM, the
     * caller drops the run)
     */
    private Bitmap copyForTask(Bitmap bitmap) {
        if (bitmap == null) {
            return null;
        }
        try {
            return bitmap.copy(bitmap.getConfig(), false);
        } catch (Exception | OutOfMemoryError e) {
            mLogger.e(TAG, e.getMessage(), e);
            return null;
        }
    }

    /**
     * Recycle a per-run copy that was created but never handed to a task
     * (the drop path of a failed schedule)
     */
    private void recycleCopy(Bitmap copy) {
        if (copy != null) {
            copy.recycle();
        }
    }

    /**
     * Show the unobtrusive render progress (a no-op when the view is
     * already gone)
     */
    private void showRenderProgress() {
        if (mProgressRender != null) {
            mProgressRender.setVisibility(View.VISIBLE);
        }
    }

    /**
     * Hide the unobtrusive render progress (a no-op when the view is
     * already gone)
     */
    private void hideRenderProgress() {
        if (mProgressRender != null) {
            mProgressRender.setVisibility(View.GONE);
        }
    }

    // ------------------------------------------------------------------
    // style chips (code-built, the style editor tile pattern)
    // ------------------------------------------------------------------

    /**
     * Build the preset chips of the bottom style strip in code, one chip per
     * {@link SketchStyle#presets() preset} in the table order. NO download
     * badges: there is exactly one sketch model and it is gated at entry
     * (the photo filter precedent), every preset is renderable as soon as
     * the page opens.
     */
    private void buildStyleChips(Activity activity) {
        List<SketchStyle> presets = SketchStyle.presets();
        mStyleChips = new ArrayList<>(presets.size() + 1);
        int thumbSize = Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, STYLE_SWATCH_DIP,
                activity.getResources().getDisplayMetrics()));
        int chipMargin = activity.getResources()
                .getDimensionPixelSize(m.co.rh.id.a_jarwis.base.R.dimen.text_margin) / 2;
        // the leading "Original" pseudo-style chip (the untouched source
        // photo), the photo filter Original-tile precedent: FIRST in the
        // strip and in the chip list
        mStyleChips.add(buildStyleChip(activity, ORIGINAL_STYLE_KEY,
                R.string.sketch_style_original, R.drawable.thumb_sketch_original,
                thumbSize, chipMargin));
        for (SketchStyle preset : presets) {
            mStyleChips.add(buildStyleChip(activity, preset.getKey(),
                    styleLabelRes(preset.getKey()),
                    sketchThumbRes(preset.getKey()), thumbSize, chipMargin));
        }
    }

    private StyleChip buildStyleChip(Activity activity, String styleKey,
                                     int labelRes, int thumbRes,
                                     int thumbSize, int chipMargin) {
        FrameLayout chipRoot = new FrameLayout(activity);
        // runtime-resolved selection background: "?attr" references in drawable XML
        // are not reliably resolved when a StateListDrawable is inflated as a view
        // background and crash when unresolvable; resolve the theme color here instead
        StateListDrawable selectedBackground = new StateListDrawable();
        selectedBackground.addState(new int[]{android.R.attr.state_selected},
                new ColorDrawable(MaterialColors.getColor(chipRoot,
                        androidx.appcompat.R.attr.colorPrimary)));
        chipRoot.setBackground(selectedBackground);
        chipRoot.setClickable(true);
        chipRoot.setFocusable(true);
        int chipPadding = chipMargin / 2;
        chipRoot.setPadding(chipPadding, chipPadding, chipPadding, chipPadding);
        LinearLayout chipContent = new LinearLayout(activity);
        chipContent.setOrientation(LinearLayout.VERTICAL);
        chipContent.setGravity(Gravity.CENTER);
        // pre-generated preset preview thumbnail per preset (the landscape
        // sample detected once and rendered per preset offline via
        // SketchThumbnailGenerationTest); full-color result, no tint
        AppCompatImageView thumb = new AppCompatImageView(activity);
        thumb.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        thumb.setImageResource(thumbRes);
        chipContent.addView(thumb, new LinearLayout.LayoutParams(thumbSize, thumbSize));
        AppCompatTextView label = new AppCompatTextView(activity);
        label.setBackgroundResource(R.color.transparent_gray_700);
        label.setTextColor(ContextCompat.getColor(activity,
                m.co.rh.id.a_jarwis.base.R.color.white));
        label.setTextSize(14);
        label.setPadding(chipPadding, 0, chipPadding, 0);
        label.setText(labelRes);
        // explicit WRAP_CONTENT width: LinearLayout's generated default for
        // a vertical orientation is MATCH_PARENT, which pins the label to
        // the swatch width and truncates the preset name
        chipContent.addView(label, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        chipRoot.addView(chipContent, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        chipRoot.setContentDescription(activity.getString(labelRes));
        chipRoot.setOnClickListener(v -> selectStyle(styleKey));
        LinearLayout.LayoutParams rootParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rootParams.setMargins(chipMargin, 0, chipMargin, 0);
        mContainerStyleTiles.addView(chipRoot, rootParams);
        return new StyleChip(styleKey, chipRoot);
    }

    /**
     * @return the pre-generated effect thumbnail drawable of a preset
     * (thumb_sketch_&lt;key-without-prefix&gt;, the landscape sample
     * detected once and rendered per preset offline via
     * SketchThumbnailGenerationTest), resolved compile-time over the
     * fixed 40-preset table
     */
    private static int sketchThumbRes(String styleKey) {
        switch (styleKey) {
            case ORIGINAL_STYLE_KEY:
                return R.drawable.thumb_sketch_original;
            case "sketch_style_ink":
                return R.drawable.thumb_sketch_ink;
            case "sketch_style_fine_liner":
                return R.drawable.thumb_sketch_fine_liner;
            case "sketch_style_coloring_page":
                return R.drawable.thumb_sketch_coloring_page;
            case "sketch_style_marker":
                return R.drawable.thumb_sketch_marker;
            case "sketch_style_stamp":
                return R.drawable.thumb_sketch_stamp;
            case "sketch_style_photocopy":
                return R.drawable.thumb_sketch_photocopy;
            case "sketch_style_white_on_black":
                return R.drawable.thumb_sketch_white_on_black;
            case "sketch_style_double_outline":
                return R.drawable.thumb_sketch_double_outline;
            case "sketch_style_soft_pencil":
                return R.drawable.thumb_sketch_soft_pencil;
            case "sketch_style_hb_pencil":
                return R.drawable.thumb_sketch_hb_pencil;
            case "sketch_style_dark_pencil":
                return R.drawable.thumb_sketch_dark_pencil;
            case "sketch_style_charcoal":
                return R.drawable.thumb_sketch_charcoal;
            case "sketch_style_chalk":
                return R.drawable.thumb_sketch_chalk;
            case "sketch_style_graphite_shading":
                return R.drawable.thumb_sketch_graphite_shading;
            case "sketch_style_lead_smudge":
                return R.drawable.thumb_sketch_lead_smudge;
            case "sketch_style_blueprint":
                return R.drawable.thumb_sketch_blueprint;
            case "sketch_style_reverse_blueprint":
                return R.drawable.thumb_sketch_reverse_blueprint;
            case "sketch_style_conte_sanguine":
                return R.drawable.thumb_sketch_conte_sanguine;
            case "sketch_style_sepia_ink":
                return R.drawable.thumb_sketch_sepia_ink;
            case "sketch_style_terminal_green":
                return R.drawable.thumb_sketch_terminal_green;
            case "sketch_style_neon_cyan":
                return R.drawable.thumb_sketch_neon_cyan;
            case "sketch_style_purple_pencil":
                return R.drawable.thumb_sketch_purple_pencil;
            case "sketch_style_red_ink":
                return R.drawable.thumb_sketch_red_ink;
            case "sketch_style_crosshatch":
                return R.drawable.thumb_sketch_crosshatch;
            case "sketch_style_engraving":
                return R.drawable.thumb_sketch_engraving;
            case "sketch_style_halftone_dots":
                return R.drawable.thumb_sketch_halftone_dots;
            case "sketch_style_stipple":
                return R.drawable.thumb_sketch_stipple;
            case "sketch_style_canvas_grain":
                return R.drawable.thumb_sketch_canvas_grain;
            case "sketch_style_water_paper":
                return R.drawable.thumb_sketch_water_paper;
            case "sketch_style_colored_pencil":
                return R.drawable.thumb_sketch_colored_pencil;
            case "sketch_style_color_outline":
                return R.drawable.thumb_sketch_color_outline;
            case "sketch_style_comic_panel":
                return R.drawable.thumb_sketch_comic_panel;
            case "sketch_style_photo_overlay":
                return R.drawable.thumb_sketch_photo_overlay;
            case "sketch_style_faded_sketch":
                return R.drawable.thumb_sketch_faded_sketch;
            case "sketch_style_ink_royal_blue":
                return R.drawable.thumb_sketch_ink_royal_blue;
            case "sketch_style_ink_emerald":
                return R.drawable.thumb_sketch_ink_emerald;
            case "sketch_style_ink_amber":
                return R.drawable.thumb_sketch_ink_amber;
            case "sketch_style_ink_rose":
                return R.drawable.thumb_sketch_ink_rose;
            case "sketch_style_ink_slate":
                return R.drawable.thumb_sketch_ink_slate;
            case "sketch_style_ink_burgundy":
                return R.drawable.thumb_sketch_ink_burgundy;
            default:
                throw new IllegalArgumentException("Unknown sketch style: "
                        + styleKey);
        }
    }

    /**
     * Reflect the state's preset in the chips (selection highlight)
     */
    private void updateStyleChips(EditorState editorState) {
        if (mStyleChips == null) {
            return;
        }
        for (StyleChip styleChip : mStyleChips) {
            styleChip.mRoot.setSelected(styleChip.mStyleKey.equals(editorState.mStyleKey));
        }
    }

    /**
     * @return the string resource of a preset's localized display name,
     * resolved compile-time over the fixed 40-preset table
     */
    private static int styleLabelRes(String styleKey) {
        switch (styleKey) {
            case ORIGINAL_STYLE_KEY:
                return R.string.sketch_style_original;
            case "sketch_style_ink":
                return R.string.sketch_style_ink;
            case "sketch_style_fine_liner":
                return R.string.sketch_style_fine_liner;
            case "sketch_style_coloring_page":
                return R.string.sketch_style_coloring_page;
            case "sketch_style_marker":
                return R.string.sketch_style_marker;
            case "sketch_style_stamp":
                return R.string.sketch_style_stamp;
            case "sketch_style_photocopy":
                return R.string.sketch_style_photocopy;
            case "sketch_style_white_on_black":
                return R.string.sketch_style_white_on_black;
            case "sketch_style_double_outline":
                return R.string.sketch_style_double_outline;
            case "sketch_style_soft_pencil":
                return R.string.sketch_style_soft_pencil;
            case "sketch_style_hb_pencil":
                return R.string.sketch_style_hb_pencil;
            case "sketch_style_dark_pencil":
                return R.string.sketch_style_dark_pencil;
            case "sketch_style_charcoal":
                return R.string.sketch_style_charcoal;
            case "sketch_style_chalk":
                return R.string.sketch_style_chalk;
            case "sketch_style_graphite_shading":
                return R.string.sketch_style_graphite_shading;
            case "sketch_style_lead_smudge":
                return R.string.sketch_style_lead_smudge;
            case "sketch_style_blueprint":
                return R.string.sketch_style_blueprint;
            case "sketch_style_reverse_blueprint":
                return R.string.sketch_style_reverse_blueprint;
            case "sketch_style_conte_sanguine":
                return R.string.sketch_style_conte_sanguine;
            case "sketch_style_sepia_ink":
                return R.string.sketch_style_sepia_ink;
            case "sketch_style_terminal_green":
                return R.string.sketch_style_terminal_green;
            case "sketch_style_neon_cyan":
                return R.string.sketch_style_neon_cyan;
            case "sketch_style_purple_pencil":
                return R.string.sketch_style_purple_pencil;
            case "sketch_style_red_ink":
                return R.string.sketch_style_red_ink;
            case "sketch_style_crosshatch":
                return R.string.sketch_style_crosshatch;
            case "sketch_style_engraving":
                return R.string.sketch_style_engraving;
            case "sketch_style_halftone_dots":
                return R.string.sketch_style_halftone_dots;
            case "sketch_style_stipple":
                return R.string.sketch_style_stipple;
            case "sketch_style_canvas_grain":
                return R.string.sketch_style_canvas_grain;
            case "sketch_style_water_paper":
                return R.string.sketch_style_water_paper;
            case "sketch_style_colored_pencil":
                return R.string.sketch_style_colored_pencil;
            case "sketch_style_color_outline":
                return R.string.sketch_style_color_outline;
            case "sketch_style_comic_panel":
                return R.string.sketch_style_comic_panel;
            case "sketch_style_photo_overlay":
                return R.string.sketch_style_photo_overlay;
            case "sketch_style_faded_sketch":
                return R.string.sketch_style_faded_sketch;
            case "sketch_style_ink_royal_blue":
                return R.string.sketch_style_ink_royal_blue;
            case "sketch_style_ink_emerald":
                return R.string.sketch_style_ink_emerald;
            case "sketch_style_ink_amber":
                return R.string.sketch_style_ink_amber;
            case "sketch_style_ink_rose":
                return R.string.sketch_style_ink_rose;
            case "sketch_style_ink_slate":
                return R.string.sketch_style_ink_slate;
            case "sketch_style_ink_burgundy":
                return R.string.sketch_style_ink_burgundy;
            default:
                throw new IllegalArgumentException("Unknown sketch style: " + styleKey);
        }
    }

    // ------------------------------------------------------------------
    // edits (preset pick, sliders, invert toggle) + undo/redo
    // ------------------------------------------------------------------

    /**
     * @return the preset of the given key, the default preset as the
     * fallback (an unknown restored key can never crash the editor)
     */
    private static SketchStyle resolveStyle(String styleKey) {
        SketchStyle style = SketchStyle.forKey(styleKey);
        return style != null ? style : SketchStyle.defaultStyle();
    }

    /**
     * @return the effective threshold of the current state: the user
     * override when the slider was moved, else the preset default
     */
    private static int resolveThreshold(EditorState editorState, SketchStyle style) {
        return editorState.mThresholdOverride != null
                ? editorState.mThresholdOverride : style.getThreshold();
    }

    /**
     * @return the effective line weight of the current state: the user
     * override when the slider was moved, else the preset default
     */
    private static int resolveLineWeight(EditorState editorState, SketchStyle style) {
        return editorState.mLineWeightOverride != null
                ? editorState.mLineWeightOverride : style.getLineWeight();
    }

    /**
     * @return the effective invert of the current state: the user override
     * when the toggle was used, else the preset default
     */
    private static boolean resolveInvert(EditorState editorState, SketchStyle style) {
        return editorState.mInvertOverride != null
                ? editorState.mInvertOverride : style.isDefaultInvert();
    }

    /**
     * Select the given preset: the persisted style key changes and the
     * preview re-renders from the cached map (NO re-detect, a preset is a
     * parameter row)
     */
    private void selectStyle(String styleKey) {
        if (mProgressDialog.isWorking() || mIsUpdatingSketchControls) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null || styleKey.equals(editorState.mStyleKey)) {
            return;
        }
        pushUndoSnapshot(editorState);
        editorState.mStyleKey = styleKey;
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
        scheduleRender();
    }

    /**
     * Apply the given threshold override to the state and re-render the
     * preview from the cached map. Runs on EVERY slider change tick inside
     * a drag: the re-render coalescing folds the ticks into the running
     * pipeline (no undo push here — the PRIOR snapshot was captured at the
     * tracking start, see {@link #captureGestureSnapshot()})
     */
    private void changeThresholdOverride(int threshold) {
        if (mProgressDialog.isWorking() || mIsUpdatingSketchControls) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        SketchStyle style = resolveStyle(editorState.mStyleKey);
        if (resolveThreshold(editorState, style) == threshold) {
            return;
        }
        editorState.mThresholdOverride = threshold;
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        scheduleRender();
    }

    /**
     * Apply the given line weight override to the state and re-render the
     * preview from the cached map, the slider sibling of
     * {@link #changeThresholdOverride(int)}
     */
    private void changeLineWeightOverride(int lineWeight) {
        if (mProgressDialog.isWorking() || mIsUpdatingSketchControls) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        SketchStyle style = resolveStyle(editorState.mStyleKey);
        if (resolveLineWeight(editorState, style) == lineWeight) {
            return;
        }
        editorState.mLineWeightOverride = lineWeight;
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        scheduleRender();
    }

    /**
     * Toggle the invert override of the current state and re-render the
     * preview from the cached map. The checkable button auto-toggles its
     * visual on the click BEFORE this handler runs, so a guarded return
     * must revert the visual to stay in sync with the state
     */
    private void changeInvertOverride() {
        EditorState editorState = mEditorState.getValue();
        if (mProgressDialog.isWorking() || mIsUpdatingSketchControls
                || editorState == null) {
            syncInvertVisual(editorState);
            return;
        }
        SketchStyle style = resolveStyle(editorState.mStyleKey);
        boolean newValue = mButtonInvert != null && mButtonInvert.isChecked();
        if (newValue == resolveInvert(editorState, style)) {
            return;
        }
        pushUndoSnapshot(editorState);
        editorState.mInvertOverride = newValue;
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
        scheduleRender();
    }

    /**
     * Reflect the effective invert of the given state on the checkable
     * button (the guard-path revert, see {@link #changeInvertOverride()})
     */
    private void syncInvertVisual(EditorState editorState) {
        if (mButtonInvert == null) {
            return;
        }
        if (editorState == null) {
            mButtonInvert.setChecked(false);
            return;
        }
        mButtonInvert.setChecked(resolveInvert(editorState,
                resolveStyle(editorState.mStyleKey)));
    }

    /**
     * Capture the PRIOR state snapshot at a slider tracking start (ONE undo
     * entry per drag gesture, no matter how many change ticks fire inside
     * it), cleared at the tracking stop by
     * {@link #commitGestureSnapshot()}
     */
    private void captureGestureSnapshot() {
        EditorState editorState = mEditorState.getValue();
        mGestureSnapshot = editorState == null
                ? null : captureSnapshot(editorState);
    }

    /**
     * Commit the gesture's undo entry at a slider tracking stop: the drag
     * pushed ONE entry (the pre-gesture snapshot captured at the tracking
     * start) when the state actually changed, else the capture is silently
     * discarded (a tap back onto the same value must not pollute the undo
     * stack)
     */
    private void commitGestureSnapshot() {
        Snapshot preGesture = mGestureSnapshot;
        mGestureSnapshot = null;
        EditorState editorState = mEditorState.getValue();
        if (preGesture == null || editorState == null) {
            return;
        }
        if (isSnapshotEqual(preGesture, editorState)) {
            // the gesture ended on the value it started with, nothing was
            // edited
            return;
        }
        editorState.mUndoRedoStacks.pushUndo(preGesture);
        editorState.mUndoRedoStacks.clearRedo();
        updateUndoRedoControls();
    }

    /**
     * @return a value snapshot of the current persisted edit
     */
    private static Snapshot captureSnapshot(EditorState editorState) {
        return new Snapshot(editorState.mStyleKey, editorState.mThresholdOverride,
                editorState.mLineWeightOverride, editorState.mInvertOverride);
    }

    /**
     * @return true when the given snapshot carries the same values as the
     * current state (the gesture no-op check)
     */
    private static boolean isSnapshotEqual(Snapshot snapshot, EditorState editorState) {
        return valuesEqual(snapshot.mStyleKey, editorState.mStyleKey)
                && valuesEqual(snapshot.mThresholdOverride, editorState.mThresholdOverride)
                && valuesEqual(snapshot.mLineWeightOverride, editorState.mLineWeightOverride)
                && valuesEqual(snapshot.mInvertOverride, editorState.mInvertOverride);
    }

    private static boolean valuesEqual(Object a, Object b) {
        return a == null ? b == null : a.equals(b);
    }

    /**
     * @return true when the given style key is the leading "Original"
     * pseudo-style (the untouched source photo, no edge-map render)
     */
    private static boolean isOriginalStyle(String styleKey) {
        return ORIGINAL_STYLE_KEY.equals(styleKey);
    }

    /**
     * Push the PRIOR state snapshot onto the undo stack and clear the redo
     * branch (a newly committed edit invalidates it). Must run BEFORE the
     * edit mutates the state (the discrete edits: preset pick, invert
     * toggle; the slider gestures capture instead, see
     * {@link #captureGestureSnapshot()})
     */
    private void pushUndoSnapshot(EditorState editorState) {
        editorState.mUndoRedoStacks.pushUndo(captureSnapshot(editorState));
        editorState.mUndoRedoStacks.clearRedo();
    }

    /**
     * Undo the newest sketch edit: pop the prior parameter snapshot and
     * restore it. The restore runs through the editor state emission (the
     * controls re-reflect the restored state) plus the existing re-render
     * path (no engine call outside it, and NO re-detect — the cached map
     * survives undo/redo untouched)
     */
    private void undoImageEdit() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        popAndRestoreSnapshot(editorState, true);
    }

    /**
     * Redo the newest undone sketch edit, the exact mirror of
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
        popAndRestoreSnapshot(editorState, false);
    }

    /**
     * Pop the newest undo/redo parameter snapshot and restore it: the
     * displaced state is captured FIRST and pushed to the opposite stack
     * (so the redo/undo of this revert pops symmetrically), then the popped
     * snapshot is installed into the state (its values are immutable boxed
     * types and strings, the popped entry owns them alone after the pop)
     * and the existing re-render path rebuilds the preview.
     *
     * @param undo true to pop the undo stack, false to pop the redo stack
     */
    private void popAndRestoreSnapshot(EditorState editorState, boolean undo) {
        UndoRedoStacks<Snapshot> stacks = editorState.mUndoRedoStacks;
        Snapshot popped = undo ? stacks.popUndo() : stacks.popRedo();
        if (popped == null) {
            return;
        }
        Snapshot displaced = captureSnapshot(editorState);
        if (undo) {
            stacks.pushRedo(displaced);
        } else {
            stacks.pushUndo(displaced);
        }
        installSnapshot(editorState, popped);
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
        scheduleRender();
    }

    /**
     * Install the values of the given snapshot into the live state (the
     * restore step of the undo/redo pop)
     */
    private static void installSnapshot(EditorState editorState, Snapshot snapshot) {
        editorState.mStyleKey = snapshot.mStyleKey;
        editorState.mThresholdOverride = snapshot.mThresholdOverride;
        editorState.mLineWeightOverride = snapshot.mLineWeightOverride;
        editorState.mInvertOverride = snapshot.mInvertOverride;
    }

    /**
     * Reflect the undo/redo stacks in the buttons, disabled while a
     * pipeline runs behind the busy-guard (a re-render never runs behind
     * it, the single-flight coalescing folds an undo's re-render into the
     * running one)
     */
    private void updateUndoRedoControls() {
        if (mButtonUndo == null || mButtonRedo == null) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        UndoRedoStacks<Snapshot> stacks =
                editorState == null ? null : editorState.mUndoRedoStacks;
        boolean working = mProgressDialog != null && mProgressDialog.isWorking();
        mButtonUndo.setEnabled(stacks != null && stacks.canUndo() && !working);
        mButtonRedo.setEnabled(stacks != null && stacks.canRedo() && !working);
    }

    /**
     * Reflect the state in the style chips, both sliders and the invert
     * toggle, the programmatic updates must not feed back into the change
     * handlers
     */
    private void updateSketchControls(EditorState editorState) {
        if (mSliderThreshold == null) {
            return;
        }
        SketchStyle style = resolveStyle(editorState.mStyleKey);
        mIsUpdatingSketchControls = true;
        try {
            mSliderThreshold.setValue(resolveThreshold(editorState, style));
            mSliderLineWeight.setValue(resolveLineWeight(editorState, style));
            mButtonInvert.setChecked(resolveInvert(editorState, style));
        } finally {
            mIsUpdatingSketchControls = false;
        }
        updateStyleChips(editorState);
    }

    // ------------------------------------------------------------------
    // back / display / share plumbing
    // ------------------------------------------------------------------

    private NavBackPressResult handleBack() {
        if (mProgressDialog.isWorking()) {
            // a load/detect/save/share is running, the back press is ignored
            return NavBackPressResult.noPop();
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState != null && editorState.mHasUnsavedChanges) {
            Activity activity = mNavigator.getActivity();
            new AlertDialog.Builder(activity)
                    .setTitle(R.string.title_discard_changes)
                    .setMessage(R.string.msg_discard_sketch_changes)
                    .setPositiveButton(android.R.string.ok, (dialog, which) -> mNavigator.pop())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return NavBackPressResult.noPop();
        }
        return NavBackPressResult.pop();
    }

    /**
     * Swap the bitmap currently shown on the image view: the replaced
     * sketch render is recycled (the compare display may still show it, the
     * compare is closed before the recycle), the unedited preview source is
     * NEVER recycled through this path (it stays the compare source and the
     * source-photo input of the render pipeline).
     */
    private void setDisplayBitmap(Bitmap display) {
        if (mDisplayBitmap != null && mDisplayBitmap != display
                && mDisplayBitmap != mPreviewSource) {
            if (mZoomPanController != null) {
                // the replaced display may be the compare display source,
                // close the compare before recycling it
                mZoomPanController.endCompare();
            }
            mDisplayBitmap.recycle();
        }
        mDisplayBitmap = display;
    }

    /**
     * Swap the bitmap shown on the image view.
     * Runs on the main thread, the bitmap lifetime is never shared with the
     * background threads.
     */
    private void showResult(Bitmap result) {
        if (mZoomPanController != null) {
            // the controller owns the display swap (fit/zoom matrix), a
            // same-size re-render keeps the zoom state (every preview
            // render outputs the cached map's dimensions, so the zoom
            // survives)
            mZoomPanController.onNewBitmap(result);
        }
    }

    /**
     * Cancel click handler of a CHECKPOINT-LESS pipeline dialog (the load,
     * the detect, the save and the share have no engine checkpoint, the
     * re-render deliberately runs without this dialog): dispose the
     * pipeline, hide the dialog and restore the controls
     */
    private void onPipelineCancelRequested(String rxKey) {
        mRxDisposer.dispose(rxKey);
        mProgressDialog.hide();
        updateUndoRedoControls();
    }

    // ------------------------------------------------------------------
    // save pipeline
    // ------------------------------------------------------------------

    /**
     * Save the sketched image to the gallery: the render runs at the output
     * dimensions straight from the CACHED map (the map is reused, NO
     * re-detect runs on save) and the full-resolution source is decoded
     * ONLY when the selected preset needs it
     * ({@link SketchStyle#usesSource()}). The result is inserted as PNG
     * (lossless, the sketch is a line artwork).
     */
    private void saveImage() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null || editorState.mSourceUri == null) {
            return;
        }
        // the Original pseudo-style saves the untouched source photo — no
        // edge map and no render, so the just-in-time re-detect gate below
        // is skipped for it
        boolean isOriginal = isOriginalStyle(editorState.mStyleKey);
        if (mEdgeMap == null && !isOriginal) {
            // the cached map is gone (a cancelled detection): just-in-time
            // re-detect first (the lens blur preparation precedent), the
            // save is retried once the detection completed
            startDetect();
            return;
        }
        Activity activity = mNavigator.getActivity();
        // the save is a checkpoint-less render + insert pipeline, the
        // dialog cancel DISPOSES it (the in-flight task's delivery is cut)
        mProgressDialog.show(false, 0, activity.getString(R.string.saving_progress, 1, 1),
                () -> onPipelineCancelRequested("saveImage"));
        // snapshot of the config, the task works on its own copy (a preset
        // or slider change during the save stays in the current config, the
        // saved image is exactly this snapshot)
        SketchStyle style = resolveStyle(editorState.mStyleKey);
        Snapshot snapshot = captureSnapshot(editorState);
        // single-owner handoff of a main-thread map copy, the same dispose
        // race discipline as the preview renders (see scheduleRender); NO
        // map copy for the Original pseudo-style (no render reads it)
        Bitmap mapCopy = isOriginal ? null : copyForTask(mEdgeMap);
        if (mapCopy == null && !isOriginal) {
            mProgressDialog.hide();
            updateUndoRedoControls();
            return;
        }
        AtomicReference<Bitmap> mapHolder = new AtomicReference<>(mapCopy);
        mRxDisposer.add("saveImage", Single.fromCallable(() ->
                        saveTask(editorState.mSourceUri, style, snapshot, mapHolder,
                                isOriginal))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((saved, throwable) -> {
                    mProgressDialog.hide();
                    updateUndoRedoControls();
                    if (throwable != null) {
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        return;
                    }
                    if (saved) {
                        editorState.mHasUnsavedChanges = false;
                        mEditorState.onNext(editorState);
                        showSaveSummary(activity);
                    } else {
                        mLogger.e(TAG, activity.getString(R.string.failed_to_save_,
                                activity.getString(R.string.title_sketch)));
                    }
                }));
    }

    /**
     * Render the sketched image at the output dimensions from the cached
     * map and insert the result into the gallery (PNG). Runs on a
     * background thread. The cached map copy, the decoded source (only for
     * the presets that need one) and the rendered result are recycled here
     * on every path (the engine never consumes its inputs). The Original
     * pseudo-style ({@code isOriginal}) skips the render entirely: the
     * output IS the decoded source photo (the same ≤ 4096 decode path the
     * source-combining presets use), inserted as PNG.
     */
    @SuppressLint("MissingPermission")
    private boolean saveTask(String sourceUri, SketchStyle style,
                             Snapshot snapshot, AtomicReference<Bitmap> mapHolder,
                             boolean isOriginal) {
        Bitmap map = isOriginal ? null : mapHolder.getAndSet(null);
        if (map == null && !isOriginal) {
            // the dispose cleanup claimed the map copy first (the page was
            // disposed before this task could take it), the run is dropped
            return false;
        }
        Bitmap source = null;
        Bitmap result = null;
        try {
            if (mIsDisposed) {
                return false;
            }
            Uri uri = Uri.parse(sourceUri);
            if (isOriginal) {
                // the Original pseudo-style: the saved image IS the source
                // photo (the ≤ 4096 full decode of the source-combining
                // presets), inserted as PNG
                result = mImageHelper.decodeFullBitmap(uri);
            } else {
                SketchRenderParams params = buildSaveParams(style, snapshot, uri);
                if (style.usesSource()) {
                    // only the source-combining presets read the original photo,
                    // the map-only presets render without any decode
                    source = mImageHelper.decodeFullBitmap(uri);
                }
                result = mSketchEngine.render(map, style, params, source);
            }
            String title = "sketch_" + styleToken(style.getKey()) + "_"
                    + System.currentTimeMillis();
            return mMediaHelper.insertImage(result, title, title,
                    Bitmap.CompressFormat.PNG) != null;
        } catch (Exception | OutOfMemoryError e) {
            mLogger.e(TAG, e.getMessage(), e);
            return false;
        } finally {
            if (result != null) {
                result.recycle();
            }
            if (source != null) {
                source.recycle();
            }
            if (map != null) {
                map.recycle();
            }
        }
    }

    /**
     * Build the render params of a save/share run: the snapshotted
     * overrides plus the output dimensions of the source image (EXIF
     * orientation applied), proportionally capped to the renderer's
     * validated ceiling
     */
    private SketchRenderParams buildSaveParams(SketchStyle style, Snapshot snapshot,
                                               Uri uri) throws IOException {
        int[] dimensions = mImageHelper.decodeImageDimension(uri);
        int width = dimensions[0];
        int height = dimensions[1];
        int maxSide = Math.max(width, height);
        if (maxSide > SketchRenderParams.MAX_OUTPUT_DIM) {
            float scale = SketchRenderParams.MAX_OUTPUT_DIM / (float) maxSide;
            width = Math.max(SketchRenderParams.MIN_OUTPUT_DIM,
                    Math.round(width * scale));
            height = Math.max(SketchRenderParams.MIN_OUTPUT_DIM,
                    Math.round(height * scale));
        }
        return new SketchRenderParams(snapshot.mThresholdOverride,
                snapshot.mLineWeightOverride, snapshot.mInvertOverride,
                width, height);
    }

    /**
     * @return the saved/shared file title token of a style key, the
     * {@code sketch_style_} prefix stripped; the Original pseudo-style
     * yields {@code original}
     */
    private static String styleToken(String styleKey) {
        if (isOriginalStyle(styleKey)) {
            return ORIGINAL_STYLE_KEY;
        }
        if (styleKey != null && styleKey.startsWith(STYLE_KEY_PREFIX)) {
            return styleKey.substring(STYLE_KEY_PREFIX.length());
        }
        return "unknown";
    }

    private void showSaveSummary(Activity activity) {
        StringBuilder message = new StringBuilder();
        message.append(activity.getString(R.string.saved_summary, 1, 1));
        message.append("\n").append(activity.getString(R.string.metadata_removed));
        new AlertDialog.Builder(activity)
                .setTitle(R.string.title_save_result)
                .setMessage(message.toString())
                .setPositiveButton(android.R.string.ok, (dialog, which) -> mNavigator.pop())
                .setCancelable(false)
                .show();
    }

    // ------------------------------------------------------------------
    // share pipeline
    // ------------------------------------------------------------------

    /**
     * Share the sketched image: the render runs at the output dimensions
     * from the CACHED map (the save discipline, NO re-detect) and the
     * result is written to a temp PNG file to be shared.
     */
    private void shareImage() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        EditorState editorState = mEditorState.getValue();
        if (editorState == null || editorState.mSourceUri == null) {
            return;
        }
        // the Original pseudo-style shares the untouched source photo — no
        // edge map and no render, so the just-in-time re-detect gate below
        // is skipped for it (the saveImage sibling)
        boolean isOriginal = isOriginalStyle(editorState.mStyleKey);
        if (mEdgeMap == null && !isOriginal) {
            // the cached map is gone: just-in-time re-detect first (see
            // saveImage), the share is retried once the detection completed
            startDetect();
            return;
        }
        mProgressDialog.show(false, 0, activity.getString(R.string.preparing_share),
                () -> onPipelineCancelRequested("shareImage"));
        // snapshot of the config, the task works on its own copy (see saveImage)
        SketchStyle style = resolveStyle(editorState.mStyleKey);
        Snapshot snapshot = captureSnapshot(editorState);
        Bitmap mapCopy = isOriginal ? null : copyForTask(mEdgeMap);
        if (mapCopy == null && !isOriginal) {
            mProgressDialog.hide();
            updateUndoRedoControls();
            return;
        }
        AtomicReference<Bitmap> mapHolder = new AtomicReference<>(mapCopy);
        mRxDisposer.add("shareImage", Single.fromCallable(() ->
                        buildShareFile(editorState.mSourceUri, style, snapshot,
                                mapHolder, isOriginal))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((file, throwable) -> {
                    mProgressDialog.hide();
                    updateUndoRedoControls();
                    if (throwable != null) {
                        if (throwable instanceof PipelineCancelledException) {
                            // a cancel is a silent abort, never a share
                            // failure
                            return;
                        }
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        mLogger.i(TAG, activity.getString(R.string.share_failed));
                    } else {
                        // a previous share file is deleted before the new one
                        // replaces it (the page holds only the latest file)
                        if (mLastShareFile != null) {
                            mLastShareFile.delete();
                        }
                        mLastShareFile = file;
                        UiUtils.shareFile(activity, file,
                                activity.getString(R.string.share), "image/png");
                    }
                }));
    }

    /**
     * Render the sketched image at the output dimensions from the cached
     * map and write it to a temp PNG file to be shared. Runs on a
     * background thread. The cached map copy, the decoded source (only for
     * the presets that need one) and the rendered result are recycled here
     * on every path (the engine never consumes its inputs). The Original
     * pseudo-style ({@code isOriginal}) skips the render entirely: the
     * shared image IS the decoded source photo (the ≤ 4096 decode path the
     * source-combining presets use).
     */
    private File buildShareFile(String sourceUri, SketchStyle style,
                                Snapshot snapshot, AtomicReference<Bitmap> mapHolder,
                                boolean isOriginal) {
        Bitmap map = isOriginal ? null : mapHolder.getAndSet(null);
        if (map == null && !isOriginal) {
            // the dispose cleanup claimed the map copy first (the run is
            // dropped as a silent abort (the disposed Rx chain never
            // delivers anything to the dead page anyway)
            throw new PipelineCancelledException("Sketch share dropped");
        }
        Bitmap source = null;
        Bitmap result = null;
        try {
            if (mIsDisposed) {
                throw new PipelineCancelledException("Sketch share cancelled");
            }
            Uri uri = Uri.parse(sourceUri);
            if (isOriginal) {
                // the Original pseudo-style: the shared image IS the source
                // photo (the ≤ 4096 full decode of the source-combining
                // presets)
                result = mImageHelper.decodeFullBitmap(uri);
            } else {
                SketchRenderParams params = buildSaveParams(style, snapshot, uri);
                if (style.usesSource()) {
                    source = mImageHelper.decodeFullBitmap(uri);
                }
                result = mSketchEngine.render(map, style, params, source);
            }
            return mImageHelper.createImageTempFile(
                    SHARE_FILE_PREFIX + System.currentTimeMillis() + ".png",
                    result, Bitmap.CompressFormat.PNG,
                    mSettingsSharedPreferences.getSaveQuality());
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
        } finally {
            if (result != null) {
                result.recycle();
            }
            if (source != null) {
                source.recycle();
            }
            if (map != null) {
                map.recycle();
            }
        }
    }
}
