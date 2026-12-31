package m.co.rh.id.a_jarwis.base.ui.component;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.widget.ImageView;

import androidx.appcompat.widget.AppCompatImageView;

/**
 * Pinch-zoom / pan / double-tap-reset / hold-to-compare controller attached
 * to an existing editor preview {@link AppCompatImageView}. The controller
 * switches the image view to the MATRIX scale type in code and composes every
 * gesture transform on top of a base fit matrix computed as the EXACT
 * fitCenter equivalent ({@code Matrix.setRectToRect} with
 * {@link Matrix.ScaleToFit#CENTER} over the view's own bounds — the same
 * computation ImageView itself performs for FIT_CENTER), so the zoom 1.0
 * display is pixel-identical to the previous fitCenter behavior and any
 * hit-testing that inverts the image matrix keeps working unchanged.
 * <p>
 * TRANSIENT STATE ONLY: the controller is a plain (transient) field of its
 * owning page, nothing here is ever serialized — the navigator snapshot rule
 * (no Bitmap/Matrix in the serializable editor state) is respected by design.
 * <p>
 * Gesture model:
 * <ul>
 * <li>Pinch — {@link ScaleGestureDetector}, focal-point zoom, clamped to
 * [1.0 (fit) .. {@link #MAX_ZOOM}] relative to the fit matrix</li>
 * <li>Pan — edge clamped so the scaled image never leaves the viewport
 * (a smaller-than-viewport image is kept centered)</li>
 * <li>Double-tap — instant reset to the fit display</li>
 * <li>Single confirmed tap — {@link OnTapListener#onTap(float, float)} in
 * view coordinates plus {@code performClick()} for accessibility</li>
 * <li>Hold-to-compare — a stationary press longer than
 * {@link #COMPARE_HOLD_DELAY_MS} notifies the
 * {@link CompareHost#onCompareStart()}, the host swaps the original bitmap
 * in through {@link #startCompare(Bitmap)}; the hold is cancelled by
 * movement beyond the touch slop, by UP/CANCEL or by a second pointer, and
 * {@link CompareHost#onCompareEnd()} always follows a started compare</li>
 * </ul>
 * <p>
 * MID-STREAM TOLERANCE: the first event the controller receives may be
 * {@code ACTION_POINTER_DOWN} (forwarded mid-pinch from another view, e.g.
 * the magic eraser brush overlay). The scale detector re-baselines its span
 * on any pointer config change and the gesture detector cancels its tap
 * state on a second pointer, so the synthesized internal down state makes
 * two-finger pan/zoom work without a preceding ACTION_DOWN.
 * <p>
 * LAYOUT SAFETY: the first bitmap may arrive before the first layout pass
 * (zero view dimensions), the fit is computed on the first non-zero layout
 * and re-computed on every subsequent size change (rotation, split-screen)
 * — a size change refits the display and resets the zoom.
 */
public class ZoomPanController {

    /**
     * Listener of a single confirmed tap, the coordinates are in the image
     * view space (the same space the inverted image matrix maps into
     * bitmap coordinates)
     */
    public interface OnTapListener {
        void onTap(float viewX, float viewY);
    }

    /**
     * Host of the hold-to-compare gesture: {@link #onCompareStart()} swaps
     * the original bitmap in through {@link ZoomPanController#startCompare(Bitmap)},
     * {@link #onCompareEnd()} is notified exactly once per started compare
     * (also when the compare was ended internally, e.g. by a second pointer
     * joining the gesture) so the host can restore its own overlay states
     */
    public interface CompareHost {
        void onCompareStart();

        void onCompareEnd();
    }

    /**
     * Listener notified whenever the display matrix changed (fit, zoom, pan
     * and both compare transitions), the passed matrix is the live one of
     * the controller — read only, never mutate or retain it
     */
    public interface OnMatrixChangeListener {
        void onMatrixChanged(Matrix matrix);
    }

