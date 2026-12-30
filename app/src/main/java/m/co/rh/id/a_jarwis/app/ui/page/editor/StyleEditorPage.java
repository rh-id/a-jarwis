package m.co.rh.id.a_jarwis.app.ui.page.editor;

import m.co.rh.id.a_jarwis.app.ui.page.common.ModelDownloadDialog;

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

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.AppCompatImageButton;
import androidx.appcompat.widget.AppCompatImageView;
import androidx.appcompat.widget.AppCompatTextView;
import androidx.core.content.ContextCompat;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;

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
import m.co.rh.id.a_jarwis.app.ui.component.UndoRedoStacks;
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
import m.co.rh.id.a_jarwis.ml_engine.model.PipelineCancelledException;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.STEngine;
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
 * Interactive neural style transfer editor.
 * Shows each picked image with a row of style tiles, tapping a style renders
 * a live stylized preview of the image on a downscaled bitmap. The save/share
 * applies the selected style at the full resolution before writing the result
 * to the gallery/temp file.
 */
public class StyleEditorPage extends StatefulView<Activity> implements RequireComponent<Provider>, NavOnBackPressed<Activity>, View.OnClickListener, ZoomPanController.CompareHost {

    private static final String TAG = "StyleEditorPage";

    /**
     * Theme constant meaning no style applied (the original image is shown)
     */
    private static final int THEME_NONE = 0;
    /**
     * Max dimension (longest side) of the decoded preview bitmap shown on the editor
     */
    private static final int PREVIEW_MAX_DIM = 1280;
    /**
     * Size (in dip) of a style tile thumbnail
     */
    private static final int STYLE_THUMB_DIP = 64;
    /**
     * File name prefix of the temp file created for sharing an edited image
     */
    private static final String SHARE_FILE_PREFIX = "steditor_share_";
    /**
     * File name prefix of the private cache copy of a picked image, created once
     * per image at load time because content uri grants are ephemeral and
     * do not survive a process restart
     */
    private static final String EDITOR_SOURCE_PREFIX = "st_editor_source_";

    /**
     * Serializable editor state of this page,
     * only holds serializable fields (strings, boxed types and primitive arrays)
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
         * death. Every entry is the PRIOR snapshot of one image tagged with
         * the batch id of the committed edit: a single style pick pushes a
         * one-image batch, the apply-to-all bulk op pushes the SAME id to
         * EVERY affected image's stack so one undo reverts the whole bulk op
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
     * One undo/redo entry of a single image: the snapshot of the image's
     * edit state plus the batch id of the committed edit (the id groups a
     * bulk op's sibling entries across the per-image stacks so a single
     * undo reverts the whole bulk op)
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
         * Selected neural style transfer theme,
         * {@link #THEME_NONE} means the original image without any style
         */
        private int mSelectedTheme;
        /**
         * Known image dimension (longest-side preview decode basis),
         * zero means the image has not been loaded yet
         */
        private int mPreviewWidth;
        private int mPreviewHeight;

