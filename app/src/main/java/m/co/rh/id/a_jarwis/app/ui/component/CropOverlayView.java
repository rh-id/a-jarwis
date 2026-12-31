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
 * Freeform crop overlay of the image-utilities editor (issue #42), drawn on
 * top of the editor image view while the CROP op is selected: the crop frame
 * the save will cut, the area outside it dimmed, 4 L-shaped corner resize
 * handles and 4 edge resize handles.
 * <p>
 * All geometry is NORMALIZED (0..1, y down) in the UNROTATED source space —
 * the same space the page state's crop rect uses — mapped through the image
 * view's current matrix for display (the caller supplies
 * {@code new Matrix(imageMatrix).preScale(bitmapW, bitmapH)}, the
 * IdPhotoGuideOverlay push pattern) and inverted for the touch mapping.
 * <p>
 * GESTURE CONTRACT (the IdPhotoGuideOverlay pattern, copied structurally):
 * a single finger on a handle RESIZES the rect (the opposite corner/edge
 * stays fixed, clamped to 0..1 and to the {@link #MIN_RECT_SIZE} minimum),
 * a single finger inside the rect TRANSLATES it (normalized, clamped to
 * 0..1; committing the result is the page's job through
 * {@link OnCropCommittedListener}), a second pointer joining cancels the
 * drag (the pre-drag rect is restored) and the whole touch stream is
 * forwarded through {@link OnNavigationForwardListener} so two fingers
 * navigate the display; a stationary single-finger press on the frame or
 * outside the rect longer than the hold delay fires
 * {@link OnCompareHoldListener} so the page's hold-to-compare peek keeps
 * working while the overlay is active. The busy guard
 * ({@link #setBusyGuard(BooleanSupplier)}) makes a drag start a no-op while
 * an editor pipeline is running.
 * <p>
 * The view is transient (a plain field of the editor page); the committed
 * crop lives in the serializable page state and is pushed back with
 * {@link #setCropRect(float[])} on every rebuild. The page hides the overlay
 * with {@link #setHidden(boolean)} while the compare peek is active or
 * another op is selected.
 */
public class CropOverlayView extends View {

    /**
     * Listener notified when a crop drag was committed (the finger was
     * lifted), carrying the new normalized {left, top, right, bottom} in
     * the unrotated source space; the editor page stores it in its state
     * and re-emits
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
     * Crop frame stroke width in dp
     */
    private static final float CROP_STROKE_DP = 1.5f;
    /**
     * Handle stroke width in dp
     */
    private static final float HANDLE_STROKE_DP = 2f;
    /**
     * Touch radius of a handle in dp, a press within this distance of a
     * corner or edge handle starts a resize
     */
    private static final float HANDLE_TOUCH_RADIUS_DP = 24f;
    /**
     * Arm length of the drawn L-shaped corner mark in dp
     */
    private static final float CORNER_ARM_DP = 14f;
    /**
     * Length of the drawn edge handle mark in dp
     */
    private static final float EDGE_MARK_DP = 24f;
    /**
     * Translucent fill of the area dimmed OUTSIDE the crop frame
     */
    private static final int OUTSIDE_DIM_COLOR = 0x66000000;
    /**
     * Press duration that turns a stationary single-finger press into the
     * hold-to-compare gesture
     */
    private static final long COMPARE_HOLD_DELAY_MS = 300;
    /**
     * Minimum normalized size (width AND height) a resize can shrink the
     * rect to, 10% of the smaller normalized dimension (the normalized
     * space is 0..1 on both axes)
     */
    private static final float MIN_RECT_SIZE = 0.1f;

    /**
     * Drag modes of the current gesture
     */
    private static final int DRAG_NONE = 0;
    private static final int DRAG_TRANSLATE = 1;
    private static final int DRAG_CORNER = 2;
    private static final int DRAG_EDGE = 3;

    /**
     * Handle ids, the corner ids double as the corner indexes (0 = top
     * left, 1 = top right, 2 = bottom right, 3 = bottom left), the edge
     * ids 4..7 = top, bottom, left, right
     */
    private static final int HANDLE_NONE = -1;
    private static final int HANDLE_TOP_LEFT = 0;
    private static final int HANDLE_TOP_RIGHT = 1;
    private static final int HANDLE_BOTTOM_RIGHT = 2;
    private static final int HANDLE_BOTTOM_LEFT = 3;
    private static final int HANDLE_EDGE_TOP = 4;
    private static final int HANDLE_EDGE_BOTTOM = 5;
    private static final int HANDLE_EDGE_LEFT = 6;
    private static final int HANDLE_EDGE_RIGHT = 7;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Runnable mCompareHoldRunnable = this::fireCompareHold;
    private final Paint mCropStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mHandlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mDimPaint = new Paint();
    private final Matrix mMatrix = new Matrix();
    private final Matrix mInverseMatrix = new Matrix();
    private final RectF mTmpRectF = new RectF();
    private final float[] mTmpPoint = new float[2];

    /**
     * The crop rect drawn and dragged, normalized {left, top, right,
     * bottom} — a working copy of the page state pushed via
     * {@link #setCropRect(float[])}
     */
    @Nullable
    private float[] mCropRect;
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
     * Page-owned hidden state: the overlay draws nothing and consumes no
     * touches while hidden (the compare peek is active or another op is
     * selected — the page removes it from the touch path entirely then)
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
     * Drag mode of the current gesture, one of the {@code DRAG_*} constants
     */
    private int mDragMode = DRAG_NONE;
    /**
     * Handle the resize drag is attached to, one of the {@code HANDLE_*}
     * constants
     */
    private int mActiveHandle = HANDLE_NONE;
    /**
     * The crop rect at the drag start, restored when the drag is cancelled
     * by a second pointer or a gesture cancel
     */
    @Nullable
    private float[] mDragStartCropRect;
    private float mLastX;
    private float mLastY;
    private float mDownX;
    private float mDownY;
    private float mViewTouchSlop;
    private float mViewHandleRadius;
    /**
     * true while the current drag changed the rect (a tap that never moved
     * commits nothing)
     */
    private boolean mDragChangedRect;

    public CropOverlayView(Context context) {
        super(context);
        init();
    }

    public CropOverlayView(Context context, @Nullable AttributeSet attrs) {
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
        mHandlePaint.setColor(accent);
        mHandlePaint.setStyle(Paint.Style.STROKE);
        mHandlePaint.setStrokeWidth(HANDLE_STROKE_DP * density);
        mHandlePaint.setStrokeCap(Paint.Cap.ROUND);
        mDimPaint.setColor(OUTSIDE_DIM_COLOR);
        mViewTouchSlop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        mViewHandleRadius = HANDLE_TOUCH_RADIUS_DP * density;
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
        if (mDragMode != DRAG_NONE) {
            // a drag in flight owns the working rect, the page state push
            // (a reflection pass) must not snap it under the finger
            return;
        }
        mCropRect = cropRect == null ? null : cropRect.clone();
        invalidate();
    }

    /**
     * Page-owned hidden state: the overlay draws nothing while hidden
     * (compare peek active, another op selected)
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
        // the crop frame on top of the dim
        canvas.drawRect(cropView, mCropStrokePaint);
        drawCornerMark(canvas, cropView.left, cropView.top, 1, 1);
        drawCornerMark(canvas, cropView.right, cropView.top, -1, 1);
        drawCornerMark(canvas, cropView.right, cropView.bottom, -1, -1);
        drawCornerMark(canvas, cropView.left, cropView.bottom, 1, -1);
        float halfEdge = EDGE_MARK_DP * android.content.res.Resources
                .getSystem().getDisplayMetrics().density / 2f;
        float edgeCenterX = cropView.centerX();
        float edgeCenterY = cropView.centerY();
        canvas.drawLine(edgeCenterX - halfEdge, cropView.top,
                edgeCenterX + halfEdge, cropView.top, mHandlePaint);
        canvas.drawLine(edgeCenterX - halfEdge, cropView.bottom,
                edgeCenterX + halfEdge, cropView.bottom, mHandlePaint);
        canvas.drawLine(cropView.left, edgeCenterY - halfEdge,
                cropView.left, edgeCenterY + halfEdge, mHandlePaint);
        canvas.drawLine(cropView.right, edgeCenterY - halfEdge,
                cropView.right, edgeCenterY + halfEdge, mHandlePaint);
    }

    /**
     * Draw one L-shaped corner mark pointing into the rect, the corner at
     * the given view point, the arm directions given as +1/-1 signs
     */
    private void drawCornerMark(Canvas canvas, float cornerX, float cornerY,
                                int dirX, int dirY) {
        float arm = CORNER_ARM_DP * android.content.res.Resources.getSystem()
                .getDisplayMetrics().density;
        canvas.drawLine(cornerX, cornerY, cornerX + dirX * arm, cornerY,
                mHandlePaint);
        canvas.drawLine(cornerX, cornerY, cornerX, cornerY + dirY * arm,
                mHandlePaint);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        // cancel pending hold callbacks, the page may already be disposed
        cancelCompareHold();
        mCompareHoldActive = false;
        mIsForwardingNavigation = false;
        resetDrag();
    }

    @Override
    public boolean performClick() {
        // a tap on the overlay never performs an action (the crop drag
        // commits on the finger lift, a tap moves nothing), the
        // accessibility click is a deliberate no-op; called by the touch
        // handling on a plain tap so ClickableViewAccessibility holds
        return super.performClick();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (mHidden || mMatrix.isIdentity() || mCropRect == null) {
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
                mDragChangedRect = false;
                mActiveHandle = hitHandle(mDownX, mDownY);
                if (mActiveHandle != HANDLE_NONE) {
                    // a handle press is a resize immediately, no hold
                    mDragMode = mActiveHandle <= HANDLE_BOTTOM_LEFT
                            ? DRAG_CORNER : DRAG_EDGE;
                } else {
                    // inside or outside: the press may become a translate
                    // (inside + slop) or the hold-to-compare peek
                    mDragMode = DRAG_NONE;
                    startCompareHold();
                }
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
                if (mDragMode == DRAG_NONE && mActiveHandle == HANDLE_NONE
                        && movedBeyondSlop(event)
                        && isInsideRect(mDownX, mDownY)) {
                    // the press inside the rect became a translate (the
                    // hold was cancelled above)
                    mDragMode = DRAG_TRANSLATE;
                }
                if (mDragMode == DRAG_TRANSLATE) {
                    translateCrop(event.getX() - mLastX, event.getY() - mLastY);
                    mLastX = event.getX();
                    mLastY = event.getY();
                } else if (mDragMode == DRAG_CORNER || mDragMode == DRAG_EDGE) {
                    resizeCrop(mActiveHandle, event.getX(), event.getY());
                    mLastX = event.getX();
                    mLastY = event.getY();
                }
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                // a second finger joined: the in-progress drag is cancelled
                // (the pre-drag crop rect is restored) and the stream
                // becomes a navigation gesture
                cancelCompareHold();
                cancelDrag();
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
                    resetDrag();
                    return true;
                }
                boolean plainTap = !mDragChangedRect;
                commitDrag();
                if (plainTap) {
                    // a tap that moved nothing is a plain click: fire the
                    // accessibility click (the zoom controller tap pattern)
                    performClick();
                }
                return true;
            case MotionEvent.ACTION_CANCEL:
                // a cancelled gesture discards the in-progress drag
                cancelCompareHold();
                if (mCompareHoldActive) {
                    mCompareHoldActive = false;
                    if (mOnCompareHoldListener != null) {
                        mOnCompareHoldListener.onCompareHoldEnd();
                    }
                }
                cancelDrag();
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
     * in-progress crop drag is cancelled (the pre-drag rect is restored)
     * and the page peeks the original image until the finger lifts
     */
    private void fireCompareHold() {
        mCompareHoldPending = false;
        mCompareHoldActive = true;
        cancelDrag();
        if (mOnCompareHoldListener != null) {
            mOnCompareHoldListener.onCompareHoldStart();
        }
    }

    /**
     * Discard the in-progress drag and restore the pre-drag rect (the page
     * state was never mutated by the drag)
     */
    private void cancelDrag() {
        resetDrag();
        if (mDragStartCropRect != null) {
            mCropRect = mDragStartCropRect;
            mDragStartCropRect = null;
            invalidate();
        }
    }

    /**
     * Commit a finished drag through {@link OnCropCommittedListener}: only
     * a drag that actually moved the rect commits, a tap leaves the page
     * state copy unchanged (the working rect never diverged from it). The
     * committed rect is a copy of the working rect, the page state stays
     * the single owner afterwards.
     */
    private void commitDrag() {
        boolean changed = mDragChangedRect;
        float[] committed = mCropRect == null ? null : mCropRect.clone();
        resetDrag();
        mDragStartCropRect = null;
        if (changed && committed != null && mOnCropCommittedListener != null) {
            mOnCropCommittedListener.onCropCommitted(committed);
        }
        invalidate();
    }

    /**
     * End the drag bookkeeping without touching the working rect (the
     * rect itself is restored or kept by the callers)
     */
    private void resetDrag() {
        mDragMode = DRAG_NONE;
        mActiveHandle = HANDLE_NONE;
        mDragChangedRect = false;
    }

    /**
     * @return the handle under the given view point, one of the
     * {@code HANDLE_*} constants, {@link #HANDLE_NONE} when the point is
     * on no handle (corner handles win over edges)
     */
    private int hitHandle(float viewX, float viewY) {
        if (mCropRect == null) {
            return HANDLE_NONE;
        }
        RectF cropView = toViewRect(mCropRect);
        float radius = mViewHandleRadius;
        // corners first (top left, top right, bottom right, bottom left)
        if (within(cropView.left, cropView.top, viewX, viewY, radius)) {
            return HANDLE_TOP_LEFT;
        }
        if (within(cropView.right, cropView.top, viewX, viewY, radius)) {
            return HANDLE_TOP_RIGHT;
        }
        if (within(cropView.right, cropView.bottom, viewX, viewY, radius)) {
            return HANDLE_BOTTOM_RIGHT;
        }
        if (within(cropView.left, cropView.bottom, viewX, viewY, radius)) {
            return HANDLE_BOTTOM_LEFT;
        }
        if (Math.abs(viewY - cropView.top) <= radius
                && viewX >= cropView.left && viewX <= cropView.right) {
            return HANDLE_EDGE_TOP;
        }
        if (Math.abs(viewY - cropView.bottom) <= radius
                && viewX >= cropView.left && viewX <= cropView.right) {
            return HANDLE_EDGE_BOTTOM;
        }
        if (Math.abs(viewX - cropView.left) <= radius
                && viewY >= cropView.top && viewY <= cropView.bottom) {
            return HANDLE_EDGE_LEFT;
        }
        if (Math.abs(viewX - cropView.right) <= radius
                && viewY >= cropView.top && viewY <= cropView.bottom) {
            return HANDLE_EDGE_RIGHT;
        }
        return HANDLE_NONE;
    }

    private static boolean within(float handleX, float handleY,
                                  float viewX, float viewY, float radius) {
        float dx = viewX - handleX;
        float dy = viewY - handleY;
        return dx * dx + dy * dy <= radius * radius;
    }

    private boolean isInsideRect(float viewX, float viewY) {
        if (mCropRect == null) {
            return false;
        }
        RectF cropView = toViewRect(mCropRect);
        mTmpRectF.set(cropView);
        mTmpRectF.inset(-mViewHandleRadius, -mViewHandleRadius);
        return mTmpRectF.contains(viewX, viewY);
    }

    /**
     * Translate the working crop rect by the given view-space delta mapped
     * into the normalized image space (clamped to 0..1)
     */
    private void translateCrop(float viewDx, float viewDy) {
        if (mCropRect == null) {
            return;
        }
        mTmpPoint[0] = viewDx;
        mTmpPoint[1] = viewDy;
        mInverseMatrix.mapVectors(mTmpPoint);
        float width = mCropRect[2] - mCropRect[0];
        float height = mCropRect[3] - mCropRect[1];
        float left = clamp(mCropRect[0] + mTmpPoint[0], 0f,
                Math.max(0f, 1f - width));
        float top = clamp(mCropRect[1] + mTmpPoint[1], 0f,
                Math.max(0f, 1f - height));
        mCropRect = new float[]{left, top, left + width, top + height};
        mDragChangedRect = true;
        invalidate();
    }

    /**
     * Resize the working crop rect by moving the given handle to the given
     * view point (mapped into the normalized image space): the opposite
     * corner/edge stays fixed, the moving edges are clamped into 0..1 and
     * never pushed past the fixed edges minus the {@link #MIN_RECT_SIZE}
     * minimum
     */
    private void resizeCrop(int handle, float viewX, float viewY) {
        if (mCropRect == null) {
            return;
        }
        mTmpPoint[0] = viewX;
        mTmpPoint[1] = viewY;
        mInverseMatrix.mapPoints(mTmpPoint);
        float x = clamp(mTmpPoint[0], 0f, 1f);
        float y = clamp(mTmpPoint[1], 0f, 1f);
        float left = mCropRect[0];
        float top = mCropRect[1];
        float right = mCropRect[2];
        float bottom = mCropRect[3];
        switch (handle) {
            case HANDLE_TOP_LEFT:
                left = clamp(x, 0f, right - MIN_RECT_SIZE);
                top = clamp(y, 0f, bottom - MIN_RECT_SIZE);
                break;
            case HANDLE_TOP_RIGHT:
                right = clamp(x, left + MIN_RECT_SIZE, 1f);
                top = clamp(y, 0f, bottom - MIN_RECT_SIZE);
                break;
            case HANDLE_BOTTOM_RIGHT:
                right = clamp(x, left + MIN_RECT_SIZE, 1f);
                bottom = clamp(y, top + MIN_RECT_SIZE, 1f);
                break;
            case HANDLE_BOTTOM_LEFT:
                left = clamp(x, 0f, right - MIN_RECT_SIZE);
                bottom = clamp(y, top + MIN_RECT_SIZE, 1f);
                break;
            case HANDLE_EDGE_TOP:
                top = clamp(y, 0f, bottom - MIN_RECT_SIZE);
                break;
            case HANDLE_EDGE_BOTTOM:
                bottom = clamp(y, top + MIN_RECT_SIZE, 1f);
                break;
            case HANDLE_EDGE_LEFT:
                left = clamp(x, 0f, right - MIN_RECT_SIZE);
                break;
            case HANDLE_EDGE_RIGHT:
                right = clamp(x, left + MIN_RECT_SIZE, 1f);
                break;
            default:
                return;
        }
        mCropRect = new float[]{left, top, right, bottom};
        mDragChangedRect = true;
        invalidate();
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private RectF toViewRect(float[] normalizedRect) {
        float[] points = new float[]{normalizedRect[0], normalizedRect[1],
                normalizedRect[2], normalizedRect[3]};
        mMatrix.mapPoints(points);
        return new RectF(points[0], points[1], points[2], points[3]);
    }
}