    /**
     * Maximum zoom factor relative to the fit display
     */
    public static final float MAX_ZOOM = 6.0f;
    /**
     * Press duration that turns a stationary single-finger press into the
     * hold-to-compare gesture
     */
    public static final long COMPARE_HOLD_DELAY_MS = 300;
    /**
     * Pan correction below this many pixels is skipped so the untouched fit
     * matrix stays bit-identical to the fitCenter result (the tap
     * hit-testing inverts exactly that matrix)
     */
    private static final float PAN_EPSILON = 0.01f;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Matrix mFitMatrix = new Matrix();
    /**
     * The composed display matrix of the working bitmap, at zoom 1.0 it is
     * identical to {@link #mFitMatrix}
     */
    private final Matrix mMatrix = new Matrix();
    /**
     * The compare display matrix (only set while comparing), derived from
     * the compare bitmap's own fit while preserving the working zoom factor
     */
    private final Matrix mCompareMatrix = new Matrix();
    private final ScaleGestureDetector mScaleGestureDetector;
    private final GestureDetector mGestureDetector;
    private final Runnable mCompareHoldRunnable = this::fireCompareHold;
    private final ViewTreeObserver.OnGlobalLayoutListener mLayoutListener =
            this::onGlobalLayout;

    private AppCompatImageView mImageView;
    /**
     * The working (primary) display bitmap handed over by
     * {@link #onNewBitmap(Bitmap)}, its dimensions are kept alongside
     * because a recycled bitmap may not be read anymore
     */
    private Bitmap mWorkingBitmap;
    private int mWorkingWidth;
    private int mWorkingHeight;
    /**
     * View dimensions the current {@link #mFitMatrix} was computed with,
     * zero means no fit was applied yet (pre first layout)
     */
    private int mFittedWidth;
    private int mFittedHeight;
    /**
     * Current zoom factor of the working display relative to the fit matrix
     */
    private float mZoomFactor = 1f;
    private int mCompareWidth;
    private int mCompareHeight;
    private boolean mComparing;
    private boolean mGestureActive;
    /**
     * true when the hold-to-compare fired during the active gesture, such a
     * release is never a confirmed tap (the user peeked the original, not
     * toggled)
     */
    private boolean mCompareFiredThisGesture;
    private boolean mCompareHoldPending;
    private float mTouchSlop;
    private float mDownX;
    private float mDownY;
    /**
     * Focus (pointer centroid) of the previous pan step, re-anchored when
     * the pointer count changes so a finger lift never jumps the image
     */
    private float mLastFocusX;
    private float mLastFocusY;
    private OnTapListener mOnTapListener;
    private CompareHost mCompareHost;
    private OnMatrixChangeListener mOnMatrixChangeListener;

    public ZoomPanController(AppCompatImageView imageView) {
        mImageView = imageView;
        mTouchSlop = ViewConfiguration.get(imageView.getContext())
                .getScaledTouchSlop();
        // the matrix scale type is set in code: every transform composes on
        // top of the computed fit matrix instead of a predefined scale type
        imageView.setScaleType(ImageView.ScaleType.MATRIX);
        mScaleGestureDetector = new ScaleGestureDetector(imageView.getContext(),
                mOnScaleListener);
        mGestureDetector = new GestureDetector(imageView.getContext(),
                mOnGestureListener);
        imageView.getViewTreeObserver().addOnGlobalLayoutListener(mLayoutListener);
    }

    public void setTapListener(OnTapListener tapListener) {
        mOnTapListener = tapListener;
    }

    public void setCompareHost(CompareHost compareHost) {
        mCompareHost = compareHost;
    }

    public void setOnMatrixChangeListener(OnMatrixChangeListener listener) {
        mOnMatrixChangeListener = listener;
    }

    /**
     * Swap the primary display bitmap of the image view (the page calls it
     * at every display site instead of a plain {@code setImageBitmap}) and
     * apply the fit matrix. The zoom resets when the new bitmap is a
     * genuinely different image (different dimensions from the previous
     * one); a same-size re-render of the same image (e.g. a recomposited
     * preview after a toggle) keeps the zoom state so a zoomed-in toggle
     * flow survives. An active compare display is dropped first — the new
     * bitmap replaces the whole display (the compare host is notified so
     * its overlay states restore).
     */
    public void onNewBitmap(Bitmap bitmap) {
        AppCompatImageView imageView = mImageView;
        if (imageView == null || bitmap == null || bitmap.isRecycled()) {
            return;
        }
        if (bitmap == mWorkingBitmap && !mComparing) {
            // the same bitmap re-displayed (e.g. a state re-emission
            // re-showing the current cache), keep the zoom state
            return;
        }
        boolean newImage = mWorkingBitmap == null
                || bitmap.getWidth() != mWorkingWidth
                || bitmap.getHeight() != mWorkingHeight;
        if (mComparing) {
            endCompareInternal(true);
        }
        mWorkingBitmap = bitmap;
        mWorkingWidth = bitmap.getWidth();
        mWorkingHeight = bitmap.getHeight();
        imageView.setImageBitmap(bitmap);
        if (newImage || mFittedWidth == 0) {
            refit();
        } else {
            // same-size re-render: the composed matrix stays valid for the
            // new pixels, only the display swaps
            applyMatrix(mMatrix);
        }
    }