        /**
         * @return a copy of this edit state (primitive fields only, the
         * plain value copy is the deep copy)
         */
        private ImageEditState snapshot() {
            ImageEditState snapshot = new ImageEditState();
            snapshot.mSelectedTheme = mSelectedTheme;
            snapshot.mPreviewWidth = mPreviewWidth;
            snapshot.mPreviewHeight = mPreviewHeight;
            return snapshot;
        }
    }

    /**
     * Runtime preview cache of the currently displayed image,
     * never serialized (bitmaps must not be in the navigator snapshot)
     */
    private static class PreviewCache {
        private final int mImageIndex;
        private final int mTheme;
        private final Bitmap mOriginalPreview;
        /**
         * Stylized version of {@link #mOriginalPreview},
         * null when no style is applied or the style model was not downloaded yet
         */
        private final Bitmap mStyledPreview;

        private PreviewCache(int imageIndex, int theme,
                             Bitmap originalPreview, Bitmap styledPreview) {
            mImageIndex = imageIndex;
            mTheme = theme;
            mOriginalPreview = originalPreview;
            mStyledPreview = styledPreview;
        }
    }

    /**
     * Load result of a single image, used while the initial load pipeline is running
     */
    private static class LoadedImage {
        private final int mIndex;
        /**
         * Private cache copy of the source image created during load when
         * the source uri is not a file uri, null when the source is already a
         * file uri or the copy failed (the original uri keeps being used)
         */
        private File mSourceFile;
        private int mPreviewWidth;
        private int mPreviewHeight;

        private LoadedImage(int index) {
            mIndex = index;
        }
    }

    /**
     * Save result of a single image, used while the save pipeline is running
     */
    private static class SaveResult {
        private static final int STATUS_SAVED = 1;
        private static final int STATUS_FAILED = 2;
        private static final int STATUS_NO_STYLE = 3;

        private final int mIndex;
        private int mStatus;

        private SaveResult(int index) {
            mIndex = index;
        }
    }

    /**
     * Runtime holder of a single style tile view built in code
     */
    private static class StyleTile {
        private final int mTheme;
        private final View mRoot;
        private final View mBadge;

        private StyleTile(int theme, View root, View badge) {
            mTheme = theme;
            mRoot = root;
            mBadge = badge;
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
    private transient STEngine mSTEngine;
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
    private transient ProgressBar mProgressRender;
    private transient LinearLayout mContainerStyle;
    private transient View mContainerPager;
    private transient AppCompatTextView mTextImagePager;
    private transient AppCompatImageButton mButtonPrevImage;
    private transient AppCompatImageButton mButtonNextImage;
    private transient MaterialButton mButtonApplyAll;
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
    private transient boolean mIsRendering;
    private transient boolean mIsLoading;
    private transient int mLoadProgressCount;
    private transient ArrayList<SaveResult> mSaveResults;
    private transient File mLastShareFile;
    private transient ArrayList<StyleTile> mStyleTiles;
    /**
     * Private cache copies of the picked images created by this session,
     * never serialized. Deleted on dispose, a process death leaves them in
     * place so the restored snapshot can still read them (stale leftovers are
     * purged by age in a later session)
     */
    private transient ArrayList<File> mSessionSourceFiles;
    /**
     * Per-session availability cache of the style models (index 0 is unused,
     * THEME_NONE has no model), populated lazily by
     * {@link #isModelAvailable(int)} and refreshed when a model download
     * completes, so the tile updates do not run disk checks on every state
     * emission
     */
    private transient boolean[] mModelAvailabilityCache;

    public StyleEditorPage() {
        mEditorState = new SerialBehaviorSubject<>();
        mSessionSourceFiles = new ArrayList<>();
    }

    @Override
    public void provideComponent(Provider provider) {
        mSvProvider = provider.get(IStatefulViewProvider.class);
        mLogger = mSvProvider.get(ILogger.class);
        mExecutorService = mSvProvider.get(ExecutorService.class);
        mRxDisposer = mSvProvider.get(RxDisposer.class);
        mSTEngine = mSvProvider.get(STEngine.class);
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
        View rootView = activity.getLayoutInflater().inflate(R.layout.page_style_editor, container, false);
        // the busy-guard progress dialog component is created before the
        // first pipeline can start (the initial load below shows it)
        mProgressDialog = new EditorProgressDialog(activity, R.string.title_nst_apply_image);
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
        mProgressRender = rootView.findViewById(R.id.progress_render);
        mContainerStyle = rootView.findViewById(R.id.container_style);
        buildStyleTiles(activity);
        mContainerPager = rootView.findViewById(R.id.container_pager);
        mTextImagePager = rootView.findViewById(R.id.text_image_pager);
        mButtonPrevImage = rootView.findViewById(R.id.button_prev_image);
        mButtonPrevImage.setOnClickListener(this);
        mButtonNextImage = rootView.findViewById(R.id.button_next_image);
        mButtonNextImage.setOnClickListener(this);
        mButtonApplyAll = rootView.findViewById(R.id.button_apply_all);
        mButtonApplyAll.setOnClickListener(this);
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
            // first open, parse the picked image uris
            mEditorState.onNext(parseRouteArgs());
        }
        // load the images whose dimension is not known yet (mPreviewWidth == 0),
        // on restore (e.g. process death in the middle of the load) only the pending
        // images are re-loaded, the loaded ones keep their persisted file uris
        // and the subscription above re-decodes their preview without re-loading
        startInitialLoad(mEditorState.getValue());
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
        mProgressRender = null;
        if (mZoomPanController != null) {
            // close a pending compare display before any bitmap is recycled
            mZoomPanController.endCompare();
            mZoomPanController.detach();
            mZoomPanController = null;
        }
        recyclePreviewCache();
        if (mLastShareFile != null) {
            mLastShareFile.delete();
            mLastShareFile = null;
        }
        if (mSessionSourceFiles != null) {
            // best effort deletion of the source copies owned by this session,
            // nothing reads them once the editor page is popped. The list is kept
            // (cleared only) so a straggling load emission can never NPE
            for (File sourceFile : mSessionSourceFiles) {
                sourceFile.delete();
            }
            mSessionSourceFiles.clear();
        }
        mImageView = null;
        mContainerStyle = null;
        if (mStyleTiles != null) {
            mStyleTiles.clear();
            mStyleTiles = null;
        }
        mContainerPager = null;
        mTextImagePager = null;
        mButtonPrevImage = null;
        mButtonNextImage = null;
        mButtonApplyAll = null;
        mButtonUndo = null;
        mButtonRedo = null;
        if (mSvProvider != null) {
            mSvProvider.dispose();
            mSvProvider = null;
        }
        mLogger = null;
        mExecutorService = null;
        mRxDisposer = null;
        mSTEngine = null;
        mFileHelper = null;
        mImageHelper = null;
        mMediaHelper = null;
    }

    @Override
    public void onClick(View view) {
        int id = view.getId();
        if (id == R.id.button_apply_all) {
            applyStyleToAll();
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
        // hold-to-compare peek: swap the un-stylized original preview in,
        // the controller derives the display matrix from its own fit while
        // preserving the current zoom
        PreviewCache previewCache = mPreviewCache;
        if (mZoomPanController != null && previewCache != null) {
            mZoomPanController.startCompare(previewCache.mOriginalPreview);
        }
    }

    @Override
    public void onCompareEnd() {
        // the peek reverts to the styled preview, guarded (a no-op when the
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
        updateStyleTiles(editorState);
        updatePager(activity, editorState);
        updateUndoRedoControls();
        if (mIsLoading) {
            // the load pipeline replaces the source uris of the displayed images,
            // the preview display is blocked until it is done
            return;
        }
        displayCurrentImage(editorState);
    }

    /**
     * Build the style tiles of the bottom style strip in code,
     * tile 0 is the original image without any style
     */
    private void buildStyleTiles(Activity activity) {
        int[] themes = collectStyleThemes();
        mStyleTiles = new ArrayList<>(themes.length);
        int tileSize = Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP,
                STYLE_THUMB_DIP, activity.getResources().getDisplayMetrics()));
        int tileMargin = activity.getResources()
                .getDimensionPixelSize(m.co.rh.id.a_jarwis.base.R.dimen.text_margin) / 2;
        for (int theme : themes) {
            mStyleTiles.add(buildStyleTile(activity, theme, tileSize, tileMargin));
        }
    }

    private StyleTile buildStyleTile(Activity activity, int theme, int tileSize, int tileMargin) {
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
        if (theme == THEME_NONE) {
            // simple placeholder in place of the style thumbnail
            View placeholder = new View(activity);
            placeholder.setBackgroundResource(R.color.transparent_gray_700);
            tileContent.addView(placeholder, new LinearLayout.LayoutParams(tileSize, tileSize));
        } else {
            AppCompatImageView thumb = new AppCompatImageView(activity);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumb.setImageResource(themeThumbRes(theme));
            tileContent.addView(thumb, new LinearLayout.LayoutParams(tileSize, tileSize));
        }
        AppCompatTextView label = new AppCompatTextView(activity);
        label.setBackgroundResource(R.color.transparent_gray_700);
        label.setTextColor(ContextCompat.getColor(activity,
                m.co.rh.id.a_jarwis.base.R.color.white));
        label.setTextSize(14);
        label.setPadding(tilePadding, 0, tilePadding, 0);
        label.setText(themeLabelRes(theme));
        tileContent.addView(label);
        tileRoot.addView(tileContent, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        AppCompatTextView badge = new AppCompatTextView(activity);
        badge.setBackgroundResource(m.co.rh.id.a_jarwis.base.R.color.red_800);
        badge.setTextColor(ContextCompat.getColor(activity,
                m.co.rh.id.a_jarwis.base.R.color.white));
        badge.setTextSize(12);
        int badgePadding = tilePadding / 2;
        badge.setPadding(badgePadding, badgePadding, badgePadding, badgePadding);
        // down arrow glyph so the badge is not an empty red box
        badge.setText("\u2193");
        badge.setContentDescription(activity.getString(R.string.badge_content_description));
        FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeParams.gravity = Gravity.TOP | Gravity.END;
        badgeParams.setMargins(badgePadding, badgePadding, badgePadding, 0);
        badge.setVisibility(View.GONE);
        tileRoot.addView(badge, badgeParams);
        tileRoot.setOnClickListener(v -> selectStyle(theme));
        LinearLayout.LayoutParams rootParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rootParams.setMargins(tileMargin, 0, tileMargin, 0);
        mContainerStyle.addView(tileRoot, rootParams);
        return new StyleTile(theme, tileRoot, badge);
    }

    /**
     * Reflect the style of the currently displayed image in the tiles
     * (selection highlight and the model download badge of each styled tile)
     */
    private void updateStyleTiles(EditorState editorState) {
        if (mStyleTiles == null) {
            return;
        }
        ImageEditState imageEditState = editorState.mImageEditStates.get(editorState.mCurrentIndex);
        for (StyleTile styleTile : mStyleTiles) {
            styleTile.mRoot.setSelected(styleTile.mTheme == imageEditState.mSelectedTheme);
            if (styleTile.mTheme != THEME_NONE) {
                boolean available = isModelAvailable(styleTile.mTheme);
                styleTile.mBadge.setVisibility(available ? View.GONE : View.VISIBLE);
            }
        }
        if (mButtonApplyAll != null) {
            // applying THEME_NONE to all would silently clear the style of every
            // other image, so the bulk action is offered only with a real style
            boolean hasStyle = imageEditState.mSelectedTheme != THEME_NONE;
            mButtonApplyAll.setEnabled(hasStyle);
            mButtonApplyAll.setAlpha(hasStyle ? 1.0f : 0.5f);
        }
    }

    /**
     * @return true when the style model of the given theme is downloaded, served
     * from the per-session cache populated on first use
     * ({@code theme} must not be {@link #THEME_NONE})
     */
    private boolean isModelAvailable(int theme) {
        if (mModelAvailabilityCache == null) {
            mModelAvailabilityCache = new boolean[6];
            // single population pass, the later reads are pure memory reads
            for (int i = 1; i < mModelAvailabilityCache.length; i++) {
                mModelAvailabilityCache[i] = mSTEngine.isNSTAvailable(i);
            }
        }
        return mModelAvailabilityCache[theme];
    }

    /**
     * Refresh the per-session model availability cache after a model download,
     * the state re-emission that follows reflects it in the tile badges
     */
    private void refreshModelAvailabilityCache() {
        if (mModelAvailabilityCache == null) {
            // never read yet, the first isModelAvailable call populates it fresh
            return;
        }
        for (int i = 1; i < mModelAvailabilityCache.length; i++) {
            mModelAvailabilityCache[i] = mSTEngine.isNSTAvailable(i);
        }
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
        ImageEditState imageEditState = editorState.mImageEditStates.get(editorState.mCurrentIndex);
        if (isCacheMatch(mPreviewCache, editorState.mCurrentIndex, imageEditState.mSelectedTheme)) {
            showPreviewCache(editorState);
        } else if (mIsRendering) {
            // a render is already in flight, its completion re-evaluates the display
            return;
        } else {
            preparePreviewCache(editorState);
        }
    }

    /**
     * @return true when the given preview cache can be reused as is for the
     * image at the given index with the given theme (rebuild/trigger duty,
     * decides whether a render must be scheduled, see showPreviewCache for the
     * display duty). A styled cache whose styled bitmap is missing (the style
     * model was not downloaded at render time) never matches so the render is
     * re-triggered once the model is available
     */
    private boolean isCacheMatch(PreviewCache previewCache, int index, int theme) {
        return previewCache != null
                && previewCache.mImageIndex == index
                && previewCache.mTheme == theme
                && (theme == THEME_NONE || previewCache.mStyledPreview != null);
    }

    /**
     * Load the images whose dimension is not known yet,
     * an image is pending when its dimension has never been recorded
     */
    private void startInitialLoad(EditorState editorState) {
        ArrayList<Integer> pendingIndexes = new ArrayList<>();
        for (int i = 0; i < editorState.mUris.size(); i++) {
            if (editorState.mImageEditStates.get(i).mPreviewWidth == 0) {
                pendingIndexes.add(i);
            }
        }
        if (pendingIndexes.isEmpty()) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        int total = pendingIndexes.size();
        mIsLoading = true;
        mLoadProgressCount = 0;
        // the load is a checkpoint-less decode/copy pipeline, the dialog
        // cancel DISPOSES it (the in-flight task's delivery is cut)
        mProgressDialog.show(true, total,
                activity.getString(R.string.loading_images_progress,
                        mLoadProgressCount, total),
                () -> onInitialLoadCancelRequested());
        mRxDisposer.add("startInitialLoad", Flowable.fromIterable(pendingIndexes)
                .subscribeOn(Schedulers.from(mExecutorService))
                .map(index -> loadImageTask(editorState, index))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        loadedImage -> {
                            onImageLoaded(editorState, loadedImage);
                            mLoadProgressCount++;
                            mProgressDialog.update(mLoadProgressCount, total,
                                    activity.getString(R.string.loading_images_progress,
                                            mLoadProgressCount, total));
                        },
                        throwable -> {
                            mIsLoading = false;
                            mProgressDialog.hide();
                            updateUndoRedoControls();
                            // a catastrophic scheduler error must not leave a blank editor,
                            // the preview build degrades gracefully to the original image
                            displayCurrentImage(mEditorState.getValue());
                            mLogger.e(TAG, throwable.getMessage(), throwable);
                        },
                        () -> {
                            mIsLoading = false;
                            mProgressDialog.hide();
                            displayCurrentImage(mEditorState.getValue());
                            updateUndoRedoControls();
                        }
                ));
    }

    /**
     * Copy the source image at the given index to a private cache file when it is
     * not a file uri and read its dimension. Runs on a background thread.
     */
    private LoadedImage loadImageTask(EditorState editorState, int index) {
        LoadedImage loadedImage = new LoadedImage(index);
        try {
            Uri sourceUri = Uri.parse(editorState.mUris.get(index));
            // content uri grants are ephemeral and die with the process, copy the
            // image to a private cache file once so the editor still works after a
            // process restart (the snapshot persists the file uri, see onImageLoaded)
            if (!"file".equals(sourceUri.getScheme())) {
                loadedImage.mSourceFile = copySourceToTempFile(sourceUri, index);
            }
            Uri uri = loadedImage.mSourceFile != null
                    ? Uri.fromFile(loadedImage.mSourceFile) : sourceUri;
            int[] dimension = mImageHelper.decodeImageDimension(uri);
            loadedImage.mPreviewWidth = dimension[0];
            loadedImage.mPreviewHeight = dimension[1];
        } catch (Exception | OutOfMemoryError e) {
            // the image stays pending (dimension not recorded) and keeps the
            // editor usable for the remaining images
            mLogger.e(TAG, e.getMessage(), e);
        }
        return loadedImage;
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

    private void onImageLoaded(EditorState editorState, LoadedImage loadedImage) {
        ImageEditState imageEditState = editorState.mImageEditStates.get(loadedImage.mIndex);
        if (loadedImage.mPreviewWidth > 0) {
            imageEditState.mPreviewWidth = loadedImage.mPreviewWidth;
            imageEditState.mPreviewHeight = loadedImage.mPreviewHeight;
        }
        if (loadedImage.mSourceFile != null) {
            // replace the ephemeral content uri with the private copy uri on the
            // main thread before the state emission, so the snapshot persists the
            // file uri and every later step (preview render, save, share, restore)
            // reads the copy
            editorState.mUris.set(loadedImage.mIndex,
                    Uri.fromFile(loadedImage.mSourceFile).toString());
            if (mSessionSourceFiles == null) {
                // belt-and-braces against a deserialized instance (the list is
                // normally re-initialized in provideComponent)
                mSessionSourceFiles = new ArrayList<>();
            }
            mSessionSourceFiles.add(loadedImage.mSourceFile);
        }
        mEditorState.onNext(editorState);
    }

    /**
     * Decode the preview of the current image and apply its selected style,
     * shown only on completion through the stale guarded subscriber
     */
    private void preparePreviewCache(EditorState editorState) {
        int index = editorState.mCurrentIndex;
        int theme = editorState.mImageEditStates.get(index).mSelectedTheme;
        mIsRendering = true;
        mProgressRender.setVisibility(View.VISIBLE);
        mRxDisposer.add("renderCurrentImage", Single.fromCallable(() ->
                        buildPreviewCache(editorState.mUris.get(index), index, theme))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((previewCache, throwable) -> {
                    mIsRendering = false;
                    mProgressRender.setVisibility(View.GONE);
                    if (throwable != null) {
                        // the previous image stays shown so the editor keeps usable
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        return;
                    }
                    EditorState currentState = mEditorState.getValue();
                    ImageEditState currentStateEdit =
                            currentState.mImageEditStates.get(currentState.mCurrentIndex);
                    if (previewCache.mImageIndex != currentState.mCurrentIndex
                            || previewCache.mTheme != currentStateEdit.mSelectedTheme) {
                        // the user has switched to another image or style meanwhile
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
                    recordPreviewSize(currentStateEdit, previewCache);
                    showPreviewCache(mEditorState.getValue());
                    if (previewCache.mStyledPreview == null
                            && previewCache.mTheme != THEME_NONE
                            && mSTEngine.isNSTAvailable(previewCache.mTheme)) {
                        // the model finished downloading while the render was in
                        // flight and the re-emission that would have re-triggered
                        // the render was swallowed, schedule exactly one re-render
                        // (its styled bitmap terminates the cycle, the disposer
                        // key below replaces any duplicate)
                        preparePreviewCache(mEditorState.getValue());
                    }
                }));
    }

    /**
     * Decode the downscaled preview of the given image and apply the given theme
     * when its model is available. Runs on a background thread.
     */
    private PreviewCache buildPreviewCache(String uriString, int index, int theme) throws IOException {
        Uri uri = Uri.parse(uriString);
        Bitmap preview = mImageHelper.decodeDownscaledBitmap(uri, PREVIEW_MAX_DIM);
        try {
            Bitmap styledPreview = null;
            if (theme != THEME_NONE
                    && mSTEngine.isNSTAvailable(theme)) {
                styledPreview = mSTEngine.apply(preview, theme);
            }
            return new PreviewCache(index, theme, preview, styledPreview);
        } catch (Exception | OutOfMemoryError e) {
            // the preview cache was never created, recycle the preview before
            // rethrowing so the failure does not leak it
            preview.recycle();
            if (e instanceof PipelineCancelledException) {
                // a cancel is a silent abort, never a render failure: rethrow
                // it unwrapped (after the cleanup above) so the error
                // consumer recognizes it
                throw (PipelineCancelledException) e;
            }
            // RxJava rethrows fatal throwables (e.g. OutOfMemoryError) instead of
            // delivering them to the error consumer, wrap it into a runtime exception
            // so it is handled as a render failure and the editor stays usable
            throw new RuntimeException(e.getMessage(), e);
        }
    }

    /**
     * Show the preview of the currently displayed image.
     * Unlike {@link #isCacheMatch(PreviewCache, int, int)} (the rebuild/trigger
     * duty) this display duty never bails on a missing styled bitmap: the styled
     * preview is shown when it exists, otherwise the original preview is shown,
     * so the view always ends up attached to a live bitmap of the current cache
     * (a recycled bitmap left attached here would crash the next draw).
     * Runs on the main thread, only bitmap drawing happens here so the
     * bitmap lifetime is never shared with the background threads.
     */
    private void showPreviewCache(EditorState editorState) {
        PreviewCache previewCache = mPreviewCache;
        if (previewCache == null
                || previewCache.mImageIndex != editorState.mCurrentIndex
                || previewCache.mTheme != editorState.mImageEditStates
                .get(editorState.mCurrentIndex).mSelectedTheme) {
            return;
        }
        Bitmap bitmapToShow = previewCache.mTheme != THEME_NONE
                && previewCache.mStyledPreview != null
                ? previewCache.mStyledPreview : previewCache.mOriginalPreview;
        if (mZoomPanController != null) {
            // the controller owns the display swap (fit/zoom matrix), a
            // same-size re-render keeps the zoom state
            mZoomPanController.onNewBitmap(bitmapToShow);
        }
    }

    private void recordPreviewSize(ImageEditState imageEditState, PreviewCache previewCache) {
        int previewWidth = previewCache.mOriginalPreview.getWidth();
        int previewHeight = previewCache.mOriginalPreview.getHeight();
        if (imageEditState.mPreviewWidth != previewWidth
                || imageEditState.mPreviewHeight != previewHeight) {
            imageEditState.mPreviewWidth = previewWidth;
            imageEditState.mPreviewHeight = previewHeight;
        }
    }

    /**
     * Apply the given theme to the currently displayed image,
     * the state is written first so the emission triggers the render
     * of the new theme (and the tile highlight update)
     */
    private void selectStyle(int theme) {
        if (mIsRendering || isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        ImageEditState imageEditState = editorState.mImageEditStates.get(editorState.mCurrentIndex);
        if (imageEditState.mSelectedTheme == theme) {
            return;
        }
        pushUndoEntries(editorState, new int[]{editorState.mCurrentIndex});
        imageEditState.mSelectedTheme = theme;
        editorState.mHasUnsavedChanges = true;
        mEditorState.onNext(editorState);
        updateUndoRedoControls();
        if (theme != THEME_NONE && !isModelAvailable(theme)) {
            startModelDownload(theme);
        }
    }

    /**
     * Prompt the download of the missing model of the given theme,
     * on success the current state is re-emitted to re-trigger the render
     */
    private void startModelDownload(int theme) {
        ArrayList<String> models = new ArrayList<>(
                Arrays.asList(mSTEngine.modelIdForTheme(theme)));
        mNavigator.push(Routes.MODEL_DOWNLOAD_PAGE, new ModelDownloadDialog.ModelList(models),
                (navigator, navRoute, activity, currentView) -> {
                    Serializable serializable = navRoute.getRouteResult();
                    if (serializable instanceof SelectedChoice
                            && ((SelectedChoice) serializable).getSelectedChoice()
                            == SelectedChoice.POSITIVE) {
                        // the model may just have been downloaded, refresh the
                        // availability cache before the re-emission updates the tiles
                        refreshModelAvailabilityCache();
                        EditorState editorState = mEditorState.getValue();
                        if (editorState != null) {
                            mEditorState.onNext(editorState);
                        }
                    }
                });
    }

    /**
     * Apply the style of the currently displayed image to every image in the batch.
     * Only reachable with a real style selected because the apply-to-all button is
     * disabled (see {@link #updateStyleTiles}) while the original tile is selected:
     * applying {@link #THEME_NONE} to all would silently clear every image's style.
     */
    private void applyStyleToAll() {
        if (mIsRendering || isWorking()) {
            return;
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        int theme = editorState.mImageEditStates.get(editorState.mCurrentIndex).mSelectedTheme;
        ArrayList<Integer> affectedIndexes = new ArrayList<>();
        for (int i = 0; i < editorState.mImageEditStates.size(); i++) {
            if (editorState.mImageEditStates.get(i).mSelectedTheme != theme) {
                affectedIndexes.add(i);
            }
        }
        if (!affectedIndexes.isEmpty()) {
            // ONE batch entry covering every affected image (one entry per
            // image under one batch id), so a single undo reverts the whole
            // bulk op
            pushUndoEntries(editorState, affectedIndexes);
            for (int index : affectedIndexes) {
                editorState.mImageEditStates.get(index).mSelectedTheme = theme;
            }
            editorState.mHasUnsavedChanges = true;
            mEditorState.onNext(editorState);
            updateUndoRedoControls();
        }
    }

    private void switchImage(int direction) {
        if (mIsRendering || isWorking()) {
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

    private NavBackPressResult handleBack() {
        if (mIsRendering || isWorking()) {
            // a render/load/save/share is running, the back press is ignored
            return NavBackPressResult.noPop();
        }
        EditorState editorState = mEditorState.getValue();
        if (editorState != null && editorState.mHasUnsavedChanges) {
            Activity activity = mNavigator.getActivity();
            new AlertDialog.Builder(activity)
                    .setTitle(R.string.title_discard_changes)
                    .setMessage(R.string.msg_discard_style_changes)
                    .setPositiveButton(android.R.string.ok, (dialog, which) -> mNavigator.pop())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            return NavBackPressResult.noPop();
        }
        return NavBackPressResult.pop();
    }

    private void saveImages() {
        if (mIsRendering || isWorking()) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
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
     * Save the image at the given index to the gallery when it has a style applied.
     * Runs on a background thread.
     */
    @SuppressLint("MissingPermission")
    private SaveResult saveImageTask(EditorState editorState, int index) {
        SaveResult saveResult = new SaveResult(index);
        try {
            ImageEditState imageEditState = editorState.mImageEditStates.get(index);
            int theme = imageEditState.mSelectedTheme;
            if (theme == THEME_NONE) {
                saveResult.mStatus = SaveResult.STATUS_NO_STYLE;
                return saveResult;
            }
            Uri uri = Uri.parse(editorState.mUris.get(index));
            Bitmap fullBitmap = mImageHelper.decodeFullBitmap(uri);
            Bitmap styledBitmap = null;
            try {
                styledBitmap = mSTEngine.apply(fullBitmap, theme);
                String title = buildSavedImageTitle(index, theme);
                String stringUrl = mMediaHelper.insertImage(styledBitmap, title, title,
                        Bitmap.CompressFormat.JPEG,
                        mSettingsSharedPreferences.getSaveQuality());
                if (stringUrl == null) {
                    saveResult.mStatus = SaveResult.STATUS_FAILED;
                } else {
                    saveResult.mStatus = SaveResult.STATUS_SAVED;
                }
            } finally {
                fullBitmap.recycle();
                if (styledBitmap != null) {
                    styledBitmap.recycle();
                }
            }
        } catch (Exception | OutOfMemoryError e) {
            mLogger.e(TAG, e.getMessage(), e);
            saveResult.mStatus = SaveResult.STATUS_FAILED;
        }
        return saveResult;
    }

    private String buildSavedImageTitle(int index, int theme) {
        String token;
        switch (theme) {
            case STEngine.THEME_MOSAIC:
                token = "mosaic";
                break;
            case STEngine.THEME_CANDY:
                token = "candy";
                break;
            case STEngine.THEME_RAIN_PRINCESS:
                token = "rain_princess";
                break;
            case STEngine.THEME_UDNIE:
                token = "udnie";
                break;
            case STEngine.THEME_POINTILISM:
                token = "pointilism";
                break;
            default:
                token = "unknown";
                break;
        }
        return "nst_" + token + "_" + (index + 1) + "_" + System.currentTimeMillis() + ".jpg";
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
            } else if (saveResult.mStatus == SaveResult.STATUS_NO_STYLE) {
                message.append("\n").append(activity.getString(R.string.no_style_applied_, imageLabel));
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
        if (mIsRendering || isWorking()) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        EditorState editorState = mEditorState.getValue();
        if (editorState == null) {
            return;
        }
        if (editorState.mImageEditStates.get(editorState.mCurrentIndex).mSelectedTheme
                == THEME_NONE) {
            new AlertDialog.Builder(activity)
                    .setTitle(R.string.title_share_no_style)
                    .setMessage(R.string.msg_share_no_style)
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
     * Apply the style of the currently displayed image at the full resolution
     * and write it to a temp JPEG file to be shared, the original image is
     * shared when it has no style applied. Runs on a background thread.
     */
    private File buildShareFile(EditorState editorState, int index) {
        Uri uri = Uri.parse(editorState.mUris.get(index));
        int theme = editorState.mImageEditStates.get(index).mSelectedTheme;
        try {
            Bitmap fullBitmap = mImageHelper.decodeFullBitmap(uri);
            Bitmap styledBitmap = null;
            try {
                Bitmap bitmapToSave = fullBitmap;
                if (theme != THEME_NONE) {
                    styledBitmap = mSTEngine.apply(fullBitmap, theme);
                    bitmapToSave = styledBitmap;
                }
                File outFile = mImageHelper.createImageTempFile(
                        SHARE_FILE_PREFIX + System.currentTimeMillis() + ".jpg", bitmapToSave,
                        Bitmap.CompressFormat.JPEG,
                        mSettingsSharedPreferences.getSaveQuality());
                return outFile;
            } finally {
                fullBitmap.recycle();
                if (styledBitmap != null) {
                    styledBitmap.recycle();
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

    private static int[] collectStyleThemes() {
        return new int[]{
                THEME_NONE,
                STEngine.THEME_MOSAIC,
                STEngine.THEME_CANDY,
                STEngine.THEME_RAIN_PRINCESS,
                STEngine.THEME_UDNIE,
                STEngine.THEME_POINTILISM
        };
    }

    private static int themeThumbRes(int theme) {
        switch (theme) {
            case STEngine.THEME_MOSAIC:
                return R.drawable.nst_theme_mosaic;
            case STEngine.THEME_CANDY:
                return R.drawable.nst_theme_candy;
            case STEngine.THEME_RAIN_PRINCESS:
                return R.drawable.nst_theme_rain_princess;
            case STEngine.THEME_UDNIE:
                return R.drawable.nst_theme_udnie;
            case STEngine.THEME_POINTILISM:
                return R.drawable.nst_theme_pointilism;
            default:
                throw new IllegalArgumentException("Unknown theme: " + theme);
        }
    }

    private static int themeLabelRes(int theme) {
        switch (theme) {
            case THEME_NONE:
                return R.string.style_original;
            case STEngine.THEME_MOSAIC:
                return R.string.title_mosaic;
            case STEngine.THEME_CANDY:
                return R.string.title_candy;
            case STEngine.THEME_RAIN_PRINCESS:
                return R.string.title_rain_princess;
            case STEngine.THEME_UDNIE:
                return R.string.title_udnie;
            case STEngine.THEME_POINTILISM:
                return R.string.title_pointilism;
            default:
                throw new IllegalArgumentException("Unknown theme: " + theme);
        }
    }

    private boolean isWorking() {
        return mProgressDialog != null && mProgressDialog.isWorking();
    }

    /**
     * Cancel click handler of the CHECKPOINT-LESS initial load dialog: dispose
     * the load pipeline, reset the load gate (the display stays blocked by it
     * otherwise, the cancelled delivery would never clear it), hide the
     * dialog and show the current image un-styled
     */
    private void onInitialLoadCancelRequested() {
        mRxDisposer.dispose("startInitialLoad");
        mIsLoading = false;
        mProgressDialog.hide();
        displayCurrentImage(mEditorState.getValue());
        updateUndoRedoControls();
    }

    /**
     * Cancel click handler of a CHECKPOINT-LESS pipeline dialog (the style
     * render runs on the inline progress without this dialog, the save and
     * the share have no engine checkpoint): dispose the pipeline, hide the
     * dialog and restore the controls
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
     * Undo the newest style change of the CURRENT image: pop its entry (plus
     * the sibling entries of the same batch from the other affected images'
     * stacks — the apply-to-all bulk op pushed one entry per image under one
     * id) and restore the popped snapshots. The restore runs through the
     * editor state emission: the existing renderCurrentImage path re-renders
     * the current image (no model call outside that path).
     */
    private void undoImageEdit() {
        if (mIsRendering || isWorking()) {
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
     * Redo the newest undone style change of the CURRENT image, the exact
     * mirror of {@link #undoImageEdit()} over the redo stacks
     */
    private void redoImageEdit() {
        if (mIsRendering || isWorking()) {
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
     * id, so the redo/undo of this revert pops symmetrically.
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
        if (previewCache.mOriginalPreview != null) {
            previewCache.mOriginalPreview.recycle();
        }
        if (previewCache.mStyledPreview != null) {
            previewCache.mStyledPreview.recycle();
        }
    }
}
