package m.co.rh.id.a_jarwis.settings.provider.component;

import android.app.Activity;
import android.text.style.URLSpan;
import android.view.View;

import m.co.rh.id.a_jarwis.base.util.UiUtils;

/**
 * A {@link URLSpan} that routes taps through {@link LinkOpener#openLink(Activity, String)}
 * so links inside HTML text and Linkified text honor the "Open links in"
 * preference instead of firing a raw ACTION_VIEW.
 * <p>
 * Subclassing URLSpan (rather than swapping in a generic ClickableSpan) keeps the
 * platform link semantics: TalkBack still announces the text as a link and
 * activates it with the standard double-tap.
 */
public class CustomTabsUrlSpan extends URLSpan {

    private final LinkOpener mLinkOpener;

    public CustomTabsUrlSpan(String url, LinkOpener linkOpener) {
        super(url);
        mLinkOpener = linkOpener;
    }

    @Override
    public void onClick(View widget) {
        Activity activity = UiUtils.getActivity(widget);
        if (activity != null) {
            // the preference is read inside openLink at CLICK time, never when
            // the span was attached, so a settings change applies immediately
            mLinkOpener.openLink(activity, getURL());
        } else {
            // no activity behind the view (defensive): keep the platform behavior
            super.onClick(widget);
        }
    }
}