    /**
     * Swap the given compare bitmap into the display with a matrix derived
     * from the compare bitmap's OWN fit while preserving the current zoom
     * factor and keeping the content point under the viewport center
     * stationary: the viewport center is mapped through the working matrix
     * into working bitmap coordinates, normalized into the compare bitmap's
     * coordinate space (both bitmaps show the same photo, the normalized
     * coordinate is the bridge between the two resolutions) and the compare
     * matrix is built so that same bitmap point sits at the same view point
     * at the same zoom. The compare bitmap may have DIFFERENT dimensions
     * than the working bitmap, the working matrix is never reused for it.
     * <p>
     * The compare display is transient: while comparing the gesture
     * transforms apply to the compare display only, {@link #endCompare()}
     * restores the working bitmap and its exact pre-compare matrix.
     */
    public void startCompare(Bitmap compareBitmap) {
        AppCompatImageView imageView = mImageView;
        if (imageView == null || compareBitmap == null || compareBitmap.isRecycled()
                || mWorkingBitmap == null || mFittedWidth == 0) {
            return;
        }
        mComparing = true;
        mCompareWidth = compareBitmap.getWidth();
        mCompareHeight = compareBitmap.getHeight();
        // the viewport center in working bitmap coordinates, then
        // normalized into the compare bitmap's coordinate space
        Matrix inverse = new Matrix();
        mMatrix.invert(inverse);
        float[] content = {imageView.getWidth() / 2f, imageView.getHeight() / 2f};
        inverse.mapPoints(content);
        content[0] = content[0] / mWorkingWidth * mCompareWidth;
        content[1] = content[1] / mWorkingHeight * mCompareHeight;
        // compare display at the preserved zoom with the content point kept
        // under the viewport center
        float scale = mZoomFactor * uniformScale(computeFitMatrix(mCompareWidth,
                mCompareHeight, imageView.getWidth(), imageView.getHeight()));
        mCompareMatrix.setScale(scale, scale);
        mCompareMatrix.postTranslate(
                imageView.getWidth() / 2f - scale * content[0],
                imageView.getHeight() / 2f - scale * content[1]);
        clampPan(mCompareMatrix, mCompareWidth, mCompareHeight);
        imageView.setImageBitmap(compareBitmap);
        imageView.setImageMatrix(mCompareMatrix);
        imageView.invalidate();
        notifyMatrixChanged(mCompareMatrix);
    }

    /**
     * Restore the working bitmap and its exact pre-compare matrix, a no-op
     * when no compare display is active. Must be called before any bitmap
     * that may be the compare display source is recycled.
     */
    public void endCompare() {
        endCompareInternal(true);
    }

    public boolean isComparing() {
        return mComparing;
    }

    /**
     * @return true when the fit matrix is computed for the image view's
     * CURRENT layout (no pending first-fit or layout refit), a caller that
     * derives its own geometry from
     * {@link android.widget.ImageView#getImageMatrix()} (e.g. an overlay
     * mapping normalized image space through the display matrix) can
     * trust that matrix only while this holds
     */
    public boolean isFitCurrent() {
        AppCompatImageView imageView = mImageView;
        return imageView != null && mFittedWidth > 0
                && imageView.getWidth() == mFittedWidth
                && imageView.getHeight() == mFittedHeight;
    }

    /**
     * @return true when the working display is zoomed beyond the fit
     */
    public boolean isZoomed() {
        return mZoomFactor > 1f;
    }

    /**
     * Reset the working display to the fit matrix (instant), an active
     * compare display is ended first
     */
    public void reset() {
        if (mComparing) {
            endCompareInternal(true);
        }
        if (mImageView == null || mWorkingBitmap == null || mFittedWidth == 0) {
            return;
        }
        mMatrix.set(mFitMatrix);
        mZoomFactor = 1f;
        applyMatrix(mMatrix);
    }

