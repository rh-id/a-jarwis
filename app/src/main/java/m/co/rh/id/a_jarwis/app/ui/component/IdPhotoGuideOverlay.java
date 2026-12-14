package m.co.rh.id.a_jarwis.app.ui.component;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import androidx.annotation.Nullable;

import java.util.function.BooleanSupplier;

/**
 * Transparent guide overlay of the ID photo (pas-foto) mode, drawn on top of
 * the portrait editor image view while the ID mode is enabled: the crop
 * frame the export will cut, a translucent band between the estimated crown
 * and chin of the detected head and the eye line of the detected landmarks.
 * <p>
 * All geometry is NORMALIZED (0..1, y down) — the same space the page state
 * (crop rect, landmarks) uses — mapped through the image view's current
 * matrix for display (the caller supplies
 * {@code new Matrix(imageMatrix).preScale(bitmapW, bitmapH)}, the
 * MagicEraser overlay sync pattern) and inverted for the touch mapping.
 * <p>
 * GESTURE CONTRACT (the BrushOverlayView pattern, copied structurally): a
 * single finger TRANSLATES the crop rect (normalized, clamped to 0..1;
 * committing the translation is the page's job through
 * {@link OnCropCommittedListener}); a second pointer joining cancels the
 * translation (the pre-drag rect is restored) and the whole touch stream is
 * forwarded through {@link OnNavigationForwardListener} so two fingers
 * navigate the display; a stationary single-finger press longer than the
 * hold delay fires {@link OnCompareHoldListener} so the page's
 * hold-to-compare peek keeps working while the overlay is active. Accepted
 * trade-off: there is NO single-finger pan while the overlay is active.
 * The busy guard ({@link #setBusyGuard(BooleanSupplier)}) makes a drag
 * start a no-op while an editor pipeline is running.
 * <p>
 * The view is transient (a plain field of the editor page); the committed
 * crop lives in the serializable page state and is pushed back with
 * {@link #setCropRect(float[])} on every rebuild. The page hides the overlay
 * with {@link #setHidden(boolean)} while the compare peek is active, while
 * the ID mode is disabled or while the blur mode is active.
 */
public class IdPhotoGuideOverlay extends View {

    /**
     * Listener notified when a crop translation was committed (the finger
     * was lifted), carrying the new normalized {left, top, right, bottom};
     * the editor page stores it in its state and re-emits
     */
    public interface OnCropCommittedListener {
        void onCropCommitted(float[] cropRect);
    }

    /**
     * Listener receiving the touch stream after a second pointer joined a
     * single-finger crop drag: the editor page forwards it to its zoom
     * controller so two fingers navigate the display while one finger
     * drags the crop
     */
    public interface OnNavigationForwardListener {
        /**
         * @return true when the forwarded event was consumed
         */
        boolean onForwardTouchEvent(MotionEvent event);
    }

    /**
     * Listener notified when a stationary single-finger press became the
     * hold-to-compare gesture, the page peeks the original image until
     * {@link #onCompareHoldEnd()} — the events stay consumed by this view
     * meanwhile
     */
    public interface OnCompareHoldListener {
        void onCompareHoldStart();

        void onCompareHoldEnd();
    }

    /**
     * Stroke width of the crop frame in dp
     */
    private static final float CROP_STROKE_DP = 1.5f;
    /**
     * Eye line stroke width in dp
     */
    private static final float EYE_LINE_STROKE_DP = 1f;
    /**
     * Translucent fill of the area dimmed OUTSIDE the crop frame
     */
    private static final int OUTSIDE_DIM_COLOR = 0x66000000;
    /**
     * Translucent fill of the crown-to-chin head band inside the crop
     */
    private static final int HEAD_BAND_COLOR = 0x33FFFFFF;
    /**
     * Press duration that turns a stationary single-finger press into the
     * hold-to-compare gesture
     */
    private static final long COMPARE_HOLD_DELAY_MS = 300;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Runnable mCompareHoldRunnable = this::fireCompareHold;
    private final Paint mCropStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mDimPaint = new Paint();
    private final Paint mHeadBandPaint = new Paint();
    private final Paint mEyeLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix mMatrix = new Matrix();
    private final Matrix mInverseMatrix = new Matrix();
    private final RectF mTmpRectF = new RectF();

