package m.co.rh.id.a_jarwis.app.ui.page.common;

import android.net.Uri;

import androidx.annotation.NonNull;

import java.util.List;

/**
 * Contract for routes that can receive the images shared into the app
 * (issue #25). MainActivity stashes the uris extracted from an
 * ACTION_SEND / ACTION_SEND_MULTIPLE intent in {@link
 * m.co.rh.id.a_jarwis.app.provider.component.ShareIntake} and delivers them to the
 * CURRENT route exactly when that route's StatefulView implements this
 * interface (delivered through the navigator's route-changed listener plus
 * a last-chance attempt in onResume), so a share received while the user
 * is deep inside another page is deferred until the home page becomes the
 * current route again.
 */
public interface ShareIntentHandler {

    /**
     * Deliver the images shared into the app. The uris are already
     * deduplicated, scheme-filtered, mime-checked and capped by
     * {@link m.co.rh.id.a_jarwis.app.provider.component.ShareIntake}, the receiver
     * must copy them into its own storage before use (the sender's read
     * grant is only valid for the current process lifetime).
     *
     * @param uris the non-empty list of shared image uris
     */
    void onSharedImages(@NonNull List<Uri> uris);
}
