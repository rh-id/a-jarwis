package m.co.rh.id.a_jarwis.app.ui.page;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.widget.Toast;

import androidx.core.app.ActivityCompat;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import m.co.rh.id.a_jarwis.R;
import m.co.rh.id.a_jarwis.app.ui.page.common.ModelDownloadDialog;
import m.co.rh.id.a_jarwis.app.ui.page.nav.param.SelectedChoice;
import m.co.rh.id.a_jarwis.app.ui.page.nav.param.UriList;
import m.co.rh.id.a_jarwis.base.constants.Routes;
import m.co.rh.id.a_jarwis.base.provider.IStatefulViewProvider;
import m.co.rh.id.a_jarwis.base.rx.RxDisposer;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.AIDetectEngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.DepthEngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.FaceEngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.MagicEraserEngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.PersonSegEngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.PhotoRestoreEngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.SubjectSegEngine;
import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.anavigator.component.INavigator;
import m.co.rh.id.aprovider.ProviderValue;

class HomeWorkflow implements Serializable {
    private static final long serialVersionUID = 1L;

    private static final String TAG = "HomeWorkflow";

    // RxDisposer keys of the async model-availability gates, one per tile so
    // a re-tap of the same tile replaces (and disposes) the stale in-flight
    // check of that tile instead of stacking parallel checks
    private static final String DISPOSABLE_FACE_GATE = "DISPOSABLE_FACE_GATE";
    private static final String DISPOSABLE_PORTRAIT_GATE = "DISPOSABLE_PORTRAIT_GATE";
    private static final String DISPOSABLE_MAGIC_ERASER_GATE = "DISPOSABLE_MAGIC_ERASER_GATE";
    private static final String DISPOSABLE_AI_DETECT_GATE = "DISPOSABLE_AI_DETECT_GATE";
    private static final String DISPOSABLE_PHOTO_RESTORE_GATE = "DISPOSABLE_PHOTO_RESTORE_GATE";
    private static final String DISPOSABLE_LENS_BLUR_GATE = "DISPOSABLE_LENS_BLUR_GATE";
    private static final String DISPOSABLE_SUBJECT_GATE = "DISPOSABLE_SUBJECT_GATE";

    private static final int REQUEST_CODE_IMAGE_BLUR_FACE = 1;
    private static final int REQUEST_CODE_IMAGE_NST_APPLY_PICTURE = 4;
    private static final int REQUEST_CODE_IMAGE_QR_CENSOR = 5;
    private static final int REQUEST_CODE_QR_SCAN = 6;
    private static final int REQUEST_CODE_IMAGE_PORTRAIT = 7;
    private static final int REQUEST_CODE_IMAGE_MAGIC_ERASER = 8;
    private static final int REQUEST_CODE_IMAGE_AI_DETECT = 9;
    private static final int REQUEST_CODE_IMAGE_RESTORE = 10;
    private static final int REQUEST_CODE_IMAGE_LENS_BLUR = 11;
    private static final int REQUEST_CODE_IMAGE_BACKGROUND_REMOVAL = 12;
    private static final int REQUEST_CODE_IMAGE_REDACT = 13;

    private transient INavigator mNavigator;
    private transient ProviderValue<FaceEngine> mFaceEngine;
    private transient ProviderValue<PersonSegEngine> mPersonSegEngine;
    private transient ProviderValue<MagicEraserEngine> mMagicEraserEngine;
    private transient ProviderValue<AIDetectEngine> mAIDetectEngine;
    private transient ProviderValue<PhotoRestoreEngine> mPhotoRestoreEngine;
    private transient ProviderValue<DepthEngine> mDepthEngine;
    private transient ProviderValue<SubjectSegEngine> mSubjectSegEngine;
    // async-gate plumbing, re-wired in init like every other transient above
    private transient ExecutorService mExecutorService;
    private transient RxDisposer mRxDisposer;
    private transient ILogger mLogger;

    private interface ContinueAction extends Serializable {
        void run();
    }

