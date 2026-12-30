package m.co.rh.id.a_jarwis.ml_engine.provider.component;

import static junit.framework.TestCase.assertNotNull;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.opencv.core.Mat;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import m.co.rh.id.a_jarwis.ml_engine.model.BlurConfig;
import m.co.rh.id.a_jarwis.ml_engine.model.FaceLandmarks;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.MLEngineInstance.ModelType;
import m.co.rh.id.a_jarwis.ml_engine.provider.MLEngineTestProviderModule;
import m.co.rh.id.a_jarwis.ml_engine.test.R;
import m.co.rh.id.aprovider.Provider;

/**
 * Instrumented test, which will execute on an Android device.
 *
 * @see <a href="http://d.android.com/tools/testing">Testing documentation</a>
 */
@RunWith(AndroidJUnit4.class)
public class FaceEngineTest {

    /**
     * Parity test upscale factor: the full resolution crop is
     * PARITY_SCALE x the preview crop (same scheme as the
     * MagicEraserEngineTest censorStrokes parity test)
     */
    private static final int PARITY_SCALE = 3;
    /**
     * Max mean absolute per-channel diff of the blur parity comparison
     * (the MagicEraserEngineTest parity tolerance)
     */
    private static final double PARITY_MEAN_ABS_DIFF_MAX = 8.0;
    /**
     * Looser mean gate for the pixelate style only: pixel parity for a
     * hard-edged quantization is approximate by accepted design — the cell
     * averages are computed over a 3x area on the oracle side and the
     * feathered shape mask anti-aliasing resamples differently, so boundary
     * pixels differ slightly even with the mosaic grids aligned by
     * construction (the preview reuses the full-resolution cell counts).
     * The preserved invariant is the censor strength via the back-scaled
     * block size (see the CensorEffects pixelateBlockSize clamp-asymmetry
     * javadoc), the censoring effectiveness is pinned by the
     * detector-oracle tests
     */
    private static final double PARITY_PIXELATE_MEAN_ABS_DIFF_MAX = 12.0;
    /**
     * Per-pixel diff under which a pixel counts as matching in the parity
     * comparison
     */
    private static final int PARITY_PER_PIXEL_DIFF_MAX = 16;
    /**
     * Min fraction of pixels within PARITY_PER_PIXEL_DIFF_MAX in the parity
     * comparison
     */
    private static final double PARITY_WITHIN_TOLERANCE_MIN = 0.99;
    /**
     * Looser fraction gate for the blur style only: the preview blur runs the
     * back-scaled clamped kernel (min kernel 3, forced odd), so parity vs a
     * downscaled full-res blur is approximate by accepted design — the
     * clamps dominate for small kernels and move the blur slightly off the
     * exact rescaled look (see FaceEngine.computeFullKernelSize and the
     * CensorEffects min-2 clamp asymmetry)
     */
    private static final double PARITY_BLUR_WITHIN_TOLERANCE_MIN = 0.90;
    /**
     * Looser fraction gate for the pixelate style only (see
     * {@link #PARITY_PIXELATE_MEAN_ABS_DIFF_MAX} for the quantization
     * approximation rationale)
     */
    private static final double PARITY_PIXELATE_WITHIN_TOLERANCE_MIN = 0.90;
    /**
     * The solid style is deterministic (opaque black through the same
     * feathered mask on both paths), so its parity is asserted exact apart
     * from a tiny anti-alias resampling tolerance
     */
    private static final double PARITY_SOLID_MEAN_ABS_DIFF_MAX = 2.0;

    private static FaceEngine mFaceEngine;
    private static Provider mMLEngineProvider;

    @BeforeClass
    public static void beforeAnyTest() throws IOException {
        Context appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        mMLEngineProvider = Provider.createProvider(appContext, new MLEngineTestProviderModule());
        ModelTestHelper.installModels(mMLEngineProvider,
                ModelType.FACE_DETECT, ModelType.FACE_RECOGNIZER);
        mFaceEngine = mMLEngineProvider.get(FaceEngine.class);
    }

    @AfterClass
    public static void afterAnyTest() {
        // if provider null it means there is problem creating it
        assertNotNull(mMLEngineProvider);
        mMLEngineProvider.dispose();
    }

