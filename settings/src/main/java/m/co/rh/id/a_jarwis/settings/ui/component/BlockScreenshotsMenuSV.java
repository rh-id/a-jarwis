package m.co.rh.id.a_jarwis.settings.ui.component;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import m.co.rh.id.a_jarwis.base.provider.IStatefulViewProvider;
import m.co.rh.id.a_jarwis.base.rx.RxDisposer;
import m.co.rh.id.a_jarwis.settings.R;
import m.co.rh.id.a_jarwis.settings.provider.component.SettingsSharedPreferences;
import m.co.rh.id.anavigator.StatefulView;
import m.co.rh.id.anavigator.component.RequireComponent;
import m.co.rh.id.aprovider.Provider;

public class BlockScreenshotsMenuSV extends StatefulView<Activity> implements RequireComponent<Provider>, CompoundButton.OnCheckedChangeListener {

    private transient Provider mSvProvider;
    private transient SettingsSharedPreferences mSettingsSharedPreferences;
    private transient RxDisposer mRxDisposer;
    private transient Activity mActivity;

    @Override
    public void provideComponent(Provider provider) {
        mSvProvider = provider.get(IStatefulViewProvider.class);
        mSettingsSharedPreferences = mSvProvider.get(SettingsSharedPreferences.class);
        mRxDisposer = mSvProvider.get(RxDisposer.class);
    }

    @Override
    protected View createView(Activity activity, ViewGroup container) {
        mActivity = activity;
        // We need a layout file for this. We will create it in the next step.
        View view = activity.getLayoutInflater().inflate(R.layout.menu_block_screenshots, container, false);
        CompoundButton switchBlockScreenshots = view.findViewById(R.id.switch_block_screenshots);
        
        // Set the initial state from preferences
        switchBlockScreenshots.setChecked(mSettingsSharedPreferences.isBlockScreenshots());
        switchBlockScreenshots.setOnCheckedChangeListener(this);
        
        return view;
    }

    @Override
    public void dispose(Activity activity) {
        super.dispose(activity);
        mActivity = null;
        if (mSvProvider != null) {
            mSvProvider.dispose();
            mSvProvider = null;
        }
    }

    @Override
    public void onCheckedChanged(CompoundButton compoundButton, boolean isChecked) {
        if (compoundButton.getId() == R.id.switch_block_screenshots) {
            mSettingsSharedPreferences.setBlockScreenshots(isChecked);
            Activity activity = mActivity;
            if (activity != null) {
                // Apply the FLAG_SECURE change immediately
                if (isChecked) {
                    activity.getWindow().setFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE, android.view.WindowManager.LayoutParams.FLAG_SECURE);
                } else {
                    activity.getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
                }
                // Recreate to apply changes to all screens if needed
                activity.recreate();
            }
        }
    }
}