    void init(INavigator navigator, IStatefulViewProvider svProvider) {
        mNavigator = navigator;
        // the executor is eagerly registered, this get() never blocks; the
        // logger and the RxDisposer are registerAsync but by the time the
        // home page is created (provideComponent runs) the provider startup
        // init has long landed, so the get() matches the sibling pages'
        // idiom (QRScannerPage, AIDetectPage) and adds no main-thread block
        mExecutorService = svProvider.get(ExecutorService.class);
        mRxDisposer = svProvider.get(RxDisposer.class);
        mLogger = svProvider.get(ILogger.class);
        mFaceEngine = svProvider.lazyGet(FaceEngine.class);
        mPersonSegEngine = svProvider.lazyGet(PersonSegEngine.class);
        mMagicEraserEngine = svProvider.lazyGet(MagicEraserEngine.class);
        mAIDetectEngine = svProvider.lazyGet(AIDetectEngine.class);
        mPhotoRestoreEngine = svProvider.lazyGet(PhotoRestoreEngine.class);
        mDepthEngine = svProvider.lazyGet(DepthEngine.class);
        mSubjectSegEngine = svProvider.lazyGet(SubjectSegEngine.class);
    }

    public void startBlurFace() {
        requestWriteExternalStoragePermission(() -> startIfFaceModelsAvailable(() ->
                pickImage(REQUEST_CODE_IMAGE_BLUR_FACE)), REQUEST_CODE_IMAGE_BLUR_FACE);
    }

    public void startNstApply() {
        requestWriteExternalStoragePermission(() ->
                pickImage(REQUEST_CODE_IMAGE_NST_APPLY_PICTURE), REQUEST_CODE_IMAGE_NST_APPLY_PICTURE);
    }

    public void startQrCensor() {
        // the QR detection runs fully on the in-box OpenCV detector,
        // no model download is needed
        requestWriteExternalStoragePermission(() ->
                pickImage(REQUEST_CODE_IMAGE_QR_CENSOR), REQUEST_CODE_IMAGE_QR_CENSOR);
    }

    public void startPortrait() {
        requestWriteExternalStoragePermission(() -> startIfPortraitModelsAvailable(() ->
                pickImage(REQUEST_CODE_IMAGE_PORTRAIT)), REQUEST_CODE_IMAGE_PORTRAIT);
    }

    public void startMagicEraser() {
        requestWriteExternalStoragePermission(() ->
                startIfMagicEraserModelsAvailable(() ->
                        pickImage(REQUEST_CODE_IMAGE_MAGIC_ERASER, false)),
                REQUEST_CODE_IMAGE_MAGIC_ERASER);
    }

    /**
     * Start the manual redact flow: the paint-to-censor editor. The
     * censoring runs fully on in-box OpenCV (strokes rasterized into a
     * mask, covered with the configured style), no model download is needed.
     * The edit works on a single image, the pick is restricted to a single
     * one.
     */
    public void startRedact() {
        requestWriteExternalStoragePermission(() ->
                pickImage(REQUEST_CODE_IMAGE_REDACT, false), REQUEST_CODE_IMAGE_REDACT);
    }

    public void startAIDetect() {
        requestWriteExternalStoragePermission(() -> startIfAIDetectModelsAvailable(() ->
                pickImage(REQUEST_CODE_IMAGE_AI_DETECT, false)), REQUEST_CODE_IMAGE_AI_DETECT);
    }

    /**
     * Start the photo restore (NAFNet deblur) flow. The 64-bit gate runs
     * FIRST, before anything else: the NAFNet forward memory scales at
     * ~8.3 KB per input pixel and the OpenCV dnn failure mode on 32-bit is
     * UNRELIABLE — the spike (issue #5, measured 2026-11-18) recorded a
     * catchable CvException at the 512 px forward but a hard SIGSEGV inside
     * TBB already at the 192 px one, so a 32-bit device would die at an
     * unpredictable point instead of failing gracefully. On 32-bit the
     * feature is refused with a toast before any model download or picker
     * opens (the gate also mirrors the app-lifetime net policy of
     * {@link m.co.rh.id.a_jarwis.ml_engine.provider.component.MLEngineInstance}:
     * a process that can never run the net safely must never parse it).
     */
    public void startPhotoRestore() {
        Activity activity = mNavigator.getActivity();
        if (Build.SUPPORTED_64_BIT_ABIS.length == 0) {
            Toast.makeText(activity, R.string.photo_restore_error_64bit_required,
                    Toast.LENGTH_LONG).show();
            return;
        }
        requestWriteExternalStoragePermission(() ->
                startIfPhotoRestoreModelsAvailable(() ->
                        pickImage(REQUEST_CODE_IMAGE_RESTORE, false)),
                REQUEST_CODE_IMAGE_RESTORE);
    }