    /**
     * Detach from the image view: the compare display is reverted without
     * the host callback (the page drives its own restore before recycling),
     * the pending callbacks are cancelled and the view/layout references
     * are dropped. Must be called by the owning page before it recycles any
     * bitmap (an active compare display would otherwise reference a
     * recycled bitmap on the next draw).
     */
    public void detach() {
        endCompareInternal(false);
        cancelCompareHold();
        if (mImageView != null) {
            ViewTreeObserver observer = mImageView.getViewTreeObserver();
            if (observer != null && observer.isAlive()) {
                observer.removeOnGlobalLayoutListener(mLayoutListener);
            }
        }
        mImageView = null;
        mWorkingBitmap = null;
        mOnTapListener = null;
        mCompareHost = null;
        mOnMatrixChangeListener = null;
    }

    /**
     * Feed a touch event of the attached image view (the owning page sets
     * the view's touch listener and forwards every event here).
     *
     * @return true when the event was consumed
     */
    public boolean onTouch(MotionEvent event) {
        AppCompatImageView imageView = mImageView;
        if (imageView == null || mWorkingBitmap == null) {
            return false;
        }
        final int actionMasked = event.getActionMasked();
        switch (actionMasked) {
            case MotionEvent.ACTION_DOWN:
                mGestureActive = true;
                mCompareFiredThisGesture = false;
                mDownX = event.getX();
                mDownY = event.getY();
                cancelCompareHold();
                scheduleCompareHold();
                reanchorFocus(event, -1);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                cancelCompareHold();
                if (mComparing) {
                    // a pinch over the compare display ends it first, the
                    // zoom then works on the working display (the compare
                    // is a single-finger peek, never a two-finger target)
                    endCompareInternal(true);
                }
                if (!mGestureActive) {
                    // mid-stream forwarded pinch: synthesize the internal
                    // down state so the two-finger pan/zoom works
                    mGestureActive = true;
                    mCompareFiredThisGesture = false;
                }
                reanchorFocus(event, -1);
                break;
            case MotionEvent.ACTION_POINTER_UP:
                // re-anchor the pan focus to the remaining pointers so the
                // lift of one finger does not jump the image
                reanchorFocus(event, event.getActionIndex());
                break;
            case MotionEvent.ACTION_MOVE:
                if (mCompareHoldPending && movedBeyondSlop(event)) {
                    cancelCompareHold();
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                cancelCompareHold();
                if (mComparing) {
                    endCompareInternal(true);
                }
                mGestureActive = false;
                break;
            default:
                break;
        }
        if (mCompareHoldPending && event.getPointerCount() > 1) {
            // safety net for irregular streams (e.g. two fingers landing in
            // one event): more than one pointer cancels the pending hold
            cancelCompareHold();
        }
        // the detectors run before the pan: onScale applies the zoom about
        // the focal point, the gesture listener resolves the confirmed tap
        // and the double-tap reset
        mScaleGestureDetector.onTouchEvent(event);
        mGestureDetector.onTouchEvent(event);
        if (actionMasked == MotionEvent.ACTION_MOVE && mFittedWidth > 0) {
            applyPan(event);
        }
        return true;
    }

    private final ScaleGestureDetector.SimpleOnScaleGestureListener mOnScaleListener =
            new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override
                public boolean onScale(ScaleGestureDetector detector) {
                    if (mImageView == null || mWorkingBitmap == null
                            || mFittedWidth == 0 || mComparing) {
                        return true;
                    }
                    float clamped = Math.min(MAX_ZOOM,
                            Math.max(1f, mZoomFactor * detector.getScaleFactor()));
                    float applied = clamped / mZoomFactor;
                    if (applied == 1f) {
                        // clamped at a bound, keep the current display
                        return true;
                    }
                    mZoomFactor = clamped;
                    // focal-point zoom: the bitmap point under the pinch
                    // focal stays under it
                    mMatrix.postScale(applied, applied,
                            detector.getFocusX(), detector.getFocusY());
                    clampPan(mMatrix, mWorkingWidth, mWorkingHeight);
                    applyMatrix(mMatrix);
                    return true;
                }
            };

    private final GestureDetector.SimpleOnGestureListener mOnGestureListener =
            new GestureDetector.SimpleOnGestureListener() {
                @Override
                public boolean onSingleTapConfirmed(MotionEvent event) {
                    AppCompatImageView imageView = mImageView;
                    if (imageView == null) {
                        return false;
                    }
                    if (mCompareFiredThisGesture) {
                        // the press was a hold-to-compare peek, its release
                        // is never a toggle tap
                        return true;
                    }
                    if (mOnTapListener != null) {
                        mOnTapListener.onTap(event.getX(), event.getY());
                    }
                    imageView.performClick();
                    return true;
                }

                @Override
                public boolean onDoubleTap(MotionEvent event) {
                    // the second tap of a double-tap resets to the fit
                    // display, the pending hold is cancelled with it (the
                    // gesture is a reset, not a compare)
                    cancelCompareHold();
                    reset();
                    return true;
                }
            };

