package com.jasongzy.mirecorderenhancer;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ContentResolver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ContextThemeWrapper;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.DatePicker;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.IntConsumer;

@SuppressLint("DiscouragedApi")
final class FilterUi {
    private static final String TAG = "MiRecorderEnhancer";
    private static final String VIEW_TAG = "com.jasongzy.mirecorderenhancer.FILTER";
    private static final Uri RECORDS_URI = Uri.parse("content://records/records");
    private static final int MENU_LOCATION = 1;
    private static final int MENU_SOURCE_APP = 2;
    private static final int MENU_DURATION = 3;
    private static final int MENU_DATE = 4;
    private static final int MENU_TRANSCRIPTION = 5;
    private static final int MENU_CLEAR = 6;
    private static final int MENU_CANCEL_TRANSCRIPTIONS = 7;
    private static final int MAX_DURATION_SECONDS = 999_999;
    private static final int FILTER_ACTION_ID = View.generateViewId();
    private static CompletableFuture<Set<Integer>> probedFilters;

    private FilterUi() {}

    static View wrapEndView(View actionBar, ApplicationInfo moduleInfo, View endView)
            throws PackageManager.NameNotFoundException {
        if (endView == null || VIEW_TAG.equals(endView.getTag())) {
            return endView;
        }
        Context targetContext = actionBar.getContext();
        int settingsId = targetContext.getResources().getIdentifier("settings", "id", RecorderSymbols.PACKAGE);
        if (endView.findViewById(settingsId) == null) {
            return endView;
        }

        Resources moduleResources = targetContext.getPackageManager().getResourcesForApplication(moduleInfo);
        ImageButton button = createButton(targetContext, moduleResources);
        LinearLayout actions = new LinearLayout(targetContext);
        actions.setTag(VIEW_TAG);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        int buttonSize = dp(targetContext, 48);
        actions.addView(button, new LinearLayout.LayoutParams(buttonSize, buttonSize));
        actions.addView(endView);
        button.setOnClickListener(view -> showMenu(moduleResources, view, actionBar));
        button.setVisibility(View.GONE);
        filters(targetContext).thenAcceptAsync(available -> {
            if (!available.isEmpty()) button.setVisibility(View.VISIBLE);
        }, targetContext.getMainExecutor());
        return actions;
    }

    static void addFilterAction(View actionBar, ApplicationInfo moduleInfo, Menu menu)
            throws PackageManager.NameNotFoundException {
        if (actionBar == null || menu == null) {
            return;
        }
        Context context = actionBar.getContext();
        Resources host = context.getResources();
        MenuItem settings = menu.findItem(host.getIdentifier("action_settings", "id", RecorderSymbols.PACKAGE));
        if (settings == null && RecorderSymbols.ACTION_BAR_CLASS.equals(actionBar.getClass().getName())) {
            settings = menu.findItem(host.getIdentifier("settings", "id", RecorderSymbols.PACKAGE));
        }
        MenuItem existing = menu.findItem(FILTER_ACTION_ID);
        if (existing != null) {
            if (settings == null || !settings.isVisible()) existing.setVisible(false);
            else updateFilterVisibility(context, existing, settings);
            return;
        }
        if (settings == null || !settings.isVisible()) {
            return;
        }
        Resources resources = context.getPackageManager().getResourcesForApplication(moduleInfo);
        MenuItem filter = menu.add(settings.getGroupId(), FILTER_ACTION_ID, settings.getOrder(),
                resources.getString(R.string.filter));
        filter.setIcon(filterIcon(context, resources));
        filter.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        filter.setOnMenuItemClickListener(item -> {
            View anchor = actionBar.findViewById(FILTER_ACTION_ID);
            if (anchor == null) {
                ArrayList<View> buttons = new ArrayList<>();
                actionBar.findViewsWithText(buttons, item.getTitle(), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                buttons.removeIf(view -> !view.isShown() || !view.isClickable()
                        || !TextUtils.equals(view.getContentDescription(), item.getTitle()));
                if (buttons.size() == 1) anchor = buttons.get(0);
            }
            if (anchor == null) {
                try {
                    Object actionView = item.getClass().getField("C").get(item);
                    if (actionView instanceof View view && view.isShown() && view.isAttachedToWindow()) anchor = view;
                } catch (ReflectiveOperationException ignored) {
                    // Some menus only expose their action view through the view hierarchy.
                }
            }
            showMenu(resources, anchor, actionBar);
            return true;
        });
        updateFilterVisibility(context, filter, settings);
    }

    private static void updateFilterVisibility(Context context, MenuItem filter, MenuItem settings) {
        CompletableFuture<Set<Integer>> available = filters(context);
        if (available.isDone()) {
            filter.setVisible(settings.isVisible() && !available.join().isEmpty());
            return;
        }
        filter.setVisible(false);
        available.thenAcceptAsync(found -> filter.setVisible(settings.isVisible() && !found.isEmpty()),
                context.getMainExecutor());
    }

    private static ImageButton createButton(Context targetContext, Resources moduleResources) {
        ImageButton button = new ImageButton(targetContext);
        button.setContentDescription(moduleResources.getString(R.string.filter));
        int padding = dp(targetContext, 12);
        button.setPadding(padding, padding, padding, padding);
        button.setScaleType(ImageButton.ScaleType.CENTER_INSIDE);

        TypedValue value = new TypedValue();
        if (targetContext.getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, value, true)
                && value.resourceId != 0) {
            button.setBackgroundResource(value.resourceId);
        }
        button.setImageDrawable(filterIcon(targetContext, moduleResources));
        return button;
    }

