package m.co.rh.id.a_jarwis.app.provider;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Handler;
import android.view.LayoutInflater;

import androidx.collection.ArrayMap;

import java.util.LinkedHashMap;
import java.util.Map;

import m.co.rh.id.a_jarwis.R;
import m.co.rh.id.a_jarwis.app.MainActivity;
import m.co.rh.id.a_jarwis.app.ManageSpaceActivity;
import m.co.rh.id.a_jarwis.app.ui.page.editor.AIDetectPage;
import m.co.rh.id.a_jarwis.app.ui.page.editor.MetadataCleanerPage;
import m.co.rh.id.a_jarwis.settings.ui.page.DonationsPage;
import m.co.rh.id.a_jarwis.app.ui.page.HomePage;
import m.co.rh.id.a_jarwis.app.ui.page.QRScannerPage;
import m.co.rh.id.a_jarwis.app.ui.page.SplashPage;
import m.co.rh.id.a_jarwis.app.ui.page.common.ModelDownloadDialog;
import m.co.rh.id.a_jarwis.app.ui.page.common.ShareTargetChooserDialog;
import m.co.rh.id.a_jarwis.app.ui.page.editor.BackgroundRemovalEditorPage;
import m.co.rh.id.a_jarwis.app.ui.page.editor.FaceEditorPage;
import m.co.rh.id.a_jarwis.app.ui.page.editor.LensBlurEditorPage;
import m.co.rh.id.a_jarwis.app.ui.page.editor.MagicEraserEditorPage;
import m.co.rh.id.a_jarwis.app.ui.page.editor.PhotoFilterEditorPage;
import m.co.rh.id.a_jarwis.app.ui.page.editor.PhotoRestoreEditorPage;
import m.co.rh.id.a_jarwis.app.ui.page.editor.PortraitEditorPage;
import m.co.rh.id.a_jarwis.app.ui.page.editor.QRCensorEditorPage;
import m.co.rh.id.a_jarwis.app.ui.page.editor.RedactEditorPage;
import m.co.rh.id.a_jarwis.app.ui.page.editor.SketchEditorPage;
import m.co.rh.id.a_jarwis.app.ui.page.editor.StyleEditorPage;
import m.co.rh.id.a_jarwis.app.ui.page.editor.UtilitiesEditorPage;
import m.co.rh.id.a_jarwis.base.constants.Routes;
import m.co.rh.id.a_jarwis.settings.ui.page.SettingsPage;
import m.co.rh.id.a_jarwis.settings.ui.page.StoragePage;
import m.co.rh.id.anavigator.NavConfiguration;
import m.co.rh.id.anavigator.Navigator;
import m.co.rh.id.anavigator.StatefulView;
import m.co.rh.id.anavigator.component.INavigator;
import m.co.rh.id.anavigator.component.StatefulViewFactory;
import m.co.rh.id.anavigator.extension.dialog.ui.NavExtDialogConfig;
import m.co.rh.id.aprovider.Provider;
import m.co.rh.id.aprovider.ProviderDisposable;

@SuppressWarnings("rawtypes")
public class NavigatorProvider implements ProviderDisposable {
    private Application mApplication;
    private Provider mProvider;
    private NavExtDialogConfig mNavExtDialogConfig;
    private Map<Class<? extends Activity>, Navigator> mActivityNavigatorMap;

    public NavigatorProvider(Application application, Provider provider) {
        mApplication = application;
        mProvider = provider;
        mActivityNavigatorMap = new LinkedHashMap<>();
        mNavExtDialogConfig = mProvider.get(NavExtDialogConfig.class);
        setupMainActivityNavigator();
        setupManageSpaceNavigator();
    }

    public INavigator getNavigator(Activity activity) {
        return mActivityNavigatorMap.get(activity.getClass());
    }

