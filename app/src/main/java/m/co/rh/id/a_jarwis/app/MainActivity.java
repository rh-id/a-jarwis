package m.co.rh.id.a_jarwis.app;

import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.util.TypedValue;

import androidx.activity.BackEventCompat;
import androidx.activity.EdgeToEdge;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.color.DynamicColors;

import java.util.List;
import java.util.concurrent.TimeUnit;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.subjects.PublishSubject;
import m.co.rh.id.a_jarwis.app.provider.component.ShareIntake;
import m.co.rh.id.a_jarwis.app.ui.page.common.ShareIntentHandler;
import m.co.rh.id.a_jarwis.base.BaseApplication;
import m.co.rh.id.a_jarwis.base.provider.RxProviderModule;
import m.co.rh.id.a_jarwis.base.rx.RxDisposer;
import m.co.rh.id.a_jarwis.settings.provider.component.SettingsSharedPreferences;
import m.co.rh.id.anavigator.NavRoute;
import m.co.rh.id.anavigator.StatefulView;
import m.co.rh.id.anavigator.component.INavigator;
import m.co.rh.id.anavigator.component.NavBackEvent;
import m.co.rh.id.anavigator.component.NavOnRouteChangedListener;
import m.co.rh.id.aprovider.Provider;

public class MainActivity extends AppCompatActivity {

    private Provider mProvider;
    private RxDisposer mRxDisposer;
    private SettingsSharedPreferences mSettingsSharedPreferences;
    private PublishSubject<Boolean> mRebuildUi;
    private INavigator mNavigator;
    private NavOnRouteChangedListener mRouteChangedListener;
    // app-scoped holder of the images shared into the app (issue #25)
    private ShareIntake mShareIntake;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        mProvider = Provider.createProvider(this, new RxProviderModule());
        mRxDisposer = mProvider.get(RxDisposer.class);
        mSettingsSharedPreferences = BaseApplication.of(this).getProvider()
                .get(SettingsSharedPreferences.class);
        // apply Material You dynamic colors before super.onCreate installs the
        // theme; gated on both the user setting and the device support
        if (mSettingsSharedPreferences.isDynamicColorsEnabled()
                && DynamicColors.isDynamicColorAvailable()) {
            getTheme().applyStyle(m.co.rh.id.a_jarwis.base.R.style.Theme_Asnapblur_Overlay_DynamicColors, true);
        }
        mRebuildUi = PublishSubject.create();
        // rebuild UI is expensive and error prone, avoid spam rebuild (especially due to day and night mode)
        mRxDisposer
                .add("onCreate_rebuildUI", mRebuildUi.debounce(100, TimeUnit.MILLISECONDS)
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(aBoolean -> {
                            if (aBoolean) {
                                // mirrors the onCreate applyStyle gate: the activity handles
                                // uiMode config changes without recreation, so re-apply the
                                // overlay to re-resolve its DayNight variant (light/dark)
                                // for the new configuration before views rebuild
                                if (mSettingsSharedPreferences.isDynamicColorsEnabled()
                                        && DynamicColors.isDynamicColorAvailable()) {
                                    getTheme().applyStyle(m.co.rh.id.a_jarwis.base.R.style.Theme_Asnapblur_Overlay_DynamicColors, true);
                                }
                                // the window background drawable was instantiated under the
                                // previous configuration and is never re-created by applyStyle,
                                // so re-resolve it explicitly
                                TypedValue windowBackground = new TypedValue();
                                getTheme().resolveAttribute(android.R.attr.windowBackground, windowBackground, true);
                                if (windowBackground.type >= TypedValue.TYPE_FIRST_COLOR_INT
                                        && windowBackground.type <= TypedValue.TYPE_LAST_COLOR_INT) {
                                    getWindow().setBackgroundDrawable(new ColorDrawable(windowBackground.data));
                                } else if (windowBackground.resourceId != 0) {
                                    getWindow().setBackgroundDrawableResource(windowBackground.resourceId);
                                }
                                BaseApplication.of(this).getNavigator(this).reBuildAllRoute();
                                // reBuildAllRoute re-installs the activity content view while the
                                // activity is running; the new hierarchy misses the initial inset
                                // dispatch, so request one explicitly or content lays out under
                                // the transparent status bar (edge-to-edge)
                                getWindow().getDecorView().requestApplyInsets();
                            }
                        })
                );
        mRxDisposer.add("onCreate_onSelectedThemeChanged",
                mSettingsSharedPreferences.getSelectedThemeFlow().observeOn(AndroidSchedulers.mainThread())
                        .subscribe(AppCompatDelegate::setDefaultNightMode));

