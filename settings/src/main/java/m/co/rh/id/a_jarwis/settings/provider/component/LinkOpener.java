package m.co.rh.id.a_jarwis.settings.provider.component;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.style.URLSpan;
import android.widget.TextView;

import androidx.browser.customtabs.CustomTabColorSchemeParams;
import androidx.browser.customtabs.CustomTabsClient;
import androidx.browser.customtabs.CustomTabsIntent;

import m.co.rh.id.a_jarwis.base.util.UiUtils;
import m.co.rh.id.a_jarwis.settings.util.OpenLinkPolicy;
import m.co.rh.id.aprovider.Provider;

/**
 * Opens web links for the UI, honoring the "Open links in" preference. Its
 * dependency is a Provider-injected final field instead of a per-call
 * service-locator lookup. The preference is read inside
 * {@link #openLink(Activity, String)}, at CLICK time, so a settings change
 * applies to the very next tap.
 */
public class LinkOpener {

    private final SettingsSharedPreferences mSettingsSharedPreferences;

    public LinkOpener(Provider provider) {
        mSettingsSharedPreferences = provider.get(SettingsSharedPreferences.class);
    }

    /**
     * Opens a web link honoring the "Open links in" preference. The preference
     * is read here, at CLICK time, so a settings change applies to the very
     * next tap. Custom Tabs mode launches via androidx.browser when a
     * supporting browser is installed (decided by the
     * {@link OpenLinkPolicy}); every other case - including a missing
     * supporting browser - falls back to a raw ACTION_VIEW intent.
     * ActivityNotFoundException is swallowed here so every call site fails
     * gracefully instead of crashing.
     * <p>
     * The caller must pass an Activity (never the application context) so no
     * FLAG_ACTIVITY_NEW_TASK is needed and exit animations apply.
     *
     * @param activity launching activity, may be null (fails gracefully)
     * @param url      web url to open
     * @return true if an activity was started to handle the link
     */
    public boolean openLink(Activity activity, String url) {
        if (activity == null || url == null || url.isEmpty()) {
            return false;
        }
        Uri uri = Uri.parse(url);
        String customTabsPackageName = CustomTabsClient.getPackageName(activity, null);
        OpenLinkPolicy.Decision decision = OpenLinkPolicy.decide(
                mSettingsSharedPreferences.getOpenLinksMode(), customTabsPackageName);
        try {
            if (decision == OpenLinkPolicy.Decision.OPEN_CUSTOM_TAB) {
                try {
                    launchCustomTabs(activity, uri, customTabsPackageName);
                    return true;
                } catch (ActivityNotFoundException e) {
                    // the provider vanished between the availability check and the
                    // launch: fall through to the plain ACTION_VIEW path below
                }
            }
            activity.startActivity(new Intent(Intent.ACTION_VIEW, uri));
            return true;
        } catch (ActivityNotFoundException e) {
            // no browser installed to handle the link: fail gracefully
            return false;
        }
    }

    /**
     * Starts a Custom Tabs session with the browser that declared Custom Tabs
     * support. Theming follows the system day/night scheme and the app's own
     * daynight theme attributes (never a hardcoded toolbar color), so a dark-mode
     * user never gets a white toolbar flash.
     *
     * @param activity    launching activity
     * @param uri         link to open
     * @param packageName package of the Custom Tabs-capable browser, never null
     */
    private void launchCustomTabs(Activity activity, Uri uri, String packageName) {
        CustomTabsIntent.Builder builder = new CustomTabsIntent.Builder();
        // COLOR_SCHEME_SYSTEM (the 1.9.0 name for follow-the-system day/night)
        // so the custom tab never flashes a white toolbar in dark mode; the
        // params below add the app's own brand colors for both schemes
        builder.setColorScheme(CustomTabsIntent.COLOR_SCHEME_SYSTEM);
        // resolved from the daynight theme at click time (dynamic-color aware),
        // so the custom tab matches the app's action bar / status bar in both
        // modes; the Material R is referenced directly because this project
        // builds with android.nonTransitiveRClass=true (no theme attrs in the
        // module R)
        CustomTabColorSchemeParams colorSchemeParams = new CustomTabColorSchemeParams.Builder()
                .setToolbarColor(UiUtils.getColorFromAttribute(activity,
                        androidx.appcompat.R.attr.colorPrimary))
                .setNavigationBarColor(UiUtils.getColorFromAttribute(activity,
                        com.google.android.material.R.attr.colorPrimaryVariant))
                .build();
        builder.setColorSchemeParams(CustomTabsIntent.COLOR_SCHEME_LIGHT, colorSchemeParams);
        builder.setColorSchemeParams(CustomTabsIntent.COLOR_SCHEME_DARK, colorSchemeParams);
        CustomTabsIntent customTabsIntent = builder.build();
        // pin to the browser found by CustomTabsClient so the tap cannot resolve
        // to a non-supporting default browser instead
        customTabsIntent.intent.setPackage(packageName);
        customTabsIntent.launchUrl(activity, uri);
    }

    /**
     * Reroutes every {@link URLSpan} in the TextView's current text through
     * {@link #openLink(Activity, String)}, so links inside HTML text and
     * Linkified text honor the "Open links in" preference instead of firing a
     * raw ACTION_VIEW internally. Swapping in a {@link CustomTabsUrlSpan} (a
     * URLSpan subclass) keeps the platform link semantics - TalkBack still
     * announces and activates the text as a link.
     *
     * @param textView text view whose links should be rerouted
     */
    public void routeUrlSpans(TextView textView) {
        CharSequence text = textView.getText();
        Spannable spannable;
        if (text instanceof Spannable) {
            spannable = (Spannable) text;
        } else {
            // HtmlCompat.fromHtml returns an immutable Spanned: copy it into a
            // mutable buffer the TextView keeps, so the spans below can be swapped
            textView.setText(new SpannableStringBuilder(text), TextView.BufferType.SPANNABLE);
            spannable = (Spannable) textView.getText();
        }
        URLSpan[] urlSpans = spannable.getSpans(0, spannable.length(), URLSpan.class);
        for (URLSpan urlSpan : urlSpans) {
            int start = spannable.getSpanStart(urlSpan);
            int end = spannable.getSpanEnd(urlSpan);
            int flags = spannable.getSpanFlags(urlSpan);
            spannable.removeSpan(urlSpan);
            spannable.setSpan(new CustomTabsUrlSpan(urlSpan.getURL(), this), start, end, flags);
        }
    }
}
