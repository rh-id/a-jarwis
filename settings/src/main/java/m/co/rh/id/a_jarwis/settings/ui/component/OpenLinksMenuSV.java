package m.co.rh.id.a_jarwis.settings.ui.component;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.RadioGroup;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import m.co.rh.id.a_jarwis.base.provider.IStatefulViewProvider;
import m.co.rh.id.a_jarwis.base.rx.RxDisposer;
import m.co.rh.id.a_jarwis.settings.R;
import m.co.rh.id.a_jarwis.settings.provider.component.SettingsSharedPreferences;
import m.co.rh.id.anavigator.StatefulView;
import m.co.rh.id.anavigator.component.RequireComponent;
import m.co.rh.id.aprovider.Provider;

public class OpenLinksMenuSV extends StatefulView<Activity> implements RequireComponent<Provider>, RadioGroup.OnCheckedChangeListener {

    private transient Provider mSvProvider;
    private transient SettingsSharedPreferences mSettingsSharedPreferences;
    private transient RxDisposer mRxDisposer;

    @Override
    public void provideComponent(Provider provider) {
        mSvProvider = provider.get(IStatefulViewProvider.class);
        mSettingsSharedPreferences = mSvProvider.get(SettingsSharedPreferences.class);
        mRxDisposer = mSvProvider.get(RxDisposer.class);
    }

    @Override
    protected View createView(Activity activity, ViewGroup container) {
        View view = activity.getLayoutInflater().inflate(R.layout.menu_open_links_in, container, false);
        RadioGroup radioGroup = view.findViewById(R.id.radioGroup);
        // apply current value before attaching the listener so initialization
        // does not write back to the shared preferences
        int mode = mSettingsSharedPreferences.getOpenLinksMode();
        // defensive: a corrupt or future pref value must never leave the radios unset
        if (mode != SettingsSharedPreferences.MODE_CUSTOM_TABS
                && mode != SettingsSharedPreferences.MODE_DEFAULT_BROWSER) {
            mode = SettingsSharedPreferences.MODE_DEFAULT_BROWSER;
        }
        radioGroup.check(mode == SettingsSharedPreferences.MODE_CUSTOM_TABS
                ? R.id.radio_custom_tabs : R.id.radio_default_browser);
        radioGroup.setOnCheckedChangeListener(this);
        mRxDisposer.add("createView_onOpenLinksModeChanged",
                mSettingsSharedPreferences.getOpenLinksModeFlow()
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(openLinksMode -> {
                            // defensive: clamp a corrupt or future pref value to
                            // the default-browser radio, same as the init above
                            if (openLinksMode != SettingsSharedPreferences.MODE_CUSTOM_TABS
                                    && openLinksMode != SettingsSharedPreferences.MODE_DEFAULT_BROWSER) {
                                openLinksMode = SettingsSharedPreferences.MODE_DEFAULT_BROWSER;
                            }
                            radioGroup.check(openLinksMode == SettingsSharedPreferences.MODE_CUSTOM_TABS
                                    ? R.id.radio_custom_tabs : R.id.radio_default_browser);
                        }));
        return view;
    }

    @Override
    public void dispose(Activity activity) {
        super.dispose(activity);
        if (mSvProvider != null) {
            mSvProvider.dispose();
            mSvProvider = null;
        }
    }

    @Override
    public void onCheckedChanged(RadioGroup radioGroup, int i) {
        int mode = SettingsSharedPreferences.MODE_DEFAULT_BROWSER;
        if (i == R.id.radio_custom_tabs) {
            mode = SettingsSharedPreferences.MODE_CUSTOM_TABS;
        }
        mSettingsSharedPreferences.setOpenLinksMode(mode);
    }
}