    /**
     * Start the lens blur flow: the standalone whole-image depth bokeh editor.
     * The Depth Anything V2 model availability is checked FIRST (the portrait
     * PERSON_SEG gate pattern: a missing model pushes the
     * {@link ModelDownloadDialog} and the pick continues on a POSITIVE result),
     * then a multi-image pick feeds the dedicated lens blur editor.
     */
    public void startLensBlur() {
        requestWriteExternalStoragePermission(() ->
                startIfLensBlurModelsAvailable(() ->
                        pickImage(REQUEST_CODE_IMAGE_LENS_BLUR)),
                REQUEST_CODE_IMAGE_LENS_BLUR);
    }

    /**
     * Start the background removal flow: the standalone subject
     * background-removal editor. The ISNet general-use model availability is
     * checked FIRST (the lens-blur gate-in-workflow shape: a missing model
     * pushes the {@link ModelDownloadDialog} and the pick continues on a
     * POSITIVE result), then a single-image pick feeds the dedicated editor.
     * NO 64-bit gate: the issue-#4 spike measured the ISNet GO on the 2 GB
     * 32-bit tier (the BiRefNet candidate it replaced was the OOM gate, the
     * ISNet CNN workspace fits both tiers).
     */
    public void startBackgroundRemoval() {
        requestWriteExternalStoragePermission(() ->
                startIfSubjectModelAvailable(() ->
                        pickImage(REQUEST_CODE_IMAGE_BACKGROUND_REMOVAL, false)),
                REQUEST_CODE_IMAGE_BACKGROUND_REMOVAL);
    }

    public void startQrScan() {
        // the scanner page opens the live camera directly, the camera permission
        // must be granted before the page is pushed (the scan from image action
        // lives inside the scanner page)
        requestCameraPermission(this::pushQrScanner, REQUEST_CODE_QR_SCAN);
    }