    @Test
    public void faceEngineDetect() throws IOException {
        Context context = mMLEngineProvider.getContext();
        Bitmap bitmap = null;
        try {
            try (InputStream in = context.getResources().
                    openRawResource(R.raw.abbas_kiarostami_0001)) {
                bitmap = BitmapFactory.decodeStream(in);
            }
            List<Rect> rectList = mFaceEngine.detectFace(bitmap, () -> false);
            assertEquals(1, rectList.size());
        } finally {
            if (bitmap != null) {
                bitmap.recycle();
            }
        }
    }

    /**
     * The landmark exposure of the ID photo flow (issue #35): the real-face
     * fixture yields at least one landmark result whose two eyes are
     * horizontally distinct (a sane detection, |x2-x1| beyond 15% of the
     * face width) with a confidence score in (0, 1].
     */
    @Test
    public void faceEngineDetectLandmarks() throws IOException {
        Context context = mMLEngineProvider.getContext();
        Bitmap bitmap = null;
        try {
            try (InputStream in = context.getResources().
                    openRawResource(R.raw.abbas_kiarostami_0001)) {
                bitmap = BitmapFactory.decodeStream(in);
            }
            List<FaceLandmarks> landmarkList =
                    mFaceEngine.detectFaceLandmarks(bitmap);
            assertTrue("at least one face with landmarks expected, got "
                    + landmarkList.size(), landmarkList.size() >= 1);
            FaceLandmarks first = landmarkList.get(0);
            assertNotNull(first.getRightEye());
            assertNotNull(first.getLeftEye());
            assertNotNull(first.getFaceRect());
            assertTrue("confidence in (0, 1] expected, got "
                            + first.getConfidence(),
                    first.getConfidence() > 0f && first.getConfidence() <= 1f);
            float eyeDistance = Math.abs(first.getLeftEye().x
                    - first.getRightEye().x);
            assertTrue("eyes horizontally distinct expected (|dx|="
                            + eyeDistance + " face width "
                            + first.getFaceRect().width() + ")",
                    eyeDistance > first.getFaceRect().width() * 0.15f);
        } finally {
            if (bitmap != null) {
                bitmap.recycle();
            }
        }
    }

