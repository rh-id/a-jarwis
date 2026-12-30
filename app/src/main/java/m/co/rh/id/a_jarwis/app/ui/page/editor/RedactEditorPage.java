package m.co.rh.id.a_jarwis.app.ui.page.editor;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.AppCompatImageView;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButtonToggleGroup;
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
import m.co.rh.id.a_jarwis.app.ui.component.BrushOverlayView;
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
import m.co.rh.id.a_jarwis.ml_engine.model.CensorConfig;
import m.co.rh.id.a_jarwis.ml_engine.model.EditorStroke;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.MagicEraserEngine;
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
 * Interactive manual redact editor (issue #30): the user paints brush
 * strokes over an image region and the painted mask is censored with the
 * configured {@link CensorConfig} style — SOLID (default), PIXELATE or
 * BLUR — at the preview resolution while editing and at the full resolution
 * on save/share. Pure OpenCV ({@link MagicEraserEngine#censorStrokes}), no
 * ML model is involved or downloaded: the censoring is NOT committed into
 * the preview base, every stroke/style/strength change recomposites ALL
 * strokes over the kept uncensored preview (apply-to-all precedent of the
 * per-image config editors) and the hold-to-compare peek shows the true
 * uncensored original.
 * <p>
 * The translucent committed-stroke capsules only draw while a stroke is
 * being painted: a censored composite IS the mark, so whenever it is
 * displayed the committed strokes stay hidden and only the in-progress
 * stroke draws while the finger is down (see
 * {@link #updateStrokeOverlayVisibility(EditorState)}).
 * <p>
 * The page structure mirrors {@link MagicEraserEditorPage} minus all
 * SAM/LaMa detect/erase machinery: there is no mask overlay view, no
 * detect/erase step and no debounced auto-detect — the strokes ARE the
 * persisted edit, so unlike the magic eraser there is no stroke cap (the
 * strokes are a tiny serializable ArrayList, dropping any stroke would
 * silently un-censor the marked region).
 * <p>
 * Unlike the magic eraser, the censoring never mutates the preview base:
 * the base is recomposited on every change and re-decoded + re-censored at
 * the full resolution on save/share, so the editor never diverges from the
 * persisted result by construction.
 */
public class RedactEditorPage extends StatefulView<Activity> implements RequireComponent<Provider>, NavOnBackPressed<Activity>, View.OnClickListener, ZoomPanController.CompareHost {

    private static final String TAG = "RedactEditorPage";

    /**
     * Max dimension (longest side) of the decoded preview bitmap shown on the editor
     */
    private static final int PREVIEW_MAX_DIM = 1280;
    /**
     * File name prefix of the temp file created for sharing an edited image
     */
    private static final String SHARE_FILE_PREFIX = "redact_share_";
    /**
     * File name prefix of the private cache copy of a picked image, created
     * up-front BEFORE the first stroke can be committed because content uri
     * grants are ephemeral and do not survive a process restart — a process
     * death right after painting must still be able to restore (and
     * re-censor) from the cached file
     */
    private static final String EDITOR_SOURCE_PREFIX = "redact_editor_source_";

    /**
     * Serializable editor state of this page,
     * only holds serializable fields (strings, boxed types),
     * so it survives the navigator snapshot, never hold Uri/Bitmap here
     */
    private static class EditorState implements Serializable {
        private static final long serialVersionUID = 1L;

        /**
         * The picked image uri, replaced with the private cache FILE uri
         * before the first stroke can be committed (see
         * {@link #loadPreview(EditorState)})
         */
        private String mSourceUri;
        /**
         * The committed strokes of this edit, the persisted censor marking
         * (no cap: dropping any stroke would silently un-censor its region)
         */
        private ArrayList<EditorStroke> mStrokes;
        /**
         * Strokes undone and available for redo; only the redo half of
         * {@link UndoRedoStacks} is used here — the live {@link #mStrokes}
         * list is the undo stack. Cleared when a new stroke is drawn and
         * on reset (a newly committed edit invalidates the redo branch)
         */
        private UndoRedoStacks<EditorStroke> mRedoneStrokes =
                new UndoRedoStacks<>();
        /**
         * The censor style and strength, applied to ALL strokes (issue #26
         * apply-to-all precedent)
         */
        private CensorConfig mCensorConfig;
        private int mBrushSize;
        private boolean mHasUnsavedChanges;

        private void readObject(ObjectInputStream in) throws IOException,
                ClassNotFoundException {
            in.defaultReadObject();
            if (mRedoneStrokes == null) {
                // a snapshot saved before the stroke redo existed (Java
                // deserialization does not run the field initializer)
                mRedoneStrokes = new UndoRedoStacks<>();
            }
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
    private transient MagicEraserEngine mMagicEraserEngine;
    private transient FileHelper mFileHelper;
    private transient ImageHelper mImageHelper;
    private transient MediaHelper mMediaHelper;
    private transient SettingsSharedPreferences mSettingsSharedPreferences;

    // view
    private transient AppCompatImageView mImageView;
    private transient BrushOverlayView mBrushOverlayView;
    /**
     * Pinch-zoom/pan/double-tap/hold-to-compare controller of the preview
     * image view, transient only (never part of the navigator snapshot).
     * The brush overlay consumes the single-finger touches (drawing), so
     * the controller only receives the two-finger streams the overlay
     * forwards and the hold-to-compare is detected by the overlay itself
     */
    private transient ZoomPanController mZoomPanController;
    private transient Slider mSliderBrushSize;
    private transient MaterialButtonToggleGroup mToggleCensorStyle;
    private transient Slider mSliderCensorStrength;
    private transient View mButtonUndo;
    private transient View mButtonRedo;
    private transient View mButtonReset;
    /**
     * Busy-guard progress dialog of the load/save/share pipelines (see
     * {@link EditorProgressDialog}). The recomposite deliberately runs
     * WITHOUT it (an OpenCV blur/pixelate on the preview is fast), its
     * single-flight discipline is the Rx unique key alone
     */
    private transient EditorProgressDialog mProgressDialog;

    // runtime
    /**
     * The UNCENSORED preview bitmap: kept untouched for the whole session
     * (censorStrokes copies internally and never mutates its input), it is
     * the recomposite base of every run and the hold-to-compare source
     */
    private transient Bitmap mPreviewBase;
    /**
     * The bitmap currently shown on mImageView: the uncensored preview
     * while nothing is painted, else the latest censored composite. The
     * base is never displayed through this field's recycle path (see
     * {@link #setDisplayBitmap(Bitmap)})
     */
    private transient Bitmap mDisplayBitmap;
    private transient File mLastShareFile;
    /**
     * Private cache copies of the picked image created by this session,
     * never serialized. Deleted on dispose, a process death leaves them in
     * place so the restored snapshot can still read them (stale leftovers are
     * purged by age in a later session). A synchronized list: the load task
     * registers its copy from the executor thread while the main thread can
     * add/dispose concurrently
     */
    private transient List<File> mSessionSourceFiles;
    /**
     * Guard flag while the censor controls reflect the state programmatically,
     * so the update does not feed back into the change handlers
     */
    private transient boolean mIsUpdatingCensorControls;
    /**
     * Set as the very first step of {@link #dispose(Activity)}: the load
     * task checks it under the mSessionSourceFiles monitor before registering
     * its source copy, so a copy created while the page is being disposed is
     * deleted by the task itself instead of being stranded in the
     * already-cleared session list
     */
    private transient volatile boolean mIsDisposed;

    public RedactEditorPage() {
        mEditorState = new SerialBehaviorSubject<>();
        mSessionSourceFiles = Collections.synchronizedList(new ArrayList<>());
    }

    @Override
    public void provideComponent(Provider provider) {
        mSvProvider = provider.get(IStatefulViewProvider.class);
        mLogger = mSvProvider.get(ILogger.class);
        mExecutorService = mSvProvider.get(ExecutorService.class);
        mRxDisposer = mSvProvider.get(RxDisposer.class);
        mMagicEraserEngine = mSvProvider.get(MagicEraserEngine.class);
        mFileHelper = mSvProvider.get(FileHelper.class);
        mImageHelper = mSvProvider.get(ImageHelper.class);
        mMediaHelper = mSvProvider.get(MediaHelper.class);
        mSettingsSharedPreferences = mSvProvider.get(SettingsSharedPreferences.class);
        // session-level source copy list (not persisted), re-initialized here
        // because Java deserialization does not run the constructor
        mSessionSourceFiles = Collections.synchronizedList(new ArrayList<>());
    }

    @Override
    protected View createView(Activity activity, ViewGroup container) {
        View rootView = activity.getLayoutInflater().inflate(R.layout.page_redact_editor, container, false);
        // the busy-guard progress dialog component is created before the
        // first pipeline can start (the preview load below shows it)
        mProgressDialog = new EditorProgressDialog(activity, R.string.title_redact);
        MaterialToolbar toolbar = rootView.findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> {
            NavBackPressResult result = handleBack();
            if (result != null && result.shouldPop()) {
                mNavigator.pop();
            }
        });
        mImageView = rootView.findViewById(R.id.imageView);
        mBrushOverlayView = rootView.findViewById(R.id.brush_overlay);
        mBrushOverlayView.setOnStrokeCommittedListener(this::onStrokeCommitted);
        // pinch-zoom/pan navigation: the brush overlay is the topmost touch
        // target and consumes the single-finger drawing, so the controller
        // only receives the two-finger streams the overlay forwards
        // (two fingers navigate, one finger draws) and the hold-to-compare
        // long-press is detected by the overlay itself
        mZoomPanController = new ZoomPanController(mImageView);
        mZoomPanController.setCompareHost(this);
        mZoomPanController.setOnMatrixChangeListener(matrix -> syncOverlayMatrix());
        mBrushOverlayView.setOnNavigationForwardListener(
                event -> mZoomPanController.onTouch(event));
        mBrushOverlayView.setOnCompareHoldListener(
                new BrushOverlayView.OnCompareHoldListener() {
                    @Override
                    public void onCompareHoldStart() {
                        onCompareHoldStarted();
                    }

                    @Override
                    public void onCompareHoldEnd() {
                        onCompareEnd();
                    }
                });
        mImageView.setContentDescription(activity.getString(R.string.editor_hold_to_compare));
        // the overlay maps the touches through the image view matrix, resync
        // it whenever the image view lays out (initial layout, size changes)
        mImageView.addOnLayoutChangeListener((v, left, top, right, bottom,
                                              oldLeft, oldTop, oldRight, oldBottom) ->
                mImageView.post(this::syncOverlayMatrix));
        mSliderBrushSize = rootView.findViewById(R.id.slider_brush_size);
        mSliderBrushSize.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override
            public void onStartTrackingTouch(Slider slider) {
                // nothing to track, the size is applied on stop tracking so
                // the strokes drawn meanwhile use the last committed size
            }

            @Override
            public void onStopTrackingTouch(Slider slider) {
                changeBrushSize(Math.round(slider.getValue()));
            }
        });
        mToggleCensorStyle = rootView.findViewById(R.id.toggle_censor_style);
        mToggleCensorStyle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (!isChecked) {
                // only the newly checked button selects the style
                return;
            }
            if (checkedId == R.id.button_style_solid) {
                changeCensorStyle(CensorConfig.STYLE_SOLID);
            } else if (checkedId == R.id.button_style_pixelate) {
                changeCensorStyle(CensorConfig.STYLE_PIXELATE);
            } else if (checkedId == R.id.button_style_blur) {
                changeCensorStyle(CensorConfig.STYLE_BLUR);
            }
        });
        mSliderCensorStrength = rootView.findViewById(R.id.slider_censor_strength);
        mSliderCensorStrength.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override
            public void onStartTrackingTouch(Slider slider) {
                // nothing to track, the strength is applied on stop tracking
                // so the recomposite runs once per adjustment
            }

            @Override
            public void onStopTrackingTouch(Slider slider) {
                changeCensorStrength(Math.round(slider.getValue()));
            }
        });
        mButtonUndo = rootView.findViewById(R.id.button_undo);
        mButtonUndo.setOnClickListener(this);
        mButtonRedo = rootView.findViewById(R.id.button_redo);
        mButtonRedo.setOnClickListener(this);
        mButtonReset = rootView.findViewById(R.id.button_reset);
        mButtonReset.setOnClickListener(this);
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
        // private cache file path after a restore) — a restore with strokes
        // recomposites automatically once the preview is loaded
        loadPreview(editorState);
        // the controls reflect the restored state directly, the state emission
        // (which normally syncs them) only runs on a state change
        updateCensorControls(editorState);
        updateActionControls(editorState);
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
        // registerSessionSourceFile), so nothing created from here on can
        // outlive the session cleanup below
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
        if (mDisplayBitmap != null) {
            // the display is either the base itself (owned by mPreviewBase
            // below) or a censored composite owned only by this field; the
            // censor pipeline never touches these bitmaps off-thread (it
            // works on per-run copies, see scheduleRecomposite)
            if (mDisplayBitmap != mPreviewBase) {
                mDisplayBitmap.recycle();
            }
            mDisplayBitmap = null;
        }
        if (mPreviewBase != null) {
            mPreviewBase.recycle();
            mPreviewBase = null;
        }
        if (mLastShareFile != null) {
            mLastShareFile.delete();
            mLastShareFile = null;
        }
        if (mSessionSourceFiles != null) {
            // best effort deletion of the source copies owned by this session,
            // nothing reads them once the editor page is popped. The list is kept
            // (cleared only) so a straggling emission can never NPE
            synchronized (mSessionSourceFiles) {
                for (File sourceFile : mSessionSourceFiles) {
                    sourceFile.delete();
                }
                mSessionSourceFiles.clear();
            }
        }
        mImageView = null;
        mBrushOverlayView = null;
        mSliderBrushSize = null;
        mToggleCensorStyle = null;
        mSliderCensorStrength = null;
        mButtonUndo = null;
        mButtonRedo = null;
        mButtonReset = null;
        if (mSvProvider != null) {
            mSvProvider.dispose();
            mSvProvider = null;
        }
        mLogger = null;
        mExecutorService = null;
        mRxDisposer = null;
        mMagicEraserEngine = null;
        mFileHelper = null;
        mImageHelper = null;
        mMediaHelper = null;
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
        if (id == R.id.button_undo) {
            undoLastStroke();
        } else if (id == R.id.button_redo) {
            redoStroke();
        } else if (id == R.id.button_reset) {
            resetStrokes();
        } else if (id == R.id.button_save) {
            saveImage();
        } else if (id == R.id.button_share) {
            shareImage();
        }
    }

    @Override
    public void onCompareStart() {
        // hold-to-compare peek (the brush overlay already cancelled its
        // in-progress stroke): keep the committed strokes hidden so the
        // clean uncensored original is visible — they are already hidden
        // whenever a censored composite is displayed, the explicit true
        // keeps the pairing complete for the stroke-less state too. The
        // compare source is the kept uncensored mPreviewBase, so the peek
        // shows the TRUE original (not a stroke-less version of the
        // censored preview), the display matrix is unchanged
        if (mBrushOverlayView != null) {
            mBrushOverlayView.setMaskDisplayed(true);
        }
        if (mZoomPanController != null && mPreviewBase != null) {
            mZoomPanController.startCompare(mPreviewBase);
        }
    }

    @Override
    public void onCompareEnd() {
        // the peek ends: restore the stroke visibility from the state — the
        // committed strokes stay hidden while a censored composite is
        // displayed (any stroke committed), they only re-appear over the
        // uncensored original once undo/reset emptied the list. Guarded (a
        // no-op when the compare was already ended internally)
        if (mZoomPanController != null) {
            mZoomPanController.endCompare();
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState != null) {
            updateStrokeOverlayVisibility(editorState);
        }
    }

    /**
     * The brush overlay long-press hold-to-compare started, routed through
     * the same compare host the controller-driven hold uses (skipped while
     * a pipeline runs behind the busy-guard dialog)
     */
    private void onCompareHoldStarted() {
        if (mZoomPanController == null || mProgressDialog == null
                || mProgressDialog.isWorking() || mPreviewBase == null) {
            return;
        }
        onCompareStart();
    }

    /**
     * Cancel click handler of a progress dialog: dispose the running
     * pipeline and hide the dialog. Every pipeline of this page is
     * CHECKPOINT-LESS (the recomposite and the save/share re-encode are
     * fast deterministic pure-OpenCV runs with no engine checkpoint), so
     * the dispose is the honest cancel — the doOnDispose recycling cleans
     * the abandoned run up
     */
    private void onPipelineCancelRequested(String rxKey, EditorState editorState) {
        mRxDisposer.dispose(rxKey);
        mProgressDialog.hide();
        updateActionControls(editorState);
    }

    @Override
    public NavBackPressResult onBackPressed(View currentView, Activity activity, INavigator navigator) {
        return handleBack();
    }

    private EditorState parseRouteArgs() {
        EditorState editorState = new EditorState();
        editorState.mStrokes = new ArrayList<>();
        editorState.mCensorConfig = new CensorConfig();
        editorState.mBrushSize = EditorStroke.BRUSH_SIZE_DEFAULT;
        if (mNavRoute != null && mNavRoute.getRouteArgs() instanceof UriList) {
            ArrayList<String> uris = ((UriList) mNavRoute.getRouteArgs()).getUris();
            if (!uris.isEmpty()) {
                // the redact editor edits a single image, only the first
                // picked uri is used
                editorState.mSourceUri = uris.get(0);
            }
        }
        return editorState;
    }

    private void onEditorStateChanged(EditorState editorState) {
        // the overlay draws the state's live stroke list (a committed stroke
        // is added into it directly by the overlay), no rebuild round-trip
        mBrushOverlayView.setStrokes(editorState.mStrokes);
        updateStrokeOverlayVisibility(editorState);
        updateCensorControls(editorState);
        updateActionControls(editorState);
    }

    /**
     * Sync the committed-strokes visibility of the brush overlay with the
     * editor state: while strokes exist a censored composite is (or is about
     * to be) displayed and the censor IS the mark — the translucent stroke
     * capsules must not draw on top of it and hide the censor effect, only
     * the in-progress stroke keeps drawing while the finger is down. With an
     * empty stroke list the uncensored original is displayed and the
     * committed strokes become visible again (nothing to hide behind).
     */
    private void updateStrokeOverlayVisibility(EditorState editorState) {
        if (mBrushOverlayView == null) {
            return;
        }
        mBrushOverlayView.setMaskDisplayed(!editorState.mStrokes.isEmpty());
    }

    /**
     * Decode the downscaled preview of the source image and display it.
     * The load task ALSO copies a non-file (ephemeral picker) source to a
     * private cache file and the delivery REWRITES the state source uri with
     * the cache path BEFORE the preview becomes visible: the brush overlay
     * only becomes drawable once this preview is displayed, so no stroke can
     * ever be committed while the snapshot still points at the ephemeral
     * grant — a process death right after painting restores from the cached
     * file and recomposites.
     */
    private void loadPreview(EditorState editorState) {
        Activity activity = mNavigator.getActivity();
        mProgressDialog.show(false, 0, activity.getString(R.string.loading_image),
                () -> onPipelineCancelRequested("loadPreview", editorState));
        mRxDisposer.add("loadPreview", Single.fromCallable(() ->
                        loadPreviewTask(editorState.mSourceUri))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((loadedPreview, throwable) -> {
                    mProgressDialog.hide();
                    // re-sync the stroke actions: they were disabled while
                    // this load's dialog was working (the direct createView
                    // sync ran behind it) and the restore path has no state
                    // emission of its own (the source uri is already the
                    // cache file, nothing to rewrite)
                    updateActionControls(editorState);
                    if (throwable != null) {
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        mLogger.i(TAG, activity.getString(R.string.failed_to_load_image));
                        return;
                    }
                    if (loadedPreview.mSourceFile != null) {
                        // replace the ephemeral content uri with the private
                        // copy uri before the state emission, so the snapshot
                        // persists the file uri and every later step
                        // (recomposite, save, share, restore) reads the copy
                        // (the copy is already registered in
                        // mSessionSourceFiles by the load task, immediately
                        // after its creation)
                        editorState.mSourceUri =
                                Uri.fromFile(loadedPreview.mSourceFile).toString();
                        mEditorState.onNext(editorState);
                    }
                    if (mPreviewBase != null && mPreviewBase != loadedPreview.mPreview) {
                        // the replaced preview may be the compare display
                        // source, close the compare before recycling it
                        if (mZoomPanController != null) {
                            mZoomPanController.endCompare();
                        }
                        if (mDisplayBitmap == mPreviewBase) {
                            mDisplayBitmap = null;
                        }
                        mPreviewBase.recycle();
                    }
                    mPreviewBase = loadedPreview.mPreview;
                    if (!editorState.mStrokes.isEmpty()) {
                        // process-death restore with strokes (or a reload
                        // while marked): re-censor the freshly decoded
                        // preview automatically
                        scheduleRecomposite();
                    } else {
                        showUncensoredPreview();
                    }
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
        // the image to a private cache file up-front (BEFORE any stroke can
        // be committed) so the editor still works after a process restart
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
     * Show the uncensored preview base as the display bitmap (used before
     * anything is painted and after undo/reset emptied the strokes)
     */
    private void showUncensoredPreview() {
        if (mPreviewBase == null) {
            return;
        }
        // the uncensored original becomes the display (this path only runs
        // with an empty stroke list): the committed strokes, if any are left
        // on the overlay, draw again
        if (mBrushOverlayView != null) {
            mBrushOverlayView.setMaskDisplayed(false);
        }
        setDisplayBitmap(mPreviewBase);
        showResult(mPreviewBase);
    }

    /**
     * Swap the bitmap currently shown on the image view.
     * Runs on the main thread, the bitmap lifetime is never shared with the
     * background threads.
     */
    private void showResult(Bitmap result) {
        if (mZoomPanController != null) {
            // the controller owns the display swap (fit/zoom matrix), a
            // same-size re-render keeps the zoom state (every recomposite
            // outputs the preview dimensions, so the zoom survives)
            mZoomPanController.onNewBitmap(result);
        }
        // the fit matrix may have just changed (a new image), resync the
        // stroke overlay after the next layout/draw pass
        if (mImageView != null) {
            mImageView.post(this::syncOverlayMatrix);
        }
    }

    /**
     * Swap the display bitmap: the replaced censored composite is recycled
     * (the compare display may still show it, the compare is closed before
     * the recycle), the uncensored base is NEVER recycled through this path
     * (it stays the recomposite base and compare source).
     */
    private void setDisplayBitmap(Bitmap display) {
        if (mDisplayBitmap != null && mDisplayBitmap != display
                && mDisplayBitmap != mPreviewBase) {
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
     * Push the current image view matrix composed with the preview bitmap
     * size to the stroke overlay, so the strokes and the touch mapping track
     * the displayed image position. The overlay feeds normalized 0..1 image
     * coordinates: preScale applies its scale to the input first
     * (M' = M * S), so scaling by the bitmap size lifts the normalized
     * coordinates into the bitmap pixel space the fitCenter matrix expects
     * (normalized -> pixels -> view). The inverted matrix maps the touch
     * input back into 0..1.
     */
    private void syncOverlayMatrix() {
        if (mImageView == null || mBrushOverlayView == null || mPreviewBase == null) {
            return;
        }
        Matrix matrix = new Matrix(mImageView.getImageMatrix());
        matrix.preScale(mPreviewBase.getWidth(), mPreviewBase.getHeight());
        mBrushOverlayView.setMatrix(matrix);
    }

    /**
     * A stroke was committed by the overlay (the finger was lifted): the
     * stroke was added into the state's live stroke list directly by the
     * overlay — there is deliberately NO stroke cap here (unlike the magic
     * eraser): the strokes ARE the persisted edit of this editor, dropping
     * any stroke would silently un-censor its marked region. Flag the
     * unsaved change and recomposite all strokes with the current config.
     */
    private void onStrokeCommitted() {
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        // a newly drawn stroke invalidates the redo branch (standard editor
        // semantics), its entries are gone for good
        editorState.mRedoneStrokes.clearRedo();
        editorState.mHasUnsavedChanges = true;
        updateActionControls(editorState);
        scheduleRecomposite();
    }

    /**
     * Recomposite ALL committed strokes over the uncensored preview with the
     * current censor config behind the single-flight Rx key ("recomposite":
     * a newer run replaces and disposes the older one, so only the newest
     * marking reaches the display). The stroke list and the config are
     * snapshotted per run (the state list keeps receiving commits while the
     * pipeline runs, committed strokes are never mutated) and the preview is
     * handed to the task as a main-thread copy: censorStrokes never mutates
     * its input, but a dispose on the main thread would recycle the retained
     * base while the background run reads it — the per-run copy with the
     * single-owner handoff closes exactly that race.
     */
    private void scheduleRecomposite() {
        if (mRxDisposer == null) {
            // the page is already disposed, nothing to schedule
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        if (editorState.mStrokes.isEmpty()) {
            // nothing marked anymore (undo/reset to empty): show the
            // uncensored original directly, no pipeline needed
            showUncensoredPreview();
            return;
        }
        // snapshot of the committed strokes, the in-progress stroke of the
        // overlay is a different object so the list is stable
        ArrayList<EditorStroke> strokes = new ArrayList<>(editorState.mStrokes);
        CensorConfig config = new CensorConfig(editorState.mCensorConfig);
        // identical copy of the preview for the background task, taken on
        // the main thread so the retained base is never touched off-thread
        Bitmap previewCopy = null;
        if (mPreviewBase != null) {
            previewCopy = mPreviewBase.copy(mPreviewBase.getConfig(), false);
        }
        // single-owner handoff: the task takes the copy out of the holder
        // when it starts (and recycles it in its finally), the dispose
        // cleanup takes it when the task never started — a dispose racing
        // the task start can neither double-recycle nor leak the copy. A
        // null holder means there was no preview base (the task falls back
        // to the source decode), an emptied holder means the dispose cleanup
        // claimed the copy first (the task drops the run)
        AtomicReference<Bitmap> previewHolder = previewCopy == null
                ? null : new AtomicReference<>(previewCopy);
        // delivered/pending dispose protection: the result is parked the
        // moment the task produced it, a dispose before the delivery
        // recycles it instead of leaking it
        AtomicBoolean delivered = new AtomicBoolean(false);
        AtomicBoolean disposed = new AtomicBoolean(false);
        AtomicReference<Bitmap> pendingResult = new AtomicReference<>();
        mRxDisposer.add("recomposite", Single.fromCallable(() -> {
                    Bitmap censored = recompositeTask(strokes, config, previewHolder);
                    if (censored == null) {
                        // the run was dropped (disposed or no preview), the
                        // caller-side cleanup already handled everything
                        return null;
                    }
                    pendingResult.set(censored);
                    if (disposed.get()
                            && pendingResult.compareAndSet(censored, null)) {
                        // the dispose taker ran while the result was still
                        // being produced (its getAndSet found the empty
                        // holder): self-release here instead, the CAS
                        // against the taker's getAndSet keeps the release
                        // exactly-once
                        censored.recycle();
                    }
                    return censored;
                })
                .doOnDispose(() -> {
                    // the page was disposed (or a newer recomposite replaced
                    // this one) before the result reached the UI: flag the
                    // disposal for the callable's self-release above, drain
                    // the preview copy (a task that never started would
                    // otherwise never take it) and recycle the produced
                    // result the same way a replaced display bitmap is
                    // recycled, nothing else would free it
                    disposed.set(true);
                    Bitmap claimedCopy = previewHolder == null
                            ? null : previewHolder.getAndSet(null);
                    if (claimedCopy != null) {
                        claimedCopy.recycle();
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
                .subscribe((censored, throwable) -> {
                    delivered.set(true);
                    pendingResult.set(null);
                    if (throwable != null) {
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        return;
                    }
                    if (censored == null) {
                        // a dropped run (disposed page), nothing to display
                        return;
                    }
                    EditorState currentState = mEditorState.getValue();
                    if (currentState == null || currentState.mStrokes.isEmpty()) {
                        // stale delivery: the strokes were undone/reset to
                        // empty while this recomposite was in flight (the
                        // empty case already showed the uncensored original
                        // directly), the censored result is outdated — keep
                        // the clean display and recycle the never-shown
                        // bitmap here (delivered.set(true) above took the
                        // ownership from the doOnDispose self-release)
                        censored.recycle();
                        return;
                    }
                    setDisplayBitmap(censored);
                    // a censored composite is now the display: the censor IS
                    // the mark, hide the committed strokes so they do not
                    // cover the censor effect — only the in-progress stroke
                    // keeps drawing
                    if (mBrushOverlayView != null) {
                        mBrushOverlayView.setMaskDisplayed(true);
                    }
                    showResult(censored);
                }));
    }

    /**
     * Run the recomposite on a background thread: take the preview copy
     * handed over by {@link #scheduleRecomposite()} (falling back to a
     * source decode when there is no preview base yet) and censor the
     * painted strokes with the current config. censorStrokes never mutates
     * or recycles its input, the returned censored bitmap ownership moves to
     * the caller (the Rx delivery shows it — or recycles it when the state
     * already moved past it, a superseded/disposed run recycles it), the
     * preview copy is recycled here on every path.
     */
    private Bitmap recompositeTask(ArrayList<EditorStroke> strokes,
                                   CensorConfig config,
                                   AtomicReference<Bitmap> previewHolder)
            throws IOException {
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return null;
        }
        Bitmap preview = previewHolder == null
                ? null : previewHolder.getAndSet(null);
        if (preview == null && previewHolder != null) {
            // the dispose cleanup claimed the copy first (the page was
            // disposed before this task could take it), the run is dropped
            return null;
        }
        try {
            if (preview == null) {
                // no preview base yet (the initial load is still running),
                // fall back to the source decode the first preview is built
                // from
                preview = mImageHelper.decodeDownscaledBitmap(
                        Uri.parse(editorState.mSourceUri), PREVIEW_MAX_DIM);
            }
            if (mIsDisposed) {
                // the page was disposed while this recomposite was queued or
                // starting: drop the run (the finally below recycles the
                // preview copy; the disposed Rx chain never delivers the
                // result to the dead page)
                return null;
            }
            return mMagicEraserEngine.censorStrokes(preview, strokes, config);
        } finally {
            if (preview != null) {
                preview.recycle();
            }
        }
    }

    /**
     * Remove the last committed stroke, push it to the redo stack (kept in
     * the state so a redo can re-append it) and recomposite the remaining
     * ones (an emptied list shows the uncensored original directly)
     */
    private void undoLastStroke() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null || editorState.mStrokes.isEmpty()) {
            return;
        }
        EditorStroke popped =
                editorState.mStrokes.remove(editorState.mStrokes.size() - 1);
        editorState.mRedoneStrokes.pushRedo(popped);
        editorState.mHasUnsavedChanges = !editorState.mStrokes.isEmpty();
        mEditorState.onNext(editorState);
        scheduleRecomposite();
    }

    /**
     * Re-append the most recently undone stroke (a no-op when the redo
     * stack is empty): the stroke leaves the redo stack back onto the
     * committed strokes (no cap here — the strokes are the persisted edit,
     * see {@link #onStrokeCommitted()}) and the censor recomposite re-runs
     * with it. No censoring re-inference beyond that recomposite.
     */
    private void redoStroke() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null || !editorState.mRedoneStrokes.canRedo()) {
            return;
        }
        EditorStroke redone = editorState.mRedoneStrokes.popRedo();
        editorState.mStrokes.add(redone);
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        scheduleRecomposite();
    }

    /**
     * Clear all committed strokes and show the uncensored original, the
     * redo stack dies with them
     */
    private void resetStrokes() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null || editorState.mStrokes.isEmpty()) {
            return;
        }
        editorState.mStrokes.clear();
        editorState.mRedoneStrokes.clearRedo();
        editorState.mHasUnsavedChanges = false;
        mEditorState.onNext(editorState);
        scheduleRecomposite();
    }

    /**
     * Apply the given brush size to the state so the next strokes use it
     */
    private void changeBrushSize(int brushSize) {
        if (mProgressDialog.isWorking() || mIsUpdatingCensorControls) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null || editorState.mBrushSize == brushSize) {
            return;
        }
        editorState.mBrushSize = brushSize;
        mEditorState.onNext(editorState);
    }

    /**
     * Apply the given censor style to the state config (applied to ALL
     * strokes, issue #26 apply-to-all precedent) and recomposite
     */
    private void changeCensorStyle(int style) {
        if (mProgressDialog.isWorking() || mIsUpdatingCensorControls) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null || editorState.mCensorConfig.getStyle() == style) {
            return;
        }
        editorState.mCensorConfig.setStyle(style);
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        scheduleRecomposite();
    }

    /**
     * Apply the given censor strength to the state config (applied to ALL
     * strokes, issue #26 apply-to-all precedent) and recomposite
     */
    private void changeCensorStrength(int strength) {
        if (mProgressDialog.isWorking() || mIsUpdatingCensorControls) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null || editorState.mCensorConfig.getStrength() == strength) {
            return;
        }
        editorState.mCensorConfig.setStrength(strength);
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        scheduleRecomposite();
    }

    /**
     * Reflect the state in the brush/censor controls, the programmatic
     * updates must not feed back into the change handlers
     */
    private void updateCensorControls(EditorState editorState) {
        if (mSliderBrushSize == null || mToggleCensorStyle == null
                || mSliderCensorStrength == null) {
            return;
        }
        int brushSize = editorState.mBrushSize;
        if (brushSize < EditorStroke.BRUSH_SIZE_MIN
                || brushSize > EditorStroke.BRUSH_SIZE_MAX) {
            brushSize = EditorStroke.BRUSH_SIZE_DEFAULT;
        }
        CensorConfig config = editorState.mCensorConfig;
        if (config == null) {
            config = new CensorConfig();
        }
        config.normalize();
        mIsUpdatingCensorControls = true;
        try {
            mSliderBrushSize.setValue(brushSize);
            mBrushOverlayView.setBrushSize(brushSize);
            if (config.getStyle() == CensorConfig.STYLE_PIXELATE) {
                mToggleCensorStyle.check(R.id.button_style_pixelate);
            } else if (config.getStyle() == CensorConfig.STYLE_BLUR) {
                mToggleCensorStyle.check(R.id.button_style_blur);
            } else {
                mToggleCensorStyle.check(R.id.button_style_solid);
            }
            mSliderCensorStrength.setValue(config.getStrength());
        } finally {
            mIsUpdatingCensorControls = false;
        }
    }

    /**
     * Enable/disable the stroke actions: undo/reset work on the current
     * strokes, redo needs an undone stroke (save/share stay enabled,
     * mirroring the magic eraser where saving the unedited original is
     * allowed)
     */
    private void updateActionControls(EditorState editorState) {
        if (mButtonUndo == null || mButtonRedo == null || mButtonReset == null) {
            return;
        }
        boolean hasStrokes = !editorState.mStrokes.isEmpty();
        boolean working = mProgressDialog.isWorking();
        mButtonUndo.setEnabled(hasStrokes && !working);
        mButtonRedo.setEnabled(editorState.mRedoneStrokes.canRedo() && !working);
        mButtonReset.setEnabled(hasStrokes && !working);
    }

    private NavBackPressResult handleBack() {
        if (mProgressDialog.isWorking()) {
            // a load/save/share is running, the back press is ignored
            return NavBackPressResult.noPop();
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState != null && editorState.mHasUnsavedChanges) {
            Activity activity = mNavigator.getActivity();
            new AlertDialog.Builder(activity)
                    .setTitle(R.string.title_discard_changes)
                    .setMessage(R.string.msg_discard_redact_changes)
                    .setPositiveButton(android.R.string.ok, (dialog, which) -> mNavigator.pop())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return NavBackPressResult.noPop();
        }
        return NavBackPressResult.pop();
    }

    /**
     * Save the censored image to the gallery: the committed strokes are
     * censored at the full resolution (never serialized, always rebuilt)
     * before the result is inserted.
     */
    private void saveImage() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        mProgressDialog.show(false, 0, activity.getString(R.string.saving_progress, 1, 1),
                () -> onPipelineCancelRequested("saveImage", editorState));
        // snapshot of the committed strokes and a copy of the config, the
        // task works on its own copies (strokes painted during the save
        // stay in the current strokes, the saved image is exactly this
        // snapshot)
        ArrayList<EditorStroke> strokes = new ArrayList<>(editorState.mStrokes);
        CensorConfig config = new CensorConfig(editorState.mCensorConfig);
        mRxDisposer.add("saveImage", Single.fromCallable(() ->
                        saveTask(editorState.mSourceUri, strokes, config))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((saved, throwable) -> {
                    mProgressDialog.hide();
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
                                activity.getString(R.string.title_redact)));
                    }
                }));
    }

    /**
     * Decode the source at the full resolution, censor the committed strokes
     * and insert the result into the gallery (JPEG). Runs on a background
     * thread. Both the decoded input and the censored result are recycled
     * here on every path (censorStrokes never consumes its input).
     */
    @SuppressLint("MissingPermission")
    private boolean saveTask(String sourceUri, List<EditorStroke> strokes,
                             CensorConfig config) {
        Bitmap fullBitmap = null;
        Bitmap resultBitmap = null;
        try {
            fullBitmap = mImageHelper.decodeFullBitmap(Uri.parse(sourceUri));
            resultBitmap = mMagicEraserEngine.censorStrokes(fullBitmap,
                    strokes, config);
            String title = "redact_" + System.currentTimeMillis() + ".jpg";
            return mMediaHelper.insertImage(resultBitmap, title, title,
                    Bitmap.CompressFormat.JPEG,
                    mSettingsSharedPreferences.getSaveQuality()) != null;
        } catch (Exception | OutOfMemoryError e) {
            mLogger.e(TAG, e.getMessage(), e);
            return false;
        } finally {
            if (resultBitmap != null) {
                resultBitmap.recycle();
            }
            if (fullBitmap != null) {
                fullBitmap.recycle();
            }
        }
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

    /**
     * Share the censored image: the committed strokes are censored at the
     * full resolution and the result is written to a temp file (JPEG) to be
     * shared.
     */
    private void shareImage() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        EditorState editorState = mEditorState.getValue();
        mProgressDialog.show(false, 0, activity.getString(R.string.preparing_share),
                () -> onPipelineCancelRequested("shareImage", editorState));
        // snapshot of the committed strokes and a copy of the config, the
        // task works on its own copies (see saveImage)
        ArrayList<EditorStroke> strokes = new ArrayList<>(editorState.mStrokes);
        CensorConfig config = new CensorConfig(editorState.mCensorConfig);
        mRxDisposer.add("shareImage", Single.fromCallable(() ->
                        buildShareFile(editorState.mSourceUri, strokes, config))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((file, throwable) -> {
                    mProgressDialog.hide();
                    if (throwable != null) {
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
                                activity.getString(R.string.share), "image/jpeg");
                    }
                }));
    }

    /**
     * Build the temp file of the censored image to be shared. Runs on a
     * background thread. Both the decoded input and the censored result are
     * recycled here on every path (censorStrokes never consumes its input).
     */
    private File buildShareFile(String sourceUri, List<EditorStroke> strokes,
                                CensorConfig config) {
        Bitmap fullBitmap = null;
        Bitmap resultBitmap = null;
        try {
            fullBitmap = mImageHelper.decodeFullBitmap(Uri.parse(sourceUri));
            resultBitmap = mMagicEraserEngine.censorStrokes(fullBitmap,
                    strokes, config);
            return mImageHelper.createImageTempFile(
                    SHARE_FILE_PREFIX + System.currentTimeMillis() + ".jpg",
                    resultBitmap, Bitmap.CompressFormat.JPEG,
                    mSettingsSharedPreferences.getSaveQuality());
        } catch (Exception | OutOfMemoryError e) {
            // RxJava rethrows fatal throwables (e.g. OutOfMemoryError) instead of
            // delivering them to the error consumer, wrap it into a runtime exception
            // so it is handled as a share failure
            throw new RuntimeException(e.getMessage(), e);
        } finally {
            if (resultBitmap != null) {
                resultBitmap.recycle();
            }
            if (fullBitmap != null) {
                fullBitmap.recycle();
            }
        }
    }
}
