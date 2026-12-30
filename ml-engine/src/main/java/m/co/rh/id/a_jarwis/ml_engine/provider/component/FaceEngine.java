package m.co.rh.id.a_jarwis.ml_engine.provider.component;

import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;

import android.graphics.PointF;

import m.co.rh.id.a_jarwis.ml_engine.model.BlurConfig;
import m.co.rh.id.a_jarwis.ml_engine.model.CancelledCheck;
import m.co.rh.id.a_jarwis.ml_engine.model.FaceLandmarks;
import m.co.rh.id.a_jarwis.ml_engine.model.PipelineCancelledException;

import org.opencv.android.Utils;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;
import org.opencv.objdetect.FaceDetectorYN;
import org.opencv.objdetect.FaceRecognizerSF;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import m.co.rh.id.a_jarwis.base.provider.component.helper.ImageHelper;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.MLEngineInstance.ModelType;
import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.aprovider.Provider;
import m.co.rh.id.aprovider.ProviderValue;

/**
 * Face engine of the module: detects faces in a bitmap, compares two faces
 * for identity and composites the configured censor style (Gaussian blur,
 * opaque black solid or pixelate) over the detected or selected face
 * regions.
 * <p>
 * All face operations are synchronized on the engine monitor: the face
 * models will become shared cached instances (follow-up commit), and every
 * detector call mutates the shared detector via setInputSize, so two
 * concurrent face operations on one instance would race on the shared
 * native detector. Callers already run them from background executors,
 * the engine monitor makes the required serialization explicit instead of
 * relying on that discipline.
 */
public class FaceEngine {
    private static final String TAG = "FaceEngine";
    /**
     * Gaussian blur kernel size used to blur a full resolution face crop
     */
    private static final int BLUR_KERNEL_SIZE = 201;
    /**
     * Minimum Gaussian blur kernel size, OpenCV requires a positive odd kernel size
     */
    private static final int BLUR_KERNEL_SIZE_MIN = 3;
    /**
     * Gaussian blur sigma used to blur a full resolution face crop
     */
    private static final double BLUR_KERNEL_SIGMA = 100;
    /**
     * Gaussian blur kernel size relative to the face min dimension for each
     * strength level 1..5 (see BlurConfig strength constants), the kernel scales
     * with the face size so the blur strength is consistent across face sizes
     * (the previous fixed 201 kernel blurred small faces much stronger than
     * large ones), strength 3 on a typical face size approximates that look
     */
    private static final float[] STRENGTH_KERNEL_FACTOR = {0.35f, 0.50f, 0.67f, 0.85f, 1.00f};
    /**
     * Gaussian blur sigma relative to its kernel size, the previous fixed
     * kernel 201 / sigma 100 look is preserved with the same ratio.
     * Package-private so the portrait background blur reuses the same look
     */
    static final float BLUR_SIGMA_SCALE = 0.5f;
    /**
     * Feather width of the shape mask relative to the face crop min dimension
     */
    private static final float SHAPE_FEATHER_SCALE = 0.12f;
    /**
     * Rounded corner radius of the square shape mask relative to the face crop min dimension
     */
    private static final float SHAPE_SQUARE_CORNER_SCALE = 0.10f;

    private final ILogger mLogger;
    private final ImageHelper mImageHelper;
    private final ProviderValue<MLEngineInstance> mEngineInstance;

    public FaceEngine(Provider provider) {
        mLogger = provider.get(ILogger.class);
        mImageHelper = provider.get(ImageHelper.class);
        mEngineInstance = provider.lazyGet(MLEngineInstance.class);
    }

    /**
     * Check whether the YuNet face detection model is downloaded and usable,
     * so the face flows can prompt the model download before opening the
     * editor.
     *
     * @return true when the face detection model file is already downloaded
     */
    public boolean isFaceDetectAvailable() {
        return mEngineInstance.get().isModelAvailable(ModelType.FACE_DETECT);
    }

    /**
     * Opaque model id of the face detection model, used to key download
     * requests through ModelDownloadDialog/ModelDownloadWorker (the engines
     * are the only model id producers).
     *
     * @return the opaque model id of the face detection model
     */
    public String faceDetectModelId() {
        return ModelType.FACE_DETECT.getId();
    }