        // predictive back wiring: ONE OnBackPressedCallback is registered for
        // the whole activity lifetime, the gesture events (start/progress/
        // cancel) are forwarded to the navigator for the back preview while
        // the commit rides navigator.onBackPressed() (no separate commit
        // path). The callback's enabled state is synced from route changes
        // (the single sync point) so the system shows its default
        // back-to-home animation when the navigator cannot pop.
        // MainApplication always registers a navigator for this activity, so
        // resolve it directly
        mNavigator = BaseApplication.of(this).getNavigator(this);
        // share intake (issue #25): stash the images of a share intent
        // BEFORE the route-changed listener below is registered, so a
        // saved-state restore (which fires the listener with
        // previous == null during super.onCreate) can already deliver. The
        // call runs on EVERY create — a process death mid-share relaunches
        // the activity with the ORIGINAL share intent (the task's
        // ActivityRecord intent survives both setIntent and the death) and
        // THAT relaunch must still deliver. Whether the incoming intent is
        // a fresh share or the duplicate echo of an already delivered one
        // is decided inside stashShareIntent from the saved instance state
        // and the persisted delivered-marker. The stash replaces the
        // activity intent with a plain one afterwards so a later IN-MEMORY
        // recreation never re-delivers the same share.
        mShareIntake = BaseApplication.of(this).getProvider().get(ShareIntake.class);
        stashShareIntent(getIntent(), savedInstanceState);
        final OnBackPressedCallback callback = new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                mNavigator.onBackPressed();
            }

            @Override
            public void handleOnBackStarted(@NonNull BackEventCompat backEvent) {
                mNavigator.onBackStarted(toNavBackEvent(backEvent));
            }

            @Override
            public void handleOnBackProgressed(@NonNull BackEventCompat backEvent) {
                mNavigator.onBackProgressed(toNavBackEvent(backEvent));
            }

            @Override
            public void handleOnBackCancelled() {
                mNavigator.onBackCancelled();
            }
        };
        getOnBackPressedDispatcher().addCallback(this, callback);
        // the single enabled-state sync point: fires on every push/pop AND
        // once after a saved-state restore (previous == null). The same
        // event also drives the pending share delivery (issue #25): a share
        // stashed on create/onNewIntent is handed to the current route as
        // soon as that route can receive it, which covers the fresh cold
        // start (Splash replaces to Home), the restore case above, and the
        // deferral while the user is deep inside another page (the stash
        // waits until Home becomes the current route again)
        mRouteChangedListener = (previous, current) -> {
            callback.setEnabled(mNavigator.shouldInterceptBack());
            deliverPendingShare(current);
        };
        mNavigator.addOnRouteChangedListener(mRouteChangedListener);
        callback.setEnabled(mNavigator.shouldInterceptBack());
        super.onCreate(savedInstanceState);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content), (v, windowInsets) -> {
            Insets insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(insets.left, insets.top, insets.right, insets.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        // this is required to let navigator handle onActivityResult
        BaseApplication.of(this).getNavigator(this).onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        BaseApplication.of(this).getNavigator(this).onRequestPermissionsResult(requestCode, permissions, grantResults);
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // using AppCompatDelegate.setDefaultNightMode trigger this method
        // but not triggering Application.onConfigurationChanged
        mRebuildUi.onNext(true);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // a share while the app is already running arrives here (singleTop
        // launchMode), stash it like a fresh create and try to deliver right
        // away when the current route can already receive it so the user
        // does not have to wait for the next route change. A share arriving
        // here is ALWAYS a genuinely new one (the system only fires
        // onNewIntent for a freshly delivered intent), so null is passed as
        // the saved state to route through the new-share branch
        stashShareIntent(intent, null);
        if (mNavigator != null) {
            deliverPendingShare(mNavigator.getCurrentRoute());
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // last-chance delivery of a pending share: covers a share stashed
        // through onNewIntent while the activity was in the background whose
        // immediate delivery was deferred (current route could not receive
        // it), the route-changed event and this resume attempt together
        // make the delivery independent of the arrival order
        if (mNavigator != null) {
            deliverPendingShare(mNavigator.getCurrentRoute());
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // leak guard: the navigator is application-scoped and outlives this
        // activity, the route-changed listener must not retain it
        if (mRouteChangedListener != null && mNavigator != null) {
            mNavigator.removeOnRouteChangedListener(mRouteChangedListener);
            mRouteChangedListener = null;
        }
        mProvider.dispose();
        mProvider = null;
        mRebuildUi.onComplete();
        mRebuildUi = null;
        mShareIntake = null;
    }

    /**
     * Stash the images of the given intent when it is a share intent
     * (issue #25) and sanitize the activity intent (the share is replaced
     * with a plain non-share intent so a later IN-MEMORY recreation of the
     * activity, which re-runs onCreate with getIntent, carries no share
     * anymore). A failed extraction (no usable uri) stashes nothing and
     * still sanitizes, a broken share must not loop on every recreation.
     * <p>
     * setIntent alone cannot stop a RECREATE-AFTER-DEATH re-delivery: the
     * system relaunches the dead activity with the task's original
     * ActivityRecord intent (the surviving setIntent replacement is
     * irrelevant there), so the incoming share intent of a recreate is
     * indistinguishable from the share intent of a fresh cold start by the
     * intent itself. The persisted delivered-marker of ShareIntake makes
     * them distinguishable (issue #25 review fix):
     * <ul>
     * <li>marker SET + a saved instance state (a recreate): the share was
     * already delivered, its chooser route was pushed and restores itself
     * from the snapshot with its own route args — DROP the incoming share
     * (no stash, no delivery) and keep the marker so the restored chooser
     * stays the single owner of the flow</li>
     * <li>any other incoming share — a fresh cold start
     * (savedInstanceState == null, the original share intent being the
     * launch intent) or an onNewIntent delivery (always a genuinely new
     * share) — CLEAR any stale marker first (it can only be left over from
     * a chooser that never completed) and stash normally. This keeps the
     * pre-delivery death recovery working: a share whose process died
     * BEFORE the chooser was pushed has no marker, so the relaunch
     * re-stashes and delivers it.</li>
     * </ul>
     */
    private void stashShareIntent(Intent intent, Bundle savedInstanceState) {
        if (mShareIntake == null || !ShareIntake.isShareIntent(intent)) {
            return;
        }
        if (mShareIntake.isDelivered() && savedInstanceState != null) {
            // recreate-after-death of an already delivered share (the
            // chooser route is coming back from the snapshot): drop the
            // duplicate, do NOT deliver and do NOT clear the marker (the
            // restored chooser still owns the flow and clears the marker
            // when it completes)
            setIntent(new Intent());
            return;
        }
        // a genuinely new share: clear the stale marker (if any) before
        // stashing so the marker never blocks a future share
        mShareIntake.clearDelivered();
        mShareIntake.stash(ShareIntake.extract(intent, getContentResolver()));
        setIntent(new Intent());
    }

    /**
     * Deliver the pending share stash to the given current route, one-shot
     * (the stash is consumed on delivery). The route only receives the
     * share when its StatefulView implements {@link ShareIntentHandler}
     * (today only the home page), otherwise the stash is kept for the next
     * attempt (route change toward home, or the next onResume).
     */
    private void deliverPendingShare(NavRoute currentRoute) {
        if (mShareIntake == null || !mShareIntake.hasPending()) {
            return;
        }
        if (currentRoute == null) {
            return;
        }
        StatefulView statefulView = currentRoute.getStatefulView();
        if (statefulView instanceof ShareIntentHandler) {
            List<Uri> pendingUris = mShareIntake.consumePending();
            if (pendingUris != null) {
                ((ShareIntentHandler) statefulView).onSharedImages(pendingUris);
            }
        }
    }

    private static NavBackEvent toNavBackEvent(BackEventCompat backEvent) {
        return new NavBackEvent(
                backEvent.getTouchX(),
                backEvent.getTouchY(),
                backEvent.getProgress());
    }
}