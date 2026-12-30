package m.co.rh.id.a_jarwis.app.ui.page.editor;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Bitmap;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.AppCompatImageButton;
import androidx.appcompat.widget.AppCompatImageView;
import androidx.appcompat.widget.AppCompatTextView;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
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
import m.co.rh.id.a_jarwis.ml_engine.provider.component.DepthEngine;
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
 * Interactive lens blur editor (a dedicated whole-image workflow, opened
 * from its own home tile — NOT a mode of the portrait editor): applies the
 * depth-aware bokeh of {@link DepthEngine} to every picked image. Pure
 * monocular depth, no person segmentation is involved at all — the whole
 * image is blurred in graduated layers and the layers are blended per pixel
 * by the estimated closeness map (far = strongest blur, near = sharp), so
 * any photo works: landscapes, food, product shots.
 * <p>
 * Per image the user only tunes a blur strength slider (the BlurConfig 1..5
 * range); the depth map is estimated once per image in the preparation pass
 * and engine-cached by the image index, so strength toggles re-blend without
 * re-running the inference. The preview renders at a downscaled preview
 * resolution, the save/share re-reads the cached depth (just-in-time
 * full resolution estimation when the cache is empty) and always exports
 * JPEG. The model download gate lives in {@code HomeWorkflow} before this
 * page is pushed, so the page can assume the depth model is present.
 */
public class LensBlurEditorPage extends StatefulView<Activity> implements RequireComponent<Provider>, NavOnBackPressed<Activity>, View.OnClickListener, ZoomPanController.CompareHost {

    private static final String TAG = "LensBlurEditorPage";

    /**
     * Max dimension (longest side) of the decoded preview bitmap shown on the editor
     */
    private static final int PREVIEW_MAX_DIM = 1280;
    /**
     * File name prefix of the temp file created for sharing an edited image
     */
    private static final String SHARE_FILE_PREFIX = "lensblur_share_";
    /**
     * File name prefix of the private cache copy of a picked image, created once
     * per image at preparation time because content uri grants are ephemeral and
     * do not survive a process restart
     */
    private static final String EDITOR_SOURCE_PREFIX = "lens_blur_editor_source_";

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
         * state (the strength is the only user-editable field, the snapshot
         * covers the whole state holder anyway)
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
         * true when the preparation pass ran for the image (the depth map is
         * engine-cached or the preparation failed and the display/save
         * pipelines retry the estimation just in time), null means the image
         * has not been prepared yet
         */
        private Boolean mPrepared;
        /**
         * Blur strength (BlurConfig range)
         */
        private int mStrength;

        private Boolean getPrepared() {
            return mPrepared;
        }

        private void setPrepared(Boolean prepared) {
            mPrepared = prepared;
        }

        private int getStrength() {
            return mStrength;
        }

        private void setStrength(int strength) {
            mStrength = strength;
        }

