package m.co.rh.id.a_jarwis.ml_engine.provider.component;

import android.graphics.Bitmap;

import m.co.rh.id.a_jarwis.ml_engine.provider.component.MLEngineInstance.ModelType;
import m.co.rh.id.aprovider.Provider;
import m.co.rh.id.aprovider.ProviderValue;

/**
 * AI-generated-image detection engine of the CommunityForensics
 * DeepfakeDet-ViT model: classifies one bitmap as AI-generated (fake) or
 * real with a single probability (pFake in 0..1).
 * <p>
 * The facade exists so the :app pages never import org.opencv: the heavy
 * lifting is the {@link AIImageDetectProcessor} behind the
 * {@link MLEngineInstance} cache, this engine only mediates access to it.
 * <p>
 * Lifecycle policy: the cached processor is created lazily on the first
 * classify and KEPT for the page session — a per-classify re-parse of the
 * ~87 MB model (a seconds-long operation) would wreck the check-another-
 * image UX, and the round-2 spike measured ~278 MB native retained after
 * the inference (real, but far below the SAM/LaMa retained-workspace
 * levels that force the magic eraser's eager per-step releases). The
 * detector page releases the processor on dispose through {@link #release()}
 * (delegating to {@link MLEngineInstance#releaseAIImageDetectProcessor()}),
 * matching the FaceEditorPage releaseFaceModels precedent: the next
 * session lazily recreates the processor from the model file on demand.
 * <p>
 * The processing is a heavy native operation, callers are expected to run
 * it serialized (e.g. on a single background executor) and to never invoke
 * {@link #classify(Bitmap)} concurrently (the processor's
 * no-concurrent-calls contract, see AIImageDetectProcessor).
 */
public class AIDetectEngine {

    private final ProviderValue<MLEngineInstance> mMLEngine;

    public AIDetectEngine(Provider provider) {
        mMLEngine = provider.lazyGet(MLEngineInstance.class);
    }

    /**
     * Check whether the AI-generated-image detection model is downloaded and
     * usable, so the detector flow can prompt the model download before
     * opening the page.
     *
     * @return true when the detection model file is already downloaded
     */
    public boolean isAvailable() {
        return mMLEngine.get().isModelAvailable(ModelType.AI_IMAGE_DETECT);
    }

    /**
     * Opaque model id of the AI-image-detection model, used to key download
     * requests through ModelDownloadDialog/ModelDownloadWorker (the engines
     * are the only model id producers).
     *
     * @return the opaque model id of the AI-image-detection model
     */
    public String aiDetectModelId() {
        return ModelType.AI_IMAGE_DETECT.getId();
    }

    /**
     * Classify the given bitmap: probability that the image is AI-generated.
     *
     * @param input bitmap to be classified, never recycled by this method
     * @return pFake in 0..1, the probability of the AI-generated class,
     * 1 - result is the probability of the real class
     */
    public float classify(Bitmap input) {
        return mMLEngine.get().getAIImageDetectProcessor().classify(input, () -> false);
    }

    /**
     * Release the cached processor (frees its native net, see
     * {@link MLEngineInstance#releaseAIImageDetectProcessor()}), called by
     * the detector page on dispose. The next {@link #classify(Bitmap)}
     * lazily recreates the processor from the model file on demand. A no-op
     * when no processor is cached.
     */
    public void release() {
        mMLEngine.get().releaseAIImageDetectProcessor();
    }
}