    private static Drawable filterIcon(Context targetContext, Resources moduleResources) {
        Drawable icon = moduleResources.getDrawable(R.drawable.ic_filter_list, null).mutate();
        TypedValue value = new TypedValue();
        if (targetContext.getTheme().resolveAttribute(android.R.attr.textColorPrimary, value, true)) {
            ColorStateList colors = value.resourceId == 0
                    ? ColorStateList.valueOf(value.data)
                    : targetContext.getColorStateList(value.resourceId);
            icon.setTintList(colors);
        }
        return icon;
    }

    private static void showMenu(Resources resources, View anchor, View actionBar) {
        Context context = actionBar.getContext();
        filters(context)
                .thenApplyAsync(available -> withPendingTasks(context, available))
                .thenAcceptAsync(available -> {
                    View host = anchor != null ? anchor : actionBar;
                    if (!host.isShown() || !host.hasWindowFocus()) {
                        return;
                    }
                    FilterState state = FilterController.get();
                    Map<Integer, String> items = new LinkedHashMap<>();
                    items.put(MENU_LOCATION, resources.getString(R.string.filter_location,
                            resources.getString(state.location().label())));
                    items.put(MENU_SOURCE_APP, resources.getString(R.string.filter_source_app,
                            sourceAppLabel(resources, state.appType())));
                    items.put(MENU_DURATION, resources.getString(R.string.filter_duration,
                            durationDescription(resources, state)));
                    items.put(MENU_DATE, resources.getString(R.string.filter_date, dateDescription(resources, state)));
                    items.put(MENU_TRANSCRIPTION, resources.getString(R.string.filter_transcription,
                            resources.getString(state.transcription().label())));
                    if (!state.isEmpty()) {
                        items.put(MENU_CLEAR, resources.getString(R.string.clear_filters));
                    }
                    items.keySet().removeIf(id -> id != MENU_CLEAR && !available.contains(id));
                    if (available.contains(MENU_CANCEL_TRANSCRIPTIONS)) {
                        items.put(MENU_CANCEL_TRANSCRIPTIONS, resources.getString(R.string.cancel_transcriptions));
                    }
                    if (items.isEmpty()) return;
                    if (anchor == null) {
                        showMiuixMenuDialog(actionBar, resources, items);
                    } else {
                        showMiuixPopupMenu(resources, anchor, actionBar, items);
                    }
                }, context.getMainExecutor());
    }

    private static Set<Integer> withPendingTasks(Context context, Set<Integer> filters) {
        try {
            if (TranscriptionCancellation.hasPending(context)) {
                Set<Integer> entries = new HashSet<>(filters);
                entries.add(MENU_CANCEL_TRANSCRIPTIONS);
                return entries;
            }
        } catch (RuntimeException exception) {
            Log.w(TAG, "Unable to check pending transcriptions", exception);
        }
        return filters;
    }

    private static CompletableFuture<Set<Integer>> filters(Context context) {
        Context app = context.getApplicationContext();
        if (probedFilters == null || (probedFilters.isDone() && probedFilters.join().isEmpty())) {
            probedFilters = CompletableFuture.supplyAsync(() -> probeFilters(app));
        }
        return probedFilters;
    }

    private static Set<Integer> probeFilters(Context context) {
        Set<String> records = queryColumns(context, "records");
        Set<String> calls = queryColumns(context, "call_records_view");
        Set<Integer> available = new HashSet<>();
        if (records.contains("app_type") && records.contains("rec_type")) {
            available.add(MENU_SOURCE_APP);
        }
        Set<String> common = new HashSet<>(records);
        common.retainAll(calls);
        if (common.containsAll(List.of("in_local", "in_cloud"))) {
            available.add(MENU_LOCATION);
        }
        if (common.contains("duration")) {
            available.add(MENU_DURATION);
        }
        if (common.contains("create_time")) {
            available.add(MENU_DATE);
        }
        if (common.contains("sha1") && queryColumns(context, "recognition_sentence").contains("sha1")) {
            available.add(MENU_TRANSCRIPTION);
        }
        return available;
    }

    private static Set<String> queryColumns(Context context, String path) {
        try (Cursor cursor = context.getContentResolver().query(Uri.parse("content://records/" + path),
                null, "0", null, null)) {
            return cursor == null ? Set.of() : new HashSet<>(Arrays.asList(cursor.getColumnNames()));
        } catch (RuntimeException exception) {
            Log.w(TAG, "Unable to read columns for " + path, exception);
            return Set.of();
        }
    }

