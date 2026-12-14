package m.co.rh.id.a_jarwis.ml_engine.model;

import android.graphics.PointF;
import android.graphics.Rect;

/**
 * Immutable landmark result of one YuNet face detection
 * ({@code FaceEngine.detectFaceLandmarks}), shaped like the QRDecodeResult
 * POJO: private final fields + public getters, only android.graphics types,
 * no OpenCV types (the :app module has no OpenCV on its classpath).
 * <p>
 * All coordinates are in the DETECTED BITMAP's pixel space (the same space
 * the detection ran in), not normalized — callers normalize them against
 * the bitmap dimensions when they need resolution-independent values.
 * <p>
 * YuNet landmark order (the detector's fixed output layout): right eye,
 * left eye, nose tip, right mouth corner, left mouth corner — "right" and
 * "left" are the SUBJECT's right and left, so for a facing subject the
 * right eye sits on the image's left side.
 */
public class FaceLandmarks {

    private final PointF mRightEye;
    private final PointF mLeftEye;
    private final PointF mNoseTip;
    private final PointF mRightMouth;
    private final PointF mLeftMouth;
    private final Rect mFaceRect;
    private final float mConfidence;

    public FaceLandmarks(PointF rightEye, PointF leftEye, PointF noseTip,
                         PointF rightMouth, PointF leftMouth, Rect faceRect,
                         float confidence) {
        mRightEye = rightEye;
        mLeftEye = leftEye;
        mNoseTip = noseTip;
        mRightMouth = rightMouth;
        mLeftMouth = leftMouth;
        mFaceRect = faceRect;
        mConfidence = confidence;
    }

    public PointF getRightEye() {
        return mRightEye;
    }

    public PointF getLeftEye() {
        return mLeftEye;
    }

    public PointF getNoseTip() {
        return mNoseTip;
    }

    public PointF getRightMouth() {
        return mRightMouth;
    }

    public PointF getLeftMouth() {
        return mLeftMouth;
    }

    public Rect getFaceRect() {
        return mFaceRect;
    }

    /**
     * YuNet detection score of this face, in (0, 1]
     */
    public float getConfidence() {
        return mConfidence;
    }

    @Override
    public String toString() {
        return "FaceLandmarks{rightEye=" + mRightEye + ", leftEye=" + mLeftEye
                + ", noseTip=" + mNoseTip + ", rightMouth=" + mRightMouth
                + ", leftMouth=" + mLeftMouth + ", faceRect=" + mFaceRect
                + ", confidence=" + mConfidence + "}";
    }
}