        /**
         * @return a copy of this edit state (primitive/boxed fields only,
         * the plain value copy is the deep copy)
         */
        private ImageEditState snapshot() {
            ImageEditState snapshot = new ImageEditState();
            snapshot.mPrepared = mPrepared;
            snapshot.mStrength = mStrength;
            return snapshot;
        }
    }

    /**
     * Display result of the currently displayed image, never serialized
     * (bitmaps must not be in the navigator snapshot)
     */
    private static class ResultCache {
        private final int mImageIndex;
        private final int mStrength;
        private final Bitmap mResult;
        /**
         * The un-blended base preview this result was built from, the
         * hold-to-compare source. The ownership moves to the page compare
         * cache on acceptance.
         */
        private Bitmap mBasePreview;

        private ResultCache(int imageIndex, int strength, Bitmap result) {
            mImageIndex = imageIndex;
            mStrength = strength;
            mResult = result;
        }
    }

    /**
     * Preparation state of a single image, used while the preparation pipeline is running
     */
    private static class PreparedImage {
        private final int mIndex;
        /**
         * Private cache copy of the source image created during preparation when
         * the source uri is not a file uri, null when the source is already a
         * file uri or the copy failed (the original uri keeps being used)
         */
        private File mSourceFile;

        private PreparedImage(int index) {
            mIndex = index;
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
    private transient DepthEngine mDepthEngine;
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
    private transient MaterialButton mButtonUndo;
    private transient MaterialButton mButtonRedo;
    private transient Slider mSliderBlurStrength;
    /**
     * Busy-guard progress dialog of the editor pipelines (see
     * {@link EditorProgressDialog}), its isWorking is the gate every
     * pipeline relies on
     */
    private transient EditorProgressDialog mProgressDialog;

    // runtime
    private transient ResultCache mResultCache;
    /**
     * The composited bitmap currently shown on mImageView
     */
    private transient Bitmap mDisplayBitmap;
    /**
     * Transient compare cache: the un-blended base preview of the currently
     * displayed result, the hold-to-compare source. Recycled when replaced
     * (guarded by the compare end) and on dispose, never serialized.
     */
    private transient Bitmap mComparePreview;
    private transient boolean mIsPreparing;
    private transient int mPreparationProgressCount;
    private transient ArrayList<SaveResult> mSaveResults;
    private transient File mLastShareFile;
    /**
     * Private cache copies of the picked images created by this session,
     * never serialized. Deleted on dispose, a process death leaves them in
     * place so the restored snapshot can still read them (stale leftovers are
     * purged by age in a later session)
     */
    private transient ArrayList<File> mSessionSourceFiles;

    public LensBlurEditorPage() {
        mEditorState = new SerialBehaviorSubject<>();
        mSessionSourceFiles = new ArrayList<>();
    }

    @Override
    public void provideComponent(Provider provider) {
        mSvProvider = provider.get(IStatefulViewProvider.class);
        mLogger = mSvProvider.get(ILogger.class);
        mExecutorService = mSvProvider.get(ExecutorService.class);
        mRxDisposer = mSvProvider.get(RxDisposer.class);
        mDepthEngine = mSvProvider.get(DepthEngine.class);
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
        View rootView = activity.getLayoutInflater().inflate(R.layout.page_lens_blur_editor, container, false);
        // the busy-guard progress dialog component is created before the
        // first pipeline can start (the preparation below shows it)
        mProgressDialog = new EditorProgressDialog(activity, R.string.title_lens_blur);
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
        mContainerPager = rootView.findViewById(R.id.container_pager);
        mTextImagePager = rootView.findViewById(R.id.text_image_pager);
        mButtonPrevImage = rootView.findViewById(R.id.button_prev_image);
        mButtonPrevImage.setOnClickListener(this);
        mButtonNextImage = rootView.findViewById(R.id.button_next_image);
        mButtonNextImage.setOnClickListener(this);
        mButtonUndo = rootView.findViewById(R.id.button_undo);
        mButtonUndo.setOnClickListener(this);
        mButtonRedo = rootView.findViewById(R.id.button_redo);
        mButtonRedo.setOnClickListener(this);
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
                // applied on stop tracking so the blurred image is not rebuilt
                // on every tick
                EditorState editorState = mEditorState.getValue();
                if (editorState == null || editorState.mCurrentIndex != mTrackedImageIndex) {
                    // the user switched to another image meanwhile, skip the apply
                    return;
                }
                changeBlurStrength(Math.round(slider.getValue()));
            }
        });
        View saveButton = rootView.findViewById(R.id.button_save);
        saveButton.setOnClickListener(this);
        View shareButton = rootView.findViewById(R.id.button_share);
        shareButton.setOnClickListener(this);
        mRxDisposer.add("createView_onEditorStateChanged", mEditorState.getSubject()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::onEditorStateChanged));
        if (mEditorState.getValue() == null) {
            // first open, parse the picked image uris and prepare each image
            mEditorState.onNext(parseRouteArgs());
        }
        // prepare the images that have not been prepared yet (prepared == null),
        // on restore (e.g. process death in the middle of the preparation) only
        // the pending images are re-prepared, the prepared ones keep their
        // persisted states (the engine depth cache is empty then, the display
        // pipeline re-estimates just in time)
        startPreparation(mEditorState.getValue());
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
        if (mDepthEngine != null) {
            // the session depth maps are released so the same keys of a later
            // session never read the maps of this session's images
            mDepthEngine.releaseAllDepths();
            // the depth processor's native dnn workspace (~480-550 MB) must
            // not outlive the lens blur session (the mandatory
            // release-on-dispose + nudge pattern), the next session lazily
            // re-parses the model file
            mDepthEngine.releaseProcessor();
        }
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
        mImageView = null;
        mContainerPager = null;
        mTextImagePager = null;
        mButtonPrevImage = null;
        mButtonNextImage = null;
        mButtonUndo = null;
        mButtonRedo = null;
        mSliderBlurStrength = null;
        if (mSvProvider != null) {
            mSvProvider.dispose();
            mSvProvider = null;
        }
        mLogger = null;
        mExecutorService = null;
        mRxDisposer = null;
        mDepthEngine = null;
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
        // hold-to-compare peek: swap the un-blended base preview in, the
        // controller derives the display matrix from its own fit while
        // preserving the current zoom
        if (mZoomPanController != null && mComparePreview != null) {
            mZoomPanController.startCompare(mComparePreview);
        }
    }

    @Override
    public void onCompareEnd() {
        // the peek reverts to the blended result, guarded (a no-op when the
        // compare was already ended internally)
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
        updateStrengthControls(editorState);
        updateUndoRedoControls();
        if (mIsPreparing) {
            // the preparation pipeline shows the progress dialog and the image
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
        int strength = getImageStrength(editorState, index);
        ResultCache resultCache = mResultCache;
        if (resultCache != null && resultCache.mImageIndex == index
                && resultCache.mStrength == strength) {
            showResult(resultCache.mResult);
            return;
        }
        if (editorState.mImageEditStates.get(index).getPrepared() != null) {
            // prepared already (a switch back or a snapshot restore), the
            // depth map is either engine-cached or re-estimated just in time
            prepareResult(editorState, index, strength);
        } else {
            // only reachable when the createView preparation completed without
            // covering this image, retry the preparation then
            startPreparation(editorState);
        }
    }

    /**
     * Prepare the images that have not been prepared yet (prepared == null),
     * copies each content uri to a private cache file and runs the depth
     * inference at the preview resolution of each image (engine-cached by the
     * image index)
     */
    private void startPreparation(EditorState editorState) {
        ArrayList<Integer> pendingIndexes = new ArrayList<>();
        for (int i = 0; i < editorState.mUris.size(); i++) {
            if (editorState.mImageEditStates.get(i).getPrepared() == null) {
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
        // the preparation is a checkpoint-less decode + depth inference
        // pipeline (the DepthEngine facade carries no CancelledCheck), the
        // dialog cancel DISPOSES it (the in-flight task's delivery is cut)
        mProgressDialog.show(true, total,
                activity.getString(R.string.loading_images_progress,
                        mPreparationProgressCount, total),
                () -> onPreparationCancelRequested());
        mRxDisposer.add("startPreparation", Flowable.fromIterable(pendingIndexes)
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
                            // a catastrophic scheduler error must not leave a blank editor,
                            // the remaining images keep their states untouched
                            displayCurrentImage(mEditorState.getValue());
                            mLogger.e(TAG, throwable.getMessage(), throwable);
                        },
                        () -> {
                            mIsPreparing = false;
                            mProgressDialog.hide();
                            displayCurrentImage(mEditorState.getValue());
                            updateUndoRedoControls();
                        }
                ));
    }

    /**
     * Cancel click handler of the CHECKPOINT-LESS preparation dialog:
     * dispose the running preparation, reset the preparation gate (the
     * display stays blocked by it otherwise, the cancelled delivery would
     * never clear it) and hide the dialog. The pending images stay
     * un-prepared — a later display pass re-prepares them (the depth is
     * estimated just in time), no auto-restart runs here so the cancel
     * actually cancels.
     */
    private void onPreparationCancelRequested() {
        mRxDisposer.dispose("startPreparation");
        mIsPreparing = false;
        mProgressDialog.hide();
        updateUndoRedoControls();
    }

    /**
     * Decode the downscaled preview of the image at the given index, copy the
     * content uri to a private cache file and estimate its depth map. Runs on
     * a background thread.
     */
    private PreparedImage prepareImageTask(EditorState editorState, int index) {
        PreparedImage preparedImage = new PreparedImage(index);
        Bitmap preview = null;
        try {
            Uri sourceUri = Uri.parse(editorState.mUris.get(index));
            // content uri grants are ephemeral and die with the process, copy the
            // image to a private cache file once so the editor still works after a
            // process restart (the snapshot persists the file uri, see onImagePrepared)
            if (!"file".equals(sourceUri.getScheme())) {
                preparedImage.mSourceFile = mFileHelper.copySourceToTempFile(
                        EDITOR_SOURCE_PREFIX + index + ".jpg", sourceUri);
            }
            Uri uri = preparedImage.mSourceFile != null
                    ? Uri.fromFile(preparedImage.mSourceFile) : sourceUri;
            preview = mImageHelper.decodeDownscaledBitmap(uri, PREVIEW_MAX_DIM);
            // the depth map is warmed under the image index inside the
            // engine (no handle is returned), the display and the strength
            // toggles reuse it instead of re-running the inference
            mDepthEngine.prepareDepth(index, preview);
        } catch (Exception | OutOfMemoryError e) {
            // keep the editor usable for the remaining images, the image is
            // marked prepared anyway so the display/save pipelines retry the
            // depth estimation just in time instead of looping the preparation
            mLogger.e(TAG, e.getMessage(), e);
        } finally {
            if (preview != null) {
                preview.recycle();
            }
        }
        return preparedImage;
    }

    private void onImagePrepared(EditorState editorState, PreparedImage preparedImage) {
        ImageEditState imageEditState = editorState.mImageEditStates.get(preparedImage.mIndex);
        imageEditState.setPrepared(Boolean.TRUE);
        if (preparedImage.mSourceFile != null) {
            // replace the ephemeral content uri with the private copy uri on the
            // main thread before the state emission, so the snapshot persists the
            // file uri and every later step (preview rebuild, save, share, restore)
            // reads the copy
            editorState.mUris.set(preparedImage.mIndex,
                    Uri.fromFile(preparedImage.mSourceFile).toString());
            if (mSessionSourceFiles == null) {
                // belt-and-braces against a deserialized instance (the list is
                // normally re-initialized in provideComponent)
                mSessionSourceFiles = new ArrayList<>();
            }
            mSessionSourceFiles.add(preparedImage.mSourceFile);
        }
        mEditorState.onNext(editorState);
    }

    /**
     * Composite the displayed image at the preview resolution, a rebuild only
     * re-decodes the preview and re-blends (the depth map stays cached), the
     * inference is not re-run
     */
    private void prepareResult(EditorState editorState, int index, int strength) {
        Activity activity = mNavigator.getActivity();
        // the re-blend is checkpoint-less (the depth map is engine-cached by
        // the image index, the blend is a pure OpenCV run), the dialog
        // cancel DISPOSES it and the previous display stays
        mProgressDialog.show(false, 0, activity.getString(R.string.loading_image),
                () -> onPipelineCancelRequested("prepareResult"));
        mRxDisposer.add("prepareResult", Single.fromCallable(() ->
                        buildResult(editorState, index, strength))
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
                            || resultCache.mStrength != getImageStrength(currentState, resultCache.mImageIndex)) {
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
                }));
    }

    /**
     * Build the display result of the image at the given index. Runs on a
     * background thread: decodes the preview and blends the depth-aware
     * bokeh over the whole image, the engine resolves the per-key cached
     * map internally (estimated just in time when the key has no entry yet).
     */
    private ResultCache buildResult(EditorState editorState, int index, int strength)
            throws IOException {
        Uri uri = Uri.parse(editorState.mUris.get(index));
        Bitmap preview = mImageHelper.decodeDownscaledBitmap(uri, PREVIEW_MAX_DIM);
        try {
            float previewScale = computePreviewScale(uri, preview);
            Bitmap result = mDepthEngine.lensBlurBackground(index, preview,
                    strength, previewScale);
            // the un-blended preview is kept as the hold-to-compare source,
            // its ownership moves into the ResultCache
            ResultCache resultCache = new ResultCache(index, strength, result);
            resultCache.mBasePreview = preview;
            preview = null;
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
     * Apply the given strength to the currently displayed image so the result
     * cache becomes stale and the preview rebuild triggers through the editor
     * state emission
     */
    private void changeBlurStrength(int strength) {
        if (mProgressDialog.isWorking()) {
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
     * Undo the newest strength change of the CURRENT image: pop its prior
     * snapshot and restore it. The restore runs through the editor state
     * emission: the existing re-blend display path rebuilds the preview with
     * the engine-cached depth map (no re-inference).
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
     * Redo the newest undone strength change of the CURRENT image, the exact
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
     * snapshot is installed wholesale (it is a value copy owned solely by
     * its entry after the pop) and the state emission triggers the existing
     * re-blend display path.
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

    /**
     * Reflect the strength of the currently displayed image on the slider,
     * the programmatic setValue does not fire the slider touch listener, so
     * no feedback guard is needed here
     */
    private void updateStrengthControls(EditorState editorState) {
        if (mSliderBlurStrength == null) {
            return;
        }
        mSliderBlurStrength.setValue(
                getImageStrength(editorState, editorState.mCurrentIndex));
    }

    private NavBackPressResult handleBack() {
        if (mProgressDialog.isWorking()) {
            // a preparation/prepare/save is running, the back press is ignored
            return NavBackPressResult.noPop();
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState != null && editorState.mHasUnsavedChanges) {
            Activity activity = mNavigator.getActivity();
            new AlertDialog.Builder(activity)
                    .setTitle(R.string.title_discard_changes)
                    .setMessage(R.string.msg_discard_lens_blur_changes)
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
        if (editorState == null) {
            return;
        }
        int total = editorState.mUris.size();
        mSaveResults = new ArrayList<>();
        // the save is a checkpoint-less decode + blend + insert pipeline, the
        // dialog cancel DISPOSES it (the in-flight task's delivery is cut)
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
     * Cancel click handler of a CHECKPOINT-LESS pipeline dialog (the
     * re-blend, the save and the share have no engine checkpoint): dispose
     * the pipeline, hide the dialog and restore the controls
     */
    private void onPipelineCancelRequested(String rxKey) {
        mRxDisposer.dispose(rxKey);
        mProgressDialog.hide();
        updateUndoRedoControls();
    }

    /**
     * Clear the unsaved-changes state through the editor state subject when the
     * whole batch finished without any failure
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
     * Save the image at the given index to the gallery. The engine resolves
     * the per-key cached map internally (just-in-time full resolution
     * estimation when the key has no cached entry, e.g. after a process
     * death restore). Runs on a background thread.
     */
    @SuppressLint("MissingPermission")
    private SaveResult saveImageTask(EditorState editorState, int index) {
        SaveResult saveResult = new SaveResult(index);
        try {
            Uri uri = Uri.parse(editorState.mUris.get(index));
            Bitmap fullBitmap = mImageHelper.decodeFullBitmap(uri);
            Bitmap resultBitmap = null;
            try {
                resultBitmap = buildLensBlurBitmap(editorState, index, fullBitmap);
                String title = buildSavedImageTitle(index);
                String stringUrl = mMediaHelper.insertImage(resultBitmap, title, title,
                        Bitmap.CompressFormat.JPEG,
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
     * Full resolution lens blur of the given bitmap, shared by the save and
     * the share pipeline. The engine resolves the per-key cached map
     * internally (typically the cached preview-resolution map resized to the
     * full resolution inside the blend; a just-in-time full resolution
     * estimation runs when the key has no cached entry). No depth handle is
     * returned to the page.
     *
     * @return the lens blur result bitmap (ARGB_8888)
     */
    private Bitmap buildLensBlurBitmap(EditorState editorState, int index,
                                       Bitmap fullBitmap) {
        return mDepthEngine.lensBlurBackground(index, fullBitmap,
                getImageStrength(editorState, index), 1f);
    }

    /**
     * @return the gallery file title of the saved image, always JPEG because
     * the depth blend result is opaque
     */
    private String buildSavedImageTitle(int index) {
        return "lensblur_" + (index + 1) + "_" + System.currentTimeMillis() + ".jpg";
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
        if (editorState == null) {
            return;
        }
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
                                activity.getString(R.string.share),
                                "image/jpeg");
                    }
                }));
    }

    /**
     * Composite the currently displayed image at the full resolution and write
     * it to a temp file to be shared (always JPEG). Runs on a background thread.
     */
    private File buildShareFile(EditorState editorState, int index) {
        try {
            Uri uri = Uri.parse(editorState.mUris.get(index));
            Bitmap fullBitmap = mImageHelper.decodeFullBitmap(uri);
            Bitmap resultBitmap = null;
            try {
                resultBitmap = buildLensBlurBitmap(editorState, index, fullBitmap);
                return mImageHelper.createImageTempFile(
                        SHARE_FILE_PREFIX + System.currentTimeMillis() + ".jpg",
                        resultBitmap, Bitmap.CompressFormat.JPEG,
                        mSettingsSharedPreferences.getSaveQuality());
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
