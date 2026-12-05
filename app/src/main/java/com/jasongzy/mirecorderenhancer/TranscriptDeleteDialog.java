package com.jasongzy.mirecorderenhancer;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.Resources;
import android.util.Log;
import android.util.TypedValue;

final class TranscriptDeleteDialog {
    private TranscriptDeleteDialog() {}

    @SuppressLint("DiscouragedApi")
    static void show(Activity activity, Resources resources, int count, Runnable onDelete) {
        String title = resources.getString(R.string.delete_text);
        String message = resources.getQuantityString(R.plurals.confirm_delete_transcripts, count, count);
        String delete = resources.getString(R.string.delete_action);
        String cancel = resources.getString(R.string.cancel);
        DialogInterface.OnClickListener confirm = (dialog, which) -> onDelete.run();
        try {
            int theme = activity.getResources().getIdentifier(
                    "AlertDialog.Theme.DayNight.Danger", "style", RecorderSymbols.PACKAGE);
            if (theme == 0) {
                throw new Resources.NotFoundException("Missing recorder danger dialog theme");
            }
            MiuixDialog dialog = new MiuixDialog(activity, theme);
            dialog.set("mTitle", title);
            dialog.set("mMessage", message);
            dialog.set("mNegativeButtonText", cancel);
            dialog.set("mPositiveButtonText", delete);
            dialog.set("mPositiveButtonListener", confirm);
            dialog.show();
        } catch (ReflectiveOperationException | RuntimeException exception) {
            Log.w("MiRecorderEnhancer", "Recorder deletion dialog unavailable", exception);
            AlertDialog fallback = new AlertDialog.Builder(activity).setTitle(title).setMessage(message)
                    .setNegativeButton(cancel, null).setPositiveButton(delete, confirm).show();
            TypedValue color = new TypedValue();
            Context context = fallback.getContext();
            if (context.getTheme().resolveAttribute(android.R.attr.colorError, color, true)) {
                fallback.getButton(DialogInterface.BUTTON_POSITIVE).setTextColor(
                        color.resourceId == 0 ? color.data : context.getColor(color.resourceId));
            }
        }
    }
}