    /**
     * Pan by the centroid delta of the current pointers, applied to the
     * active display matrix (the compare display while comparing) and edge
     * clamped afterwards
     */
    private void applyPan(MotionEvent event) {
        float focusX = centroidX(event, -1);
        float focusY = centroidY(event, -1);
        float dx = focusX - mLastFocusX;
        float dy = focusY - mLastFocusY;
        mLastFocusX = focusX;
        mLastFocusY = focusY;
        if (dx == 0f && dy == 0f) {
            return;
        }
        Matrix matrix = mComparing ? mCompareMatrix : mMatrix;
        matrix.postTranslate(dx, dy);
        if (mComparing) {
            clampPan(matrix, mCompareWidth, mCompareHeight);
        } else {
            clampPan(matrix, mWorkingWidth, mWorkingHeight);
        }
        applyMatrix(matrix);
    }

    /**
     * Compute the pointer centroid, skipping the pointer at the given index
     * (a lifted pointer, -1 skips none)
     */
    private void reanchorFocus(MotionEvent event, int skipIndex) {
        mLastFocusX = centroidX(event, skipIndex);
        mLastFocusY = centroidY(event, skipIndex);
    }

    private static float centroidX(MotionEvent event, int skipIndex) {
        float sum = 0f;
        int count = 0;
        for (int i = 0; i < event.getPointerCount(); i++) {
            if (i == skipIndex) {
                continue;
            }
            sum += event.getX(i);
            count++;
        }
        return count > 0 ? sum / count : 0f;
    }

    private static float centroidY(MotionEvent event, int skipIndex) {
        float sum = 0f;
        int count = 0;
        for (int i = 0; i < event.getPointerCount(); i++) {
            if (i == skipIndex) {
                continue;
            }
            sum += event.getY(i);
            count++;
        }
        return count > 0 ? sum / count : 0f;
    }

    private boolean movedBeyondSlop(MotionEvent event) {
        float dx = event.getX() - mDownX;
        float dy = event.getY() - mDownY;
        return dx * dx + dy * dy > mTouchSlop * mTouchSlop;
    }

    /**
     * Compute (or recompute) the fit base matrix of the current working
     * bitmap over the current view bounds and reset the display to it, a
     * no-op before the first layout pass (the layout listener refits then)
     */
    private void refit() {
        AppCompatImageView imageView = mImageView;
        if (imageView == null || mWorkingBitmap == null) {
            return;
        }
        int viewWidth = imageView.getWidth();
        int viewHeight = imageView.getHeight();
        if (viewWidth <= 0 || viewHeight <= 0) {
            return;
        }
        mFitMatrix.set(computeFitMatrix(mWorkingWidth, mWorkingHeight,
                viewWidth, viewHeight));
        mFittedWidth = viewWidth;
        mFittedHeight = viewHeight;
        mMatrix.set(mFitMatrix);
        mZoomFactor = 1f;
        applyMatrix(mMatrix);
    }

    /**
     * @return the EXACT fitCenter equivalent matrix of a bitmap over the
     * given view bounds ({@code Matrix.setRectToRect} with
     * {@link Matrix.ScaleToFit#CENTER} — the same computation ImageView
     * performs for FIT_CENTER, so the zoom 1.0 display stays pixel-identical
     * to the previous fitCenter behavior)
     */
    private static Matrix computeFitMatrix(int bitmapWidth, int bitmapHeight,
                                           int viewWidth, int viewHeight) {
        Matrix matrix = new Matrix();
        matrix.setRectToRect(
                new RectF(0, 0, bitmapWidth, bitmapHeight),
                new RectF(0, 0, viewWidth, viewHeight),
                Matrix.ScaleToFit.CENTER);
        return matrix;
    }

    private static float uniformScale(Matrix matrix) {
        // the fit matrix is scale+translate only, the x scale is the
        // uniform scale factor
        float[] values = new float[9];
        matrix.getValues(values);
        return values[Matrix.MSCALE_X];
    }

