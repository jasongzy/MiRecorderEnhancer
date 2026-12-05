package com.jasongzy.mirecorderenhancer;

import android.annotation.SuppressLint;
import android.app.Application;
import android.content.pm.ApplicationInfo;
import android.net.Uri;
import android.util.Log;
import android.view.Menu;
import android.view.View;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

@SuppressLint("PrivateApi")
final class RecorderHook {
    private static final String TAG = "MiRecorderEnhancer";

    private final XposedModule module;
    private final ClassLoader classLoader;
    private final ApplicationInfo hostInfo;

    RecorderHook(XposedModule module, ClassLoader classLoader, ApplicationInfo hostInfo) {
        this.module = module;
        this.classLoader = classLoader;
        this.hostInfo = hostInfo;
    }

    void install() {
        boolean canFilter = installSafely("Record query hook", this::installQueryHook);
        if (RecorderSymbols.PACKAGE.equals(Application.getProcessName())) {
            if (canFilter) {
                installSafely("Filter end view", this::installEndView);
                if (!installSafely("Filter action menu", this::installActionMenu)) {
                    installSafely("Filter options menu", this::installOptionsMenu);
                }
            }
            installSafely("Transcription hook", () -> new TranscriptionHook(module, classLoader).install(hostInfo));
        }
        installSafely("Transcription cancellation", () -> TranscriptionCancellation.install(module, classLoader));
    }

    private void installQueryHook() throws ReflectiveOperationException {
        Class<?> provider = Class.forName(RecorderSymbols.PROVIDER_CLASS, false, classLoader);
        Method query = provider.getDeclaredMethod(
                "query", Uri.class, String[].class, String.class, String[].class, String.class);
        module.hook(query).intercept(chain -> {
            Object[] args = null;
            FilterState state = FilterController.get();
            if (!state.isEmpty()) {
                Uri uri = (Uri) chain.getArg(0);
                String[] projection = (String[]) chain.getArg(1);
                String sortOrder = (String) chain.getArg(4);
                String path = uri.getPathSegments().isEmpty() ? "" : uri.getPathSegments().get(0);
                if (QueryFilter.isRecordListQuery(uri.getAuthority(), path, projection == null, sortOrder)) {
                    args = new Object[] {
                        uri,
                        projection,
                        QueryFilter.appendPredicate((String) chain.getArg(2), state.predicate(path)),
                        chain.getArg(3),
                        sortOrder
                    };
                }
            }
            return args == null ? chain.proceed() : chain.proceed(args);
        });
    }

    private void installActionMenu() throws ReflectiveOperationException {
        Class<?> delegate = Class.forName("miuix.appcompat.app.c", false, classLoader);
        Class<?> menuClass = Class.forName(RecorderSymbols.MIUIX_MENU_BUILDER_CLASS, false, classLoader);
        Field actionBar = delegate.getField("b");
        if (!View.class.isAssignableFrom(actionBar.getType())) throw new NoSuchFieldException("Action bar view");
        module.hook(delegate.getDeclaredMethod("B", menuClass)).intercept(chain -> {
            try {
                FilterUi.addFilterAction((View) actionBar.get(chain.getThisObject()),
                        module.getModuleApplicationInfo(), (Menu) chain.getArg(0));
            } catch (Exception exception) {
                module.log(Log.ERROR, TAG, "Failed to add filter menu action", exception);
            }
            return chain.proceed();
        });
    }

    private void installEndView() throws ReflectiveOperationException {
        Class<?> actionBarClass = Class.forName(RecorderSymbols.ACTION_BAR_CLASS, false, classLoader);
        Method setEndView = actionBarClass.getDeclaredMethod("setEndView", View.class);
        module.hook(setEndView).intercept(chain -> {
            View endView = (View) chain.getArg(0);
            View wrapped = endView;
            try {
                wrapped = FilterUi.wrapEndView(
                        (View) chain.getThisObject(), module.getModuleApplicationInfo(), endView);
            } catch (Exception throwable) {
                module.log(Log.ERROR, TAG, "Failed to install filter UI", throwable);
            }
            return wrapped == endView ? chain.proceed() : chain.proceed(new Object[] {wrapped});
        });
    }

    private void installOptionsMenu() throws ReflectiveOperationException {
        Class<?> fragment = Class.forName(RecorderSymbols.PACKAGE + ".fragment.ContentFragment", false, classLoader);
        Method activity = fragment.getMethod("getActivity");
        module.hook(fragment.getDeclaredMethod("onPrepareOptionsMenu", Menu.class)).intercept(chain -> {
            Object result = chain.proceed();
            try {
                android.app.Activity host = (android.app.Activity) activity.invoke(chain.getThisObject());
                if (host != null) {
                    View root = host.getWindow().getDecorView();
                    FilterUi.addFilterAction(root, module.getModuleApplicationInfo(), (Menu) chain.getArg(0));
                }
            } catch (Exception exception) {
                module.log(Log.WARN, TAG, "Unable to add filter to options menu", exception);
            }
            return result;
        });
    }

    private boolean installSafely(String name, HookInstaller installer) {
        try {
            installer.install();
            module.log(Log.INFO, TAG, name + " installed");
            return true;
        } catch (ClassNotFoundException | NoSuchMethodException | NoSuchFieldException missing) {
            module.log(Log.INFO, TAG, name + " unavailable: " + missing);
        } catch (Throwable throwable) {
            module.log(Log.ERROR, TAG, "Failed to install " + name, throwable);
        }
        return false;
    }

    @FunctionalInterface
    private interface HookInstaller {
        void install() throws ReflectiveOperationException;
    }
}
