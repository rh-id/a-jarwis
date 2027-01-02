package m.co.rh.id.a_jarwis.ml_engine.provider;

import m.co.rh.id.a_jarwis.ml_engine.provider.component.AIDetectEngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.BackgroundComposer;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.DepthEngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.FaceEngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.MLEngineInstance;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.MagicEraserEngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.ModelDownloader;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.ModelDownloadStopReasonLogger;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.ModelStorageManager;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.ModelUsageStore;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.PersonSegEngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.PhotoFiltersEngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.PhotoRestoreEngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.QREngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.SketchEngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.STEngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.component.SubjectSegEngine;
import m.co.rh.id.a_jarwis.ml_engine.provider.notifier.ModelChangeNotifier;
import m.co.rh.id.aprovider.Provider;
import m.co.rh.id.aprovider.ProviderModule;
import m.co.rh.id.aprovider.ProviderRegistry;

public class MLEngineProviderModule implements ProviderModule {
    @Override
    public void provides(ProviderRegistry providerRegistry, Provider provider) {
        providerRegistry.registerAsync(MLEngineInstance.class, () -> new MLEngineInstance(provider));
        providerRegistry.registerLazy(FaceEngine.class, () -> new FaceEngine(provider));
        providerRegistry.registerLazy(QREngine.class, () -> new QREngine(provider));
        providerRegistry.registerLazy(STEngine.class, () -> new STEngine(provider));
        providerRegistry.registerLazy(PersonSegEngine.class,
                () -> new PersonSegEngine(provider));
        providerRegistry.registerLazy(SubjectSegEngine.class,
                () -> new SubjectSegEngine(provider));
        providerRegistry.registerLazy(BackgroundComposer.class,
                () -> new BackgroundComposer(provider));
        providerRegistry.registerLazy(DepthEngine.class,
                () -> new DepthEngine(provider));
        providerRegistry.registerLazy(MagicEraserEngine.class,
                () -> new MagicEraserEngine(provider));
        providerRegistry.registerLazy(AIDetectEngine.class,
                () -> new AIDetectEngine(provider));
        providerRegistry.registerLazy(PhotoRestoreEngine.class,
                () -> new PhotoRestoreEngine(provider));
        providerRegistry.registerLazy(PhotoFiltersEngine.class,
                () -> new PhotoFiltersEngine(provider));
        providerRegistry.registerLazy(SketchEngine.class,
                () -> new SketchEngine(provider));
        providerRegistry.registerLazy(ModelDownloader.class,
                () -> new ModelDownloader(provider));
        providerRegistry.registerLazy(ModelDownloadStopReasonLogger.class,
                () -> new ModelDownloadStopReasonLogger(provider));
        providerRegistry.registerLazy(ModelUsageStore.class,
                () -> new ModelUsageStore(provider));
        providerRegistry.registerLazy(ModelStorageManager.class,
                () -> new ModelStorageManager(provider));
        providerRegistry.registerLazy(ModelChangeNotifier.class,
                ModelChangeNotifier::new);
    }

    /**
     * Drain the cached native processors of the engine instance
     * synchronously: the registry entry dispose of
     * {@link MLEngineInstance} runs asynchronously on DefaultProvider's
     * static executor, which can still be pending when the next
     * instrumentation class starts loading models on the memory-constrained
     * CI emulator — draining synchronously here (the registry is still
     * intact during the module dispose) makes that async call an idempotent
     * no-op.
     */
    @Override
    public void dispose(Provider provider) {
        provider.get(MLEngineInstance.class).dispose(provider.getContext());
    }
}
