package com.jasongzy.mirecorderenhancer;

import android.app.Dialog;
import android.content.Context;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

final class MiuixDialog {
    private final Object builder;
    private final Object params;
    private final Method create;

    MiuixDialog(Context context, int theme) throws ReflectiveOperationException {
        ClassLoader loader = context.getClassLoader();
        Class<?> paramsType = loader.loadClass("miuix.appcompat.app.AlertController$AlertParams");
        for (String name : new String[]{"miuix.appcompat.app.k", "miuix.appcompat.app.p$a"}) {
            Class<?> type;
            try {
                type = loader.loadClass(name);
            } catch (ClassNotFoundException ignored) {
                continue;
            }
            for (Field field : type.getDeclaredFields()) {
                if (field.getType() != paramsType) continue;
                Method method = type.getMethod("a");
                if (!Dialog.class.isAssignableFrom(method.getReturnType())) continue;
                builder = type.getConstructor(Context.class, int.class).newInstance(context, theme);
                field.setAccessible(true);
                params = field.get(builder);
                create = method;
                return;
            }
        }
        throw new ClassNotFoundException("MIUIX alert dialog builder");
    }

    void set(String name, Object value) throws ReflectiveOperationException {
        Field field = params.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(params, value);
    }

    Dialog show() throws ReflectiveOperationException {
        Dialog dialog = (Dialog) create.invoke(builder);
        dialog.show();
        return dialog;
    }
}
