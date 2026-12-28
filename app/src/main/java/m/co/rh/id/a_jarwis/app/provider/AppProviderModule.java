package m.co.rh.id.a_jarwis.app.provider;

import android.app.Application;

import m.co.rh.id.a_jarwis.app.provider.component.ShareIntake;
import m.co.rh.id.a_jarwis.base.provider.BaseProviderModule;
import m.co.rh.id.a_jarwis.base.provider.IStatefulViewProvider;
import m.co.rh.id.a_jarwis.base.provider.RxProviderModule;
import m.co.rh.id.a_jarwis.ml_engine.provider.MLEngineProviderModule;
import m.co.rh.id.a_jarwis.settings.provider.SettingsProviderModule;
import m.co.rh.id.aprovider.Provider;
import m.co.rh.id.aprovider.ProviderModule;
import m.co.rh.id.aprovider.ProviderRegistry;

public class AppProviderModule implements ProviderModule {

    private Application mApplication;

    public AppProviderModule(Application application) {
        mApplication = application;
    }

    @Override
    public void provides(ProviderRegistry providerRegistry, Provider provider) {
        providerRegistry.registerModule(new BaseProviderModule());
        providerRegistry.registerModule(new RxProviderModule());
        providerRegistry.registerModule(new SettingsProviderModule());
        providerRegistry.registerModule(new MLEngineProviderModule());

        providerRegistry.registerPool(IStatefulViewProvider.class, () -> new StatefulViewProvider(provider));
        // app-scoped holder of the images shared into the app (issue #25),
        // MainActivity stashes the extraction here and delivers the stash
        // to the current route, HomeWorkflow marks/clears the persisted
        // delivered-marker around the chooser route lifetime
        providerRegistry.register(ShareIntake.class, () -> new ShareIntake(provider));
        // it is safer to register navigator last in case it needs dependency from all above, provider can be passed here
        providerRegistry.register(NavigatorProvider.class, () -> new NavigatorProvider(mApplication, provider));
    }
}
