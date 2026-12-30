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
import m.co.rh.id.a_jarwis.ml_engine.model.PhotoFilterConfig;
import m.co.rh.id.a_jarwis.ml_engine.model.PipelineCancelledException;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.PhotoFiltersEngine;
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
 * Interactive photo filter editor (issue #38): the user picks one of the
 * 27-tile pack of whole-image OpenCV filters ({@link PhotoFiltersEngine})
 * and dials its strength, the filtered preview recomposites on every change
 * and the filter is re-applied at the full resolution on save/share. Pure
 * OpenCV, no ML model
 * is involved or downloaded: like the redact editor the filtering is NOT
 * committed into the preview base, the kept unfiltered preview is the
 * recomposite base of every run and the hold-to-compare peek shows the true
 * unfiltered original.
 * <p>
 * The page structure mirrors {@link RedactEditorPage} minus all stroke
 * machinery: the filter strip (code-built tiles with pre-generated photo
 * thumbnails, the style-editor tile pattern) and the strength slider ARE
 * the persisted
 * edit, the denoising can take seconds so the recomposite runs behind an
 * unobtrusive inline progress (never the modal dialog) with a skip-if-busy
 * guard — a change while a recomposite runs is coalesced and the running
 * completion re-runs it once with the newest config.
 */
public class PhotoFilterEditorPage extends StatefulView<Activity> implements RequireComponent<Provider>, NavOnBackPressed<Activity>, View.OnClickListener, ZoomPanController.CompareHost {

    private static final String TAG = "PhotoFilterEditorPage";

    /**
     * Max dimension (longest side) of the decoded preview bitmap shown on the editor
     */
    private static final int PREVIEW_MAX_DIM = 1280;
    /**
     * File name prefix of the temp file created for sharing an edited image
     */
    private static final String SHARE_FILE_PREFIX = "photo_filter_share_";
    /**
     * File name prefix of the private cache copy of a picked image, created
     * up-front BEFORE the preview is shown because content uri grants are
     * ephemeral and do not survive a process restart — a process death right
     * after filtering must still be able to restore (and re-filter) from the
     * cached file
     */
    private static final String EDITOR_SOURCE_PREFIX = "photo_filter_source_";
    /**
     * Size (in dip) of a filter tile thumbnail
     */
    private static final int FILTER_THUMB_DIP = 64;
    /**
     * RxDisposer key of the preview recomposite, single-flight: a newer run
     * replaces and disposes the older one, so only the newest config reaches
     * the display
     */
    private static final String DISPOSABLE_RECOMPOSITE = "recomposite";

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
         * The applied filter and strength, the persisted edit of this editor
         */
        private PhotoFilterConfig mFilterConfig;
        private boolean mHasUnsavedChanges;
        /**
         * Undo/redo stacks of the filter config, persisted so undo/redo
         * survives a process death. Every entry is the PRIOR config snapshot
         * of the committed edit (this editor edits a single image, so one
         * stack pair covers its whole edit history)
         */
        private UndoRedoStacks<PhotoFilterConfig> mUndoRedoStacks = new UndoRedoStacks<>();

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
     * Result of the preview load pipeline: the decoded downscaled preview
     * and the private cache copy created for it (null when the source was
     * already a file uri or the copy failed)
     */
    private static class PreviewLoadResult {
        private File mSourceFile;
        private Bitmap mPreview;
    }

    /**
     * A single filter strip tile: the filter id it selects and its root
     * view (the selection highlight is the view's selected state)
     */
    private static class FilterTile {
        private final int mFilter;
        private final View mRoot;

        private FilterTile(int filter, View root) {
            mFilter = filter;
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
    private transient PhotoFiltersEngine mPhotoFiltersEngine;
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
    private transient LinearLayout mContainerFilterTiles;
    private transient Slider mSliderFilterStrength;
    private transient MaterialButton mButtonUndo;
    private transient MaterialButton mButtonRedo;
    /**
     * Unobtrusive inline progress of the recomposite pipeline, the photo
     * module effects run WITHOUT the modal busy-guard dialog (a slider drag
     * must stay possible, the coalescing below keeps the pipeline sane) but
     * the denoising takes seconds, so a running/pending recomposite is
     * always visible as a small centered spinner
     */
    private transient ProgressBar mProgressRender;
    /**
     * Busy-guard progress dialog of the load/save/share pipelines (see
     * {@link EditorProgressDialog}). The recomposite deliberately runs
     * WITHOUT it (a slider drag must stay possible and the skip-if-busy
     * guard keeps the pipeline sane), its single-flight discipline is the
     * Rx unique key plus the coalescing, reported by the inline progress
     */
    private transient EditorProgressDialog mProgressDialog;

    // runtime
    /**
     * The UNFILTERED preview bitmap: kept untouched for the whole session
     * (apply copies internally and never mutates its input), it is the
     * recomposite base of every run and the hold-to-compare source
     */
    private transient Bitmap mPreviewBase;
    /**
     * The bitmap currently shown on mImageView: the unfiltered preview while
     * the first composite is still loading, else the latest filtered
     * composite. The base is never displayed through this field's recycle
     * path (see {@link #setDisplayBitmap(Bitmap)})
     */
    private transient Bitmap mDisplayBitmap;
    private transient ArrayList<FilterTile> mFilterTiles;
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
     * Guard flag while the filter controls reflect the state programmatically,
     * so the update does not feed back into the change handlers
     */
    private transient boolean mIsUpdatingFilterControls;
    /**
     * Skip-if-busy guard of the recomposite: true while a run is in flight,
     * changes arriving meanwhile only set {@link #mRecompositePending} and
     * the running completion re-schedules once with the newest config
     * (the denoise takes seconds, starting a run per slider step would
     * queue a pipeline per detent). Transient + re-initialized in
     * provideComponent: a process death mid-run must never restore a stale
     * busy flag (its run died with the process, a wedged guard would
     * coalesce every later request into a recomposite that never runs)
     */
    private transient AtomicBoolean mRecompositing;
    private transient AtomicBoolean mRecompositePending;
    /**
     * Set as the very first step of {@link #dispose(Activity)}: the load
     * task checks it under the mSessionSourceFiles monitor before registering
     * its source copy, so a copy created while the page is being disposed is
     * deleted by the task itself instead of being stranded in the
     * already-cleared session list
     */
    private transient volatile boolean mIsDisposed;

    public PhotoFilterEditorPage() {
        mEditorState = new SerialBehaviorSubject<>();
        mSessionSourceFiles = Collections.synchronizedList(new ArrayList<>());
    }

    @Override
    public void provideComponent(Provider provider) {
        mSvProvider = provider.get(IStatefulViewProvider.class);
        mLogger = mSvProvider.get(ILogger.class);
        mExecutorService = mSvProvider.get(ExecutorService.class);
        mRxDisposer = mSvProvider.get(RxDisposer.class);
        mPhotoFiltersEngine = mSvProvider.get(PhotoFiltersEngine.class);
        mFileHelper = mSvProvider.get(FileHelper.class);
        mImageHelper = mSvProvider.get(ImageHelper.class);
        mMediaHelper = mSvProvider.get(MediaHelper.class);
        mSettingsSharedPreferences = mSvProvider.get(SettingsSharedPreferences.class);
        // session-level source copy list (not persisted), re-initialized here
        // because Java deserialization does not run the constructor
        mSessionSourceFiles = Collections.synchronizedList(new ArrayList<>());
        // the skip-if-busy guards are runtime-only, see the field javadoc
        mRecompositing = new AtomicBoolean();
        mRecompositePending = new AtomicBoolean();
    }

    // ClickableViewAccessibility is suppressed because the zoom controller
    // calls performClick when a tap is handled
    @SuppressLint("ClickableViewAccessibility")
    @Override
    protected View createView(Activity activity, ViewGroup container) {
        View rootView = activity.getLayoutInflater().inflate(R.layout.page_photo_filter_editor, container, false);
        // the busy-guard progress dialog component is created before the
        // first pipeline can start (the preview load below shows it)
        mProgressDialog = new EditorProgressDialog(activity, R.string.title_photo_filter);
        MaterialToolbar toolbar = rootView.findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> {
            NavBackPressResult result = handleBack();
            if (result != null && result.shouldPop()) {
                mNavigator.pop();
            }
        });
        mImageView = rootView.findViewById(R.id.imageView);
        // pinch-zoom/pan navigation with the hold-to-compare peek of the
        // unfiltered original, the controller switches the image view to the
        // MATRIX scale type and computes the fit itself
        mZoomPanController = new ZoomPanController(mImageView);
        mZoomPanController.setCompareHost(this);
        mImageView.setOnTouchListener((v, event) -> mZoomPanController.onTouch(event));
        mImageView.setContentDescription(activity.getString(R.string.editor_hold_to_compare));
        mProgressRender = rootView.findViewById(R.id.progress_render);
        mContainerFilterTiles = rootView.findViewById(R.id.container_filter_tiles);
        buildFilterTiles(activity);
        mSliderFilterStrength = rootView.findViewById(R.id.slider_filter_strength);
        mSliderFilterStrength.addOnSliderTouchListener(new Slider.OnSliderTouchListener() {
            @Override
            public void onStartTrackingTouch(Slider slider) {
                // nothing to track, the strength is applied on stop tracking
                // so the recomposite runs once per adjustment
            }

            @Override
            public void onStopTrackingTouch(Slider slider) {
                changeFilterStrength(Math.round(slider.getValue()));
            }
        });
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
        // private cache file path after a restore) — a restore with a
        // filter config recomposites automatically once the preview is
        // loaded
        loadPreview(editorState);
        // the controls reflect the restored state directly, the state emission
        // (which normally syncs them) only runs on a state change
        updateFilterControls(editorState);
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
            // below) or a filtered composite owned only by this field; the
            // filter pipeline never touches these bitmaps off-thread (it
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
        mContainerFilterTiles = null;
        if (mFilterTiles != null) {
            mFilterTiles.clear();
            mFilterTiles = null;
        }
        mSliderFilterStrength = null;
        mButtonUndo = null;
        mButtonRedo = null;
        mProgressRender = null;
        if (mSvProvider != null) {
            mSvProvider.dispose();
            mSvProvider = null;
        }
        mLogger = null;
        mExecutorService = null;
        mRxDisposer = null;
        mPhotoFiltersEngine = null;
        mFileHelper = null;
        mImageHelper = null;
        mMediaHelper = null;
        mRecompositing = null;
        mRecompositePending = null;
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
        // hold-to-compare peek: swap the unfiltered original preview in,
        // the controller derives the display matrix from its own fit while
        // preserving the current zoom (skipped before the preview exists)
        if (mZoomPanController != null && mPreviewBase != null) {
            mZoomPanController.startCompare(mPreviewBase);
        }
    }

    @Override
    public void onCompareEnd() {
        // the peek ends: restore the filtered display, guarded (a no-op when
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
        editorState.mFilterConfig = new PhotoFilterConfig();
        if (mNavRoute != null && mNavRoute.getRouteArgs() instanceof UriList) {
            ArrayList<String> uris = ((UriList) mNavRoute.getRouteArgs()).getUris();
            if (!uris.isEmpty()) {
                // the filter editor edits a single image, only the first
                // picked uri is used
                editorState.mSourceUri = uris.get(0);
            }
        }
        return editorState;
    }

    private void onEditorStateChanged(EditorState editorState) {
        updateFilterControls(editorState);
    }

    /**
     * Decode the downscaled preview of the source image and display it.
     * The load task ALSO copies a non-file (ephemeral picker) source to a
     * private cache file and the delivery REWRITES the state source uri with
     * the cache path BEFORE the preview becomes visible: no filter state can
     * ever be committed while the snapshot still points at the ephemeral
     * grant — a process death right after filtering restores from the
     * cached file and recomposites.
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
                        if (mPreviewBase == null) {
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
                    showUnfilteredPreview();
                    // the state config always exists; the default is the
                    // passthrough, the fresh preview is (re)rendered right
                    // away either way — this also covers the process-death
                    // restore (the restored config recomposites
                    // automatically)
                    scheduleRecomposite();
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
     * Show the unfiltered preview base as the display bitmap (used while
     * the first filtered composite is still loading)
     */
    private void showUnfilteredPreview() {
        if (mPreviewBase == null) {
            return;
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
    }

    /**
     * Swap the display bitmap: the replaced filtered composite is recycled
     * (the compare display may still show it, the compare is closed before
     * the recycle), the unfiltered base is NEVER recycled through this path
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
     * Build the filter tiles of the bottom filter strip in code, one photo
     * preview thumbnail tile per registered filter
     */
    private void buildFilterTiles(Activity activity) {
        int[] filters = collectFilters();
        mFilterTiles = new ArrayList<>(filters.length);
        int tileSize = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP,
                FILTER_THUMB_DIP, activity.getResources().getDisplayMetrics()));
        int tileMargin = activity.getResources()
                .getDimensionPixelSize(m.co.rh.id.a_jarwis.base.R.dimen.text_margin) / 2;
        for (int filter : filters) {
            mFilterTiles.add(buildFilterTile(activity, filter, tileSize, tileMargin));
        }
    }

    private static int[] collectFilters() {
        return new int[]{
                PhotoFilterConfig.FILTER_NONE,
                PhotoFilterConfig.FILTER_SKETCH,
                PhotoFilterConfig.FILTER_CARTOON,
                PhotoFilterConfig.FILTER_SMOOTH,
                PhotoFilterConfig.FILTER_ENHANCE,
                PhotoFilterConfig.FILTER_DENOISE,
                PhotoFilterConfig.FILTER_NOIR,
                PhotoFilterConfig.FILTER_SEPIA,
                PhotoFilterConfig.FILTER_POSTERIZE,
                PhotoFilterConfig.FILTER_SOLARIZE,
                PhotoFilterConfig.FILTER_AUTO,
                PhotoFilterConfig.FILTER_SHARPEN,
                PhotoFilterConfig.FILTER_PIXEL_ART,
                PhotoFilterConfig.FILTER_GLOW,
                PhotoFilterConfig.FILTER_PUNCH,
                PhotoFilterConfig.FILTER_BEAUTY,
                PhotoFilterConfig.FILTER_COMIC,
                PhotoFilterConfig.FILTER_VINTAGE,
                PhotoFilterConfig.FILTER_MOTION,
                PhotoFilterConfig.FILTER_TILT_SHIFT,
                PhotoFilterConfig.FILTER_THERMAL,
                PhotoFilterConfig.FILTER_VHS,
                PhotoFilterConfig.FILTER_ANAGLYPH,
                PhotoFilterConfig.FILTER_DITHER,
                PhotoFilterConfig.FILTER_FISHEYE,
                PhotoFilterConfig.FILTER_KALEIDO,
                PhotoFilterConfig.FILTER_HDR_TONE
        };
    }

    private FilterTile buildFilterTile(Activity activity, int filter, int tileSize, int tileMargin) {
        FrameLayout tileRoot = new FrameLayout(activity);
        // runtime-resolved selection background: "?attr" references in drawable XML
        // are not reliably resolved when a StateListDrawable is inflated as a view
        // background and crash when unresolvable; resolve the theme color here instead
        StateListDrawable selectedBackground = new StateListDrawable();
        selectedBackground.addState(new int[]{android.R.attr.state_selected},
                new ColorDrawable(MaterialColors.getColor(tileRoot,
                        androidx.appcompat.R.attr.colorPrimary)));
        tileRoot.setBackground(selectedBackground);
        tileRoot.setClickable(true);
        tileRoot.setFocusable(true);
        int tilePadding = tileMargin / 2;
        tileRoot.setPadding(tilePadding, tilePadding, tilePadding, tilePadding);
        LinearLayout tileContent = new LinearLayout(activity);
        tileContent.setOrientation(LinearLayout.VERTICAL);
        tileContent.setGravity(Gravity.CENTER);
        // pre-generated filter preview thumbnail per filter (a sample photo
        // run through the filter offline via PhotoFilterThumbnailGenerationTest,
        // no download badge — the photo filters need no model); full-color
        // photo, so no tint is applied to the thumb
        AppCompatImageView thumb = new AppCompatImageView(activity);
        thumb.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        thumb.setImageResource(filterThumbRes(filter));
        tileContent.addView(thumb, new LinearLayout.LayoutParams(tileSize, tileSize));
        AppCompatTextView label = new AppCompatTextView(activity);
        label.setBackgroundResource(R.color.transparent_gray_700);
        label.setTextColor(ContextCompat.getColor(activity,
                m.co.rh.id.a_jarwis.base.R.color.white));
        label.setTextSize(14);
        label.setPadding(tilePadding, 0, tilePadding, 0);
        label.setText(filterLabelRes(filter));
        tileContent.addView(label);
        tileRoot.addView(tileContent, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        tileRoot.setContentDescription(activity.getString(filterLabelRes(filter)));
        tileRoot.setOnClickListener(v -> changeFilter(filter));
        LinearLayout.LayoutParams rootParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rootParams.setMargins(tileMargin, 0, tileMargin, 0);
        mContainerFilterTiles.addView(tileRoot, rootParams);
        return new FilterTile(filter, tileRoot);
    }

    /**
     * Reflect the state's filter in the tiles (selection highlight)
     */
    private void updateFilterTiles(PhotoFilterConfig config) {
        if (mFilterTiles == null) {
            return;
        }
        for (FilterTile filterTile : mFilterTiles) {
            filterTile.mRoot.setSelected(filterTile.mFilter == config.getFilter());
        }
    }

    private static int filterThumbRes(int filter) {
        switch (filter) {
            case PhotoFilterConfig.FILTER_NONE:
                return R.drawable.thumb_filter_original;
            case PhotoFilterConfig.FILTER_SKETCH:
                return R.drawable.thumb_filter_sketch;
            case PhotoFilterConfig.FILTER_CARTOON:
                return R.drawable.thumb_filter_cartoon;
            case PhotoFilterConfig.FILTER_SMOOTH:
                return R.drawable.thumb_filter_smooth;
            case PhotoFilterConfig.FILTER_ENHANCE:
                return R.drawable.thumb_filter_enhance;
            case PhotoFilterConfig.FILTER_DENOISE:
                return R.drawable.thumb_filter_denoise;
            case PhotoFilterConfig.FILTER_NOIR:
                return R.drawable.thumb_filter_noir;
            case PhotoFilterConfig.FILTER_SEPIA:
                return R.drawable.thumb_filter_sepia;
            case PhotoFilterConfig.FILTER_POSTERIZE:
                return R.drawable.thumb_filter_posterize;
            case PhotoFilterConfig.FILTER_SOLARIZE:
                return R.drawable.thumb_filter_solarize;
            case PhotoFilterConfig.FILTER_AUTO:
                return R.drawable.thumb_filter_auto;
            case PhotoFilterConfig.FILTER_SHARPEN:
                return R.drawable.thumb_filter_sharpen;
            case PhotoFilterConfig.FILTER_PIXEL_ART:
                return R.drawable.thumb_filter_pixel_art;
            case PhotoFilterConfig.FILTER_GLOW:
                return R.drawable.thumb_filter_glow;
            case PhotoFilterConfig.FILTER_PUNCH:
                return R.drawable.thumb_filter_punch;
            case PhotoFilterConfig.FILTER_BEAUTY:
                return R.drawable.thumb_filter_beauty;
            case PhotoFilterConfig.FILTER_COMIC:
                return R.drawable.thumb_filter_comic;
            case PhotoFilterConfig.FILTER_VINTAGE:
                return R.drawable.thumb_filter_vintage;
            case PhotoFilterConfig.FILTER_MOTION:
                return R.drawable.thumb_filter_motion;
            case PhotoFilterConfig.FILTER_TILT_SHIFT:
                return R.drawable.thumb_filter_tilt_shift;
            case PhotoFilterConfig.FILTER_THERMAL:
                return R.drawable.thumb_filter_thermal;
            case PhotoFilterConfig.FILTER_VHS:
                return R.drawable.thumb_filter_vhs;
            case PhotoFilterConfig.FILTER_ANAGLYPH:
                return R.drawable.thumb_filter_anaglyph;
            case PhotoFilterConfig.FILTER_DITHER:
                return R.drawable.thumb_filter_dither;
            case PhotoFilterConfig.FILTER_FISHEYE:
                return R.drawable.thumb_filter_fisheye;
            case PhotoFilterConfig.FILTER_KALEIDO:
                return R.drawable.thumb_filter_kaleido;
            case PhotoFilterConfig.FILTER_HDR_TONE:
                return R.drawable.thumb_filter_hdr;
            default:
                throw new IllegalArgumentException("Unknown filter: " + filter);
        }
    }

    private static int filterLabelRes(int filter) {
        switch (filter) {
            case PhotoFilterConfig.FILTER_NONE:
                return R.string.title_original;
            case PhotoFilterConfig.FILTER_SKETCH:
                return R.string.filter_sketch;
            case PhotoFilterConfig.FILTER_CARTOON:
                return R.string.filter_cartoon;
            case PhotoFilterConfig.FILTER_SMOOTH:
                return R.string.filter_smooth;
            case PhotoFilterConfig.FILTER_ENHANCE:
                return R.string.filter_enhance;
            case PhotoFilterConfig.FILTER_DENOISE:
                return R.string.filter_denoise;
            case PhotoFilterConfig.FILTER_NOIR:
                return R.string.filter_noir;
            case PhotoFilterConfig.FILTER_SEPIA:
                return R.string.filter_sepia;
            case PhotoFilterConfig.FILTER_POSTERIZE:
                return R.string.filter_posterize;
            case PhotoFilterConfig.FILTER_SOLARIZE:
                return R.string.filter_solarize;
            case PhotoFilterConfig.FILTER_AUTO:
                return R.string.filter_auto;
            case PhotoFilterConfig.FILTER_SHARPEN:
                return R.string.filter_sharpen;
            case PhotoFilterConfig.FILTER_PIXEL_ART:
                return R.string.filter_pixel_art;
            case PhotoFilterConfig.FILTER_GLOW:
                return R.string.filter_glow;
            case PhotoFilterConfig.FILTER_PUNCH:
                return R.string.filter_punch;
            case PhotoFilterConfig.FILTER_BEAUTY:
                return R.string.filter_beauty;
            case PhotoFilterConfig.FILTER_COMIC:
                return R.string.filter_comic;
            case PhotoFilterConfig.FILTER_VINTAGE:
                return R.string.filter_vintage;
            case PhotoFilterConfig.FILTER_MOTION:
                return R.string.filter_motion;
            case PhotoFilterConfig.FILTER_TILT_SHIFT:
                return R.string.filter_tilt_shift;
            case PhotoFilterConfig.FILTER_THERMAL:
                return R.string.filter_thermal;
            case PhotoFilterConfig.FILTER_VHS:
                return R.string.filter_vhs;
            case PhotoFilterConfig.FILTER_ANAGLYPH:
                return R.string.filter_anaglyph;
            case PhotoFilterConfig.FILTER_DITHER:
                return R.string.filter_dither;
            case PhotoFilterConfig.FILTER_FISHEYE:
                return R.string.filter_fisheye;
            case PhotoFilterConfig.FILTER_KALEIDO:
                return R.string.filter_kaleido;
            case PhotoFilterConfig.FILTER_HDR_TONE:
                return R.string.filter_hdr;
            default:
                throw new IllegalArgumentException("Unknown filter: " + filter);
        }
    }

    /**
     * Apply the given filter to the state config and recomposite the preview
     */
    private void changeFilter(int filter) {
        if (mProgressDialog.isWorking() || mIsUpdatingFilterControls) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null || editorState.mFilterConfig.getFilter() == filter) {
            return;
        }
        pushUndoSnapshot(editorState);
        editorState.mFilterConfig.setFilter(filter);
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
        scheduleRecomposite();
    }

    /**
     * Apply the given strength to the state config and recomposite the preview
     */
    private void changeFilterStrength(int strength) {
        if (mProgressDialog.isWorking() || mIsUpdatingFilterControls) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null
                || editorState.mFilterConfig.getStrength() == strength) {
            return;
        }
        pushUndoSnapshot(editorState);
        editorState.mFilterConfig.setStrength(strength);
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
        scheduleRecomposite();
    }

    /**
     * Push the PRIOR config snapshot onto the undo stack and clear the redo
     * branch (a newly committed edit invalidates it). Must run BEFORE the
     * edit mutates the config.
     */
    private void pushUndoSnapshot(EditorState editorState) {
        editorState.mUndoRedoStacks.pushUndo(
                new PhotoFilterConfig(editorState.mFilterConfig));
        editorState.mUndoRedoStacks.clearRedo();
    }

    /**
     * Undo the newest filter/strength change: pop the prior config snapshot
     * and restore it. The restore runs through the editor state emission
     * (the controls re-reflect the restored config) plus the existing
     * recomposite path (no engine call outside it).
     */
    private void undoImageEdit() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        popAndRestoreConfig(editorState, true);
    }

    /**
     * Redo the newest undone filter/strength change, the exact mirror of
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
        popAndRestoreConfig(editorState, false);
    }

    /**
     * Pop the newest undo/redo config snapshot and restore it: the displaced
     * config is captured FIRST and pushed to the opposite stack (so the
     * redo/undo of this revert pops symmetrically), then the popped snapshot
     * is installed into the state (the config is never mutated in place by
     * the change handlers — a change replaces the fields of the live config,
     * the popped entry owns its copy alone after the pop) and the existing
     * recomposite path re-renders the preview.
     *
     * @param undo true to pop the undo stack, false to pop the redo stack
     */
    private void popAndRestoreConfig(EditorState editorState, boolean undo) {
        PhotoFilterConfig popped = undo ? editorState.mUndoRedoStacks.popUndo()
                : editorState.mUndoRedoStacks.popRedo();
        if (popped == null) {
            return;
        }
        PhotoFilterConfig displaced = new PhotoFilterConfig(editorState.mFilterConfig);
        if (undo) {
            editorState.mUndoRedoStacks.pushRedo(displaced);
        } else {
            editorState.mUndoRedoStacks.pushUndo(displaced);
        }
        editorState.mFilterConfig = popped;
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
        scheduleRecomposite();
    }

    /**
     * Reflect the undo/redo stacks in the buttons, disabled while a pipeline
     * runs behind the busy-guard (a recomposite never runs behind it, the
     * single-flight coalescing folds an undo's recomposite into the running
     * one)
     */
    private void updateUndoRedoControls() {
        if (mButtonUndo == null || mButtonRedo == null) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        UndoRedoStacks<PhotoFilterConfig> stacks =
                editorState == null ? null : editorState.mUndoRedoStacks;
        boolean working = mProgressDialog.isWorking();
        mButtonUndo.setEnabled(stacks != null && stacks.canUndo() && !working);
        mButtonRedo.setEnabled(stacks != null && stacks.canRedo() && !working);
    }

    /**
     * Reflect the state in the filter tiles and the strength slider, the
     * programmatic updates must not feed back into the change handlers
     */
    private void updateFilterControls(EditorState editorState) {
        if (mSliderFilterStrength == null) {
            return;
        }
        PhotoFilterConfig config = editorState.mFilterConfig;
        if (config == null) {
            config = new PhotoFilterConfig();
        }
        config.normalize();
        mIsUpdatingFilterControls = true;
        try {
            mSliderFilterStrength.setValue(config.getStrength());
        } finally {
            mIsUpdatingFilterControls = false;
        }
        updateFilterTiles(config);
    }

    /**
     * Recomposite the preview with the current filter config behind the
     * single-flight Rx key ({@link #DISPOSABLE_RECOMPOSITE}: a newer run
     * replaces and disposes the older one). The config is snapshotted per
     * run and the preview is handed to the task as a main-thread copy:
     * apply never mutates its input, but a dispose on the main thread would
     * recycle the retained base while the background run reads it — the
     * per-run copy with the single-owner handoff closes exactly that race.
     * <p>
     * Skip-if-busy: while a run is in flight no second pipeline is started,
     * the newest request is coalesced (a pending flag) and the running
     * completion re-schedules it — the denoise takes seconds, a slider drag
     * would otherwise queue one pipeline per detent. The run is reported by
     * the unobtrusive {@link #mProgressRender}, never the modal dialog.
     */
    private void scheduleRecomposite() {
        if (mRxDisposer == null || mRecompositing == null) {
            // the page is already disposed (or not yet wired), nothing to
            // schedule
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null || mPreviewBase == null) {
            // no state or the initial load is still running (its completion
            // recomposites), nothing to do yet
            return;
        }
        if (!mRecompositing.compareAndSet(false, true)) {
            // a recomposite is running, coalesce this request: the running
            // completion re-runs once with the state's then-current config
            mRecompositePending.set(true);
            showRecompositeProgress();
            return;
        }
        showRecompositeProgress();
        PhotoFilterConfig config = new PhotoFilterConfig(editorState.mFilterConfig);
        // identical copy of the preview for the background task, taken on
        // the main thread so the retained base is never touched off-thread
        Bitmap previewCopy = mPreviewBase.copy(mPreviewBase.getConfig(), false);
        // single-owner handoff: the task takes the copy out of the holder
        // when it starts (and recycles it in its finally), the dispose
        // cleanup takes it when the task never started — a dispose racing
        // the task start can neither double-recycle nor leak the copy
        AtomicReference<Bitmap> previewHolder = new AtomicReference<>(previewCopy);
        // delivered/pending dispose protection: the result is parked the
        // moment the task produced it, a dispose before the delivery
        // recycles it instead of leaking it
        AtomicBoolean delivered = new AtomicBoolean(false);
        AtomicBoolean disposed = new AtomicBoolean(false);
        AtomicReference<Bitmap> pendingResult = new AtomicReference<>();
        mRxDisposer.add(DISPOSABLE_RECOMPOSITE, Single.fromCallable(() -> {
                    Bitmap filtered = recompositeTask(config, previewHolder);
                    if (filtered == null) {
                        // the run was dropped (disposed or no preview), the
                        // caller-side cleanup already handled everything
                        return null;
                    }
                    pendingResult.set(filtered);
                    if (disposed.get()
                            && pendingResult.compareAndSet(filtered, null)) {
                        // the dispose taker ran while the result was still
                        // being produced (its getAndSet found the empty
                        // holder): self-release here instead, the CAS
                        // against the taker's getAndSet keeps the release
                        // exactly-once
                        filtered.recycle();
                    }
                    return filtered;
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
                    Bitmap claimedCopy = previewHolder.getAndSet(null);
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
                .subscribe((filtered, throwable) -> {
                    delivered.set(true);
                    pendingResult.set(null);
                    if (throwable != null) {
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                    } else if (filtered != null) {
                        setDisplayBitmap(filtered);
                        showResult(filtered);
                    }
                    // the run is over: release the busy flag FIRST, then
                    // pick up a coalesced request (it re-reads the state's
                    // newest config) or close the inline progress
                    mRecompositing.set(false);
                    if (mRecompositePending.getAndSet(false)) {
                        scheduleRecomposite();
                    } else {
                        hideRecompositeProgress();
                    }
                }));
    }

    /**
     * Run the recomposite on a background thread: take the preview copy
     * handed over by {@link #scheduleRecomposite()} and apply the filter
     * with the snapshotted config. apply never mutates or recycles its
     * input, the returned filtered bitmap ownership moves to the caller
     * (the Rx delivery shows it — or recycles it when the state already
     * moved past it, a superseded/disposed run recycles it), the preview
     * copy is recycled here on every path.
     */
    private Bitmap recompositeTask(PhotoFilterConfig config,
                                   AtomicReference<Bitmap> previewHolder) {
        if (mEditorState.getValue() == null) {
            return null;
        }
        Bitmap preview = previewHolder.getAndSet(null);
        if (preview == null) {
            // the dispose cleanup claimed the copy first (the page was
            // disposed before this task could take it), the run is dropped
            return null;
        }
        try {
            if (mIsDisposed) {
                // the page was disposed while this recomposite was queued or
                // starting: drop the run (the finally below recycles the
                // preview copy; the disposed Rx chain never delivers the
                // result to the dead page)
                return null;
            }
            return mPhotoFiltersEngine.apply(preview, config);
        } finally {
            if (preview != null) {
                preview.recycle();
            }
        }
    }

    /**
     * Show the unobtrusive recomposite progress (a no-op when the view is
     * already gone)
     */
    private void showRecompositeProgress() {
        if (mProgressRender != null) {
            mProgressRender.setVisibility(View.VISIBLE);
        }
    }

    /**
     * Hide the unobtrusive recomposite progress (a no-op when the view is
     * already gone)
     */
    private void hideRecompositeProgress() {
        if (mProgressRender != null) {
            mProgressRender.setVisibility(View.GONE);
        }
    }

    /**
     * Cancel click handler of a CHECKPOINT-LESS pipeline dialog (the load,
     * the save and the share have no engine checkpoint, the recomposite
     * deliberately runs without this dialog): dispose the pipeline, hide the
     * dialog and restore the controls
     */
    private void onPipelineCancelRequested(String rxKey) {
        mRxDisposer.dispose(rxKey);
        mProgressDialog.hide();
        updateUndoRedoControls();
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
                    .setMessage(R.string.msg_discard_photo_filter_changes)
                    .setPositiveButton(android.R.string.ok, (dialog, which) -> mNavigator.pop())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return NavBackPressResult.noPop();
        }
        return NavBackPressResult.pop();
    }

    /**
     * Save the filtered image to the gallery: the filter is applied at the
     * full resolution (the config is never serialized with a bitmap, always
     * rebuilt) before the result is inserted.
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
        // the save is a checkpoint-less decode + filter + insert pipeline,
        // the dialog cancel DISPOSES it (the in-flight task's delivery is
        // cut)
        mProgressDialog.show(false, 0, activity.getString(R.string.saving_progress, 1, 1),
                () -> onPipelineCancelRequested("saveImage"));
        // snapshot of the config, the task works on its own copy (a filter
        // or strength change during the save stays in the current config,
        // the saved image is exactly this snapshot)
        PhotoFilterConfig config = new PhotoFilterConfig(editorState.mFilterConfig);
        mRxDisposer.add("saveImage", Single.fromCallable(() ->
                        saveTask(editorState.mSourceUri, config))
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
                                activity.getString(R.string.title_photo_filter)));
                    }
                }));
    }

    /**
     * Decode the source at the full resolution, apply the filter and insert
     * the result into the gallery (JPEG). Runs on a background thread. Both
     * the decoded input and the filtered result are recycled here on every
     * path (apply never consumes its input).
     */
    @SuppressLint("MissingPermission")
    private boolean saveTask(String sourceUri, PhotoFilterConfig config) {
        Bitmap fullBitmap = null;
        Bitmap resultBitmap = null;
        try {
            fullBitmap = mImageHelper.decodeFullBitmap(Uri.parse(sourceUri));
            resultBitmap = mPhotoFiltersEngine.apply(fullBitmap, config);
            String title = "photo_filter_" + System.currentTimeMillis() + ".jpg";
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
     * Share the filtered image: the filter is applied at the full
     * resolution and the result is written to a temp file (JPEG) to be
     * shared.
     */
    private void shareImage() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        EditorState editorState = mEditorState.getValue();
        mProgressDialog.show(false, 0, activity.getString(R.string.preparing_share),
                () -> onPipelineCancelRequested("shareImage"));
        // snapshot of the config, the task works on its own copy (see saveImage)
        PhotoFilterConfig config = new PhotoFilterConfig(editorState.mFilterConfig);
        mRxDisposer.add("shareImage", Single.fromCallable(() ->
                        buildShareFile(editorState.mSourceUri, config))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((file, throwable) -> {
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
                        mLastShareFile = file;
                        UiUtils.shareFile(activity, file,
                                activity.getString(R.string.share), "image/jpeg");
                    }
                }));
    }

    /**
     * Build the temp file of the filtered image to be shared. Runs on a
     * background thread. Both the decoded input and the filtered result are
     * recycled here on every path (apply never consumes its input).
     */
    private File buildShareFile(String sourceUri, PhotoFilterConfig config) {
        Bitmap fullBitmap = null;
        Bitmap resultBitmap = null;
        try {
            fullBitmap = mImageHelper.decodeFullBitmap(Uri.parse(sourceUri));
            resultBitmap = mPhotoFiltersEngine.apply(fullBitmap, config);
            return mImageHelper.createImageTempFile(
                    SHARE_FILE_PREFIX + System.currentTimeMillis() + ".jpg",
                    resultBitmap, Bitmap.CompressFormat.JPEG,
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
            if (resultBitmap != null) {
                resultBitmap.recycle();
            }
            if (fullBitmap != null) {
                fullBitmap.recycle();
            }
        }
    }
}
