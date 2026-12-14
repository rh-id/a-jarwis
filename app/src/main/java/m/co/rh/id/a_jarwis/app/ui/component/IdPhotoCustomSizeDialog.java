package m.co.rh.id.a_jarwis.app.ui.component;

import android.app.Activity;
import android.text.TextUtils;
import android.view.View;
import android.widget.EditText;

import androidx.appcompat.app.AlertDialog;

import com.google.android.material.textfield.TextInputEditText;

import m.co.rh.id.a_jarwis.R;

/**
 * Custom ID photo size dialog (the BackgroundColorDialog pattern): two
 * numeric millimetre inputs with labels, the OK button clamps the values
 * to the supported 20..80 mm range and delivers the pair through the
 * listener, a dismissal without OK notifies the cancel so the caller can
 * revert the chip selection it opened the dialog from. The dialog is
 * non-persistent state (created per show, dismissed on pick/cancel), the
 * owning page disposes it in its own dispose so a page torn down under an
 * open dialog never leaks the window.
 */
public class IdPhotoCustomSizeDialog {

    /**
     * Supported mm range of a custom size, clamped on OK
     */
    public static final int MIN_SIZE_MM = 20;
    public static final int MAX_SIZE_MM = 80;

    /**
     * Pick callback of the dialog: the clamped mm pair on the OK button, or
     * the cancel notification when the dialog was dismissed without a pick
     */
    public interface OnCustomSizePickedListener {
        void onCustomSizePicked(int widthMm, int heightMm);

        void onPickCancelled();
    }

    private final Activity mActivity;
    private AlertDialog mDialog;
    private TextInputEditText mWidthInput;
    private TextInputEditText mHeightInput;
    /**
     * true once the OK button delivered the pick, so the dismiss listener
     * can tell a real cancel from the dismiss that follows the pick
     */
    private boolean mResultDelivered;

    public IdPhotoCustomSizeDialog(Activity activity) {
        mActivity = activity;
    }

    /**
     * Busy-guard hook of the owning page (the EditorProgressDialog
     * convention): true while the dialog is showing
     */
    public boolean isShowing() {
        return mDialog != null && mDialog.isShowing();
    }

    /**
     * Show (or rebuild) the dialog, prefilled from the given current sizes
     * (0 or negative inputs start empty)
     */
    public void show(int currentWidthMm, int currentHeightMm,
                     OnCustomSizePickedListener listener) {
        dispose();
        mResultDelivered = false;
        View contentView = mActivity.getLayoutInflater()
                .inflate(R.layout.dialog_id_photo_custom_size, null);
        mWidthInput = contentView.findViewById(R.id.edit_id_photo_width);
        mHeightInput = contentView.findViewById(R.id.edit_id_photo_height);
        if (currentWidthMm > 0) {
            mWidthInput.setText(String.valueOf(currentWidthMm));
        }
        if (currentHeightMm > 0) {
            mHeightInput.setText(String.valueOf(currentHeightMm));
        }
        mDialog = new AlertDialog.Builder(mActivity)
                .setTitle(R.string.id_photo_size)
                .setView(contentView)
                .setPositiveButton(android.R.string.ok,
                        (dialog, which) -> {
                            mResultDelivered = true;
                            listener.onCustomSizePicked(
                                    readClamped(mWidthInput),
                                    readClamped(mHeightInput));
                        })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        mDialog.setOnDismissListener(dialog -> {
            if (!mResultDelivered) {
                // a cancelled (or dismissed) pick must let the caller
                // revert to the state before the dialog opened
                listener.onPickCancelled();
            }
        });
        mDialog.show();
    }

    /**
     * Dismiss a showing dialog and null the views, called by the owning
     * page on dispose and before every show
     */
    public void dispose() {
        if (mDialog != null) {
            if (mDialog.isShowing()) {
                mDialog.dismiss();
            }
            mDialog = null;
        }
        mWidthInput = null;
        mHeightInput = null;
    }

    /**
     * @return the clamped mm value of the given input, the supported range
     * minimum when the input is empty or unparsable
     */
    private static int readClamped(EditText input) {
        CharSequence text = input == null ? null : input.getText();
        if (TextUtils.isEmpty(text)) {
            return MIN_SIZE_MM;
        }
        try {
            int value = Integer.parseInt(text.toString().trim());
            return Math.max(MIN_SIZE_MM, Math.min(MAX_SIZE_MM, value));
        } catch (NumberFormatException e) {
            return MIN_SIZE_MM;
        }
    }
}
