package com.jasongzy.mirecorderenhancer;

final class RecorderSymbols {
    private static boolean recorder820;

    static void selectHost(ClassLoader loader) {
        try {
            Class<?> build = Class.forName("com.android.soundrecorder.ai.airecorder.BuildConfig", false, loader);
            recorder820 = build.getField("VERSION_CODE").getInt(null) == 802000;
        } catch (ReflectiveOperationException ignored) {
            recorder820 = false;
        }
    }

    static boolean isRecorder820() {
        return recorder820;
    }

    static final String PACKAGE = "com.android.soundrecorder";
    static final String PROVIDER_CLASS = "com.android.soundrecorder.database.RecorderProvider";
    static final String ACTION_BAR_CLASS = "miuix.appcompat.internal.app.widget.ActionBarView";

    static final class Transcription {
        final String recordsFragment = isRecorder820() ? PACKAGE + ".fragment.M" : "o1.E";
        final String actionModeCallback = isRecorder820() ? PACKAGE + ".fragment.J" : "o1.B";
        final String recordAdapter = isRecorder820() ? "X" : "Z";
        final String contextMenuInfo = isRecorder820() ? "J1.b" : "I1.b";
        final String recordAtPosition = isRecorder820() ? "G" : "J";
        final String selectedRecords = isRecorder820() ? "F" : "I";
        final String recognitionUtils = isRecorder820() ? "I1.V" : "H1.M";
        final String languages = isRecorder820() ? "x" : "v";
        final String languageTypes = isRecorder820() ? "w" : "u";
        final String service = isRecorder820() ? "D" : "u";
        final String reloadTranscripts = isRecorder820() ? "Z" : "B";
        final String enqueue = isRecorder820() ? "F" : "J";
        final String config = isRecorder820() ? PACKAGE + ".playback.d" : "T0.a";
        final String configPath = isRecorder820() ? "d" : "c";
        final String configSha1 = isRecorder820() ? "f" : "e";
    }

    static final String CALLBACK_FRAGMENT_FIELD = "f";
    static final String CONTEXT_MENU_POSITION_FIELD = "a";

    static final String RECOGNITION_DIALOG_BUILDER_CLASS = "O4.a";
    static final String RECOGNITION_OVERLAY_CLASS = "Q1.j";
    static final String RECOGNITION_OVERLAY_SELECT_CLASS = "Q1.i";
    static final String RECOGNITION_OVERLAY_CANCEL_CLASS = "Q1.h";
    static final String RECOGNITION_TASK_CLASS =
            "com.android.soundrecorder.newrecognize.AsrTask";
    static final String RECOGNITION_CONFIG_LANGUAGE_FIELD = "a";
    static final String RECOGNITION_DIALOG_TITLE_FIELD = "c";
    static final String RECOGNITION_DIALOG_CANCEL_FIELD = "d";
    static final String RECOGNITION_DIALOG_ITEMS_FIELD = "e";
    static final String RECOGNITION_DIALOG_ITEM_LISTENER_FIELD = "f";
    static final String RECOGNITION_DIALOG_CANCELABLE_FIELD = "j";
    static final String RECOGNITION_DIALOG_CREATE_METHOD = "a";

    static final String MIUIX_MENU_BUILDER_CLASS =
            "miuix.appcompat.internal.view.menu.MenuBuilder";
    static final String MENU_PRESENTER_CONTEXT_FIELD = "b";
    static final String MENU_PRESENTER_HOST_FIELD = "K";
    static final String POPUP_ITEM_LAYOUT_FIELD = "k";
    static final String MIUIX_DIALOG_BUILDER_CLASS = "miuix.appcompat.app.k";
    static final class Filter {
        final String actionPresenter = isRecorder820() ? "I0" : "h";
        final String popupPresenter = "miuix.appcompat.internal.view.menu." + (isRecorder820() ? "j" : "i");
        final String popupShow = isRecorder820() ? "f" : "g";
        final String dialogTitle = isRecorder820() ? "x" : "w";
        final String dialogContent = isRecorder820() ? "y" : "x";
        final String dialogSingleChoice = isRecorder820() ? "u" : "t";
        final String dialogPositive = isRecorder820() ? "t" : "s";
        final String dialogNegative = isRecorder820() ? "m" : "l";
        final String dialogShow = isRecorder820() ? "z" : "y";
        final Class<?> buttonText = isRecorder820() ? CharSequence.class : String.class;
    }

    static final String MIUIX_TEXT_VIEW_CLASS = "miuix.appcompat.widget.TextView";
    static final String MIUIX_EDIT_TEXT_CLASS = "miuix.androidbasewidget.widget.EditText";
    static final String MIUIX_CALENDAR_PICKER_CLASS =
            "miuix.pickerwidget.widget.Calendar.CalendarDatePicker";

    private RecorderSymbols() {}
}