    /**
     * Check whether the SFace face recognition model is downloaded and usable.
     * Kept for API symmetry with the other engine facades, no app flow gates
     * on the recognizer today.
     *
     * @return true when the face recognition model file is already downloaded
     */
    public boolean isFaceRecognizerAvailable() {
        return mEngineInstance.get().isModelAvailable(ModelType.FACE_RECOGNIZER);
    }

    /**
     * Release the cached native face models: frees the cached YuNet detector
     * and SFace recognizer nets (see the MLEngineInstance release contract),
     * called by FaceEditorPage on dispose so the face nets stay resident
     * only during face sessions. The next face session lazily re-parses
     * them from the model files on demand.
     */
    public void releaseFaceModels() {
        mEngineInstance.get().releaseFaceModels();
    }

    /**
     * Check if faceImage detected in imageToBeSearch or not
     *
     * @param faceImage       image to be checked expected contains one face
     * @param imageToBeSearch image to be scanned
     * @return list of rectangle that this engine recognize from imageToBeSearch
     */
    public synchronized List<Rect> searchFace(Bitmap faceImage, Bitmap imageToBeSearch) {
        List<Rect> resultList = new ArrayList<>();
        // no cancellation hook on this legacy flow yet: an always-false
        // check keeps the internal detect/compare contract
        Mat faceLocOwner = detectFaceRaw(faceImage, () -> false);
        Mat imageSearch = null;
        try {
            if (faceLocOwner.rows() > 1 || faceLocOwner.rows() < 1) {
                throw new IllegalArgumentException("Face to be searched must be one only");
            }
            imageSearch = detectFaceRaw(imageToBeSearch, () -> false);
            int rowSize = imageSearch.rows();
            if (rowSize > 0) {
                // row() returns a view sharing the owner's memory, the owner
                // stays alive until the views are released below
                Mat faceLoc = faceLocOwner.row(0);
                try {
                    for (int i = 0; i < rowSize; i++) {
                        Mat detectedFace = imageSearch.row(i);
                        try {
                            boolean faceSimilar = isFaceSimilar(faceImage, imageToBeSearch,
                                    faceLoc, detectedFace, () -> false);
                            if (faceSimilar) {
                                resultList.add(faceDetectToRect(detectedFace));
                            }
                        } finally {
                            detectedFace.release();
                        }
                    }
                } finally {
                    faceLoc.release();
                }
            }
        } finally {
            if (imageSearch != null) {
                imageSearch.release();
            }
            faceLocOwner.release();
        }
        return resultList;
    }

    /**
     * Process bitmap using face detection engine and return a list of rectangle indicating location of faces
     *
     * @param bitmap image to be scanned, never recycled by this method
     * @param cancelled abort hook, checked before the detector's native
     * detect call so a dead consumer can stop the pipeline (throws
     * PipelineCancelledException — treat it as a silent abort, not a
     * failure)
     */
    public synchronized List<Rect> detectFace(Bitmap bitmap,
                                              CancelledCheck cancelled) {
        List<Rect> rectList = new ArrayList<>();
        Mat faceOutput = detectFaceRaw(bitmap, cancelled);
        try {
            int totalFace = faceOutput.rows();
            for (int i = 0; i < totalFace; i++) {
                Mat detectedFace = faceOutput.row(i);
                try {
                    rectList.add(faceDetectToRect(detectedFace));
                } finally {
                    detectedFace.release();
                }
            }
        } finally {
            faceOutput.release();
        }
        return rectList;
    }