    private void requestWriteExternalStoragePermission(ContinueAction continueAction, int requestCode) {
        Activity activity = mNavigator.getActivity();
        if (android.os.Build.VERSION.SDK_INT <= Build.VERSION_CODES.P
                && ActivityCompat.checkSelfPermission(activity, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(activity, new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, requestCode);
        } else {
            try {
                continueAction.run();
            } catch (Throwable e) {
                throw new RuntimeException(e);
            }
        }
    }

    private void requestCameraPermission(ContinueAction continueAction, int requestCode) {
        Activity activity = mNavigator.getActivity();
        if (ActivityCompat.checkSelfPermission(activity, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(activity, new String[]{Manifest.permission.CAMERA}, requestCode);
        } else {
            try {
                continueAction.run();
            } catch (Throwable e) {
                throw new RuntimeException(e);
            }
        }
    }

    /**
     * Run one tile's model-availability gate off the main thread (issue #19):
     * the engine handle resolution is a blocking Future.get and the
     * availability checks end in File.exists plus a possible legacy rename,
     * so the whole blocking part runs inside a Single on the app executor
     * and only the outcome is observed back on the main thread. That
     * observation MUST stay on main: the continue action opens the system
     * image picker (startActivityForResult) and startModelDownload pushes a
     * page, both require the main thread. The subscription is tracked under
     * the given RxDisposer key so a re-tap of the same tile disposes the
     * stale in-flight check before starting a new one (RxDisposer.add is
     * replace-and-dispose per key and is only ever called from the main
     * thread here, matching its contract). On error the failure is logged
     * and nothing is navigated (fail-safe: a broken availability check must
     * never open a broken editor flow). The Single chains are deliberately
     * not stored in fields, and the transient executor/disposer/logger
     * handles are read through this (already captured) instance only where
     * they run, never inside the Serializable ContinueAction lambdas.
     *
     * @param disposableKey     RxDisposer key unique to this gate's tile
     * @param availabilityCheck the blocking check, runs on the app executor,
     *                          returns the missing model ids in the tile's
     *                          download-list order
     * @param continueAction    action to run when no model is missing
     * @param errorMessage      log message when the check itself fails
     */
    private void runModelAvailabilityGate(String disposableKey,
            Callable<ArrayList<String>> availabilityCheck,
            ContinueAction continueAction, String errorMessage) {
        mRxDisposer.add(disposableKey, Single.fromCallable(availabilityCheck)
                .subscribeOn(Schedulers.from(mExecutorService))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(missingModels -> {
                    if (missingModels.isEmpty()) {
                        continueAction.run();
                    } else {
                        startModelDownload(missingModels, continueAction);
                    }
                }, throwable -> mLogger.e(TAG, errorMessage, throwable)));
    }

    private void startIfFaceModelsAvailable(ContinueAction continueAction) {
        runModelAvailabilityGate(DISPOSABLE_FACE_GATE, () -> {
            ArrayList<String> missingModels = new ArrayList<>();
            if (!mFaceEngine.get().isFaceDetectAvailable()) {
                missingModels.add(mFaceEngine.get().faceDetectModelId());
            }
            return missingModels;
        }, continueAction, "Face model availability check failed");
    }

    private void startIfPortraitModelsAvailable(ContinueAction continueAction) {
        runModelAvailabilityGate(DISPOSABLE_PORTRAIT_GATE, () -> {
            ArrayList<String> missingModels = new ArrayList<>();
            if (!mPersonSegEngine.get().isAvailable()) {
                missingModels.add(mPersonSegEngine.get().personSegModelId());
            }
            return missingModels;
        }, continueAction, "Portrait model availability check failed");
    }

    private void startIfMagicEraserModelsAvailable(ContinueAction continueAction) {
        runModelAvailabilityGate(DISPOSABLE_MAGIC_ERASER_GATE, () -> {
            ArrayList<String> missingModels = new ArrayList<>();
            if (!mMagicEraserEngine.get().isSamAvailable()) {
                missingModels.add(mMagicEraserEngine.get().samModelId());
            }
            if (!mMagicEraserEngine.get().isLamaAvailable()) {
                missingModels.add(mMagicEraserEngine.get().lamaModelId());
            }
            return missingModels;
        }, continueAction, "Magic eraser model availability check failed");
    }

    private void startIfAIDetectModelsAvailable(ContinueAction continueAction) {
        runModelAvailabilityGate(DISPOSABLE_AI_DETECT_GATE, () -> {
            ArrayList<String> missingModels = new ArrayList<>();
            if (!mAIDetectEngine.get().isAvailable()) {
                missingModels.add(mAIDetectEngine.get().aiDetectModelId());
            }
            return missingModels;
        }, continueAction, "AI detect model availability check failed");
    }

    private void startIfPhotoRestoreModelsAvailable(ContinueAction continueAction) {
        runModelAvailabilityGate(DISPOSABLE_PHOTO_RESTORE_GATE, () -> {
            ArrayList<String> missingModels = new ArrayList<>();
            if (!mPhotoRestoreEngine.get().isAvailable()) {
                missingModels.add(mPhotoRestoreEngine.get().deblurModelId());
            }
            return missingModels;
        }, continueAction, "Photo restore model availability check failed");
    }

    private void startIfLensBlurModelsAvailable(ContinueAction continueAction) {
        runModelAvailabilityGate(DISPOSABLE_LENS_BLUR_GATE, () -> {
            ArrayList<String> missingModels = new ArrayList<>();
            if (!mDepthEngine.get().isAvailable()) {
                missingModels.add(mDepthEngine.get().depthModelId());
            }
            return missingModels;
        }, continueAction, "Lens blur model availability check failed");
    }

    private void startIfSubjectModelAvailable(ContinueAction continueAction) {
        runModelAvailabilityGate(DISPOSABLE_SUBJECT_GATE, () -> {
            ArrayList<String> missingModels = new ArrayList<>();
            if (!mSubjectSegEngine.get().isAvailable()) {
                missingModels.add(mSubjectSegEngine.get().subjectSegModelId());
            }
            return missingModels;
        }, continueAction, "Background removal model availability check failed");
    }

    private void startModelDownload(List<String> missingModels, ContinueAction continueAction) {
        mNavigator.push(Routes.MODEL_DOWNLOAD_PAGE, new ModelDownloadDialog.ModelList(missingModels),
                (navigator, navRoute, activity1, currentView) -> {
                    Serializable serializable = navRoute.getRouteResult();
                    if (serializable instanceof SelectedChoice
                            && ((SelectedChoice) serializable).getSelectedChoice()
                            == SelectedChoice.POSITIVE) {
                        continueAction.run();
                    }
                });
    }

    private void pickImage(int requestCode) {
        pickImage(requestCode, true);
    }

    /**
     * Open the system image picker.
     *
     * @param allowMultiple true to allow a multi image pick, false to restrict
     *                      the pick to a single image (the EXTRA_ALLOW_MULTIPLE
     *                      extra is omitted)
     */
    private void pickImage(int requestCode, boolean allowMultiple) {
        Activity activity = mNavigator.getActivity();
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("image/*");
        if (allowMultiple) {
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        activity.startActivityForResult(intent, requestCode);
    }

    public void onPermissionResult(int requestCode, boolean granted) {
        if (!granted) {
            return;
        }
        if (requestCode == REQUEST_CODE_IMAGE_BLUR_FACE) {
            startBlurFace();
        } else if (requestCode == REQUEST_CODE_IMAGE_NST_APPLY_PICTURE) {
            startNstApply();
        } else if (requestCode == REQUEST_CODE_IMAGE_QR_CENSOR) {
            startQrCensor();
        } else if (requestCode == REQUEST_CODE_QR_SCAN) {
            startQrScan();
        } else if (requestCode == REQUEST_CODE_IMAGE_PORTRAIT) {
            startPortrait();
        } else if (requestCode == REQUEST_CODE_IMAGE_MAGIC_ERASER) {
            startMagicEraser();
        } else if (requestCode == REQUEST_CODE_IMAGE_AI_DETECT) {
            startAIDetect();
        } else if (requestCode == REQUEST_CODE_IMAGE_RESTORE) {
            startPhotoRestore();
        } else if (requestCode == REQUEST_CODE_IMAGE_LENS_BLUR) {
            startLensBlur();
        } else if (requestCode == REQUEST_CODE_IMAGE_BACKGROUND_REMOVAL) {
            startBackgroundRemoval();
        } else if (requestCode == REQUEST_CODE_IMAGE_REDACT) {
            startRedact();
        }
    }

    public void onImagePicked(int requestCode, int resultCode, Intent data) {
        if (resultCode != Activity.RESULT_OK) {
            return;
        }
        if (requestCode == REQUEST_CODE_IMAGE_BLUR_FACE) {
            pushFaceEditor(data);
        } else if (requestCode == REQUEST_CODE_IMAGE_NST_APPLY_PICTURE) {
            pushStyleEditor(data);
        } else if (requestCode == REQUEST_CODE_IMAGE_QR_CENSOR) {
            pushQrCensorEditor(data);
        } else if (requestCode == REQUEST_CODE_IMAGE_PORTRAIT) {
            pushPortraitEditor(data);
        } else if (requestCode == REQUEST_CODE_IMAGE_MAGIC_ERASER) {
            pushMagicEraserEditor(data);
        } else if (requestCode == REQUEST_CODE_IMAGE_REDACT) {
            pushRedactEditor(data);
        } else if (requestCode == REQUEST_CODE_IMAGE_AI_DETECT) {
            pushAIDetect(data);
        } else if (requestCode == REQUEST_CODE_IMAGE_RESTORE) {
            pushPhotoRestoreEditor(data);
        } else if (requestCode == REQUEST_CODE_IMAGE_LENS_BLUR) {
            pushLensBlurEditor(data);
        } else if (requestCode == REQUEST_CODE_IMAGE_BACKGROUND_REMOVAL) {
            pushBackgroundRemovalEditor(data);
        }
    }

    /**
     * Push the interactive face editor page for the picked images
     */
    private void pushFaceEditor(Intent data) {
        List<Uri> pickedUris = collectPickedUris(data);
        if (pickedUris.isEmpty()) {
            return;
        }
        ArrayList<String> uris = new ArrayList<>();
        for (Uri uri : pickedUris) {
            uris.add(uri.toString());
        }
        mNavigator.push(Routes.FACE_EDITOR_PAGE, new UriList(uris));
    }

    /**
     * Push the interactive style editor page for the picked images
     */
    private void pushStyleEditor(Intent data) {
        List<Uri> pickedUris = collectPickedUris(data);
        if (pickedUris.isEmpty()) {
            return;
        }
        ArrayList<String> uris = new ArrayList<>();
        for (Uri uri : pickedUris) {
            uris.add(uri.toString());
        }
        mNavigator.push(Routes.STYLE_EDITOR_PAGE, new UriList(uris));
    }

    /**
     * Push the interactive QR censor editor page for the picked images
     */
    private void pushQrCensorEditor(Intent data) {
        List<Uri> pickedUris = collectPickedUris(data);
        if (pickedUris.isEmpty()) {
            return;
        }
        ArrayList<String> uris = new ArrayList<>();
        for (Uri uri : pickedUris) {
            uris.add(uri.toString());
        }
        mNavigator.push(Routes.QR_CENSOR_EDITOR_PAGE, new UriList(uris));
    }

    /**
     * Push the interactive portrait editor page for the picked images
     */
    private void pushPortraitEditor(Intent data) {
        List<Uri> pickedUris = collectPickedUris(data);
        if (pickedUris.isEmpty()) {
            return;
        }
        ArrayList<String> uris = new ArrayList<>();
        for (Uri uri : pickedUris) {
            uris.add(uri.toString());
        }
        mNavigator.push(Routes.PORTRAIT_EDITOR_PAGE, new UriList(uris));
    }

    /**
     * Push the interactive magic eraser editor page, the edit works on a
     * single image so only the first picked uri is taken
     */
    private void pushMagicEraserEditor(Intent data) {
        List<Uri> pickedUris = collectPickedUris(data);
        if (pickedUris.isEmpty()) {
            return;
        }
        ArrayList<String> uris = new ArrayList<>();
        uris.add(pickedUris.get(0).toString());
        mNavigator.push(Routes.MAGIC_ERASER_EDITOR_PAGE, new UriList(uris));
    }

    /**
     * Push the interactive manual redact editor page, the edit works on a
     * single image so only the first picked uri is taken (the magic eraser
     * single-image pattern)
     */
    private void pushRedactEditor(Intent data) {
        List<Uri> pickedUris = collectPickedUris(data);
        if (pickedUris.isEmpty()) {
            return;
        }
        ArrayList<String> uris = new ArrayList<>();
        uris.add(pickedUris.get(0).toString());
        mNavigator.push(Routes.REDACT_EDITOR_PAGE, new UriList(uris));
    }

    /**
     * Push the AI image detector page, the detection works on a single
     * image so only the first picked uri is taken
     */
    private void pushAIDetect(Intent data) {
        List<Uri> pickedUris = collectPickedUris(data);
        if (pickedUris.isEmpty()) {
            return;
        }
        ArrayList<String> uris = new ArrayList<>();
        uris.add(pickedUris.get(0).toString());
        mNavigator.push(Routes.AI_DETECT_PAGE, new UriList(uris));
    }

    /**
     * Push the photo restore editor page, the deblur works on a single
     * image so only the first picked uri is taken
     */
    private void pushPhotoRestoreEditor(Intent data) {
        List<Uri> pickedUris = collectPickedUris(data);
        if (pickedUris.isEmpty()) {
            return;
        }
        ArrayList<String> uris = new ArrayList<>();
        uris.add(pickedUris.get(0).toString());
        mNavigator.push(Routes.PHOTO_RESTORE_EDITOR_PAGE, new UriList(uris));
    }

    /**
     * Push the interactive lens blur editor page for the picked images
     */
    private void pushLensBlurEditor(Intent data) {
        List<Uri> pickedUris = collectPickedUris(data);
        if (pickedUris.isEmpty()) {
            return;
        }
        ArrayList<String> uris = new ArrayList<>();
        for (Uri uri : pickedUris) {
            uris.add(uri.toString());
        }
        mNavigator.push(Routes.LENS_BLUR_EDITOR_PAGE, new UriList(uris));
    }

    /**
     * Push the background removal editor page, the edit works on a single
     * image so only the first picked uri is taken (the magic eraser
     * single-image pattern)
     */
    private void pushBackgroundRemovalEditor(Intent data) {
        List<Uri> pickedUris = collectPickedUris(data);
        if (pickedUris.isEmpty()) {
            return;
        }
        ArrayList<String> uris = new ArrayList<>();
        uris.add(pickedUris.get(0).toString());
        mNavigator.push(Routes.BACKGROUND_REMOVAL_EDITOR_PAGE, new UriList(uris));
    }

    /**
     * Push the live camera QR scanner page, no route args needed
     */
    private void pushQrScanner() {
        mNavigator.push(Routes.QR_SCANNER_PAGE);
    }

    private List<Uri> collectPickedUris(Intent data) {
        List<Uri> uriList = new ArrayList<>();
        if (data == null) {
            return uriList;
        }
        ClipData clipData = data.getClipData();
        if (clipData != null) {
            int count = clipData.getItemCount();
            for (int i = 0; i < count; i++) {
                uriList.add(clipData.getItemAt(i).getUri());
            }
        } else if (data.getData() != null) {
            uriList.add(data.getData());
        }
        return uriList;
    }
}