    @SuppressLint("InflateParams")
    @SuppressWarnings("unchecked")
    private void setupMainActivityNavigator() {
        Map<String, StatefulViewFactory> navMap = new ArrayMap<>();
        navMap.put(Routes.SPLASH_PAGE, (args, activity) -> new SplashPage(Routes.HOME_PAGE));
        navMap.put(Routes.HOME_PAGE, (args, activity) -> new HomePage());
        navMap.put(Routes.FACE_EDITOR_PAGE, (args, activity) -> new FaceEditorPage());
        navMap.put(Routes.QR_CENSOR_EDITOR_PAGE, (args, activity) -> new QRCensorEditorPage());
        navMap.put(Routes.QR_SCANNER_PAGE, (args, activity) -> new QRScannerPage());
        navMap.put(Routes.PORTRAIT_EDITOR_PAGE, (args, activity) -> new PortraitEditorPage());
        navMap.put(Routes.LENS_BLUR_EDITOR_PAGE, (args, activity) -> new LensBlurEditorPage());
        navMap.put(Routes.MAGIC_ERASER_EDITOR_PAGE, (args, activity) -> new MagicEraserEditorPage());
        navMap.put(Routes.REDACT_EDITOR_PAGE, (args, activity) -> new RedactEditorPage());
        navMap.put(Routes.BACKGROUND_REMOVAL_EDITOR_PAGE,
                (args, activity) -> new BackgroundRemovalEditorPage());
        navMap.put(Routes.STYLE_EDITOR_PAGE, (args, activity) -> new StyleEditorPage());
        navMap.put(Routes.SKETCH_EDITOR_PAGE, (args, activity) -> new SketchEditorPage());
        navMap.put(Routes.PHOTO_RESTORE_EDITOR_PAGE, (args, activity) -> new PhotoRestoreEditorPage());
        navMap.put(Routes.PHOTO_FILTER_PAGE, (args, activity) -> new PhotoFilterEditorPage());
        navMap.put(Routes.AI_DETECT_PAGE, (args, activity) -> new AIDetectPage());
        navMap.put(Routes.METADATA_CLEANER_PAGE, (args, activity) -> new MetadataCleanerPage());
        navMap.put(Routes.IMAGE_UTILITIES_PAGE, (args, activity) -> new UtilitiesEditorPage());
        navMap.put(Routes.MODEL_DOWNLOAD_PAGE, (args, activity) -> new ModelDownloadDialog());
        navMap.put(Routes.SHARE_CHOOSER_PAGE, (args, activity) -> new ShareTargetChooserDialog());
        navMap.put(Routes.SETTINGS_PAGE, (args, activity) -> new SettingsPage());
        navMap.put(Routes.DONATIONS_PAGE, (args, activity) -> new DonationsPage());
        navMap.putAll(mNavExtDialogConfig.getNavMap());
        NavConfiguration.Builder<Activity, StatefulView> navBuilder =
                new NavConfiguration.Builder(Routes.SPLASH_PAGE, navMap);
        navBuilder.setRequiredComponent(mProvider);
        navBuilder.setMainHandler(mProvider.get(Handler.class));
        navBuilder.setLoadingView(LayoutInflater.from(mProvider.getContext())
                .inflate(R.layout.page_splash, null));
        NavConfiguration<Activity, StatefulView> navConfiguration = navBuilder.build();
        Navigator navigator = new Navigator(MainActivity.class, navConfiguration);
        mActivityNavigatorMap.put(MainActivity.class, navigator);
        mApplication.registerActivityLifecycleCallbacks(navigator);
        mApplication.registerComponentCallbacks(navigator);
    }

    /**
     * Dedicated navigator of the standalone OS manage-space entry point
     * (ManageSpaceActivity, declared through android:manageSpaceActivity):
     * its ONLY route is the storage page ({@code standalone = true}).
     * IMPORTANT: the NavConfiguration must NOT be shared with the main
     * activity navigator — a Navigator instance collides on the save-state
     * file of a shared configuration — and the navMap must contain the
     * route NAME because the initial route of a navigator is resolved by
     * name (an anonymous factory push only works for later routes, a
     * missing name throws NavigationRouteNotFound)
     */
    @SuppressLint("InflateParams")
    private void setupManageSpaceNavigator() {
        Map<String, StatefulViewFactory> navMap = new ArrayMap<>();
        navMap.put(Routes.STORAGE_PAGE, (args, activity) -> new StoragePage(true));
        NavConfiguration.Builder<Activity, StatefulView> navBuilder =
                new NavConfiguration.Builder(Routes.STORAGE_PAGE, navMap);
        navBuilder.setRequiredComponent(mProvider);
        navBuilder.setMainHandler(mProvider.get(Handler.class));
        navBuilder.setLoadingView(LayoutInflater.from(mProvider.getContext())
                .inflate(R.layout.page_splash, null));
        NavConfiguration<Activity, StatefulView> navConfiguration = navBuilder.build();
        Navigator navigator = new Navigator(ManageSpaceActivity.class, navConfiguration);
        mActivityNavigatorMap.put(ManageSpaceActivity.class, navigator);
        mApplication.registerActivityLifecycleCallbacks(navigator);
        mApplication.registerComponentCallbacks(navigator);
    }

    @Override
    public void dispose(Context context) {
        if (mActivityNavigatorMap != null && !mActivityNavigatorMap.isEmpty()) {
            for (Map.Entry<Class<? extends Activity>, Navigator> navEntry : mActivityNavigatorMap.entrySet()) {
                Navigator navigator = navEntry.getValue();
                mApplication.unregisterActivityLifecycleCallbacks(navigator);
                mApplication.unregisterComponentCallbacks(navigator);
            }
            mActivityNavigatorMap.clear();
        }
        mActivityNavigatorMap = null;
        mProvider = null;
        mApplication = null;
    }
}