    /**
     * Detect faces in the given bitmap and return their five-point landmarks
     * plus the face rect and detection score, one entry per detected face.
     * Runs the same YuNet detector as
     * {@link #detectFace(Bitmap, CancelledCheck)} — the
     * detection gates on the single FACE_DETECT model only, the SFace
     * recognizer stays untouched.
     * <p>
     * YuNet landmark order (documented per the detector's fixed row layout):
     * right eye, left eye, nose tip, right mouth corner, left mouth corner —
     * "right" and "left" are the SUBJECT's right and left, so for a facing
     * subject the right eye sits on the image's left side. The confidence is
     * the detector score in (0, 1]. An empty list means no face was
     * detected; the landmarks are in the bitmap's pixel space.
     *
     * @param bitmap image to be scanned, never recycled by this method
     * @return one {@link FaceLandmarks} per detected face, owned by the
     * caller; empty when the detector found no face
     */
    public synchronized List<FaceLandmarks> detectFaceLandmarks(Bitmap bitmap) {
        List<FaceLandmarks> landmarkList = new ArrayList<>();
        // no cancellation hook on this flow yet (see detectFace): an
        // always-false check keeps the internal detect contract
        Mat faceOutput = detectFaceRaw(bitmap, () -> false);
        try {
            int totalFace = faceOutput.rows();
            for (int i = 0; i < totalFace; i++) {
                Mat detectedFace = faceOutput.row(i);
                try {
                    if (detectedFace.cols() < 15) {
                        // a malformed row cannot produce landmarks, skip it
                        continue;
                    }
                    landmarkList.add(new FaceLandmarks(
                            new PointF((float) detectedFace.get(0, 4)[0],
                                    (float) detectedFace.get(0, 5)[0]),
                            new PointF((float) detectedFace.get(0, 6)[0],
                                    (float) detectedFace.get(0, 7)[0]),
                            new PointF((float) detectedFace.get(0, 8)[0],
                                    (float) detectedFace.get(0, 9)[0]),
                            new PointF((float) detectedFace.get(0, 10)[0],
                                    (float) detectedFace.get(0, 11)[0]),
                            new PointF((float) detectedFace.get(0, 12)[0],
                                    (float) detectedFace.get(0, 13)[0]),
                            faceDetectToRect(detectedFace),
                            (float) detectedFace.get(0, 14)[0]));
                } finally {
                    detectedFace.release();
                }
            }
        } finally {
            faceOutput.release();
        }
        return landmarkList;
    }