    /**
     * Edge-clamp the given display matrix so the scaled bitmap never leaves
     * the viewport: a dimension smaller than the viewport is kept centered,
     * a larger one is clamped to its edges (standard pan clamping)
     */
    private void clampPan(Matrix matrix, int bitmapWidth, int bitmapHeight) {
        AppCompatImageView imageView = mImageView;
        if (imageView == null) {
            return;
        }
        int viewWidth = imageView.getWidth();
        int viewHeight = imageView.getHeight();
        if (viewWidth <= 0 || viewHeight <= 0) {
            return;
        }
        RectF mapped = new RectF(0, 0, bitmapWidth, bitmapHeight);
        matrix.mapRect(mapped);
        float dx = 0f;
        float dy = 0f;
        if (mapped.width() <= viewWidth) {
            dx = (viewWidth - mapped.width()) / 2f - mapped.left;
        } else if (mapped.left > 0f) {
            dx = -mapped.left;
        } else if (mapped.right < viewWidth) {
            dx = viewWidth - mapped.right;
        }
        if (mapped.height() <= viewHeight) {
            dy = (viewHeight - mapped.height()) / 2f - mapped.top;
        } else if (mapped.top > 0f) {
            dy = -mapped.top;
        } else if (mapped.bottom < viewHeight) {
            dy = viewHeight - mapped.bottom;
        }
        if (Math.abs(dx) < PAN_EPSILON) {
            dx = 0f;
        }
        if (Math.abs(dy) < PAN_EPSILON) {
            dy = 0f;
        }
        if (dx != 0f || dy != 0f) {
            matrix.postTranslate(dx, dy);
        }
    }

    /**
     * Apply the given display matrix to the image view and notify the
     * matrix change listener
     */
    private void applyMatrix(Matrix matrix) {
        AppCompatImageView imageView = mImageView;
        if (imageView == null) {
            return;
        }
        imageView.setImageMatrix(matrix);
        imageView.invalidate();
        notifyMatrixChanged(matrix);
    }

    private void notifyMatrixChanged(Matrix matrix) {
        if (mOnMatrixChangeListener != null) {
            mOnMatrixChangeListener.onMatrixChanged(matrix);
        }
    }

    private void scheduleCompareHold() {
        if (mCompareHost == null) {
            return;
        }
        mCompareHoldPending = true;
        mHandler.postDelayed(mCompareHoldRunnable, COMPARE_HOLD_DELAY_MS);
    }

    private void cancelCompareHold() {
        mCompareHoldPending = false;
        mHandler.removeCallbacks(mCompareHoldRunnable);
    }

    /**
     * The stationary press became the hold-to-compare gesture: the host
     * swaps the original bitmap in (through
     * {@link #startCompare(Bitmap)}), the release of this gesture is
     * suppressed as a tap
     */
    private void fireCompareHold() {
        mCompareHoldPending = false;
        if (mCompareHost == null || mComparing) {
            return;
        }
        mCompareFiredThisGesture = true;
        mCompareHost.onCompareStart();
    }

    /**
     * End the compare display: the working bitmap and its exact
     * pre-compare matrix are restored (the compare transforms never touched
     * the working matrix), the host is notified so its overlay states
     * restore. The restore is skipped when the working bitmap was replaced
     * or recycled meanwhile (the display is corrected by the next
     * {@link #onNewBitmap(Bitmap)}).
     */
    private void endCompareInternal(boolean notifyHost) {
        if (!mComparing) {
            return;
        }
        mComparing = false;
        AppCompatImageView imageView = mImageView;
        if (imageView != null && mWorkingBitmap != null
                && !mWorkingBitmap.isRecycled()) {
            imageView.setImageBitmap(mWorkingBitmap);
            imageView.setImageMatrix(mMatrix);
            imageView.invalidate();
            notifyMatrixChanged(mMatrix);
        }
        if (notifyHost && mCompareHost != null) {
            mCompareHost.onCompareEnd();
        }
    }

    /**
     * The view laid out (first time or with new dimensions): apply the fit,
     * a size change (rotation, split-screen) refits and resets the zoom
     */
    private void onGlobalLayout() {
        AppCompatImageView imageView = mImageView;
        if (imageView == null) {
            return;
        }
        int viewWidth = imageView.getWidth();
        int viewHeight = imageView.getHeight();
        if (viewWidth <= 0 || viewHeight <= 0) {
            return;
        }
        if (viewWidth == mFittedWidth && viewHeight == mFittedHeight) {
            // no size change since the last fit
            return;
        }
        if (mComparing) {
            endCompareInternal(true);
        }
        refit();
    }
}
