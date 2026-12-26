package m.co.rh.id.a_jarwis.settings.provider.component;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.concurrent.ExecutorService;

import io.reactivex.rxjava3.core.BackpressureStrategy;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.subjects.BehaviorSubject;
import m.co.rh.id.aprovider.Provider;

public class SettingsSharedPreferences {
    private static final String SHARED_PREFERENCES_NAME = "SettingsSharedPreferences";
    /** Default: Material You dynamic colors are enabled (when supported by the device). */
    public static final boolean DEFAULT_DYNAMIC_COLORS_ENABLED = true;
    /** Default: JPEG compress quality used when saving an edited image to the gallery. */
    public static final int DEFAULT_SAVE_QUALITY = 95;
    /** Default: model downloads are allowed on ANY network (the Wi-Fi-only restriction is opt-in). */
    public static final boolean DEFAULT_DOWNLOAD_UNMETERED_ONLY = false;
    /**
     * "Open links in" mode: open links in the device default browser via a raw
     * {@code ACTION_VIEW} intent. This is the default so existing users keep the
     * exact behavior they always had.
     */
    public static final int MODE_DEFAULT_BROWSER = 0;
    /**
     * "Open links in" mode: open links in a Custom Tabs session of a browser that
     * declares Custom Tabs support. When no such browser is installed the launcher
     * falls back to {@link #MODE_DEFAULT_BROWSER} at click time (see
     * {@code OpenLinkPolicy}).
     */
    public static final int MODE_CUSTOM_TABS = 1;
    /** Default: links open in the device default browser via a raw {@code ACTION_VIEW} intent. */
    public static final int DEFAULT_OPEN_LINKS_MODE = MODE_DEFAULT_BROWSER;
    private ExecutorService mExecutorService;
    private SharedPreferences mSharedPreferences;

    private BehaviorSubject<Integer> mSelectedTheme;
    private String mSelectedThemeKey;
    private BehaviorSubject<Boolean> mDynamicColorsEnabled;
    private String mDynamicColorsEnabledKey;
    private BehaviorSubject<Integer> mSaveQuality;
    private String mSaveQualityKey;
    private BehaviorSubject<Boolean> mDownloadUnmeteredOnly;
    private String mDownloadUnmeteredOnlyKey;
    private BehaviorSubject<Integer> mOpenLinksMode;
    private String mOpenLinksModeKey;

    public SettingsSharedPreferences(Provider provider) {
        mExecutorService = provider.get(ExecutorService.class);
        mSharedPreferences = provider.getContext().getSharedPreferences(
                SHARED_PREFERENCES_NAME, Context.MODE_PRIVATE);
        mSelectedTheme = BehaviorSubject.createDefault(-1);
        mDynamicColorsEnabled = BehaviorSubject.createDefault(DEFAULT_DYNAMIC_COLORS_ENABLED);
        mSaveQuality = BehaviorSubject.createDefault(DEFAULT_SAVE_QUALITY);
        mDownloadUnmeteredOnly =
                BehaviorSubject.createDefault(DEFAULT_DOWNLOAD_UNMETERED_ONLY);
        mOpenLinksMode = BehaviorSubject.createDefault(DEFAULT_OPEN_LINKS_MODE);
        initValue();
    }

    private void initValue() {
        mSelectedThemeKey = SHARED_PREFERENCES_NAME
                + ".selectedTheme";

        int selectedTheme = mSharedPreferences.getInt(
                mSelectedThemeKey,
                mSelectedTheme.getValue());
        setSelectedTheme(selectedTheme);

        mDynamicColorsEnabledKey = SHARED_PREFERENCES_NAME
                + ".dynamicColorsEnabled";
        boolean dynamicColorsEnabled = mSharedPreferences.getBoolean(
                mDynamicColorsEnabledKey,
                mDynamicColorsEnabled.getValue());
        setDynamicColorsEnabled(dynamicColorsEnabled);

        mSaveQualityKey = SHARED_PREFERENCES_NAME
                + ".saveQuality";
        int saveQuality = mSharedPreferences.getInt(
                mSaveQualityKey,
                mSaveQuality.getValue());
        setSaveQuality(saveQuality);

        mDownloadUnmeteredOnlyKey = SHARED_PREFERENCES_NAME
                + ".downloadUnmeteredOnly";
        boolean downloadUnmeteredOnly = mSharedPreferences.getBoolean(
                mDownloadUnmeteredOnlyKey,
                mDownloadUnmeteredOnly.getValue());
        setDownloadUnmeteredOnly(downloadUnmeteredOnly);

        mOpenLinksModeKey = SHARED_PREFERENCES_NAME
                + ".openLinksMode";
        int openLinksMode = mSharedPreferences.getInt(
                mOpenLinksModeKey,
                mOpenLinksMode.getValue());
        setOpenLinksMode(openLinksMode);
    }