    /**
     * A faceless input (flat gray) yields an EMPTY landmark list, never a
     * fabricated result
     */
    @Test
    public void faceEngineDetectLandmarks_faceless() {
        Bitmap flat = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888);
        try {
            flat.eraseColor(Color.GRAY);
            assertTrue("a faceless input must yield an empty landmark list",
                    mFaceEngine.detectFaceLandmarks(flat).isEmpty());
        } finally {
            flat.recycle();
        }
    }

    @Test
    public void faceEngineRecognize() throws IOException {
        Context context = mMLEngineProvider.getContext();
        Bitmap face1 = null;
        Bitmap face2 = null;
        Bitmap face1Crop = null;
        Bitmap face2Crop = null;
        try {
            try (InputStream in = context.getResources().
                    openRawResource(R.raw.abel_pacheco_0001)) {
                face1 = BitmapFactory.decodeStream(in);
            }
            List<Rect> face1List = mFaceEngine.detectFace(face1, () -> false);
            assertEquals(1, face1List.size());

            try (InputStream in = context.getResources().
                    openRawResource(R.raw.abel_pacheco_0002)) {
                face2 = BitmapFactory.decodeStream(in);
            }
            List<Rect> face2List = mFaceEngine.detectFace(face2, () -> false);
            assertEquals(1, face2List.size());

            List<Rect> faceSimilar = mFaceEngine.searchFace(face1, face2);
            assertEquals(1, faceSimilar.size());

            Rect face1Rect = face1List.get(0);
            Rect face2Rect = face2List.get(0);
            face1Crop = Bitmap.createBitmap(face1, face1Rect.left, face1Rect.top,
                    face1Rect.width(), face1Rect.height());
            face2Crop = Bitmap.createBitmap(face2, face2Rect.left, face2Rect.top,
                    face2Rect.width(), face2Rect.height());
            faceSimilar = mFaceEngine.searchFace(face1Crop, face2Crop);
            assertEquals(1, faceSimilar.size());
        } finally {
            if (face1Crop != null) {
                face1Crop.recycle();
            }
            if (face2Crop != null) {
                face2Crop.recycle();
            }
            if (face1 != null) {
                face1.recycle();
            }
            if (face2 != null) {
                face2.recycle();
            }
        }
    }

    @Test
    public void faceEngineRecognize_faceNotSimilar() throws IOException {
        Context context = mMLEngineProvider.getContext();
        Bitmap face1 = null;
        Bitmap face2 = null;
        try {
            try (InputStream in = context.getResources().
                    openRawResource(R.raw.abel_pacheco_0001)) {
                face1 = BitmapFactory.decodeStream(in);
            }
            List<Rect> face1List = mFaceEngine.detectFace(face1, () -> false);
            assertEquals(1, face1List.size());

            try (InputStream in = context.getResources().
                    openRawResource(R.raw.abbas_kiarostami_0001)) {
                face2 = BitmapFactory.decodeStream(in);
            }
            List<Rect> face2List = mFaceEngine.detectFace(face2, () -> false);
            assertEquals(1, face2List.size());

            List<Rect> faceSimilar = mFaceEngine.searchFace(face1, face2);
            assertEquals(0, faceSimilar.size());
        } finally {
            if (face1 != null) {
                face1.recycle();
            }
            if (face2 != null) {
                face2.recycle();
            }
        }
    }

    @Test
    public void faceEngine_isFaceSimilar() throws IOException {
        Context context = mMLEngineProvider.getContext();
        Bitmap face1 = null;
        Bitmap face2 = null;
        Mat face1List = null;
        Mat face2List = null;
        Mat face1Row = null;
        Mat face2Row = null;
        try {
            try (InputStream in = context.getResources().
                    openRawResource(R.raw.abel_pacheco_0001)) {
                face1 = BitmapFactory.decodeStream(in);
            }
            face1List = mFaceEngine.detectFaceRaw(face1, () -> false);
            assertEquals(1, face1List.rows());

            try (InputStream in = context.getResources().
                    openRawResource(R.raw.abel_pacheco_0002)) {
                face2 = BitmapFactory.decodeStream(in);
            }
            face2List = mFaceEngine.detectFaceRaw(face2, () -> false);
            assertEquals(1, face2List.rows());

            face1Row = face1List.row(0);
            face2Row = face2List.row(0);
            boolean faceSimilar = mFaceEngine.isFaceSimilar(face1, face2,
                    face1Row, face2Row, () -> false);
            assertTrue(faceSimilar);
        } finally {
            // detectFaceRaw documents a caller-owned result — release it like any Mat
            if (face1Row != null) {
                face1Row.release();
            }
            if (face2Row != null) {
                face2Row.release();
            }
            if (face1List != null) {
                face1List.release();
            }
            if (face2List != null) {
                face2List.release();
            }
            if (face1 != null) {
                face1.recycle();
            }
            if (face2 != null) {
                face2.recycle();
            }
        }
    }

    /**
     * The issue #23 detector oracle: after censoring the detected face with
     * every censor style (blur, solid, pixelate, square shape), the face
     * detector must no longer detect a face on the censored bitmap.
     */
    @Test
    public void faceCensor_undetectableWithEveryStyle() throws IOException {
        Context context = mMLEngineProvider.getContext();
        int[] styles = {BlurConfig.STYLE_BLUR, BlurConfig.STYLE_SOLID,
                BlurConfig.STYLE_PIXELATE};
        for (int style : styles) {
            Bitmap bitmap = null;
            Bitmap censored = null;
            try {
                try (InputStream in = context.getResources().
                        openRawResource(R.raw.abbas_kiarostami_0001)) {
                    bitmap = BitmapFactory.decodeStream(in);
                }
                List<Rect> rectList = mFaceEngine.detectFace(bitmap, () -> false);
                assertEquals(1, rectList.size());
                censored = mFaceEngine.blurFacesAt(bitmap, rectList,
                        new BlurConfig(BlurConfig.SHAPE_SQUARE,
                                BlurConfig.STRENGTH_MAX, style));
                assertTrue("the " + styleName(style) + " censored bitmap must not "
                                + "retain a detectable face",
                        mFaceEngine.detectFace(censored, () -> false).isEmpty());
            } finally {
                if (censored != null) {
                    censored.recycle();
                }
                if (bitmap != null) {
                    bitmap.recycle();
                }
            }
        }
    }

    /**
     * Preview/full-resolution parity per censor style (the MagicEraserEngineTest
     * censorStrokes parity scheme): the crop censored at the full resolution
     * (a PARITY_SCALE x upscale through the scale 1f path) and downscaled back
     * to the crop size must be near-identical to the preview-censored crop
     * (blurFaceCrop at scale 1/PARITY_SCALE), because both derive the same
     * full resolution kernel/mosaic grid. The solid style is deterministic, so
     * it is asserted parity-exact apart from a tiny anti-alias tolerance; the
     * blur (back-scaled clamped kernel) and pixelate (quantization cell
     * averaging) gates are looser — parity for a quantized effect is
     * approximate by accepted design, the preserved invariant is the censor
     * strength via the back-scaled kernel/mosaic grid (see
     * PARITY_BLUR_WITHIN_TOLERANCE_MIN / PARITY_PIXELATE_MEAN_ABS_DIFF_MAX).
     * Both sides are composited identically (the feathered censored crop is
     * drawn over the base with SRC_OVER, as the editor preview and the save
     * path do), so the comparison measures parity and not the feather band's
     * alpha ramp.
     */
    @Test
    public void faceCensor_previewAndFullResolutionParity() throws IOException {
        Context context = mMLEngineProvider.getContext();
        Bitmap fixture = null;
        Bitmap crop = null;
        try {
            try (InputStream in = context.getResources().
                    openRawResource(R.raw.abbas_kiarostami_0001)) {
                fixture = BitmapFactory.decodeStream(in);
            }
            List<Rect> rectList = mFaceEngine.detectFace(fixture, () -> false);
            assertEquals(1, rectList.size());
            Rect faceRect = rectList.get(0);
            crop = Bitmap.createBitmap(fixture, faceRect.left, faceRect.top,
                    faceRect.width(), faceRect.height());
            int[] styles = {BlurConfig.STYLE_BLUR, BlurConfig.STYLE_PIXELATE,
                    BlurConfig.STYLE_SOLID};
            for (int style : styles) {
                BlurConfig config = new BlurConfig(BlurConfig.SHAPE_SQUARE,
                        BlurConfig.STRENGTH_DEFAULT, style);
                Bitmap big = null;
                Bitmap bigCensored = null;
                Bitmap bigDownscaled = null;
                Bitmap preview = null;
                Bitmap previewComposited = null;
                try {
                    big = Bitmap.createScaledBitmap(crop,
                            crop.getWidth() * PARITY_SCALE,
                            crop.getHeight() * PARITY_SCALE, true);
                    List<Rect> fullRects = new ArrayList<>();
                    fullRects.add(new Rect(0, 0, big.getWidth(), big.getHeight()));
                    bigCensored = mFaceEngine.blurFacesAt(big, fullRects, config);
                    // pixelate is a hard-edged quantization: a bilinear
                    // downscale of the oracle would blend across the block
                    // edges into intermediate colours neither the preview nor
                    // the saved result contains, so this style compares
                    // against a crisp nearest-neighbour oracle; solid is
                    // uniform and blur is smooth, bilinear stays correct there
                    boolean smoothOracle = style != BlurConfig.STYLE_PIXELATE;
                    bigDownscaled = Bitmap.createScaledBitmap(bigCensored,
                            crop.getWidth(), crop.getHeight(), smoothOracle);
                    preview = mFaceEngine.blurFaceCrop(crop,
                            1f / PARITY_SCALE, config);
                    // both sides of the parity comparison must be composited
                    // the same way (the editor draws the feathered censored
                    // crop over the preview base, the saved result is the
                    // same composite at full resolution) — comparing the raw
                    // uncomposited crop would measure the alpha ramp of the
                    // feather band, not parity
                    previewComposited = Bitmap.createBitmap(crop.getWidth(),
                            crop.getHeight(), Bitmap.Config.ARGB_8888);
                    Canvas previewCanvas = new Canvas(previewComposited);
                    previewCanvas.drawBitmap(crop, 0, 0, null);
                    previewCanvas.drawBitmap(preview, 0, 0, null);
                    double[] parity = parityStats(bigDownscaled, previewComposited);
                    // per-style gates: solid is deterministic (near-exact),
                    // blur parity is approximate (back-scaled clamped kernel,
                    // the clamps dominate for small kernels) and pixelate
                    // parity is approximate too (mosaic grid rounding shifts
                    // the block boundaries across the two paths)
                    double maxMean = PARITY_MEAN_ABS_DIFF_MAX;
                    double minFraction = PARITY_WITHIN_TOLERANCE_MIN;
                    if (style == BlurConfig.STYLE_SOLID) {
                        maxMean = PARITY_SOLID_MEAN_ABS_DIFF_MAX;
                    } else if (style == BlurConfig.STYLE_PIXELATE) {
                        maxMean = PARITY_PIXELATE_MEAN_ABS_DIFF_MAX;
                        minFraction = PARITY_PIXELATE_WITHIN_TOLERANCE_MIN;
                    } else {
                        minFraction = PARITY_BLUR_WITHIN_TOLERANCE_MIN;
                    }
                    assertTrue("the " + styleName(style)
                                    + " parity mean abs diff must stay below "
                                    + maxMean + " (was " + parity[0] + ")",
                            parity[0] < maxMean);
                    assertTrue("the " + styleName(style)
                                    + " parity within-tolerance fraction must exceed "
                                    + minFraction + " (was " + parity[1] + ")",
                            parity[1] > minFraction);
                } finally {
                    if (big != null) {
                        big.recycle();
                    }
                    if (bigCensored != null) {
                        bigCensored.recycle();
                    }
                    if (bigDownscaled != null) {
                        bigDownscaled.recycle();
                    }
                    if (preview != null) {
                        preview.recycle();
                    }
                    if (previewComposited != null) {
                        previewComposited.recycle();
                    }
                }
            }
        } finally {
            if (crop != null) {
                crop.recycle();
            }
            fixture.recycle();
        }
    }

    /**
     * @return a readable name of the given BlurConfig style constant for the
     * assertion messages
     */
    private static String styleName(int style) {
        if (style == BlurConfig.STYLE_SOLID) {
            return "solid";
        }
        if (style == BlurConfig.STYLE_PIXELATE) {
            return "pixelate";
        }
        return "blur";
    }

    /**
     * @return {mean absolute per-channel difference (0..255), fraction of
     * pixels within {@link #PARITY_PER_PIXEL_DIFF_MAX}} of the two bitmaps
     * (must share dimensions), read in one bulk copy each (per-pixel
     * getPixel JNI calls would dominate the runtime at these sizes)
     */
    private static double[] parityStats(Bitmap a, Bitmap b) {
        int width = a.getWidth();
        int height = a.getHeight();
        assertEquals(width, b.getWidth());
        assertEquals(height, b.getHeight());
        int[] pixelsA = new int[width * height];
        int[] pixelsB = new int[width * height];
        a.getPixels(pixelsA, 0, width, 0, 0, width, height);
        b.getPixels(pixelsB, 0, width, 0, 0, width, height);
        long totalDiff = 0;
        long withinTolerance = 0;
        for (int i = 0; i < pixelsA.length; i++) {
            int pixelA = pixelsA[i];
            int pixelB = pixelsB[i];
            int diff = Math.max(
                    Math.max(Math.abs(Color.red(pixelA) - Color.red(pixelB)),
                            Math.abs(Color.green(pixelA) - Color.green(pixelB))),
                    Math.abs(Color.blue(pixelA) - Color.blue(pixelB)));
            totalDiff += diff;
            if (diff <= PARITY_PER_PIXEL_DIFF_MAX) {
                withinTolerance++;
            }
        }
        return new double[]{(double) totalDiff / pixelsA.length,
                (double) withinTolerance / pixelsA.length};
    }
}
