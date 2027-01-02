package m.co.rh.id.a_jarwis.ml_engine.provider.component;

import org.opencv.dnn.Dnn;
import org.opencv.dnn.Net;

import m.co.rh.id.alogger.ILogger;

/**
 * Shared base of the DNN-model processors ({@link STProcessor},
 * {@link PersonSegProcessor}, {@link LamaProcessor},
 * {@link EfficientSamProcessor}, {@link DepthProcessor},
 * {@link AIImageDetectProcessor}, {@link NafNetProcessor},
 * {@link SubjectSegProcessor}, {@link Swin2srProcessor}): it owns the three
 * members every processor shares (the {@link ILogger}, the loaded
 * {@link Net} and the model filename tag) plus the guarded load and the
 * release lifecycle, so a concrete processor only adds its own
 * preprocessing, inference and postprocessing on top of the inherited
 * {@link #mModelNet}.
 * <p>
 * The constructors load (or defer the load of) the ONNX model through
 * {@link Dnn#readNetFromONNX} with the shared guard (GitHub issue #41: five
 * of the nine loaders used the bare unguarded load): {@code
 * readNetFromONNX} does not reliably throw on an unparseable graph — an
 * EMPTY net is its silent failure form — so a failed load must surface as
 * the documented {@link IllegalStateException} contract ("Failed to load
 * &lt;model filename&gt; with the default DNN engine") instead of a silent
 * empty net that would fail at the first forward(). The log tag of the
 * failure is the concrete subclass's simple name ({@code
 * getClass().getSimpleName()}, which is exactly what each processor's own
 * TAG constant holds, so the log text is unchanged) and the message names
 * the model FILENAME ({@link #mTag}).
 */
abstract class NetProcessor {
    protected final ILogger mLogger;
    protected Net mModelNet;
    /**
     * The model filename tag (the failure-log identity)
     */
    protected final String mTag;

    /**
     * Parsing constructor: loads the ONNX model eagerly inside the
     * constructor with the shared empty-net guard. CONSTRUCTOR-PARSE
     * PRECAUTION (opencv/opencv#32197): on the Android AAR builds an
     * in-constructor parse is BROKEN for certain quantized graphs — the
     * net's first forward then dies at the convInferShape weight-shape
     * assertion because the conv weight blobs never materialize (the
     * DexiNed graph, proven by the RUNG-H minimal repro in
     * SketchProcessorTest). The affected consumer ({@link SketchEngine},
     * per-call method-body parse in {@code detect}) deliberately does NOT
     * extend this class — every NEW processor for an affected model must
     * keep its parse in a method body at first use, never inside a
     * constructor; if a future processor of an UNAFFECTED model is added
     * here, verify its first on-device forward before trusting this eager
     * load.
     */
    protected NetProcessor(String modelPath, ILogger logger) {
        mLogger = logger;
        mTag = modelPath.substring(modelPath.lastIndexOf("/") + 1);
        Net net;
        try {
            net = Dnn.readNetFromONNX(modelPath);
            if (net.empty()) {
                // readNetFromONNX does not reliably throw on an unparseable
                // graph, an empty net is its silent failure form
                net = null;
            }
        } catch (Exception e) {
            // the load failure must surface as the IllegalStateException contract,
            // not as a raw OpenCV exception escaping the constructor
            mLogger.e(getClass().getSimpleName(), "Failed to load " + mTag
                    + " with the default DNN engine", e);
            net = null;
        }
        if (net == null) {
            throw new IllegalStateException("Failed to load " + mTag
                    + " with the default DNN engine");
        }
        mModelNet = net;
    }

    /**
     * Release the native network of this processor: the parsed model weights
     * plus the dnn workspace OpenCV retains inside the net after the
     * forward() calls. The OpenCV 5.x Java bindings expose no public native
     * delete for cv::dnn::Net ({@code Net.finalizeNet()} only prepares the
     * inference session, it frees nothing), the native peer is deleted by
     * the net wrapper's finalizer once this processor drops its reference —
     * {@link MLEngineInstance} nudges the runtime right after releasing so
     * the reclamation happens at that predictable point instead of an
     * arbitrary later GC.
     * <p>
     * A released processor is dead: it must be discarded and never used
     * again, the {@link MLEngineInstance} cache evicts instances only
     * through dispose(), after which the next get creates a fresh processor
     * (the model file is re-parsed, a seconds-long operation). Releasing
     * more than once is a safe no-op. Synchronized on the same monitor as
     * the subclass's synchronized inference methods, so a release can never
     * run concurrently with an inference (that would be a native
     * use-after-free when a provider dispose races an in-flight task).
     */
    public synchronized void release() {
        if (mModelNet == null) {
            return;
        }
        // this was the last strong reference to the net wrapper
        mModelNet = null;
    }

    /**
     * A released processor holds no net anymore: using it would be a bug of
     * the caller (a released instance must be discarded, the engine instance
     * recreates it on demand), fail fast with a clear message instead of a
     * null native pointer deep inside the inference
     */
    protected void checkNotReleased() {
        if (mModelNet == null) {
            throw new IllegalStateException(getClass().getSimpleName()
                    + " already released, a released processor must be"
                    + " discarded (MLEngineInstance recreates it on demand)");
        }
    }
}