    private void selectedTheme(int setting) {
        mSelectedTheme.onNext(setting);
        mExecutorService.execute(() ->
                mSharedPreferences.edit().putInt(mSelectedThemeKey, setting)
                        .commit());
    }

    public void setSelectedTheme(int setting) {
        selectedTheme(setting);
    }

    public Flowable<Integer> getSelectedThemeFlow() {
        return Flowable.fromObservable(mSelectedTheme, BackpressureStrategy.BUFFER);
    }

    private void dynamicColorsEnabled(boolean enabled) {
        mDynamicColorsEnabled.onNext(enabled);
        mExecutorService.execute(() ->
                mSharedPreferences.edit().putBoolean(mDynamicColorsEnabledKey, enabled)
                        .commit());
    }

    public void setDynamicColorsEnabled(boolean enabled) {
        dynamicColorsEnabled(enabled);
    }

    public boolean isDynamicColorsEnabled() {
        Boolean current = mDynamicColorsEnabled.getValue();
        return current != null ? current : DEFAULT_DYNAMIC_COLORS_ENABLED;
    }

    public Flowable<Boolean> getDynamicColorsEnabledFlow() {
        return Flowable.fromObservable(mDynamicColorsEnabled, BackpressureStrategy.BUFFER);
    }

    private void saveQuality(int quality) {
        mSaveQuality.onNext(quality);
        mExecutorService.execute(() ->
                mSharedPreferences.edit().putInt(mSaveQualityKey, quality)
                        .commit());
    }

    public void setSaveQuality(int quality) {
        saveQuality(quality);
    }

    public int getSaveQuality() {
        Integer current = mSaveQuality.getValue();
        return current != null ? current : DEFAULT_SAVE_QUALITY;
    }

    public Flowable<Integer> getSaveQualityFlow() {
        return Flowable.fromObservable(mSaveQuality, BackpressureStrategy.BUFFER);
    }

    private void downloadUnmeteredOnly(boolean enabled) {
        mDownloadUnmeteredOnly.onNext(enabled);
        mExecutorService.execute(() ->
                mSharedPreferences.edit().putBoolean(mDownloadUnmeteredOnlyKey, enabled)
                        .commit());
    }

    public void setDownloadUnmeteredOnly(boolean enabled) {
        downloadUnmeteredOnly(enabled);
    }

    public boolean isDownloadUnmeteredOnly() {
        Boolean current = mDownloadUnmeteredOnly.getValue();
        return current != null ? current : DEFAULT_DOWNLOAD_UNMETERED_ONLY;
    }

    public Flowable<Boolean> getDownloadUnmeteredOnlyFlow() {
        return Flowable.fromObservable(mDownloadUnmeteredOnly, BackpressureStrategy.BUFFER);
    }

    private void openLinksMode(int mode) {
        mOpenLinksMode.onNext(mode);
        mExecutorService.execute(() ->
                mSharedPreferences.edit().putInt(mOpenLinksModeKey, mode)
                        .commit());
    }

    public void setOpenLinksMode(int mode) {
        openLinksMode(mode);
    }

    public int getOpenLinksMode() {
        Integer current = mOpenLinksMode.getValue();
        return current != null ? current : DEFAULT_OPEN_LINKS_MODE;
    }

    public Flowable<Integer> getOpenLinksModeFlow() {
        return Flowable.fromObservable(mOpenLinksMode, BackpressureStrategy.BUFFER);
    }
}