    private static void showMiuixPopupMenu(
            Resources resources,
            View anchor,
            View actionBar,
            Map<Integer, String> items) {
        Context context = actionBar.getContext();
        try {
            ClassLoader loader = context.getClassLoader();
            int overlay = context.getResources().getIdentifier("action_bar_overlay_layout", "id", RecorderSymbols.PACKAGE);
            View popupHost = anchor.getRootView().findViewById(overlay);
            if (popupHost == null) throw new IllegalStateException("Action bar overlay unavailable");
            Context popupContext = anchor.getContext();
            Class<?> menuClass = Class.forName(
                    RecorderSymbols.MIUIX_MENU_BUILDER_CLASS, false, loader);
            Object menu = menuClass.getConstructor(Context.class).newInstance(popupContext);
            for (var entry : items.entrySet()) {
                int itemId = entry.getKey();
                MenuItem item = (MenuItem) menuClass
                        .getMethod("add", int.class, int.class, int.class, CharSequence.class)
                        .invoke(menu, 0, itemId, 0, entry.getValue());
                item.setOnMenuItemClickListener(
                        ignored -> handleMenuItem(actionBar, resources, itemId));
            }

            int itemLayout = context.getResources().getIdentifier(
                    "miuix_appcompat_overflow_popup_menu_item_layout", "layout", RecorderSymbols.PACKAGE);
            for (String[] api : new String[][]{{"i", "g"}, {"j", "f"}, {"k", "c"}}) {
                try {
                    Class<?> type = loader.loadClass("miuix.appcompat.internal.view.menu." + api[0]);
                    var constructor = type.getConstructor(Context.class, menuClass, View.class, View.class, boolean.class);
                    var show = type.getMethod(api[1]);
                    var isShowing = type.getMethod("isShowing");
                    if (show.getReturnType() != boolean.class || isShowing.getReturnType() != boolean.class) continue;
                    Object presenter = constructor.newInstance(popupContext, menu, anchor, popupHost, true);
                    if (itemLayout != 0) {
                        try {
                            type.getField("k").setInt(presenter, itemLayout);
                        } catch (NoSuchFieldException ignored) {
                            type.getMethod("p", int.class).invoke(presenter, itemLayout);
                        }
                    }
                    if (Boolean.TRUE.equals(show.invoke(presenter)) && Boolean.TRUE.equals(isShowing.invoke(presenter))) return;
                } catch (ClassNotFoundException | NoSuchMethodException ignored) {
                    // Try the next presenter signature.
                }
            }
            throw new IllegalStateException("MIUIX popup could not attach to its anchor");
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            Log.w(TAG, "MIUIX popup unavailable", ignored);
            int night = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            int theme = night == Configuration.UI_MODE_NIGHT_YES
                    ? android.R.style.Theme_Material : android.R.style.Theme_Material_Light;
            PopupMenu popup = new PopupMenu(new ContextThemeWrapper(context, theme), anchor, Gravity.END);
            items.forEach((id, title) -> popup.getMenu().add(0, id, 0, title));
            popup.setOnMenuItemClickListener(item -> handleMenuItem(actionBar, resources, item.getItemId()));
            popup.show();
        }
    }

