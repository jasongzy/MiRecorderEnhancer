package com.jasongzy.mirecorderenhancer;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.Resources;
import android.util.Log;
import android.util.TypedValue;

import java.lang.reflect.Field;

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
            Class<?> type = activity.getClassLoader().loadClass(RecorderSymbols.MIUIX_DIALOG_BUILDER_CLASS);
            Object builder = type.getConstructor(Context.class, int.class).newInstance(activity, theme);
            // Both recorder versions keep these MIUIX parameters while their builder setters differ.
            Object params = type.getField("a").get(builder);
            set(params, "mTitle", title);
            set(params, "mMessage", message);
            set(params, "mNegativeButtonText", cancel);
            set(params, "mPositiveButtonText", delete);
            set(params, "mPositiveButtonListener", confirm);
            ((Dialog) type.getMethod("a").invoke(builder)).show();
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

    private static void set(Object params, String name, Object value) throws ReflectiveOperationException {
        Field field = params.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(params, value);
    }
}
