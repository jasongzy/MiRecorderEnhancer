package com.jasongzy.mirecorderenhancer;

import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

record RecorderDatabase(SQLiteOpenHelper helper, boolean derivedResults, long schemaVersion) {
    private static final Map<String, Set<String>> BASE = Map.of(
            "records", Set.of("sha1"),
            "ai_recognize_queue", Set.of("_id", "sha1", "state", "externalUrl", "resultFlag"),
            "recognition_sentence", Set.of("sha1", "content", "sentence"),
            "translation_sentence", Set.of("sha1", "translation_result"),
            "summary", Set.of("sha1", "state", "summary_result"),
            "mark_points", Set.of("file_sha1"));
    private static final Map<String, Set<String>> DERIVED = Map.of(
            "outline_summary", Set.of("sha1", "state", "outline_result"),
            "transcription_content", Set.of("file_sha1", "seq", "chunk"),
            "transcription_records", Set.of("file_sha1", "original_content"),
            "polish_result", Set.of("file_sha1", "sentence", "content"),
            "polish_status", Set.of("file_sha1", "state"));
    // These hash-keyed tables belong to recordings, cloud sync and the legacy recognition engine.
    private static final Set<String> UNTOUCHED = Set.of("audio_recognize", "audio_recognize_queue",
            "camera_photo", "deleted_local_records", "recognize_order", "recognize_text");

    static RecorderDatabase inspect(Context app, Map<String, String> symbols) {
        String owner = symbols.get("db.helper");
        if (owner == null) return null;
        try {
            Class<?> type = app.getClassLoader().loadClass(owner.substring(1, owner.length() - 1).replace('/', '.'));
            SQLiteOpenHelper helper = (SQLiteOpenHelper) type.getMethod(symbols.get("db.factory"), Context.class)
                    .invoke(null, app);
            if (!"record.db".equals(helper.getDatabaseName())) return null;
            SQLiteDatabase db = helper.getReadableDatabase();
            if (db.isReadOnly()) return null;
            long version = schemaVersion(db);
            Map<String, Set<String>> columns = new HashMap<>();
            try (Cursor cursor = db.rawQuery("SELECT m.name,p.name FROM sqlite_master m "
                    + "JOIN pragma_table_info(m.name) p WHERE m.type='table'", null)) {
                while (cursor.moveToNext()) {
                    String table = cursor.getString(0);
                    String column = cursor.getString(1);
                    if (BASE.containsKey(table) || DERIVED.containsKey(table)) {
                        columns.computeIfAbsent(table, key -> new HashSet<>()).add(column);
                    } else if ((column.equals("sha1") || column.equals("file_sha1")) && !UNTOUCHED.contains(table)) {
                        return null;
                    }
                }
            }
            if (!hasColumns(columns, BASE)) return null;
            Set<String> marks = columns.get("mark_points");
            boolean derived = marks.contains("mark_summary_state") || marks.contains("mark_summary_result")
                    || DERIVED.keySet().stream().anyMatch(columns::containsKey);
            if (derived && (!hasColumns(columns, DERIVED)
                    || !marks.containsAll(Set.of("mark_summary_state", "mark_summary_result")))) return null;
            return new RecorderDatabase(helper, derived, version);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w("MiRecorderEnhancer", "Unable to inspect recorder database", error);
            return null;
        }
    }

    private static boolean hasColumns(Map<String, Set<String>> actual, Map<String, Set<String>> required) {
        return required.entrySet().stream().allMatch(entry ->
                actual.getOrDefault(entry.getKey(), Set.of()).containsAll(entry.getValue()));
    }

    static long schemaVersion(SQLiteDatabase db) {
        return DatabaseUtils.longForQuery(db, "PRAGMA schema_version", null);
    }
}
