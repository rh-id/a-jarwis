package m.co.rh.id.a_jarwis.settings.ui.component;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.google.android.material.slider.Slider;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import m.co.rh.id.a_jarwis.base.provider.IStatefulViewProvider;
import m.co.rh.id.a_jarwis.base.rx.RxDisposer;
import m.co.rh.id.a_jarwis.settings.R;
import m.co.rh.id.a_jarwis.settings.provider.component.SettingsSharedPreferences;
import m.co.rh.id.anavigator.StatefulView;
import m.co.rh.id.anavigator.component.RequireComponent;
import m.co.rh.id.aprovider.Provider;

public class QualityMenuSV extends StatefulView<Activity> implements RequireComponent<Provider> {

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
        View view = activity.getLayoutInflater().inflate(R.layout.menu_quality, container, false);
        Slider slider = view.findViewById(R.id.slider_quality);
        TextView textQualityValue = view.findViewById(R.id.text_quality_value);
        slider.addOnChangeListener((s, value, fromUser) -> {
            int quality = (int) value;
            textQualityValue.setText(quality + "%");
            mSettingsSharedPreferences.setSaveQuality(quality);
        });
        mRxDisposer.add("createView_onSaveQualityChanged",
                mSettingsSharedPreferences.getSaveQualityFlow()
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(quality -> {
                            // the programmatic setValue below fires the change
                            // listener (fromUser=false) on the current material
                            // version, the equality check is what keeps the
                            // echoed same-value write-back from looping
                            textQualityValue.setText(quality + "%");
                            if ((int) slider.getValue() != quality) {
                                slider.setValue(quality);
                            }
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
}