    /**
     * Process bitmap using face detection engine, blur and process the bitmap.
     * Retained intentionally for future reference-image-based flows
     * (blur all detected faces except/similar to the given face crops),
     * currently unused by the app. Deliberately blur-only: the censor style
     * of {@link BlurConfig} is only honoured by the editor paths below.
     *
     * @return blurred image or null if face is not detected
     */
    public synchronized Bitmap blurFace(Bitmap originalBitmap, Collection<Bitmap> faces, boolean isExclude) {
        Bitmap result = null;
        // no cancellation hook on this legacy flow yet (see detectFace): an
        // always-false check keeps the internal detect/compare contract
        Mat rectList = detectFaceRaw(originalBitmap, () -> false);
        try {
            if (rectList.rows() > 0) {
                result = Bitmap.createBitmap(originalBitmap.getWidth(), originalBitmap.getHeight(), Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(result);
                canvas.drawBitmap(originalBitmap, 0, 0, null);
                boolean excludedFaceEmpty = faces == null || faces.isEmpty();
                int size = rectList.rows();
                for (int i = 0; i < size; i++) {
                    Mat faceLoc = rectList.row(i);
                    try {
                        if (!excludedFaceEmpty) {
                            boolean skipBlur = false;
                            for (Bitmap bitmap : faces) {
                                Mat excludeFaceMat = detectFaceRaw(bitmap, () -> false);
                                try {
                                    Mat excludeFaceLoc = excludeFaceMat.row(0);
                                    try {
                                        boolean faceSimilar = isFaceSimilar(originalBitmap, bitmap,
                                                faceLoc, excludeFaceLoc, () -> false);
                                        if (faceSimilar) {
                                            if (isExclude) {
                                                skipBlur = true;
                                                break;
                                            }
                                        } else {
                                            if (!isExclude) {
                                                skipBlur = true;
                                                break;
                                            }
                                        }
                                    } finally {
                                        excludeFaceLoc.release();
                                    }
                                } finally {
                                    excludeFaceMat.release();
                                }
                            }
                            if (skipBlur) {
                                continue;
                            }
                        }
                        Rect faceLocRect = faceDetectToRect(faceLoc);
                        Bitmap faceCrop = cropBitmap(originalBitmap, faceLocRect);
                        Mat faceCropRaw = new Mat();
                        try {
                            Utils.bitmapToMat(faceCrop, faceCropRaw);
                            Imgproc.GaussianBlur(faceCropRaw, faceCropRaw,
                                    new Size(BLUR_KERNEL_SIZE, BLUR_KERNEL_SIZE), BLUR_KERNEL_SIGMA);
                            Bitmap blurredFace = Bitmap.createBitmap(faceCropRaw.cols(), faceCropRaw.rows(), Bitmap.Config.ARGB_8888);
                            Utils.matToBitmap(faceCropRaw, blurredFace);
                            canvas.drawBitmap(blurredFace, null, faceLocRect, null);
                            faceCrop.recycle();
                            blurredFace.recycle();
                        } finally {
                            faceCropRaw.release();
                        }
                    } finally {
                        faceLoc.release();
                    }
                }
            }
        } finally {
            rectList.release();
        }
        return result;
    }

    /**
     * Process the bitmap by compositing the configured censor style (Gaussian
     * blur, opaque black solid or pixelate, see {@link BlurConfig} style
     * constants) only at the given rects.
     * Used by the face/QR editors to censor only the faces/codes selected by
     * the user.
     *
     * @param originalBitmap bitmap to be processed
     * @param rectsToBlur    rects (in originalBitmap coordinate) to be censored
     * @param config         censor shape, strength and style configuration,
     *                       null falls back to the default configuration
     * @return a copy of the originalBitmap with the censor effect composited at the given rects,
     * or a copy of the originalBitmap when the given rects is null or empty
     */
    public synchronized Bitmap blurFacesAt(Bitmap originalBitmap, List<Rect> rectsToBlur, BlurConfig config) {
        BlurConfig blurConfig = config == null ? new BlurConfig() : config;
        Bitmap result = Bitmap.createBitmap(originalBitmap.getWidth(),
                originalBitmap.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(result);
        canvas.drawBitmap(originalBitmap, 0, 0, null);
        if (rectsToBlur != null && !rectsToBlur.isEmpty()) {
            for (Rect faceLocRect : rectsToBlur) {
                Bitmap faceCrop = cropBitmap(originalBitmap, faceLocRect);
                Bitmap effectFace = null;
                try {
                    effectFace = createCensoredCrop(faceCrop, blurConfig, 1f);
                    canvas.drawBitmap(effectFace, null, faceLocRect, null);
                } finally {
                    faceCrop.recycle();
                    if (effectFace != null) {
                        effectFace.recycle();
                    }
                }
            }
        }
        return result;
    }

    /**
     * Censor the given face crop with the configured style, using a kernel /
     * mosaic grid scaled by the given scale factor.
     * Used by the face/QR editors to pre-censor a face crop of a downscaled
     * preview bitmap, so the preview visually matches the saved full
     * resolution result. The blur kernel is back-scaled from the full
     * resolution face size, the pixelate mosaic reuses the full-resolution
     * grid (identical cell counts) so preview and full-resolution block
     * boundaries land at the same relative positions, and the crop is masked
     * with the configured feathered shape which is drawn relative to the
     * crop size.
     *
     * @param faceCrop face crop to be censored
     * @param scale    preview to full resolution scale factor,
     *                 1.0 means the crop is a full resolution crop
     * @param config   censor shape, strength and style configuration,
     *                 null falls back to the default configuration
     * @return the censored face crop
     */
    public synchronized Bitmap blurFaceCrop(Bitmap faceCrop, float scale, BlurConfig config) {
        BlurConfig blurConfig = config == null ? new BlurConfig() : config;
        if (scale <= 0f) {
            // a failed dimension decode falls back to a full resolution crop
            scale = 1f;
        }
        return createCensoredCrop(faceCrop, blurConfig, scale);
    }

    /**
     * Produce the censored crop bitmap for the given config's style:
     * the Gaussian blur, the pixelate mosaic or the opaque black solid
     * overlay (no OpenCV Mat involved), each masked with the configured
     * feathered shape. The blur kernel is derived from the crop min
     * dimension back-scaled by the given preview scale, the pixelate mosaic
     * derives its CELL COUNTS from the crop dimensions back-scaled to the
     * full resolution (the exact integer divisions the full resolution path
     * performs), so the preview grid matches the saved full resolution grid
     * by construction instead of drifting through the old compound
     * round(fullBlock * scale) rounding.
     *
     * @param faceCrop face crop to be censored, never recycled by this method
     * @param config   censor shape, strength and style configuration
     * @param scale    preview to full resolution scale factor, 1.0 means the
     *                 crop is a full resolution crop
     * @return the censored crop, owned by the caller
     */
    private static Bitmap createCensoredCrop(Bitmap faceCrop, BlurConfig config, float scale) {
        int style = config.getStyle();
        int cropMinDim = Math.min(faceCrop.getWidth(), faceCrop.getHeight());
        if (style == BlurConfig.STYLE_SOLID) {
            Bitmap solidFace = createSolidBitmap(faceCrop.getWidth(), faceCrop.getHeight());
            applyShapeMask(solidFace, config.getShape());
            return solidFace;
        }
        Mat faceCropRaw = new Mat();
        try {
            Utils.bitmapToMat(faceCrop, faceCropRaw);
            if (style == BlurConfig.STYLE_PIXELATE) {
                // the mosaic reuses the full-resolution grid: the cell counts
                // are the exact ones the full resolution path derives from the
                // face dimensions, so the preview block boundaries land at the
                // same relative positions as the saved result (a back-scaled
                // block size would round twice and drift the preview grid by
                // up to a full block width)
                int fullWidth = Math.round(faceCrop.getWidth() / scale);
                int fullHeight = Math.round(faceCrop.getHeight() / scale);
                int fullBlockSize = CensorEffects.pixelateBlockSize(
                        Math.min(fullWidth, fullHeight), config.getStrength());
                int cellsX = Math.max(1, fullWidth / fullBlockSize);
                int cellsY = Math.max(1, fullHeight / fullBlockSize);
                Mat mosaic = new Mat();
                try {
                    Imgproc.resize(faceCropRaw, mosaic,
                            new Size(cellsX, cellsY), 0, 0, Imgproc.INTER_AREA);
                    Imgproc.resize(mosaic, faceCropRaw,
                            new Size(faceCrop.getWidth(), faceCrop.getHeight()),
                            0, 0, Imgproc.INTER_NEAREST);
                } finally {
                    mosaic.release();
                }
            } else {
                int kernelSize = blurKernelSize(cropMinDim, scale, config.getStrength());
                Imgproc.GaussianBlur(faceCropRaw, faceCropRaw,
                        new Size(kernelSize, kernelSize), kernelSize * BLUR_SIGMA_SCALE);
            }
            Bitmap effectFace = Bitmap.createBitmap(faceCropRaw.cols(), faceCropRaw.rows(), Bitmap.Config.ARGB_8888);
            Utils.matToBitmap(faceCropRaw, effectFace);
            applyShapeMask(effectFace, config.getShape());
            return effectFace;
        } finally {
            faceCropRaw.release();
        }
    }

    /**
     * Gaussian blur kernel size of a crop of the given min dimension: the
     * crop dimension is back-scaled to the full resolution face dimension
     * (see computeFullKernelSize), the full resolution kernel is scaled down
     * to the crop resolution and kept odd (OpenCV requires a positive odd
     * kernel size)
     */
    private static int blurKernelSize(int cropMinDim, float scale, int strength) {
        int fullFaceMinDim = Math.round(cropMinDim / scale);
        int fullKernelSize = computeFullKernelSize(fullFaceMinDim, strength);
        int kernelSize = Math.round(fullKernelSize * scale);
        if (kernelSize < BLUR_KERNEL_SIZE_MIN) {
            kernelSize = BLUR_KERNEL_SIZE_MIN;
        }
        if (kernelSize % 2 == 0) {
            kernelSize++;
        }
        return kernelSize;
    }

    /**
     * An opaque black ARGB_8888 bitmap of the given size, the solid censor
     * style overlay
     */
    private static Bitmap createSolidBitmap(int width, int height) {
        Bitmap solid = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        new Canvas(solid).drawColor(Color.BLACK);
        return solid;
    }

    /**
     * Compute the Gaussian blur kernel size for a face of the given minimum dimension
     * at full resolution, the kernel scales with the face size so the blur strength is
     * consistent across face sizes. The kernel is clamped to
     * {@code [BLUR_KERNEL_SIZE_MIN, BLUR_KERNEL_SIZE]} and forced odd,
     * OpenCV requires a positive odd kernel size.
     *
     * @param fullFaceMinDim face min dimension (width or height) at full resolution
     * @param strength       blur strength, expected within the BlurConfig strength range,
     *                       out of range values are clamped
     * @return the Gaussian blur kernel size to be used
     */
    static int computeFullKernelSize(int fullFaceMinDim, int strength) {
        int strengthIndex = strength - 1;
        if (strengthIndex < 0) {
            strengthIndex = 0;
        } else if (strengthIndex >= STRENGTH_KERNEL_FACTOR.length) {
            strengthIndex = STRENGTH_KERNEL_FACTOR.length - 1;
        }
        int kernelSize = Math.round(fullFaceMinDim * STRENGTH_KERNEL_FACTOR[strengthIndex]);
        if (kernelSize < BLUR_KERNEL_SIZE_MIN) {
            kernelSize = BLUR_KERNEL_SIZE_MIN;
        }
        if (kernelSize > BLUR_KERNEL_SIZE) {
            kernelSize = BLUR_KERNEL_SIZE;
        }
        if (kernelSize % 2 == 0) {
            kernelSize++;
        }
        return kernelSize;
    }

    /**
     * Multiply the alpha channel of the given blurred face crop with a feathered mask
     * of the given shape, so the blurred area blends smoothly into the image instead of
     * ending with a hard edge. The mask is drawn relative to the crop size, so the
     * preview and the full resolution crops are geometrically identical (relative)
     * and the preview parity holds.
     *
     * @param blurredFace blurred face crop to be masked, modified in place
     * @param shape       one of the BlurConfig shape constants,
     *                    unknown or reserved shapes fall back to the ellipse
     */
    private static void applyShapeMask(Bitmap blurredFace, int shape) {
        int width = blurredFace.getWidth();
        int height = blurredFace.getHeight();
        int minDim = Math.min(width, height);
        Bitmap mask = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            Canvas maskCanvas = new Canvas(mask);
            Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            maskPaint.setColor(Color.WHITE);
            // feathered shape edge so the blur blends into the surrounding image
            maskPaint.setMaskFilter(new BlurMaskFilter(minDim * SHAPE_FEATHER_SCALE,
                    BlurMaskFilter.Blur.NORMAL));
            if (shape == BlurConfig.SHAPE_SQUARE) {
                maskCanvas.drawRoundRect(0, 0, width, height,
                        minDim * SHAPE_SQUARE_CORNER_SCALE, minDim * SHAPE_SQUARE_CORNER_SCALE,
                        maskPaint);
            } else {
                maskCanvas.drawOval(0, 0, width, height, maskPaint);
            }
            Canvas blurCanvas = new Canvas(blurredFace);
            Paint xferPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            xferPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            blurCanvas.drawBitmap(mask, 0, 0, xferPaint);
            xferPaint.setXfermode(null);
        } finally {
            mask.recycle();
        }
    }

    /**
     * Compare 2 faces and check if it is similar
     *
     * @param face1Loc face location row of the detectFaceRaw output of image1Src,
     * never released by this method
     * @param face2Loc face location row of the detectFaceRaw output of image2Src,
     * never released by this method
     * @param cancelled abort hook, checked immediately before the first
     * feature() inference call so a dead consumer can stop the pipeline
     * (throws PipelineCancelledException — the finally below releases every
     * Mat on that path like on any failure)
     * @return true if similar, otherwise false
     */
    protected synchronized boolean isFaceSimilar(Bitmap image1Src, Bitmap image2Src,
                                                 Mat face1Loc, Mat face2Loc,
                                                 CancelledCheck cancelled) {
        FaceRecognizerSF faceRecognizerSF = mEngineInstance.get().getFaceRecognizerModel();
        Mat image1 = new Mat();
        Mat image2 = new Mat();
        Mat alignedF1 = new Mat();
        Mat alignedF2 = new Mat();
        Mat feature1 = new Mat();
        Mat feature2 = new Mat();
        Mat feature1Match = null;
        Mat feature2Match = null;
        try {
            Utils.bitmapToMat(image1Src, image1);
            Utils.bitmapToMat(image2Src, image2);
            Imgproc.cvtColor(image1, image1, Imgproc.COLOR_RGBA2RGB);
            Imgproc.cvtColor(image2, image2, Imgproc.COLOR_RGBA2RGB);
            faceRecognizerSF.alignCrop(image1, face1Loc, alignedF1);
            faceRecognizerSF.alignCrop(image2, face2Loc, alignedF2);
            // the cancel checkpoint fires immediately before the first
            // feature() inference call (the finally below releases every
            // Mat, the recognizer net is never released here)
            if (cancelled.isCancelled()) {
                throw new PipelineCancelledException(
                        "FaceEngine face similarity aborted: the consumer is"
                                + " cancelled");
            }
            // the feature() forward output aliases the net's internal buffer
            // (OutputArray assign shares data by refcount), the next feature()
            // call overwrites it — the clone takes the result out before that
            // next forward
            faceRecognizerSF.feature(alignedF1, feature1);
            feature1Match = feature1.clone();
            faceRecognizerSF.feature(alignedF2, feature2);
            feature2Match = feature2.clone();
            double cosScore = faceRecognizerSF.match(feature1Match, feature2Match, FaceRecognizerSF.FR_COSINE);
            /*
                two faces have same identity if the cosine distance is greater than or equal to 0.363,
                or the normL2 distance is less than or equal to 1.128.
             */
            mLogger.d(TAG, "score:" + cosScore);
            return cosScore >= 0.363;
        } finally {
            image1.release();
            image2.release();
            alignedF1.release();
            alignedF2.release();
            if (feature1 != null) {
                feature1.release();
            }
            if (feature2 != null) {
                feature2.release();
            }
            if (feature1Match != null) {
                feature1Match.release();
            }
            if (feature2Match != null) {
                feature2Match.release();
            }
        }
    }

    protected Rect faceDetectToRect(Mat detectedFace) {
        int x = (int) detectedFace.get(0, 0)[0];
        int y = (int) detectedFace.get(0, 1)[0];
        int w = (int) detectedFace.get(0, 2)[0];
        int h = (int) detectedFace.get(0, 3)[0];
        return new Rect(x, y, x + w, y + h);
    }

    /**
     * Detect faces in the given bitmap with the YuNet face detector, the
     * detector input size is set from the bitmap dimensions on every call
     * (see the class javadoc why the calls are synchronized).
     *
     * @param bitmap image to be scanned, never recycled by this method
     * @param cancelled abort hook, checked immediately before the detector's
     * native detect call so a dead consumer can stop the pipeline (throws
     * PipelineCancelledException — the catch below releases the output Mat
     * on that path like on any failure)
     * @return the raw detector output, one row per detected face (see
     * faceDetectToRect for the row layout), the caller owns it and must
     * release() it
     */
    protected synchronized Mat detectFaceRaw(Bitmap bitmap,
                                             CancelledCheck cancelled) {
        FaceDetectorYN faceDetectorYN = mEngineInstance.get().getFaceDetectModel();
        faceDetectorYN.setInputSize(new Size(bitmap.getWidth(), bitmap.getHeight()));
        Mat faceInput = new Mat();
        Mat faceOutput = new Mat();
        try {
            Utils.bitmapToMat(bitmap, faceInput);
            Imgproc.cvtColor(faceInput, faceInput, Imgproc.COLOR_RGBA2RGB);
            // the cancel checkpoint fires immediately before the single
            // native detect call (the face models are re-parsed per call,
            // an aborted detection must not pay that parse)
            if (cancelled.isCancelled()) {
                throw new PipelineCancelledException(
                        "FaceEngine face detection aborted: the consumer is"
                                + " cancelled");
            }
            faceDetectorYN.detect(faceInput, faceOutput);
        } catch (RuntimeException | OutOfMemoryError e) {
            // the caller only receives a Mat on the success path, a failed
            // detection must not leak the empty output header either
            faceOutput.release();
            throw e;
        } finally {
            faceInput.release();
        }
        return faceOutput;
    }

    private Bitmap cropBitmap(final Bitmap originalBmp, Rect dest) {
        return mImageHelper.cropBitmap(originalBmp, dest);
    }
}
