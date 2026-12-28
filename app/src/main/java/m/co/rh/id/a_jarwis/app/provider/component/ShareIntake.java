package m.co.rh.id.a_jarwis.app.provider.component;

import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.webkit.MimeTypeMap;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;

import m.co.rh.id.aprovider.Provider;

/**
 * App-scoped intake of the images shared into the app (issue #25): the
 * static half inspects an ACTION_SEND / ACTION_SEND_MULTIPLE intent and
 * extracts the shared image uris, the instance half holds the stashed uris
 * of the CURRENT share until they are delivered plus the persisted
 * delivered-marker of the LAST share. MainActivity stashes the extraction
 * result on create/newIntent (replacing the activity intent with a plain
 * one afterwards so a later in-memory recreation never re-delivers) and
 * delivers the stash to the current route when it implements
 * {@link m.co.rh.id.a_jarwis.app.ui.page.common.ShareIntentHandler}.
 * <p>
 * The stash is deliberately kept in memory only: after a process death the
 * system relaunches the activity with the ORIGINAL share intent (the
 * task's ActivityRecord intent survives both setIntent and process death),
 * so onCreate re-extracts and re-stashes it, which keeps the delivery of a
 * share that died BEFORE its delivery working without any persisted uris.
 * Distinguishing that case from a share that was ALREADY delivered (the
 * chooser route was pushed and restores itself from the saved snapshot)
 * needs one bit of persisted state: the delivered-marker (see
 * {@link #isDelivered()}), set by HomeWorkflow right before the chooser
 * route is pushed and cleared when the chooser completes or a new share
 * arrives. All instance methods run on the main thread only (activity
 * lifecycle and navigator callbacks), no locking is needed.
 */
public class ShareIntake {

    /**
     * Name of this component's tiny SharedPreferences file, follows the
     * SettingsSharedPreferences naming style (class name as file name)
     */
    private static final String SHARED_PREFERENCES_NAME = "ShareIntake";

    /**
     * Key of the delivered-marker: true while the LAST stashed share was
     * delivered and its chooser route was pushed (see {@link #isDelivered()})
     */
    private static final String KEY_SHARE_DELIVERED =
            SHARED_PREFERENCES_NAME + ".shareDelivered";

    /**
     * Upper bound of accepted images per share, a longer share is truncated
     * (the editors are interactive and never meant for bulk imports)
     */
    private static final int MAX_SHARE_IMAGES = 20;

    private final ExecutorService mExecutorService;
    private final SharedPreferences mSharedPreferences;

    /**
     * The extracted uris of the current share awaiting delivery, null when
     * nothing is pending (one-shot: nulled on consumePending)
     */
    private List<Uri> mPendingUris;

    /**
     * The executor backs the marker's disk writes (SettingsSharedPreferences
     * idiom: commit off the main thread), the prefs file persists the
     * delivered-marker across process deaths
     */
    public ShareIntake(Provider provider) {
        mExecutorService = provider.get(ExecutorService.class);
        mSharedPreferences = provider.getContext().getSharedPreferences(
                SHARED_PREFERENCES_NAME, Context.MODE_PRIVATE);
    }

