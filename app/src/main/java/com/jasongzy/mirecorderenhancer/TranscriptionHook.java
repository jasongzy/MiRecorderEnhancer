package com.jasongzy.mirecorderenhancer;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.ActionMode;
import android.view.ContextMenu;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.Toast;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

import io.github.libxposed.api.XposedModule;

@SuppressLint("DiscouragedApi")
final class TranscriptionHook {
    private static final String TAG = "MiRecorderEnhancer";
    private static final int TRANSCRIBE_ITEM_ID = 0x6d720001;
    private static final int DELETE_TEXT_ID = 0x6d720002;
    private static final Uri SENTENCES = Uri.parse("content://records/recognition_sentence");
    private static final int HASH_BATCH_SIZE = 900;
    static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "MiRecorderEnhancer-Transcription");
        thread.setDaemon(true);
        return thread;
    });

    private final XposedModule module;
    private final ClassLoader classLoader;
    private Set<String> transcriptHashes = Set.of();
    private Object activeCallback;
    private MenuItem transcribeItem;
    private MenuItem deleteTextItem;
    private boolean observing;
    private boolean refreshPending;
    private AsrBinding asr;
    private RecorderDatabase database;
    private boolean matchStarted;
    private boolean batchDeleteAvailable;
    private Field recordAdapterField;
    private Field callbackFragmentField;
    private Field contextMenuPositionField;
    private Method recordAtPositionMethod;
    private Method selectedRecordsMethod;

    TranscriptionHook(XposedModule module, ClassLoader classLoader) {
        this.module = module;
        this.classLoader = classLoader;
    }

    void install(ApplicationInfo host) throws ReflectiveOperationException {
        Class<?> activity = matchedClass(AsrMatcher.ACTIVITY);
        module.hook(activity.getDeclaredMethod("onCreate", Bundle.class)).intercept(chain -> {
            if (!matchStarted) {
                Context app = ((Activity) chain.getThisObject()).getApplicationContext();
                matchStarted = true;
                EXECUTOR.execute(() -> {
                    try {
                        Map<String, String> symbols = HostMatchCache.load(app, host, module.getModuleApplicationInfo());
                        RecorderDatabase db = RecorderDatabase.inspect(app, symbols);
                        TranscriptionCancellation.prepare(app, symbols, db);
                        if (!hasStatusColumn(app)) return;
                        app.getMainExecutor().execute(() -> {
                            database = db;
                            installPart("matched menus", () -> installMenus(app, symbols));
                        });
                    } catch (IOException | RuntimeException | LinkageError error) {
                        module.log(Log.WARN, TAG, "Unable to match transcription actions", error);
                        app.getMainExecutor().execute(() -> matchStarted = false);
                    }
                });
            }
            return chain.proceed();
        });
    }

    private static boolean hasStatusColumn(Context app) {
        try (Cursor status = app.getContentResolver().query(SENTENCES, new String[] {"sha1"}, "0", null, null)) {
            return status != null && status.getColumnIndex("sha1") >= 0;
        }
    }

    private Class<?> matchedClass(String descriptor) throws ClassNotFoundException {
        return classLoader.loadClass(descriptor.substring(1, descriptor.length() - 1).replace('/', '.'));
    }

    private void installMenus(Context app, Map<String, String> symbols) throws ReflectiveOperationException {
        if (!symbols.containsKey("fragment")) return;
        if (symbols.containsKey("asr.enqueue")) {
            installPart("transcription service", () -> {
                for (String label : List.of("text_btn_recognize", "recognize_retry_dialog_title",
                        "recognition_error_engine", "recognition_language_dialog_title", "recognition_language_dialog_cancel")) {
                    resourceId(app, label, "string");
                }
                asr = AsrBinding.bind(symbols, classLoader);
            });
        }
        Class<?> recordsFragment = matchedClass(symbols.get("fragment"));
        recordAdapterField = findField(recordsFragment, symbols.get("adapterField"));
        if (database != null) installPart("transcript status", () -> observeTranscripts(app));
        if (asr == null && !observing) return;
        if (symbols.containsKey("recordAt")) installPart("single transcription action", () -> {
            recordAtPositionMethod = recordAdapterField.getType().getMethod(
                    symbols.get("recordAt"), int.class);
            contextMenuPositionField = findField(matchedClass(symbols.get("contextInfo")), symbols.get("positionField"));
            hookContextMenu(recordsFragment);
        });
        if (symbols.containsKey("selectedRecords")) installPart("batch transcription action", () -> {
            selectedRecordsMethod = recordAdapterField.getType().getMethod(symbols.get("selectedRecords"));
            Class<?> actionModeCallback = matchedClass(symbols.get("callback"));
            callbackFragmentField = findField(actionModeCallback, symbols.get("callbackFragment"));
            hookActionMode(actionModeCallback, symbols.get("updateSelection"));
        });
    }

    private void installPart(String name, HookInstaller installer) {
        try {
            installer.install();
        } catch (ReflectiveOperationException | RuntimeException exception) {
            module.log(Log.ERROR, TAG, "Failed to install " + name, exception);
        }
    }

    private void hookContextMenu(Class<?> recordsFragment) throws NoSuchMethodException {
        Method selectItem = recordsFragment.getDeclaredMethod("onContextItemSelected", MenuItem.class);
        Method createMenu = recordsFragment.getDeclaredMethod(
                "onCreateContextMenu", ContextMenu.class, View.class, ContextMenu.ContextMenuInfo.class);
        module.hook(createMenu).intercept(chain -> {
            Object result = chain.proceed();
            try {
                addContextMenuItem((ContextMenu) chain.getArg(0), (View) chain.getArg(1),
                        chain.getThisObject(), (ContextMenu.ContextMenuInfo) chain.getArg(2));
            } catch (Throwable throwable) {
                module.log(Log.ERROR, TAG, "Failed to add single transcription action", throwable);
            }
            return result;
        });

        module.hook(selectItem).intercept(chain -> {
            MenuItem item = (MenuItem) chain.getArg(0);
            if (item.getItemId() != TRANSCRIBE_ITEM_ID && item.getItemId() != DELETE_TEXT_ID) {
                return chain.proceed();
            }
            try {
                Object fragment = chain.getThisObject();
                Object record = getContextRecord(fragment, item.getMenuInfo());
                handleAction(getActivity(fragment), List.of(record), item.getItemId());
            } catch (Throwable throwable) {
                module.log(Log.ERROR, TAG, "Failed to start single transcription", unwrap(throwable));
            }
            return true;
        });
    }

    private void hookActionMode(Class<?> callbackClass, String updateSelection) throws NoSuchMethodException {
        Method createMode = callbackClass.getDeclaredMethod("onCreateActionMode", ActionMode.class, Menu.class);
        batchDeleteAvailable = observing && updateSelection != null;
        if (asr == null && !batchDeleteAvailable) return;
        Method destroy = callbackClass.getDeclaredMethod("onDestroyActionMode", ActionMode.class);
        Method selectItem = callbackClass.getDeclaredMethod("onActionItemClicked", ActionMode.class, MenuItem.class);
        module.hook(createMode).intercept(chain -> {
            Object result = chain.proceed();
            try {
                if (Boolean.TRUE.equals(result)) {
                    addActionModeItem(chain.getThisObject(), (Menu) chain.getArg(1));
                }
            } catch (Throwable throwable) {
                module.log(Log.ERROR, TAG, "Failed to add batch transcription action", throwable);
            }
            return result;
        });

        if (batchDeleteAvailable) module.hook(callbackClass.getDeclaredMethod(updateSelection)).intercept(chain -> {
            Object result = chain.proceed();
            if (activeCallback == chain.getThisObject()) {
                updateDeleteTextAction();
            }
            return result;
        });
        module.hook(destroy).intercept(chain -> {
            if (activeCallback == chain.getThisObject()) {
                activeCallback = null;
                transcribeItem = null;
                deleteTextItem = null;
            }
            return chain.proceed();
        });

        module.hook(selectItem).intercept(chain -> {
            MenuItem item = (MenuItem) chain.getArg(1);
            if (item.getItemId() != TRANSCRIBE_ITEM_ID && item.getItemId() != DELETE_TEXT_ID) {
                return chain.proceed();
            }
            try {
                Object fragment = callbackFragmentField.get(chain.getThisObject());
                List<?> records = getSelectedRecords(fragment);
                if (!records.isEmpty()) {
                    handleAction(getActivity(fragment), List.copyOf(records), item.getItemId());
                }
                ((ActionMode) chain.getArg(0)).finish();
            } catch (Throwable throwable) {
                module.log(Log.ERROR, TAG, "Failed to start batch transcription", unwrap(throwable));
            }
            return true;
        });
    }

    private void addContextMenuItem(ContextMenu menu, View view, Object fragment, ContextMenu.ContextMenuInfo info)
            throws ReflectiveOperationException, PackageManager.NameNotFoundException {
        Context context = view.getContext();
        int deleteId = resourceId(context, "menu_delete", "id");
        MenuItem delete = menu.findItem(deleteId);
        if (delete == null || menu.findItem(TRANSCRIBE_ITEM_ID) != null || menu.findItem(DELETE_TEXT_ID) != null) {
            return;
        }

        if (asr != null) {
            MenuItem transcribe = menu.add(0, TRANSCRIBE_ITEM_ID, 2, targetString(context, "text_btn_recognize"));
            if (delete.getIcon() != null) {
                transcribe.setIcon(actionIcon(context));
            }
        }
        if (observing && hasTranscript(getContextRecord(fragment, info))) {
            MenuItem remove = menu.add(0, DELETE_TEXT_ID, 2, resources(context).getString(R.string.delete_text));
            if (delete.getIcon() != null) {
                remove.setIcon(deleteTextIcon(context));
            }
        }
    }

    private void addActionModeItem(Object callback, Menu menu)
            throws ReflectiveOperationException, PackageManager.NameNotFoundException {
        if (menu.findItem(TRANSCRIBE_ITEM_ID) != null || menu.findItem(DELETE_TEXT_ID) != null) {
            return;
        }
        Object fragment = callbackFragmentField.get(callback);
        Context context = getActivity(fragment);
        if (menu.findItem(resourceId(context, "menu_delete", "id")) == null) {
            return;
        }

        if (asr != null) {
            transcribeItem = menu.add(0, TRANSCRIBE_ITEM_ID, 1, targetString(context, "text_btn_recognize"));
            transcribeItem.setIcon(actionIcon(context));
            transcribeItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        }
        activeCallback = callback;
        if (!batchDeleteAvailable) return;
        MenuItem remove = menu.add(0, DELETE_TEXT_ID, 2, resources(context).getString(R.string.delete_text));
        remove.setIcon(deleteTextIcon(context));
        remove.setVisible(false);
        remove.setShowAsAction(transcribeItem == null ? MenuItem.SHOW_AS_ACTION_IF_ROOM : MenuItem.SHOW_AS_ACTION_NEVER);
        deleteTextItem = remove;
        updateDeleteTextAction();
    }

    private Resources resources(Context context) throws PackageManager.NameNotFoundException {
        return context.getPackageManager().getResourcesForApplication(module.getModuleApplicationInfo());
    }

    private Drawable deleteTextIcon(Context context) throws PackageManager.NameNotFoundException {
        Drawable icon = resources(context).getDrawable(R.drawable.ic_delete_text, null).mutate();
        TypedValue value = new TypedValue();
        if (context.getTheme().resolveAttribute(android.R.attr.textColorPrimary, value, true)) {
            icon.setTintList(value.resourceId == 0 ? ColorStateList.valueOf(value.data)
                    : context.getColorStateList(value.resourceId));
        }
        return icon;
    }

    private boolean hasTranscript(Object record) throws ReflectiveOperationException {
        String hash = (String) record.getClass().getMethod("getSha1").invoke(record);
        return hash != null && transcriptHashes.contains(hash);
    }

    private void updateDeleteTextAction() {
        if (deleteTextItem == null) {
            return;
        }
        boolean visible = false;
        try {
            Object fragment = callbackFragmentField.get(activeCallback);
            for (Object record : getSelectedRecords(fragment)) {
                if (hasTranscript(record)) {
                    visible = true;
                    break;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException exception) {
            module.log(Log.WARN, TAG, "Unable to check selected transcripts", exception);
        }
        if (deleteTextItem.isVisible() != visible) {
            if (transcribeItem != null) {
                transcribeItem.setShowAsAction(visible ? MenuItem.SHOW_AS_ACTION_NEVER : MenuItem.SHOW_AS_ACTION_IF_ROOM);
            }
            deleteTextItem.setVisible(visible);
        }
    }

    private void observeTranscripts(Context app) {
        if (!observing) {
            app.getContentResolver().registerContentObserver(SENTENCES, true,
                    new ContentObserver(new Handler(Looper.getMainLooper())) {
                        @Override
                        public void onChange(boolean selfChange) {
                            refreshTranscriptHashes(app);
                        }
                    });
            observing = true;
        }
        refreshTranscriptHashes(app);
    }

    private void refreshTranscriptHashes(Context app) {
        if (refreshPending) {
            return;
        }
        refreshPending = true;
        EXECUTOR.execute(() -> {
            app.getMainExecutor().execute(() -> refreshPending = false);
            Set<String> hashes = new HashSet<>();
            try (Cursor cursor = app.getContentResolver().query(
                    SENTENCES, new String[] {"DISTINCT sha1"}, null, null, null)) {
                if (cursor == null) {
                    return;
                }
                while (cursor.moveToNext()) {
                    hashes.add(cursor.getString(0));
                }
            } catch (RuntimeException exception) {
                module.log(Log.WARN, TAG, "Unable to read transcript hashes", exception);
                return;
            }
            app.getMainExecutor().execute(() -> {
                transcriptHashes = hashes;
                updateDeleteTextAction();
            });
        });
    }

    private int actionIcon(Context context) {
        int nightMode = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        String name = nightMode == Configuration.UI_MODE_NIGHT_YES
                ? "miuix_action_icon_refresh_dark"
                : "miuix_action_icon_refresh_light";
        int icon = context.getResources().getIdentifier(name, "drawable", RecorderSymbols.PACKAGE);
        return icon != 0 ? icon : android.R.drawable.ic_menu_rotate;
    }

    private Object getContextRecord(Object fragment, ContextMenu.ContextMenuInfo menuInfo)
            throws ReflectiveOperationException {
        if (!contextMenuPositionField.getDeclaringClass().isInstance(menuInfo)) {
            throw new IllegalStateException("Unexpected recorder context menu info");
        }
        int position = contextMenuPositionField.getInt(menuInfo);
        Object adapter = recordAdapterField.get(fragment);
        return recordAtPositionMethod.invoke(adapter, position);
    }

    private List<?> getSelectedRecords(Object fragment) throws ReflectiveOperationException {
        Object adapter = recordAdapterField.get(fragment);
        return (List<?>) selectedRecordsMethod.invoke(adapter);
    }

    private Activity getActivity(Object fragment) throws ReflectiveOperationException {
        Object activity = fragment.getClass().getMethod("getActivity").invoke(fragment);
        if (!(activity instanceof Activity)) {
            throw new IllegalStateException("Recorder activity is unavailable");
        }
        return (Activity) activity;
    }

    private void handleAction(Activity activity, List<?> records, int action) throws PackageManager.NameNotFoundException {
        Resources resources = resources(activity);
        EXECUTOR.execute(() -> {
            try {
                List<Recording> selection = new ArrayList<>(records.size());
                for (Object record : records) {
                    String path = (String) record.getClass().getMethod("getFilePath").invoke(record);
                    String sha1 = (String) record.getClass().getMethod("getSha1").invoke(record);
                    selection.add(new Recording(path, sha1));
                }
                Set<String> transcribed = findTranscribed(activity, selection);
                List<Recording> remaining = selection.stream()
                        .filter(record -> !transcribed.contains(record.sha1())).collect(Collectors.toList());
                activity.runOnUiThread(() -> {
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        if (action == TRANSCRIBE_ITEM_ID) {
                            confirmTranscription(activity, resources, selection, remaining);
                        } else if (transcribed.isEmpty()) {
                            Toast.makeText(activity, resources.getString(R.string.transcripts_deleted, 0),
                                    Toast.LENGTH_SHORT).show();
                        } else {
                            TranscriptDeleteDialog.show(activity, resources, transcribed.size(),
                                    () -> deleteTranscripts(activity, resources, transcribed));
                        }
                    }
                });
            } catch (ReflectiveOperationException | RuntimeException exception) {
                module.log(Log.ERROR, TAG, "Failed to check transcription status", unwrap(exception));
                activity.runOnUiThread(() -> Toast.makeText(activity,
                        resources.getString(R.string.transcription_status_error), Toast.LENGTH_SHORT).show());
            }
        });
    }

    private static Set<String> findTranscribed(Context context, List<Recording> selection) {
        Set<String> result = new HashSet<>();
        // Keep each query below SQLite's legacy limit of 999 bind parameters.
        for (int start = 0; start < selection.size(); start += HASH_BATCH_SIZE) {
            List<Recording> batch = selection.subList(start, Math.min(start + HASH_BATCH_SIZE, selection.size()));
            String[] hashes = batch.stream().map(Recording::sha1).filter(hash -> !TextUtils.isEmpty(hash))
                    .toArray(String[]::new);
            if (hashes.length == 0) {
                continue;
            }
            String parameters = String.join(",", Collections.nCopies(hashes.length, "?"));
            try (Cursor cursor = context.getContentResolver().query(SENTENCES, new String[] {"DISTINCT sha1"},
                    "sha1 IN (" + parameters + ")", hashes, null)) {
                if (cursor == null) {
                    throw new IllegalStateException("Recorder returned no transcription status cursor");
                }
                while (cursor.moveToNext()) {
                    result.add(cursor.getString(0));
                }
            }
        }
        return result;
    }

    private void confirmTranscription(Activity activity, Resources resources,
            List<Recording> selection, List<Recording> remaining) {
        int count = selection.size() - remaining.size();
        if (count == 0) {
            chooseLanguage(activity, selection, 0);
            return;
        }
        String title = selection.size() == 1
                ? resources.getString(R.string.recording_already_transcribed)
                : resources.getQuantityString(R.plurals.already_transcribed, count, count);
        String[] actions = {
            targetString(activity, "recognize_retry_dialog_title"), resources.getString(R.string.skip_transcribed)
        };
        showChoices(activity, title, actions, (dialog, position) -> {
            if (position == 0) {
                chooseLanguage(activity, selection, 0);
            } else if (position == 1) {
                chooseLanguage(activity, remaining, count);
            }
        });
    }

    private void deleteTranscripts(Activity activity, Resources resources, Set<String> hashes) {
        Context context = activity.getApplicationContext();
        EXECUTOR.execute(() -> {
            String message;
            try {
                int removed = TranscriptRemoval.remove(context, database, hashes);
                if (removed > 0) {
                    activity.runOnUiThread(() -> refreshTranscriptPreviews(activity));
                }
                int skipped = hashes.size() - removed;
                message = resources.getString(skipped == 0 ? R.string.transcripts_deleted
                        : R.string.transcripts_delete_skipped, removed, skipped);
            } catch (RuntimeException exception) {
                module.log(Log.ERROR, TAG, "Failed to delete transcripts", unwrap(exception));
                message = resources.getString(R.string.transcripts_delete_error);
            }
            String result = message;
            context.getMainExecutor().execute(() -> Toast.makeText(context, result, Toast.LENGTH_LONG).show());
        });
    }

    private void refreshTranscriptPreviews(Activity activity) {
        if (asr == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        try {
            asr.reload(activity);
        } catch (ReflectiveOperationException | RuntimeException exception) {
            module.log(Log.WARN, TAG, "Failed to refresh transcript previews", unwrap(exception));
        }
    }

    private void chooseLanguage(Activity activity, List<Recording> records, int skipped) {
        if (records.isEmpty()) {
            Toast.makeText(activity, queueResultText(activity, new EnqueueResult(0, skipped)), Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Object service = asr.service(activity);
            if (service == null) {
                Toast.makeText(activity, targetString(activity, "recognition_error_engine"), Toast.LENGTH_SHORT).show();
                return;
            }
            List<String> labels = asr.languages();
            List<Integer> languageTypes = asr.languageTypes();
            if (labels.size() != languageTypes.size()) throw new IllegalStateException("Language list mismatch");
            showChoices(activity, targetString(activity, "recognition_language_dialog_title"),
                    labels.toArray(new CharSequence[0]), (dialog, position) ->
                            enqueueAsync(activity, service, records, languageTypes.get(position), skipped));
        } catch (ReflectiveOperationException | RuntimeException exception) {
            module.log(Log.ERROR, TAG, "Failed to choose transcription language", unwrap(exception));
            Toast.makeText(activity, targetString(activity, "recognition_error_engine"), Toast.LENGTH_SHORT).show();
        }
    }

    private void showChoices(Activity activity, String title, CharSequence[] items,
            DialogInterface.OnClickListener listener) {
        String cancel = targetString(activity, "recognition_language_dialog_cancel");
        try {
            showChoiceOverlay(activity, title, cancel, items, listener);
            return;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Older action sheets use a dialog builder.
        }
        try {
            Class<?> type = Class.forName(RecorderSymbols.RECOGNITION_DIALOG_BUILDER_CLASS, false, classLoader);
            Object builder = type.getConstructor(Context.class).newInstance(activity);
            findField(type, RecorderSymbols.RECOGNITION_DIALOG_TITLE_FIELD).set(builder, title);
            findField(type, RecorderSymbols.RECOGNITION_DIALOG_CANCEL_FIELD).set(builder, cancel);
            findField(type, RecorderSymbols.RECOGNITION_DIALOG_ITEMS_FIELD).set(builder, items);
            findField(type, RecorderSymbols.RECOGNITION_DIALOG_ITEM_LISTENER_FIELD).set(builder, listener);
            findField(type, RecorderSymbols.RECOGNITION_DIALOG_CANCELABLE_FIELD).setBoolean(builder, false);
            ((Dialog) type.getMethod(RecorderSymbols.RECOGNITION_DIALOG_CREATE_METHOD).invoke(builder)).show();
        } catch (ReflectiveOperationException | RuntimeException exception) {
            module.log(Log.WARN, TAG, "Unable to show recorder action sheet", unwrap(exception));
            showBasicChoices(activity, title, cancel, items, listener);
        }
    }

    private static void showBasicChoices(Activity activity, String title, String cancel, CharSequence[] items,
            DialogInterface.OnClickListener listener) {
        new AlertDialog.Builder(activity).setTitle(title).setItems(items, listener)
                .setNegativeButton(cancel, null).show();
    }

    private void showChoiceOverlay(Activity activity, String title, String cancel, CharSequence[] items,
            DialogInterface.OnClickListener listener) throws ReflectiveOperationException {
        Class<?> type = Class.forName(RecorderSymbols.RECOGNITION_OVERLAY_CLASS, false, classLoader);
        Class<?> select = Class.forName(RecorderSymbols.RECOGNITION_OVERLAY_SELECT_CLASS, false, classLoader);
        Class<?> dismiss = Class.forName(RecorderSymbols.RECOGNITION_OVERLAY_CANCEL_CLASS, false, classLoader);
        Object onSelect = Proxy.newProxyInstance(classLoader, new Class<?>[] {select}, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return method.getName().equals("equals") ? proxy == args[0] : method.invoke(listener, args);
            }
            listener.onClick(null, (int) args[0]);
            return null;
        });
        type.getMethod("e", Activity.class, ArrayList.class, String.class, String.class, select, dismiss)
                .invoke(type.getConstructor().newInstance(), activity, new ArrayList<>(List.of(items)),
                        title, cancel, onSelect, null);
    }

    private void enqueueAsync(
            Activity activity,
            Object service,
            List<Recording> records,
            int languageType,
            int skipped) {
        Context context = activity.getApplicationContext();
        EXECUTOR.execute(() -> {
            try {
                EnqueueResult result = enqueue(context, service, records, languageType, skipped);
                String message = queueResultText(context, result);
                activity.getMainExecutor().execute(() -> Toast.makeText(
                                context,
                                message,
                                Toast.LENGTH_SHORT)
                        .show());
            } catch (Throwable throwable) {
                module.log(Log.ERROR, TAG, "Failed to enqueue transcription", unwrap(throwable));
                activity.getMainExecutor().execute(() -> Toast.makeText(
                                context,
                                targetString(context, "recognition_error_engine"),
                                Toast.LENGTH_SHORT)
                        .show());
            }
        });
    }

    private EnqueueResult enqueue(Context context, Object service, List<Recording> records, int languageType, int skipped)
            throws ReflectiveOperationException {
        int submitted = 0;
        for (Recording record : records) {
            String path = record.path();
            String sha1 = record.sha1();
            if (TextUtils.isEmpty(path) || TextUtils.isEmpty(sha1)) {
                skipped++;
                continue;
            }
            asr.enqueue(context, service, path, sha1, languageType);
            submitted++;
        }
        return new EnqueueResult(submitted, skipped);
    }

    private String queueResultText(Context context, EnqueueResult result) {
        try {
            Resources resources = resources(context);
            if (result.skipped() == 0) {
                return resources.getString(R.string.transcription_queued, result.submitted());
            }
            return resources.getString(
                    R.string.transcription_queue_result, result.submitted(), result.skipped());
        } catch (PackageManager.NameNotFoundException exception) {
            module.log(Log.WARN, TAG, "Unable to load module transcription result text", exception);
            return targetString(context, "recognition_button_add_to_queue")
                    + " " + result.submitted() + "/" + (result.submitted() + result.skipped());
        }
    }

    private String targetString(Context context, String name) {
        return context.getString(resourceId(context, name, "string"));
    }

    private int resourceId(Context context, String name, String type) {
        int id = context.getResources().getIdentifier(name, type, RecorderSymbols.PACKAGE);
        if (id == 0) {
            throw new IllegalStateException("Missing recorder resource: " + type + "/" + name);
        }
        return id;
    }

    private static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {}
        }
        throw new NoSuchFieldException(name);
    }

    private static Throwable unwrap(Throwable throwable) {
        return throwable instanceof InvocationTargetException && throwable.getCause() != null
                ? throwable.getCause()
                : throwable;
    }

    @FunctionalInterface
    private interface HookInstaller {
        void install() throws ReflectiveOperationException;
    }

    private record Recording(String path, String sha1) {}

    private record EnqueueResult(int submitted, int skipped) {}
}
