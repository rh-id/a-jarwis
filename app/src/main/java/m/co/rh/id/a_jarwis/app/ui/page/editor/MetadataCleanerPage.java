package m.co.rh.id.a_jarwis.app.ui.page.editor;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.AppCompatTextView;
import androidx.core.app.ActivityCompat;

import com.google.android.material.appbar.MaterialToolbar;

import java.io.File;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import androidx.exifinterface.media.ExifInterface;

import co.rh.id.lib.rx3_utils.subject.SerialBehaviorSubject;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import m.co.rh.id.a_jarwis.R;
import m.co.rh.id.a_jarwis.app.ui.component.EditorProgressDialog;
import m.co.rh.id.a_jarwis.app.ui.page.nav.param.UriList;
import m.co.rh.id.a_jarwis.base.provider.IStatefulViewProvider;
import m.co.rh.id.a_jarwis.base.provider.component.helper.FileHelper;
import m.co.rh.id.a_jarwis.base.provider.component.helper.ImageHelper;
import m.co.rh.id.a_jarwis.base.provider.component.helper.MediaHelper;
import m.co.rh.id.a_jarwis.base.rx.RxDisposer;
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
 * Metadata cleaner utility page (issue #33): shows a read-only EXIF summary
 * of the picked photo (camera make/model, software, shot date, dimensions,
 * orientation and the GPS location) and exports a NEW cleaned copy — save
 * into the gallery or share through a temp file. The ORIGINAL file is
 * never modified, the strip is strip-only (no per-tag editing). A JPEG
 * input is a LOSSLESS metadata-only rewrite (the pixels are copied
 * byte-exact, see {@link ImageHelper}), every other format re-encodes
 * clean; the success notice carries the same "Metadata (EXIF) removed for
 * privacy" line the editor save summaries use.
 * <p>
 * The page structure mirrors {@link AIDetectPage} (top-level utility page
 * over one picked uri) with the async/save discipline of
 * {@link m.co.rh.id.a_jarwis.app.ui.page.editor.PhotoFilterEditorPage}:
 * every pipeline (summary read, save, share) runs as one RxJava Single on
 * the shared background executor behind the busy-guard
 * {@link EditorProgressDialog}, so a second pipeline can never start while
 * one is in flight. The route args and the read summary are the persisted
 * state (a process restore re-shows the cached summary without a re-read),
 * the cleaned temp files live only in memory and are deleted on dispose.
 * The GPS row renders the summary's states honestly: on API 29+ without
 * the media location permission the location is reported as unavailable,
 * a granted-but-not-ensured photo-picker source as hidden by the system
 * photo picker (the picker redacts location by default and the permission
 * does not un-redact its path) — the system redaction is
 * byte-indistinguishable from a photo without GPS, so "no location data"
 * is only ever claimed for a proven-unredacted read (see
 * {@link ImageHelper}).
 */
public class MetadataCleanerPage extends StatefulView<Activity> implements RequireComponent<Provider>, NavOnBackPressed<Activity>, View.OnClickListener {

    private static final String TAG = "MetadataCleanerPage";

    /**
     * File name prefix of the stripped temp copies this page creates, the
     * aged purge on page creation deletes the leftovers of previous
     * sessions (the save path deletes its own copy right after the insert,
     * the share path holds only the latest file)
     */
    private static final String STRIP_FILE_PREFIX = "metadata_cleaner_";

    /**
     * Serializable state of this page, only holds serializable fields so it
     * survives the navigator snapshot, never hold File here
     */
    private static class CleanerState implements Serializable {
        private static final long serialVersionUID = 1L;

        /**
         * The picked image uri (a single image, only the first picked uri
         * is pushed by the home workflow)
         */
        private String mSourceUri;
        /**
         * The EXIF summary read for the source uri, null until the read
         * pipeline delivered (the read only runs on the first open, a
         * process restore re-shows the cached summary)
         */
        private ImageHelper.ExifSummary mSummary;
    }

    @NavInject
    private transient NavRoute mNavRoute;
    @NavInject
    private transient INavigator mNavigator;

    private final SerialBehaviorSubject<CleanerState> mCleanerState;

    // component
    private transient Provider mSvProvider;
    private transient ILogger mLogger;
    private transient ExecutorService mExecutorService;
    private transient RxDisposer mRxDisposer;
    private transient ImageHelper mImageHelper;
    private transient MediaHelper mMediaHelper;
    private transient FileHelper mFileHelper;
    private transient SettingsSharedPreferences mSettingsSharedPreferences;

    // view
    private transient MaterialToolbar mToolbar;
    private transient LinearLayout mContainerSummary;
    private transient AppCompatTextView mTextEmptyState;
    /**
     * Busy-guard progress dialog of the read/save/share pipelines (the
     * editor pages' {@link EditorProgressDialog}), its isWorking is the gate
     * every pipeline relies on
     */
    private transient EditorProgressDialog mProgressDialog;

    // runtime, never serialized
    /**
     * The cleaned temp file of the latest share, deleted when the next
     * share replaces it and on dispose (a process death leaves it in
     * place, the aged purge of a later session deletes it)
     */
    private transient File mLastShareFile;

    public MetadataCleanerPage() {
        mCleanerState = new SerialBehaviorSubject<>();
    }

    @Override
    public void provideComponent(Provider provider) {
        mSvProvider = provider.get(IStatefulViewProvider.class);
        mLogger = mSvProvider.get(ILogger.class);
        mExecutorService = mSvProvider.get(ExecutorService.class);
        mRxDisposer = mSvProvider.get(RxDisposer.class);
        mImageHelper = mSvProvider.get(ImageHelper.class);
        mMediaHelper = mSvProvider.get(MediaHelper.class);
        mFileHelper = mSvProvider.get(FileHelper.class);
        mSettingsSharedPreferences = mSvProvider.get(SettingsSharedPreferences.class);
    }

    @Override
    protected View createView(Activity activity, ViewGroup container) {
        View rootView = activity.getLayoutInflater().inflate(R.layout.page_metadata_cleaner, container, false);
        // the busy-guard progress dialog component is created before the
        // first pipeline can start (the summary read below shows it)
        mProgressDialog = new EditorProgressDialog(activity, R.string.title_metadata_cleaner);
        mToolbar = rootView.findViewById(R.id.toolbar);
        mToolbar.setNavigationOnClickListener(v -> {
            NavBackPressResult result = handleBack();
            if (result != null && result.shouldPop()) {
                mNavigator.pop();
            }
        });
        mContainerSummary = rootView.findViewById(R.id.container_summary);
        mTextEmptyState = rootView.findViewById(R.id.text_empty_state);
        View saveButton = rootView.findViewById(R.id.button_save);
        saveButton.setOnClickListener(this);
        View shareButton = rootView.findViewById(R.id.button_share);
        shareButton.setOnClickListener(this);
        mRxDisposer.add("createView_onStateChanged", mCleanerState.getSubject()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::onStateChanged));
        CleanerState cleanerState = mCleanerState.getValue();
        if (cleanerState == null) {
            // first open, parse the picked image uri and read its summary
            cleanerState = parseRouteArgs();
            if (cleanerState == null) {
                // no picked image in the route args (should not happen, the
                // home workflow always pushes exactly one), nothing to show
                mLogger.e(TAG, "No source uri in the route args, popping");
                mNavigator.pop();
                return rootView;
            }
            mCleanerState.onNext(cleanerState);
            startReadSummary(activity, cleanerState);
        } else {
            // process restore, the cached summary is re-shown without a
            // re-read (the read only runs on the first open) — EXCEPT when
            // the process died DURING the first read (the state persisted
            // but the summary never arrived): re-run the read so the
            // summary card cannot stay permanently blank
            if (cleanerState.mSummary == null) {
                startReadSummary(activity, cleanerState);
            } else {
                onStateChanged(cleanerState);
            }
        }
        // best effort purge of the stripped temp files left over by
        // previous sessions, only files older than the cutoff are deleted
        // (the share file handed to the share chooser is recent and always
        // survives)
        mRxDisposer.add("createView_purgeTempFiles", Single.fromCallable(() -> {
                    long maxAgeMillis = TimeUnit.HOURS.toMillis(1);
                    mFileHelper.deleteTempFiles(STRIP_FILE_PREFIX, maxAgeMillis);
                    return true;
                })
                .subscribeOn(Schedulers.from(mExecutorService))
                .subscribe((aBoolean, throwable) -> {
                    // any failure is ignored
                }));
        return rootView;
    }

    @Override
    public void dispose(Activity activity) {
        super.dispose(activity);
        if (mProgressDialog != null) {
            mProgressDialog.dispose();
            mProgressDialog = null;
        }
        if (mLastShareFile != null) {
            mLastShareFile.delete();
            mLastShareFile = null;
        }
        mToolbar = null;
        mContainerSummary = null;
        mTextEmptyState = null;
        if (mSvProvider != null) {
            mSvProvider.dispose();
            mSvProvider = null;
        }
        mLogger = null;
        mExecutorService = null;
        mRxDisposer = null;
        mImageHelper = null;
        mMediaHelper = null;
        mFileHelper = null;
        mSettingsSharedPreferences = null;
    }

    @Override
    public NavBackPressResult onBackPressed(View currentView, Activity activity, INavigator navigator) {
        return handleBack();
    }

    @Override
    public void onClick(View view) {
        int id = view.getId();
        if (id == R.id.button_save) {
            saveImage();
        } else if (id == R.id.button_share) {
            shareImage();
        }
    }

    private NavBackPressResult handleBack() {
        if (mProgressDialog.isWorking()) {
            // a read/save/share is running, the back press is ignored
            return NavBackPressResult.noPop();
        }
        return NavBackPressResult.pop();
    }

    /**
     * Parse the picked image uri out of the route args (the home workflow
     * pushes exactly one, see HomeWorkflow.pushMetadataCleaner)
     *
     * @return the state carrying the source uri, or null when the args
     * hold no image
     */
    private CleanerState parseRouteArgs() {
        if (mNavRoute != null && mNavRoute.getRouteArgs() instanceof UriList) {
            ArrayList<String> uris = ((UriList) mNavRoute.getRouteArgs()).getUris();
            if (!uris.isEmpty()) {
                CleanerState cleanerState = new CleanerState();
                // the cleaner works on a single image, only the first
                // picked uri is used
                cleanerState.mSourceUri = uris.get(0);
                return cleanerState;
            }
        }
        return null;
    }

    private void onStateChanged(CleanerState cleanerState) {
        if (cleanerState == null) {
            // no state yet (the first open emits the state before the read
            // pipeline delivers), the read pipeline owns the UI meanwhile
            return;
        }
        renderSummary(cleanerState.mSummary);
    }

    // summary read pipeline

    private void startReadSummary(Activity activity, CleanerState cleanerState) {
        if (mProgressDialog.isWorking()) {
            return;
        }
        // the read is a checkpoint-less EXIF parse pipeline, the dialog
        // cancel DISPOSES it (the in-flight task's delivery is cut)
        mProgressDialog.show(false, 0, activity.getString(R.string.loading_image),
                () -> onPipelineCancelRequested("readSummary"));
        ContentResolver contentResolver = activity.getContentResolver();
        boolean locationGranted = isMediaLocationGranted(activity);
        mRxDisposer.add("readSummary", Single.fromCallable(() ->
                        mImageHelper.readExifSummary(contentResolver,
                                Uri.parse(cleanerState.mSourceUri), locationGranted))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((summary, throwable) -> {
                    mProgressDialog.hide();
                    if (throwable != null) {
                        // the very first read failed (e.g. a dead picker
                        // grant after a restore-adjacent pick), there is
                        // nothing to summarize — the PhotoFilterEditorPage
                        // precedent toasts and returns home
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        Toast.makeText(activity,
                                R.string.failed_to_load_image,
                                Toast.LENGTH_LONG).show();
                        mNavigator.pop();
                        return;
                    }
                    CleanerState state = mCleanerState.getValue();
                    if (state == null) {
                        // the page was disposed while the read ran, the
                        // dead Rx chain never delivers here
                        return;
                    }
                    state.mSummary = summary;
                    mCleanerState.onNext(state);
                }));
    }

    /**
     * Rebuild the summary card rows from the given summary, each row a
     * label + value pair. The GPS row renders the summary's tri-state
     * honestly and the empty state shows when the file carried none of the
     * known privacy-relevant tags AND no readable GPS (the save and share
     * actions stay available, a clean file passes through untouched).
     */
    private void renderSummary(ImageHelper.ExifSummary summary) {
        if (mContainerSummary == null) {
            // the page is already disposed (or not yet wired)
            return;
        }
        if (summary == null) {
            // the read pipeline has not delivered yet
            return;
        }
        Activity activity = mNavigator.getActivity();
        mContainerSummary.removeAllViews();
        addSummaryRow(activity, R.string.metadata_field_camera_make,
                orNone(activity, summary.getCameraMake()));
        addSummaryRow(activity, R.string.metadata_field_camera_model,
                orNone(activity, summary.getCameraModel()));
        addSummaryRow(activity, R.string.metadata_field_software,
                orNone(activity, summary.getSoftware()));
        addSummaryRow(activity, R.string.metadata_field_date_taken,
                orNone(activity, summary.getDateTime()));
        addSummaryRow(activity, R.string.metadata_field_dimensions,
                activity.getString(R.string.metadata_dimensions_,
                        summary.getWidth(), summary.getHeight()));
        addSummaryRow(activity, R.string.metadata_field_orientation,
                orientationText(activity, summary.getOrientation()));
        addSummaryRow(activity, R.string.metadata_field_location,
                locationText(activity, summary));
        addSummaryRow(activity, R.string.metadata_field_tag_count,
                String.valueOf(summary.getMetadataTagCount()));
        boolean isEmpty = summary.getMetadataTagCount() == 0
                && summary.getGpsState() != ImageHelper.GPS_STATE_VALUE;
        mTextEmptyState.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
    }

    /**
     * Add one label + value row into the summary card (built in code, the
     * row count and the value formats follow the read summary model)
     */
    private void addSummaryRow(Activity activity, int labelRes, String valueText) {
        AppCompatTextView labelView = new AppCompatTextView(activity);
        labelView.setText(labelRes);
        labelView.setTypeface(null, Typeface.BOLD);
        labelView.setTextSize(14);
        AppCompatTextView valueView = new AppCompatTextView(activity);
        valueView.setText(valueText);
        valueView.setTextSize(14);
        int margin = activity.getResources()
                .getDimensionPixelSize(
                        m.co.rh.id.a_jarwis.base.R.dimen.text_margin);
        LinearLayout rowLayout = new LinearLayout(activity);
        rowLayout.setOrientation(LinearLayout.VERTICAL);
        rowLayout.addView(labelView);
        rowLayout.addView(valueView);
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        // every row after the first is separated by the standard margin
        if (mContainerSummary.getChildCount() > 0) {
            rowParams.topMargin = margin;
        }
        mContainerSummary.addView(rowLayout, rowParams);
    }

    /**
     * @return the given raw EXIF value, or the localized "not set"
     * placeholder when the tag is absent (an empty tag value is treated as
     * absent too)
     */
    private static String orNone(Activity activity, String exifValue) {
        if (exifValue == null || exifValue.isEmpty()) {
            return activity.getString(R.string.metadata_value_none);
        }
        return exifValue;
    }

    /**
     * The location row value of the summary's GPS states: the formatted
     * coordinates, the honest "requires location access to read" (API 29+
     * without the permission), the "hidden by the system photo picker"
     * wording for a granted-but-not-ensured picker source (the picker
     * redacts location by default and the permission does not un-redact it)
     * or "no location data" for a proven-unredacted read without GPS
     */
    private String locationText(Activity activity,
                                ImageHelper.ExifSummary summary) {
        switch (summary.getGpsState()) {
            case ImageHelper.GPS_STATE_VALUE:
                // the coordinates are plain data, the US locale keeps the
                // display stable across device locales (the log convention)
                return String.format(Locale.US, "%.6f, %.6f",
                        summary.getGpsLatitude(), summary.getGpsLongitude());
            case ImageHelper.GPS_STATE_UNAVAILABLE:
                return activity.getString(R.string.metadata_gps_unavailable);
            case ImageHelper.GPS_STATE_HIDDEN:
                return activity.getString(R.string.metadata_location_hidden);
            case ImageHelper.GPS_STATE_NONE:
            default:
                return activity.getString(R.string.metadata_gps_none);
        }
    }

    /**
     * Map the EXIF orientation value to its display text, the human wording
     * of what the gallery applies when showing the photo
     */
    private static String orientationText(Activity activity, int orientation) {
        switch (orientation) {
            case ExifInterface.ORIENTATION_NORMAL:
                return activity.getString(R.string.metadata_orientation_normal);
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                return activity.getString(R.string.metadata_orientation_flip_horizontal);
            case ExifInterface.ORIENTATION_ROTATE_180:
                return activity.getString(R.string.metadata_orientation_rotated_, 180);
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                return activity.getString(R.string.metadata_orientation_flip_vertical);
            case ExifInterface.ORIENTATION_TRANSPOSE:
                return activity.getString(R.string.metadata_orientation_flipped_rotated_, 90);
            case ExifInterface.ORIENTATION_ROTATE_90:
                return activity.getString(R.string.metadata_orientation_rotated_, 90);
            case ExifInterface.ORIENTATION_TRANSVERSE:
                return activity.getString(R.string.metadata_orientation_flipped_rotated_, 270);
            case ExifInterface.ORIENTATION_ROTATE_270:
                return activity.getString(R.string.metadata_orientation_rotated_, 270);
            case ExifInterface.ORIENTATION_UNDEFINED:
            default:
                return activity.getString(R.string.metadata_value_none);
        }
    }

    // save pipeline

    /**
     * Save the cleaned copy into the gallery: the strip produces a NEW
     * cleaned temp file (the original is never modified) and the file bytes
     * are inserted into the gallery as a raw byte copy (no recompression,
     * see {@link MediaHelper#insertImageFile}).
     */
    private void saveImage() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        CleanerState cleanerState = mCleanerState.getValue();
        if (cleanerState == null) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        // the save is a checkpoint-less strip + insert pipeline, the dialog
        // cancel DISPOSES it (the in-flight task's delivery is cut)
        mProgressDialog.show(false, 0, activity.getString(R.string.saving_progress, 1, 1),
                () -> onPipelineCancelRequested("saveImage"));
        ContentResolver contentResolver = activity.getContentResolver();
        boolean locationGranted = isMediaLocationGranted(activity);
        mRxDisposer.add("saveImage", Single.fromCallable(() ->
                        saveTask(contentResolver, cleanerState.mSourceUri,
                                locationGranted, mSettingsSharedPreferences.getSaveQuality()))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((strippedCount, throwable) -> {
                    mProgressDialog.hide();
                    if (throwable != null) {
                        mLogger.e(TAG, throwable.getMessage(), throwable);
                        return;
                    }
                    if (strippedCount != null) {
                        showSaveSummary(activity, strippedCount);
                    } else {
                        mLogger.e(TAG, activity.getString(R.string.failed_to_save_,
                                activity.getString(R.string.title_metadata_cleaner)));
                    }
                }));
    }

    /**
     * Strip the metadata into a NEW cleaned temp file and insert the file
     * bytes into the gallery. Runs on a background thread, the temp file is
     * deleted here on every path (the gallery row owns its own copy of the
     * bytes).
     *
     * @return how many strip-list tags the cleaned copy actually removed
     * (0 for an already-clean passthrough save), or null when the save
     * failed
     */
    @SuppressLint("MissingPermission")
    @SuppressWarnings("deprecation")
    private Integer saveTask(ContentResolver contentResolver, String sourceUri,
                             boolean locationGranted, int jpegQuality) {
        File cleanedFile = null;
        try {
            ImageHelper.StripResult stripResult = mImageHelper.stripMetadata(
                    contentResolver, Uri.parse(sourceUri), locationGranted, jpegQuality);
            cleanedFile = stripResult.getCleanedFile();
            String title = STRIP_FILE_PREFIX + System.currentTimeMillis();
            String mimeType = stripResult.getMimeType();
            // the format only drives the gallery entry MIME type and the
            // title extension, the cleaned bytes are stored as-is; the
            // classic WEBP constant is used (the API 30 WEBP_LOSSY variant
            // would not resolve below API 30)
            Bitmap.CompressFormat format;
            if ("image/png".equals(mimeType)) {
                format = Bitmap.CompressFormat.PNG;
            } else if ("image/webp".equals(mimeType)) {
                format = Bitmap.CompressFormat.WEBP;
            } else {
                format = Bitmap.CompressFormat.JPEG;
            }
            String stringUrl = mMediaHelper.insertImageFile(cleanedFile, title,
                    title, format);
            return stringUrl != null ? stripResult.getStrippedTagCount() : null;
        } catch (Exception | OutOfMemoryError e) {
            mLogger.e(TAG, e.getMessage(), e);
            return null;
        } finally {
            if (cleanedFile != null) {
                cleanedFile.delete();
            }
        }
    }

    /**
     * The save result dialog: the removed-metadata line only for a strip
     * that actually removed something — an already-clean passthrough save
     * (0 tags, the rewrite was skipped) honestly shows the empty-state
     * wording instead
     */
    private void showSaveSummary(Activity activity, int strippedTagCount) {
        StringBuilder message = new StringBuilder();
        message.append(activity.getString(R.string.saved_summary, 1, 1));
        message.append("\n").append(strippedTagCount > 0
                ? activity.getString(R.string.metadata_removed)
                : activity.getString(R.string.metadata_empty_state));
        new AlertDialog.Builder(activity)
                .setTitle(R.string.title_save_result)
                .setMessage(message.toString())
                .setPositiveButton(android.R.string.ok, null)
                .setCancelable(false)
                .show();
    }

    // share pipeline

    /**
     * Share the cleaned copy: the strip produces a NEW cleaned temp file
     * (JPEG inputs losslessly, the rest re-encoded clean) which is handed
     * to the system share chooser through the FileProvider.
     */
    private void shareImage() {
        if (mProgressDialog.isWorking()) {
            return;
        }
        Activity activity = mNavigator.getActivity();
        CleanerState cleanerState = mCleanerState.getValue();
        if (cleanerState == null) {
            return;
        }
        mProgressDialog.show(false, 0, activity.getString(R.string.preparing_share),
                () -> onPipelineCancelRequested("shareImage"));
        ContentResolver contentResolver = activity.getContentResolver();
        boolean locationGranted = isMediaLocationGranted(activity);
        mRxDisposer.add("shareImage", Single.fromCallable(() ->
                        shareTask(contentResolver, cleanerState.mSourceUri,
                                locationGranted, mSettingsSharedPreferences.getSaveQuality()))
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((stripResult, throwable) -> {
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
                        mLastShareFile = stripResult.getCleanedFile();
                        UiUtils.shareFile(activity, mLastShareFile,
                                activity.getString(R.string.share),
                                stripResult.getMimeType());
                    }
                }));
    }

    /**
     * Cancel click handler of a CHECKPOINT-LESS pipeline dialog (every
     * pipeline of this page is checkpoint-less: the EXIF read, the strip
     * and the share re-encode have no engine checkpoint): dispose the
     * pipeline and hide the dialog (the save/share buttons are always
     * enabled, the busy-guard gate frees itself with the hide)
     */
    private void onPipelineCancelRequested(String rxKey) {
        mRxDisposer.dispose(rxKey);
        mProgressDialog.hide();
    }

    /**
     * Strip the metadata into a NEW cleaned temp file to be shared. Runs on
     * a background thread, the file ownership moves to the caller (the
     * delivery holds it in mLastShareFile).
     */
    @SuppressLint("MissingPermission")
    private ImageHelper.StripResult shareTask(ContentResolver contentResolver,
                                                 String sourceUri,
                                                 boolean locationGranted,
                                                 int jpegQuality) {
        try {
            return mImageHelper.stripMetadata(contentResolver,
                    Uri.parse(sourceUri), locationGranted, jpegQuality);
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
     * @return true when the media location permission is readable-or-
     * irrelevant right now: below Q no redaction exists (the EXIF GPS is
     * always readable), on Q+ the runtime grant decides. Checked on the
     * main thread BEFORE every pipeline, the background task receives the
     * captured verdict (see {@link ImageHelper})
     */
    private static boolean isMediaLocationGranted(Activity activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return true;
        }
        return ActivityCompat.checkSelfPermission(activity,
                Manifest.permission.ACCESS_MEDIA_LOCATION)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }
}