    /**
     * @param intent the intent to inspect, null is treated as not-a-share
     * @return true when the intent is a send share carrying image uris
     * (EXTRA_STREAM or an image ClipData) either as a single
     * ACTION_SEND or a multiple ACTION_SEND_MULTIPLE
     */
    public static boolean isShareIntent(Intent intent) {
        if (intent == null) {
            return false;
        }
        String action = intent.getAction();
        boolean isSendAction = Intent.ACTION_SEND.equals(action)
                || Intent.ACTION_SEND_MULTIPLE.equals(action);
        if (!isSendAction) {
            return false;
        }
        if (intent.hasExtra(Intent.EXTRA_STREAM)) {
            return true;
        }
        // some senders only put the uris on the clip, a clip item without a
        // uri (text/intent only) never counts as an image share
        ClipData clipData = intent.getClipData();
        if (clipData != null) {
            for (int i = 0; i < clipData.getItemCount(); i++) {
                if (clipData.getItemAt(i).getUri() != null) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Extract the shared image uris of the given send intent. ACTION_SEND
     * contributes the single EXTRA_STREAM uri (EXTRA_TEXT is ignored), a
     * malformed or missing extra falls back to the clip items; ACTION_SEND_MULTIPLE
     * contributes the EXTRA_STREAM uri list (some senders deliver a
     * non-standard list class, the typed read handles the standard
     * ArrayList and a foreign class degrades to null safely), also falling
     * back to the clip items. The result is deduplicated, restricted to the
     * content:// and file:// schemes, mime-checked to image/* (a plain
     * file:// uri has no provider mime, its extension is used) and capped
     * at {@link #MAX_SHARE_IMAGES}.
     *
     * @param intent          the share intent
     * @param contentResolver resolver used for the per-uri mime check
     * @return the accepted uris, empty when nothing usable was shared
     */
    public static List<Uri> extract(Intent intent, ContentResolver contentResolver) {
        Set<Uri> uniqueUris = new LinkedHashSet<>();
        String action = intent.getAction();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri stream = readStreamExtra(intent);
            if (stream != null) {
                uniqueUris.add(stream);
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> streams = readStreamListExtra(intent);
            if (streams != null) {
                uniqueUris.addAll(streams);
            }
        }
        if (uniqueUris.isEmpty()) {
            // clip fallback for the senders that only put the uris on the clip
            ClipData clipData = intent.getClipData();
            if (clipData != null) {
                for (int i = 0; i < clipData.getItemCount(); i++) {
                    Uri uri = clipData.getItemAt(i).getUri();
                    if (uri != null) {
                        uniqueUris.add(uri);
                    }
                }
            }
        }
        List<Uri> uris = new ArrayList<>();
        for (Uri uri : uniqueUris) {
            if (uris.size() >= MAX_SHARE_IMAGES) {
                break;
            }
            if (!isImageUri(uri, contentResolver)) {
                continue;
            }
            uris.add(uri);
        }
        return uris;
    }

    /**
     * Read the single EXTRA_STREAM uri, the version-typed getter on API 33+
     * and the (deprecated) raw getter below it
     */
    private static Uri readStreamExtra(Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
        }
        return getStreamExtraLegacy(intent);
    }

    @SuppressWarnings("deprecation")
    private static Uri getStreamExtraLegacy(Intent intent) {
        return intent.getParcelableExtra(Intent.EXTRA_STREAM);
    }

    /**
     * Read the EXTRA_STREAM uri list, the version-typed getter on API 33+
     * and the (deprecated) raw getter below it; a non-list extra degrades
     * to null (Bundle logs the cast warning and returns null)
     */
    private static ArrayList<Uri> readStreamListExtra(Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class);
        }
        return getStreamListExtraLegacy(intent);
    }

    @SuppressWarnings("deprecation")
    private static ArrayList<Uri> getStreamListExtraLegacy(Intent intent) {
        return intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
    }

    /**
     * @return true when the uri targets a locally readable location
     * (content:// or file://, e.g. a mailto: or http:// uri never decodes
     * into an image) and resolves to an image mime (per the sending
     * provider, the file scheme falls back to its file extension)
     */
    private static boolean isImageUri(Uri uri, ContentResolver contentResolver) {
        String scheme = uri.getScheme();
        boolean isContent = "content".equals(scheme);
        boolean isFile = "file".equals(scheme);
        if (!isContent && !isFile) {
            return false;
        }
        String mime;
        try {
            mime = contentResolver.getType(uri);
        } catch (Exception | OutOfMemoryError e) {
            // a resolver failure means the uri is not usable for us, skip it
            return false;
        }
        if (mime == null && isFile) {
            // the plain file scheme cannot resolve through a provider, fall
            // back to the file extension
            String extension = MimeTypeMap.getFileExtensionFromUrl(uri.toString());
            if (extension != null) {
                mime = MimeTypeMap.getSingleton()
                        .getMimeTypeFromExtension(extension.toLowerCase(Locale.US));
            }
        }
        return mime != null && mime.startsWith("image/");
    }

    /**
     * Stash the extracted uris as the pending share, replacing any not yet
     * delivered older stash (the newest share wins). An empty list is
     * ignored so a failed extraction never triggers a delivery.
     *
     * @param uris the extracted uris, main thread only
     */
    public void stash(List<Uri> uris) {
        if (uris == null || uris.isEmpty()) {
            return;
        }
        mPendingUris = uris;
    }

    /**
     * @return true when a stashed share awaits delivery, main thread only
     */
    public boolean hasPending() {
        return mPendingUris != null && !mPendingUris.isEmpty();
    }

    /**
     * Consume the pending stash, one-shot: the next delivery attempt finds
     * nothing anymore so a share can never be delivered twice (main thread
     * only).
     *
     * @return the stashed uris or null when nothing is pending
     */
    public List<Uri> consumePending() {
        List<Uri> pendingUris = mPendingUris;
        mPendingUris = null;
        return pendingUris;
    }

    /**
     * Persisted "this share was delivered" marker: true while the chooser
     * route of the LAST stashed share was pushed (HomeWorkflow sets it
     * right before the push, clears it when the chooser completes). It
     * survives process death and lets MainActivity's recreate path tell
     * the two share intents apart: a relaunch carrying the ORIGINAL share
     * intent while the marker is set means the share was already delivered
     * (the chooser restores itself from the saved snapshot with its own
     * route args) and the incoming share must be dropped, while the same
     * intent with the marker unset means the process died BEFORE the
     * delivery and the share must be re-stashed (the pre-delivery death
     * recovery). A stale marker (chooser never restored, process died
     * again, etc.) can never block a future share: every genuinely NEW
     * share clears the marker before stashing (see MainActivity).
     *
     * @return true when the last stashed share was delivered, main thread
     * only (the first read loads the small prefs file like the settings
     * prefs read in onCreate)
     */
    public boolean isDelivered() {
        return mSharedPreferences.getBoolean(KEY_SHARE_DELIVERED, false);
    }

    /**
     * Set the delivered-marker, called by HomeWorkflow right before the
     * share target chooser route is pushed (main thread only)
     */
    public void markDelivered() {
        writeShareDelivered(true);
    }

    /**
     * Clear the delivered-marker, called when the chooser completes (any
     * pop of the chooser route: picked or canceled) and when a genuinely
     * NEW share arrives (main thread only)
     */
    public void clearDelivered() {
        writeShareDelivered(false);
    }

    /**
     * Persist the marker, mirroring the SettingsSharedPreferences write
     * idiom (commit on the app executor so the main thread never blocks on
     * the disk write). The in-memory prefs map is updated synchronously so
     * every later read in this process observes the new value immediately;
     * the commit races a SIGKILL like any other persisted write, and a
     * marker lost in that microscopic window only degrades to the
     * duplicate-chooser defect this marker exists to prevent, never to a
     * crash or a lost share.
     */
    private void writeShareDelivered(boolean delivered) {
        mExecutorService.execute(() ->
                mSharedPreferences.edit().putBoolean(KEY_SHARE_DELIVERED, delivered)
                        .commit());
    }
}