    /**
     * The crop rect drawn and translated, normalized {left, top, right,
     * bottom} — a working copy of the page state pushed via
     * {@link #setCropRect(float[])}
     */
    @Nullable
    private float[] mCropRect;
    /**
     * The normalized face landmarks (10 floats: right eye, left eye, nose
     * tip, right mouth, left mouth — x,y pairs) pushed by the page, null
     * when no face was detected (no band or eye line is drawn)
     */
    @Nullable
    private float[] mLandmarks;
    private OnCropCommittedListener mOnCropCommittedListener;
    private OnNavigationForwardListener mOnNavigationForwardListener;
    private OnCompareHoldListener mOnCompareHoldListener;
    /**
     * Busy guard consulted at every drag start, handed in by the page
     * (true = an editor pipeline is running, the gesture is a no-op)
     */
    @Nullable
    private BooleanSupplier mBusyGuard;
    /**
     * Page-owned hidden state: the overlay draws nothing while hidden (the
     * compare peek is active, the ID mode is disabled or the blur mode is
     * active)
     */
    private boolean mHidden;
    /**
     * true while the hold-to-compare delay is pending
     */
    private boolean mCompareHoldPending;
    /**
     * true while the hold-to-compare peek is active
     */
    private boolean mCompareHoldActive;
    /**
     * true while a second pointer turned the gesture into a navigation
     */
    private boolean mIsForwardingNavigation;
    /**
     * true while a single finger is translating the crop
     */
    private boolean mIsTranslatingCrop;
    /**
     * The crop rect at the drag start, restored when the translation is
     * cancelled by a second pointer or a gesture cancel
     */
    @Nullable
    private float[] mDragStartCropRect;
    private float mLastX;
    private float mLastY;
    private float mDownX;
    private float mDownY;
    private float mViewTouchSlop;

    public IdPhotoGuideOverlay(Context context) {
        super(context);
        init();
    }

    public IdPhotoGuideOverlay(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        int accent = resolveAccentColor();
        float density = android.content.res.Resources.getSystem()
                .getDisplayMetrics().density;
        mCropStrokePaint.setColor(accent);
        mCropStrokePaint.setStyle(Paint.Style.STROKE);
        mCropStrokePaint.setStrokeWidth(CROP_STROKE_DP * density);
        mEyeLinePaint.setColor(accent);
        mEyeLinePaint.setStyle(Paint.Style.STROKE);
        mEyeLinePaint.setStrokeWidth(EYE_LINE_STROKE_DP * density);
        mHeadBandPaint.setColor(HEAD_BAND_COLOR);
        mDimPaint.setColor(OUTSIDE_DIM_COLOR);
        mViewTouchSlop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
    }

    private int resolveAccentColor() {
        TypedValue typedValue = new TypedValue();
        if (getContext().getTheme().resolveAttribute(
                androidx.appcompat.R.attr.colorPrimary, typedValue, true)) {
            return typedValue.data;
        }
        return 0xFF0277BD;
    }

    public void setOnCropCommittedListener(OnCropCommittedListener listener) {
        mOnCropCommittedListener = listener;
    }

    public void setOnNavigationForwardListener(OnNavigationForwardListener listener) {
        mOnNavigationForwardListener = listener;
    }

    public void setOnCompareHoldListener(OnCompareHoldListener listener) {
        mOnCompareHoldListener = listener;
    }

    /**
     * Set the busy guard consulted at drag start: true = an editor pipeline
     * is running, the gesture is ignored. Handed in by the page so the
     * overlay never touches the progress dialog itself.
     */
    public void setBusyGuard(@Nullable BooleanSupplier busyGuard) {
        mBusyGuard = busyGuard;
    }

    /**
     * Push the current image matrix (normalized image space to view space,
     * supplied by the editor page as
     * {@code new Matrix(imageMatrix).preScale(bitmapW, bitmapH)}), a copy
     * is kept and inverted for the touch mapping
     */
    public void setMatrix(@Nullable Matrix matrix) {
        if (matrix == null) {
            return;
        }
        mMatrix.set(matrix);
        mMatrix.invert(mInverseMatrix);
        invalidate();
    }