    private static void showMiuixMenuDialog(
            View actionBar, Resources resources, Map<Integer, String> items) {
        Context context = actionBar.getContext();
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        Dialog[] shown = new Dialog[1];
        for (var entry : items.entrySet()) {
            int itemId = entry.getKey();
            TextView row = createMiuixTextView(context);
            row.setText(entry.getValue());
            row.setTextColor(resolveColor(context, android.R.attr.textColorPrimary, 0xff000000));
            row.setTextSize(18);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinHeight(dp(context, 56));
            row.setPadding(dp(context, 24), 0, dp(context, 24), 0);
            row.setBackgroundResource(resolveSelectableBackground(context));
            row.setOnClickListener(view -> {
                shown[0].dismiss();
                handleMenuItem(actionBar, resources, itemId);
            });
            content.addView(row, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        shown[0] = showMiuixDialog(context, resources.getString(R.string.filter), content, null, null, null);
    }

    private static int resolveSelectableBackground(Context context) {
        TypedValue value = new TypedValue();
        return context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, value, true)
                ? value.resourceId
                : 0;
    }

    private static boolean handleMenuItem(View actionBar, Resources resources, int itemId) {
        Context context = actionBar.getContext();
        switch (itemId) {
            case MENU_LOCATION -> showLocationDialog(context, resources);
            case MENU_SOURCE_APP -> showSourceAppDialog(actionBar, resources);
            case MENU_DURATION -> showDurationDialog(context, resources);
            case MENU_DATE -> showDateDialog(context, resources);
            case MENU_TRANSCRIPTION -> showTranscriptionDialog(context, resources);
            case MENU_CLEAR -> applyState(context, FilterState.EMPTY);
            case MENU_CANCEL_TRANSCRIPTIONS -> cancelTranscriptions(actionBar, resources);
            default -> throw new IllegalStateException("Unknown filter item: " + itemId);
        }
        return true;
    }

    private static void cancelTranscriptions(View actionBar, Resources resources) {
        Context context = actionBar.getContext();
        CompletableFuture.supplyAsync(() -> TranscriptionCancellation.snapshot(context), TranscriptionHook.EXECUTOR)
                .whenCompleteAsync((snapshot, error) -> {
                    if (!actionBar.isAttachedToWindow() || !actionBar.isShown()) {
                        return;
                    }
                    if (error != null) {
                        Log.w(TAG, "Unable to read transcription queue", error);
                        Toast.makeText(context, resources.getString(R.string.transcription_status_error),
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (snapshot.size() == 0) {
                        Toast.makeText(context, resources.getString(R.string.transcriptions_cancelled, 0),
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    TextView message = createMiuixTextView(context);
                    message.setText(snapshot.atRisk() == 0
                            ? resources.getString(R.string.cancel_transcriptions_prompt)
                            : resources.getQuantityString(R.plurals.cancel_retranscription_warning,
                                    snapshot.atRisk(), snapshot.atRisk()));
                    int padding = dp(context, 24);
                    message.setPadding(padding, dp(context, 8), padding, dp(context, 8));
                    message.setTextSize(16);
                    message.setTextColor(resolveColor(context, android.R.attr.textColorPrimary, 0xff000000));
                    showMiuixDialog(context, resources.getString(R.string.cancel_transcriptions), message,
                            resources.getString(R.string.confirm_cancellation),
                            (dialog, which) -> cancelSnapshot(context, resources, snapshot),
                            resources.getString(R.string.keep_transcribing));
                }, context.getMainExecutor());
    }

    private static void cancelSnapshot(
            Context context, Resources resources, TranscriptionCancellation.Snapshot snapshot) {
        TranscriptionHook.EXECUTOR.execute(() -> {
            String message;
            try {
                var result = TranscriptionCancellation.cancel(context, snapshot);
                message = resources.getString(R.string.transcriptions_cancelled, result.cancelled());
                if (result.skipped() > 0) {
                    message += resources.getString(R.string.transcriptions_cancel_skipped, result.skipped());
                }
                if (result.failed() > 0) {
                    message += resources.getString(R.string.transcriptions_cancel_failed, result.failed());
                }
            } catch (RuntimeException exception) {
                Log.e(TAG, "Unable to cancel transcriptions", exception);
                message = resources.getString(R.string.cancel_transcriptions_error);
            }
            String feedback = message;
            context.getMainExecutor().execute(() -> Toast.makeText(context, feedback, Toast.LENGTH_LONG).show());
        });
    }

    private static void showLocationDialog(Context targetContext, Resources resources) {
        FilterState state = FilterController.get();
        FilterState.Location[] locations = FilterState.Location.values();
        String[] labels = new String[locations.length];
        for (int i = 0; i < locations.length; i++) {
            labels[i] = resources.getString(locations[i].label());
        }
        showMiuixSingleChoiceDialog(
                targetContext,
                resources, R.string.location,
                labels,
                state.location().ordinal(),
                index -> applyState(targetContext, FilterController.get().withLocation(locations[index])));
    }

    private static String sourceAppLabel(Resources resources, Integer type) {
        if (type == null) {
            return resources.getString(R.string.filter_all);
        }
        String[] names = resources.getStringArray(R.array.source_app_names);
        return type >= 0 && type < names.length ? names[type] : resources.getString(R.string.unknown_app_type, type);
    }

    private static void showSourceAppDialog(View actionBar, Resources resources) {
        Context context = actionBar.getContext();
        CompletableFuture.supplyAsync(() -> {
            List<Integer> types = new ArrayList<>();
            types.add(null); // All recordings, including non-app recordings.
            try (Cursor cursor = context.getContentResolver().query(RECORDS_URI, new String[] {"DISTINCT app_type"},
                    FilterState.APP_RECORDINGS, null, "app_type ASC")) {
                if (cursor == null) {
                    throw new IllegalStateException("Recorder returned no source app cursor");
                }
                while (cursor.moveToNext()) {
                    types.add(cursor.getInt(0));
                }
            }
            return types;
        }).whenCompleteAsync((types, error) -> {
            if (!actionBar.isAttachedToWindow() || !actionBar.isShown()) {
                return;
            }
            if (error != null) {
                Log.w(TAG, "Unable to read recording source apps", error);
                Toast.makeText(context, resources.getString(R.string.source_apps_unavailable), Toast.LENGTH_SHORT).show();
                return;
            }
            String[] labels = types.stream().map(type -> sourceAppLabel(resources, type)).toArray(String[]::new);
            int checked = Math.max(0, types.indexOf(FilterController.get().appType()));
            showMiuixSingleChoiceDialog(context, resources, R.string.source_app, labels, checked,
                    index -> applyState(context, FilterController.get().withAppType(types.get(index))));
        }, context.getMainExecutor());
    }

    private static void showDurationDialog(Context targetContext, Resources resources) {
        FilterState state = FilterController.get();
        int[] selected = {state.durationOperator().ordinal()};
        TextView[] operators = createSegments(
                targetContext,
                resources.getString(R.string.filter_all),
                resources.getString(R.string.duration_less_than),
                resources.getString(R.string.duration_at_least));
        LinearLayout operatorGroup = createSegmentGroup(targetContext, operators, selected);

        EditText seconds = createMiuixEditText(targetContext);
        seconds.setHint(resources.getString(R.string.duration_seconds_hint));
        seconds.setInputType(InputType.TYPE_CLASS_NUMBER);
        seconds.setFilters(new InputFilter[] {new InputFilter.LengthFilter(6)});
        seconds.setSelectAllOnFocus(true);
        seconds.setSingleLine(true);
        seconds.setText(String.valueOf(Math.max(1, Math.min(state.durationSeconds(), MAX_DURATION_SECONDS))));
        seconds.setPadding(
                seconds.getPaddingLeft(),
                seconds.getPaddingTop(),
                dp(targetContext, 64),
                seconds.getPaddingBottom());

        TextView unit = createMiuixTextView(targetContext);
        unit.setText(resources.getString(R.string.seconds_unit));
        unit.setTextColor(resolveColor(targetContext, android.R.attr.textColorSecondary, 0xff666666));
        unit.setTextSize(16);
        unit.setGravity(Gravity.CENTER);
        FrameLayout input = new FrameLayout(targetContext);
        input.addView(seconds, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        FrameLayout.LayoutParams unitParams = new FrameLayout.LayoutParams(
                dp(targetContext, 56), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END);
        input.addView(unit, unitParams);
        input.setVisibility(selected[0] == FilterState.DurationOperator.ALL.ordinal()
                ? View.GONE
                : View.VISIBLE);
        for (int i = 0; i < operators.length; i++) {
            int index = i;
            operators[i].setOnClickListener(view -> {
                selected[0] = index;
                updateSegmentStyles(targetContext, operators, index);
                updateDurationInputVisibility(
                        targetContext,
                        input,
                        seconds,
                        index != FilterState.DurationOperator.ALL.ordinal());
            });
        }

        LinearLayout container = new LinearLayout(targetContext);
        container.setOrientation(LinearLayout.VERTICAL);
        int horizontalPadding = dp(targetContext, 24);
        int verticalPadding = dp(targetContext, 8);
        container.setPadding(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding);
        container.addView(operatorGroup);
        LinearLayout.LayoutParams inputParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        inputParams.topMargin = dp(targetContext, 12);
        container.addView(input, inputParams);

        Dialog dialog = showMiuixDialog(
                targetContext,
                resources.getString(R.string.duration),
                container,
                resources.getString(R.string.apply),
                (ignored, which) -> {
                    long value = parseSeconds(seconds.getText().toString(), state.durationSeconds());
                    applyState(
                            targetContext,
                            FilterController.get().withDuration(
                                    FilterState.DurationOperator.values()[selected[0]], value));
                },
                resources.getString(R.string.cancel));
        if (selected[0] != FilterState.DurationOperator.ALL.ordinal()) {
            seconds.requestFocus();
            if (dialog.getWindow() != null) {
                dialog.getWindow().setSoftInputMode(
                        WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
            }
            seconds.post(() -> showKeyboard(targetContext, seconds));
        }
    }

    private static void updateDurationInputVisibility(
            Context context, View input, EditText seconds, boolean visible) {
        input.setVisibility(visible ? View.VISIBLE : View.GONE);
        InputMethodManager keyboard = context.getSystemService(InputMethodManager.class);
        if (visible) {
            seconds.requestFocus();
            seconds.post(() -> showKeyboard(context, seconds));
        } else {
            seconds.clearFocus();
            if (keyboard != null) {
                keyboard.hideSoftInputFromWindow(seconds.getWindowToken(), 0);
            }
        }
    }

    private static void showKeyboard(Context context, EditText input) {
        InputMethodManager keyboard = context.getSystemService(InputMethodManager.class);
        if (keyboard != null) {
            keyboard.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private static void showTranscriptionDialog(Context targetContext, Resources resources) {
        FilterState state = FilterController.get();
        FilterState.Transcription[] statuses = FilterState.Transcription.values();
        String[] labels = new String[statuses.length];
        for (int i = 0; i < statuses.length; i++) {
            labels[i] = resources.getString(statuses[i].label());
        }
        showMiuixSingleChoiceDialog(
                targetContext,
                resources, R.string.transcription,
                labels,
                state.transcription().ordinal(),
                index -> applyState(targetContext, FilterController.get().withTranscription(statuses[index])));
    }

    private static void showDateDialog(Context targetContext, Resources resources) {
        FilterState state = FilterController.get();
        long today = currentDayStart();
        long initialStart = state.startTime() == null ? today : state.startTime();
        long initialEnd = state.endTime() == null ? initialStart : previousDay(state.endTime());
        long[] range = {Math.min(initialStart, initialEnd), Math.max(initialStart, initialEnd)};
        int[] selected = {0};
        TextView[] endpoints = createSegments(targetContext, "", "");
        updateDateLabels(resources, endpoints, range);
        View picker = createDatePicker(targetContext, range[0]);
        LinearLayout endpointGroup = createSegmentGroup(targetContext, endpoints, selected);
        for (int i = 0; i < endpoints.length; i++) {
            int index = i;
            endpoints[i].setOnClickListener(view -> {
                storeSelectedDate(picker, range, selected[0]);
                normalizeRange(range, selected[0]);
                updateDateLabels(resources, endpoints, range);
                selected[0] = index;
                updateSegmentStyles(targetContext, endpoints, index);
                setDatePickerDate(picker, range[index]);
            });
        }

        FrameLayout pickerCard = new FrameLayout(targetContext);
        pickerCard.setBackground(roundedBackground(
                withAlpha(resolveColor(targetContext, android.R.attr.textColorPrimary, 0xff000000), 12),
                dp(targetContext, 20)));
        pickerCard.setClipToOutline(true);
        pickerCard.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        pickerCard.setPadding(0, dp(targetContext, 8), 0, 0);
        pickerCard.addView(picker, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));

        TextView reset = createMiuixTextView(targetContext);
        reset.setText(resources.getString(R.string.clear_date_filter));
        reset.setGravity(Gravity.END);
        reset.setPadding(0, dp(targetContext, 8), 0, dp(targetContext, 8));
        reset.setTextColor(filterAccent(targetContext));

        LinearLayout container = new LinearLayout(targetContext);
        container.setOrientation(LinearLayout.VERTICAL);
        int horizontalPadding = dp(targetContext, 24);
        container.setPadding(horizontalPadding, 0, horizontalPadding, 0);
        container.addView(endpointGroup);
        LinearLayout.LayoutParams pickerParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pickerParams.topMargin = dp(targetContext, 12);
        container.addView(pickerCard, pickerParams);
        container.addView(reset, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(targetContext);
        scroll.setFillViewport(true);
        scroll.addView(container, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

        Dialog[] shown = new Dialog[1];
        shown[0] = showMiuixDialog(
                targetContext,
                resources.getString(R.string.date),
                scroll,
                resources.getString(R.string.apply),
                (ignored, which) -> {
                    storeSelectedDate(picker, range, selected[0]);
                    normalizeRange(range, selected[0]);
                    applyState(targetContext, FilterController.get().withDate(range[0], nextDay(range[1])));
                },
                resources.getString(R.string.cancel));
        observeDatePicker(picker, resources, endpoints, range, selected, shown[0]);
        reset.setOnClickListener(view -> {
            applyState(targetContext, FilterController.get().withDate(null, null));
            shown[0].dismiss();
        });
    }

    private static long parseSeconds(String text, long fallback) {
        long safeFallback = Math.max(1, Math.min(fallback, MAX_DURATION_SECONDS));
        if (text.isBlank()) {
            return safeFallback;
        }
        try {
            return Math.max(1, Math.min(Long.parseLong(text.trim()), MAX_DURATION_SECONDS));
        } catch (NumberFormatException exception) {
            Log.w(TAG, "Invalid duration input", exception);
            return safeFallback;
        }
    }

    private static TextView[] createSegments(Context context, String... labels) {
        TextView[] buttons = new TextView[labels.length];
        for (int i = 0; i < labels.length; i++) {
            TextView button = createMiuixTextView(context);
            button.setText(labels[i]);
            button.setTextSize(16);
            button.setGravity(Gravity.CENTER);
            button.setPadding(dp(context, 8), dp(context, 10), dp(context, 8), dp(context, 10));
            buttons[i] = button;
        }
        return buttons;
    }

    private static LinearLayout createSegmentGroup(Context context, TextView[] buttons, int[] selected) {
        LinearLayout group = new LinearLayout(context);
        group.setOrientation(LinearLayout.HORIZONTAL);
        group.setPadding(dp(context, 4), dp(context, 4), dp(context, 4), dp(context, 4));
        group.setBackground(roundedBackground(
                withAlpha(resolveColor(context, android.R.attr.textColorPrimary, 0xff000000), 12),
                dp(context, 16)));
        for (int i = 0; i < buttons.length; i++) {
            int index = i;
            group.addView(buttons[i], new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            buttons[i].setOnClickListener(view -> {
                selected[0] = index;
                updateSegmentStyles(context, buttons, index);
            });
        }
        updateSegmentStyles(context, buttons, selected[0]);
        return group;
    }

    private static void updateSegmentStyles(Context context, TextView[] buttons, int selected) {
        int accent = filterAccent(context);
        int primary = resolveColor(context, android.R.attr.textColorPrimary, 0xff000000);
        for (int i = 0; i < buttons.length; i++) {
            boolean active = i == selected;
            buttons[i].setBackground(active
                    ? roundedBackground(withAlpha(accent, 36), dp(context, 12))
                    : null);
            buttons[i].setTextColor(active ? accent : primary);
            buttons[i].setTypeface(Typeface.DEFAULT, active ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    private static void updateDateLabels(Resources resources, TextView[] endpoints, long[] range) {
        endpoints[0].setText(resources.getString(R.string.date_start_value, formatDate(resources, range[0])));
        endpoints[1].setText(resources.getString(R.string.date_end_value, formatDate(resources, range[1])));
    }

    private static View createDatePicker(Context context, long date) {
        try {
            Class<?> pickerClass = Class.forName(
                    RecorderSymbols.MIUIX_CALENDAR_PICKER_CLASS, false, context.getClassLoader());
            View picker = (View) pickerClass
                    .getConstructor(Context.class, android.util.AttributeSet.class)
                    .newInstance(context, null);
            pickerClass.getMethod("setDate", long.class).invoke(picker, date);
            return picker;
        } catch (ReflectiveOperationException | ClassCastException exception) {
            Log.w(TAG, "MIUIX calendar unavailable; using Android DatePicker", exception);
            Calendar calendar = Calendar.getInstance();
            calendar.setTimeInMillis(date);
            DatePicker picker = new DatePicker(context);
            picker.updateDate(
                    calendar.get(Calendar.YEAR),
                    calendar.get(Calendar.MONTH),
                    calendar.get(Calendar.DAY_OF_MONTH));
            return picker;
        }
    }

    private static void setDatePickerDate(View picker, long date) {
        if (picker instanceof DatePicker datePicker) {
            Calendar calendar = Calendar.getInstance();
            calendar.setTimeInMillis(date);
            datePicker.updateDate(
                    calendar.get(Calendar.YEAR),
                    calendar.get(Calendar.MONTH),
                    calendar.get(Calendar.DAY_OF_MONTH));
            return;
        }
        try {
            picker.getClass().getMethod("setDate", long.class).invoke(picker, date);
        } catch (ReflectiveOperationException exception) {
            Log.e(TAG, "Unable to update MIUIX calendar date", exception);
        }
    }

    private static boolean storeSelectedDate(View picker, long[] range, int selected) {
        if (picker instanceof DatePicker datePicker) {
            range[selected] = dayStart(
                    datePicker.getYear(), datePicker.getMonth(), datePicker.getDayOfMonth());
            return true;
        }
        try {
            int year = (int) picker.getClass().getMethod("getYear").invoke(picker);
            int month = (int) picker.getClass().getMethod("getMonth").invoke(picker);
            int day = (int) picker.getClass().getMethod("getDayOfMonth").invoke(picker);
            range[selected] = dayStart(year, month, day);
            return true;
        } catch (ReflectiveOperationException | ClassCastException exception) {
            Log.e(TAG, "Unable to read MIUIX calendar date", exception);
            return false;
        }
    }

    private static void normalizeRange(long[] range, int selected) {
        if (selected == 0) {
            range[1] = Math.max(range[0], range[1]);
        } else {
            range[0] = Math.min(range[0], range[1]);
        }
    }

    private static void observeDatePicker(
            View picker,
            Resources resources,
            TextView[] endpoints,
            long[] range,
            int[] selected,
            Dialog dialog) {
        if (picker instanceof DatePicker datePicker) {
            datePicker.init(
                    datePicker.getYear(),
                    datePicker.getMonth(),
                    datePicker.getDayOfMonth(),
                    (view, year, month, day) -> {
                        range[selected[0]] = dayStart(year, month, day);
                        updateDateLabels(resources, endpoints, range);
                    });
            return;
        }

        boolean[] readable = {true};
        ViewTreeObserver.OnPreDrawListener listener = () -> {
            if (!readable[0]) {
                return true;
            }
            long oldStart = range[0];
            long oldEnd = range[1];
            readable[0] = storeSelectedDate(picker, range, selected[0]);
            if (range[0] != oldStart || range[1] != oldEnd) {
                updateDateLabels(resources, endpoints, range);
            }
            return true;
        };
        picker.getViewTreeObserver().addOnPreDrawListener(listener);
        dialog.setOnDismissListener(ignored -> {
            ViewTreeObserver observer = picker.getViewTreeObserver();
            if (observer.isAlive()) {
                observer.removeOnPreDrawListener(listener);
            }
        });
    }

    private static Drawable roundedBackground(int color, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(radius);
        return background;
    }

    private static TextView createMiuixTextView(Context context) {
        try {
            Class<?> viewClass = Class.forName(
                    RecorderSymbols.MIUIX_TEXT_VIEW_CLASS, false, context.getClassLoader());
            return (TextView) viewClass
                    .getConstructor(Context.class, android.util.AttributeSet.class)
                    .newInstance(context, null);
        } catch (ReflectiveOperationException | ClassCastException ignored) {
            return new TextView(context);
        }
    }

    private static EditText createMiuixEditText(Context context) {
        try {
            Class<?> viewClass = Class.forName(
                    RecorderSymbols.MIUIX_EDIT_TEXT_CLASS, false, context.getClassLoader());
            return (EditText) viewClass
                    .getConstructor(Context.class, android.util.AttributeSet.class)
                    .newInstance(context, null);
        } catch (ReflectiveOperationException | ClassCastException ignored) {
            return new EditText(context);
        }
    }

    private static int filterAccent(Context context) {
        int color = context.getResources().getIdentifier("blue_level1", "color", RecorderSymbols.PACKAGE);
        return color != 0 ? context.getColor(color) : resolveColor(context, android.R.attr.colorAccent, 0xff3482ff);
    }

    private static int resolveColor(Context context, int attribute, int fallback) {
        TypedValue value = new TypedValue();
        if (!context.getTheme().resolveAttribute(attribute, value, true)) {
            return fallback;
        }
        if (value.resourceId != 0) {
            return context.getColorStateList(value.resourceId).getDefaultColor();
        }
        return value.data;
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00ffffff) | (alpha << 24);
    }

    private static void showMiuixSingleChoiceDialog(
            Context context,
            Resources resources,
            int titleId,
            String[] labels,
            int checked,
            IntConsumer onApply) {
        String title = resources.getString(titleId);
        String positive = resources.getString(R.string.apply);
        String negative = resources.getString(R.string.cancel);
        int[] selected = {checked};
        DialogInterface.OnClickListener itemListener = (dialog, which) -> selected[0] = which;
        DialogInterface.OnClickListener positiveListener = (dialog, which) -> onApply.accept(selected[0]);
        try {
            MiuixDialog dialog = new MiuixDialog(context, 0);
            dialog.set("mTitle", title);
            dialog.set("mItems", labels);
            dialog.set("mIsSingleChoice", true);
            dialog.set("mCheckedItem", checked);
            dialog.set("mOnClickListener", itemListener);
            dialog.set("mPositiveButtonText", positive);
            dialog.set("mPositiveButtonListener", positiveListener);
            dialog.set("mNegativeButtonText", negative);
            dialog.show();
            return;
        } catch (ReflectiveOperationException | RuntimeException exception) {
            Log.w(TAG, "MIUIX single-choice dialog unavailable", exception);
        }
        new AlertDialog.Builder(context)
                .setTitle(title)
                .setSingleChoiceItems(labels, checked, itemListener)
                .setPositiveButton(positive, positiveListener)
                .setNegativeButton(negative, null)
                .show();
    }

    private static Dialog showMiuixDialog(
            Context context,
            String title,
            View content,
            String positive,
            DialogInterface.OnClickListener listener,
            String negative) {
        try {
            MiuixDialog dialog = new MiuixDialog(context, 0);
            dialog.set("mTitle", title);
            dialog.set("mView", content);
            dialog.set("mPositiveButtonText", positive);
            dialog.set("mPositiveButtonListener", listener);
            dialog.set("mNegativeButtonText", negative);
            return dialog.show();
        } catch (ReflectiveOperationException | RuntimeException exception) {
            Log.w(TAG, "MIUIX content dialog unavailable", exception);
        }
        return new AlertDialog.Builder(context)
                .setTitle(title)
                .setView(content)
                .setPositiveButton(positive, listener)
                .setNegativeButton(negative, null)
                .show();
    }

    private static String durationDescription(Resources resources, FilterState state) {
        int seconds = Math.toIntExact(state.durationSeconds());
        return switch (state.durationOperator()) {
            case ALL -> resources.getString(R.string.filter_all);
            case LESS_THAN -> resources.getQuantityString(R.plurals.duration_value_less_than, seconds, seconds);
            case AT_LEAST -> resources.getQuantityString(R.plurals.duration_value_at_least, seconds, seconds);
        };
    }

    private static String dateDescription(Resources resources, FilterState state) {
        Long start = state.startTime();
        Long end = state.endTime() == null ? null : previousDay(state.endTime());
        if (start != null && end != null) {
            if (start.equals(end)) {
                return formatShortDate(start);
            }
            return resources.getString(
                    R.string.date_range,
                    formatShortDate(start),
                    isSameYear(start, end) ? formatShortMonthDay(end) : formatShortDate(end));
        }
        if (start != null) {
            return resources.getString(R.string.date_from, formatShortDate(start));
        }
        if (end != null) {
            return resources.getString(R.string.date_until, formatShortDate(end));
        }
        return resources.getString(R.string.date_any);
    }

    private static String formatShortDate(long time) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(time);
        return String.format(
                Locale.ROOT,
                "%04d/%d/%d",
                calendar.get(Calendar.YEAR),
                calendar.get(Calendar.MONTH) + 1,
                calendar.get(Calendar.DAY_OF_MONTH));
    }

    private static String formatShortMonthDay(long time) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(time);
        return String.format(
                Locale.ROOT,
                "%d/%d",
                calendar.get(Calendar.MONTH) + 1,
                calendar.get(Calendar.DAY_OF_MONTH));
    }

    private static boolean isSameYear(long first, long second) {
        Calendar firstDate = Calendar.getInstance();
        Calendar secondDate = Calendar.getInstance();
        firstDate.setTimeInMillis(first);
        secondDate.setTimeInMillis(second);
        return firstDate.get(Calendar.YEAR) == secondDate.get(Calendar.YEAR);
    }

    private static String formatDate(Resources resources, long time) {
        DateFormat format = DateFormat.getDateInstance(
                DateFormat.MEDIUM, resources.getConfiguration().getLocales().get(0));
        return format.format(new Date(time));
    }

    private static long dayStart(int year, int month, int day) {
        Calendar calendar = Calendar.getInstance();
        calendar.clear();
        calendar.set(year, month, day);
        return calendar.getTimeInMillis();
    }

    private static long currentDayStart() {
        Calendar calendar = Calendar.getInstance();
        return dayStart(
                calendar.get(Calendar.YEAR),
                calendar.get(Calendar.MONTH),
                calendar.get(Calendar.DAY_OF_MONTH));
    }

    private static long nextDay(long time) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(time);
        calendar.add(Calendar.DAY_OF_MONTH, 1);
        return calendar.getTimeInMillis();
    }

    private static long previousDay(long time) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(time);
        calendar.add(Calendar.DAY_OF_MONTH, -1);
        return calendar.getTimeInMillis();
    }

    private static void applyState(Context context, FilterState state) {
        FilterController.set(state);
        context.getContentResolver().notifyChange(RECORDS_URI, null, ContentResolver.NOTIFY_UPDATE);
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
