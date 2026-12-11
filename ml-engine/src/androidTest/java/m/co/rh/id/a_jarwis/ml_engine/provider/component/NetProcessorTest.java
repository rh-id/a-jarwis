package m.co.rh.id.a_jarwis.ml_engine.provider.component;

import static junit.framework.TestCase.assertNotNull;
import static org.junit.Assert.assertThrows;

import android.content.Context;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

import m.co.rh.id.a_jarwis.ml_engine.provider.MLEngineTestProviderModule;
import m.co.rh.id.alogger.ILogger;
import m.co.rh.id.aprovider.Provider;

/**
 * Instrumented test of the shared {@link NetProcessor} load guard (GitHub
 * issue #41): a corrupt model file must fail fast at construction with the
 * documented {@link IllegalStateException} contract ("Failed to load
 * &lt;model filename&gt; with the default DNN engine") instead of producing
 * a silent empty net that would fail at the first forward(). The bare
 * unguarded load of five of the nine DNN processors made the failure mode
 * of a truncated/garbage model file a deferred inference crash, this test
 * pins the shared guard that now lives in the {@link NetProcessor} base
 * constructor.
 * <p>
 * Network-free and model-free by design: the corrupt "model" files are
 * synthesized locally in the instrumentation target context's cacheDir,
 * no {@link ModelTestHelper} install and no download happens. The provider
 * bootstrap still resolves {@link MLEngineInstance} in the BeforeClass (its
 * constructor runs {@code OpenCVLoader.initLocal()} — the sole init site of
 * the OpenCV natives) so the {@code Dnn.readNetFromONNX} call inside the
 * tested constructors always runs on loaded OpenCV natives.
 * <p>
 * {@link STProcessor} is exercised as the representative concrete
 * processor: the guard is shared code in the base constructor, every other
 * DNN processor takes the identical path.
 */
@RunWith(AndroidJUnit4.class)
public class NetProcessorTest {

    private static Provider mMLEngineProvider;
    private static ILogger mLogger;

    @BeforeClass
    public static void beforeAnyTest() {
        Context appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        mMLEngineProvider = Provider.createProvider(appContext, new MLEngineTestProviderModule());
        // resolving MLEngineInstance blocks on its async construction, whose
        // ctor runs OpenCVLoader.initLocal() — the OpenCV natives must be
        // loaded before any Dnn call of the tested constructors
        mMLEngineProvider.get(MLEngineInstance.class);
        mLogger = mMLEngineProvider.get(ILogger.class);
    }

    @AfterClass
    public static void afterAnyTest() {
        // if provider null it means there is problem creating it
        assertNotNull(mMLEngineProvider);
        // no cached processors exist in this suite (every constructed
        // processor failed to load and was never cached), the dispose is
        // the same bootstrap hygiene as the other instrumentation classes
        mMLEngineProvider.dispose();
    }

    /**
     * A non-ONNX garbage file must fail the {@link STProcessor} constructor
     * with the IllegalStateException contract of the shared
     * {@link NetProcessor} guard: readNetFromONNX either throws on the
     * unparseable graph or returns its silent empty-net failure form, both
     * paths surface as the same fail-fast contract instead of an empty net
     * that would fail at the first forward().
     */
    @Test
    public void load_garbageBytesFile_failsFastAtConstruction() throws IOException {
        File garbage = File.createTempFile("netprocessor_garbage_", ".onnx",
                targetContext().getCacheDir());
        try {
            try (FileOutputStream out = new FileOutputStream(garbage)) {
                out.write("this is definitely not an ONNX protobuf model"
                        .getBytes());
                out.flush();
            }
            assertThrows(IllegalStateException.class,
                    () -> new STProcessor(garbage.getAbsolutePath(), mLogger));
        } finally {
            deleteQuietly(garbage);
        }
    }

    /**
     * An EMPTY file (a truncated-at-zero-bytes model download is the
     * realistic corruption case) must fail the {@link STProcessor}
     * constructor with the same IllegalStateException contract.
     */
    @Test
    public void load_emptyFile_failsFastAtConstruction() throws IOException {
        File empty = File.createTempFile("netprocessor_empty_", ".onnx",
                targetContext().getCacheDir());
        try {
            assertThrows(IllegalStateException.class,
                    () -> new STProcessor(empty.getAbsolutePath(), mLogger));
        } finally {
            deleteQuietly(empty);
        }
    }

    private static Context targetContext() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            file.delete();
        }
    }
}