    /**
     * Replace the drawn crop rect with the given normalized
     * {left, top, right, bottom} from the page state (a copy is kept);
     * null hides the crop drawing (no usable crop yet)
     */
    public void setCropRect(@Nullable float[] cropRect) {
        if (mIsTranslatingCrop) {
            // a drag in flight owns the working rect, the page state push
            // (a reflection pass) must not snap it under the finger
            return;
        }
        mCropRect = cropRect == null ? null : cropRect.clone();
        invalidate();
    }

    /**
     * Push the normalized face landmarks (14 floats: 10 landmark floats —
     * right eye, left eye, nose tip, right mouth, left mouth as x,y pairs —
     * followed by the face rect as {left, top, right, bottom}), null when
     * no face was detected: no head band or eye line is drawn then
     */
    public void setFaceLandmarks(@Nullable float[] landmarks) {
        mLandmarks = landmarks == null ? null : landmarks.clone();
        invalidate();
    }

    /**
     * Page-owned hidden state: the overlay draws nothing while hidden
     * (compare peek active, ID mode disabled, blur mode active)
     */
    public void setHidden(boolean hidden) {
        mHidden = hidden;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (mHidden || mMatrix.isIdentity() || mCropRect == null) {
            return;
        }
        RectF cropView = toViewRect(mCropRect);
        // dim the area outside the crop frame so the kept region reads
        canvas.drawRect(0, 0, getWidth(), cropView.top, mDimPaint);
        canvas.drawRect(0, cropView.bottom, getWidth(), getHeight(), mDimPaint);
        canvas.drawRect(0, cropView.top, cropView.left, cropView.bottom, mDimPaint);
        canvas.drawRect(cropView.right, cropView.top, getWidth(), cropView.bottom, mDimPaint);
        // the head band between the estimated crown and chin, clipped to the
        // crop (a null landmark set draws no band or eye line); the layout
        // is the page's 14-float form (10 landmarks + 4 face rect floats)
        if (mLandmarks != null && mLandmarks.length >= 14) {
            float faceBoxHeight = mLandmarks[13] - mLandmarks[11];
            float eyeMidY = (mLandmarks[1] + mLandmarks[3]) / 2f;
            float mouthMidY = (mLandmarks[7] + mLandmarks[9]) / 2f;
            float crownY = IdPhotoGeometry.crownY(eyeMidY, faceBoxHeight);
            float chinY = IdPhotoGeometry.chinY(mouthMidY, faceBoxHeight);
            mTmpRectF.set(cropView.left, toViewY(crownY), cropView.right,
                    toViewY(chinY));
            if (mTmpRectF.intersect(cropView)) {
                canvas.drawRect(mTmpRectF, mHeadBandPaint);
            }
            // the eye line between the two detected eye points
            canvas.drawLine(toViewX(mLandmarks[0]), toViewY(mLandmarks[1]),
                    toViewX(mLandmarks[2]), toViewY(mLandmarks[3]), mEyeLinePaint);
        }
        // the crop frame on top of everything
        canvas.drawRect(cropView, mCropStrokePaint);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        // cancel pending hold callbacks, the page may already be disposed
        cancelCompareHold();
        mCompareHoldActive = false;
        mIsForwardingNavigation = false;
        mIsTranslatingCrop = false;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (mMatrix.isIdentity() || mCropRect == null) {
            // the image matrix is not pushed or no crop exists yet
            return false;
        }
        final int actionMasked = event.getActionMasked();
        if (mIsForwardingNavigation) {
            // two-finger navigation stream: forward every event to the zoom
            // controller until the gesture ends
            if (mOnNavigationForwardListener != null) {
                mOnNavigationForwardListener.onForwardTouchEvent(event);
            }
            if (actionMasked == MotionEvent.ACTION_UP
                    || actionMasked == MotionEvent.ACTION_CANCEL) {
                mIsForwardingNavigation = false;
            }
            return true;
        }
        switch (actionMasked) {
            case MotionEvent.ACTION_DOWN:
                if (mBusyGuard != null && mBusyGuard.getAsBoolean()) {
                    // an editor pipeline is running, the gesture is a no-op
                    // (the guard is handed in by the page)
                    return true;
                }
                mDownX = event.getX();
                mDownY = event.getY();
                mLastX = mDownX;
                mLastY = mDownY;
                mDragStartCropRect = mCropRect.clone();
                mIsTranslatingCrop = false;
                startCompareHold();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (mCompareHoldPending && movedBeyondSlop(event)) {
                    cancelCompareHold();
                }
                if (mCompareHoldActive) {
                    // the hold-to-compare peek is active, the crop drag
                    // stays paused until the finger lifts
                    return true;
                }
                if (!mIsTranslatingCrop && movedBeyondSlop(event)) {
                    // the press became a drag (the hold was cancelled above)
                    mIsTranslatingCrop = true;
                }
                if (mIsTranslatingCrop) {
                    translateCrop(event.getX() - mLastX, event.getY() - mLastY);
                    mLastX = event.getX();
                    mLastY = event.getY();
                }
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                // a second finger joined: the in-progress translation is
                // cancelled (the pre-drag crop rect is restored) and the
                // stream becomes a navigation gesture
                cancelCompareHold();
                cancelCropTranslate();
                mIsForwardingNavigation = true;
                if (mOnNavigationForwardListener != null) {
                    mOnNavigationForwardListener.onForwardTouchEvent(event);
                }
                return true;
            case MotionEvent.ACTION_UP:
                cancelCompareHold();
                if (mCompareHoldActive) {
                    // the hold-to-compare peek ends with the finger lift
                    mCompareHoldActive = false;
                    if (mOnCompareHoldListener != null) {
                        mOnCompareHoldListener.onCompareHoldEnd();
                    }
                    return true;
                }
                if (mIsTranslatingCrop) {
                    mIsTranslatingCrop = false;
                    if (mOnCropCommittedListener != null && mCropRect != null) {
                        mOnCropCommittedListener.onCropCommitted(mCropRect.clone());
                    }
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                // a cancelled gesture discards the in-progress translation
                cancelCompareHold();
                if (mCompareHoldActive) {
                    mCompareHoldActive = false;
                    if (mOnCompareHoldListener != null) {
                        mOnCompareHoldListener.onCompareHoldEnd();
                    }
                    return true;
                }
                cancelCropTranslate();
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    private boolean movedBeyondSlop(MotionEvent event) {
        float dx = event.getX() - mDownX;
        float dy = event.getY() - mDownY;
        return dx * dx + dy * dy > mViewTouchSlop * mViewTouchSlop;
    }

    private void startCompareHold() {
        mCompareHoldPending = true;
        mHandler.postDelayed(mCompareHoldRunnable, COMPARE_HOLD_DELAY_MS);
    }

    private void cancelCompareHold() {
        mCompareHoldPending = false;
        mHandler.removeCallbacks(mCompareHoldRunnable);
    }

    /**
     * The stationary press became the hold-to-compare gesture: any
     * in-progress crop translation is cancelled (the pre-drag rect is
     * restored) and the page peeks the original image until the finger
     * lifts
     */
    private void fireCompareHold() {
        mCompareHoldPending = false;
        mCompareHoldActive = true;
        cancelCropTranslate();
        if (mOnCompareHoldListener != null) {
            mOnCompareHoldListener.onCompareHoldStart();
        }
    }

    /**
     * Discard the in-progress crop translation and restore the pre-drag
     * rect (the page state was never mutated by the drag)
     */
    private void cancelCropTranslate() {
        mIsTranslatingCrop = false;
        if (mDragStartCropRect != null) {
            mCropRect = mDragStartCropRect;
            mDragStartCropRect = null;
            invalidate();
        }
    }

    /**
     * Translate the working crop rect by the given view-space delta mapped
     * into the normalized image space (the geometry helper clamps it to
     * 0..1)
     */
    private void translateCrop(float viewDx, float viewDy) {
        if (mCropRect == null) {
            return;
        }
        float[] point = new float[]{viewDx, viewDy};
        mInverseMatrix.mapVectors(point);
        mCropRect = IdPhotoGeometry.translateCropRect(mCropRect, point[0], point[1]);
        invalidate();
    }

    private RectF toViewRect(float[] normalizedRect) {
        float[] points = new float[]{normalizedRect[0], normalizedRect[1],
                normalizedRect[2], normalizedRect[3]};
        mMatrix.mapPoints(points);
        return new RectF(points[0], points[1], points[2], points[3]);
    }

    private float toViewX(float normalizedX) {
        float[] point = new float[]{normalizedX, 0f};
        mMatrix.mapPoints(point);
        return point[0];
    }

    private float toViewY(float normalizedY) {
        float[] point = new float[]{0f, normalizedY};
        mMatrix.mapPoints(point);
        return point[1];
    }
}
