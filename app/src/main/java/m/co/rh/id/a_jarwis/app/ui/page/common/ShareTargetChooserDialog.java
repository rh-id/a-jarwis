package m.co.rh.id.a_jarwis.app.ui.page.common;

import android.app.Activity;
import android.app.Dialog;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.AppCompatImageView;
import androidx.appcompat.widget.AppCompatTextView;

import java.io.Serializable;
import java.util.List;

import m.co.rh.id.a_jarwis.R;
import m.co.rh.id.a_jarwis.app.ui.page.nav.param.ShareTarget;
import m.co.rh.id.a_jarwis.app.ui.page.nav.param.UriList;
import m.co.rh.id.anavigator.NavRoute;
import m.co.rh.id.anavigator.StatefulViewDialog;
import m.co.rh.id.anavigator.annotation.NavInject;

/**
 * Routed dialog to choose the target tool of the images shared into the
 * app (issue #25), pushed by HomeWorkflow after the shared images are
 * copied into private temp files. The dialog args carry the
 * {@link UriList} (only its size is needed), the applicable tools are
 * listed from it: a single image can go to every editor, multiple images
 * only to the multi-image editors (the QR scanner is never listed, it
 * scans the live camera). Every row shows the tool icon next to its
 * title, the icon being the SAME drawable the tool's home tile uses (see
 * {@link ShareTarget}). Pops with the picked
 * {@link ShareTarget} as the dialog result, or null when cancelled.
 * Follows the {@link ModelDownloadDialog} structure so the choice survives
 * a process death while the chooser is open (the route is restored and the
 * dialog re-created, the workflow recovers the uris from the route args).
 */
public class ShareTargetChooserDialog extends StatefulViewDialog<Activity> {

    @NavInject
    private transient NavRoute mNavRoute;

    private ShareTarget mSelectedTarget;

    private transient AlertDialog mAlertDialog;

    @Override
    protected Dialog createDialog(Activity activity) {
        int imageCount = parseImageCount();
        List<ShareTarget> targets = ShareTarget.applicableTargets(imageCount);
        mAlertDialog = new AlertDialog.Builder(activity)
                .setTitle(activity.getString(R.string.title_share_target_chooser, imageCount))
                // a custom adapter instead of the plain setItems so every
                // row can show the tool icon next to its title (the icon is
                // tinted inside item_share_target like its home tile); the
                // adapter is created fresh in createDialog, which also runs
                // again after a process death restore
                .setAdapter(new ArrayAdapter<ShareTarget>(activity,
                        R.layout.item_share_target, targets) {
                    @NonNull
                    @Override
                    public View getView(int position,
                            @Nullable View convertView, @NonNull ViewGroup parent) {
                        View rowView = convertView;
                        if (rowView == null) {
                            rowView = LayoutInflater.from(parent.getContext())
                                    .inflate(R.layout.item_share_target, parent, false);
                        }
                        // the index through the captured list instead of
                        // getItem (the list is built from enum values and
                        // never null)
                        ShareTarget target = targets.get(position);
                        AppCompatImageView iconTarget =
                                rowView.findViewById(R.id.icon_target);
                        AppCompatTextView textTitle =
                                rowView.findViewById(R.id.text_title);
                        iconTarget.setImageResource(target.getIconRes());
                        textTitle.setText(target.getTitleRes());
                        return rowView;
                    }
                }, (dialog, which) -> {
                    mSelectedTarget = targets.get(which);
                    // triggers navigator pop with the dialog result
                    mAlertDialog.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        return mAlertDialog;
    }

    /**
     * Number of shared images offered by the route args, 0 when the args
     * are missing or malformed (the caller always pushes a valid list, the
     * dialog still shows with the full tool list instead of crashing)
     */
    private int parseImageCount() {
        if (mNavRoute != null) {
            Serializable args = mNavRoute.getRouteArgs();
            if (args instanceof UriList) {
                List<String> uris = ((UriList) args).getUris();
                if (uris != null) {
                    return uris.size();
                }
            }
        }
        return 0;
    }

    @Override
    public void dispose(Activity activity) {
        super.dispose(activity);
        mAlertDialog = null;
    }

    @Override
    protected Serializable getDialogResult() {
        return mSelectedTarget;
    }
}
