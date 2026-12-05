package com.jasongzy.mirecorderenhancer;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;

import java.util.Set;

final class TranscriptRemoval {
    private TranscriptRemoval() {}

    static int remove(Context context, Set<String> hashes) throws ReflectiveOperationException {
        boolean recorder820 = RecorderSymbols.isRecorder820();
        Class<?> type = context.getClassLoader().loadClass(RecorderSymbols.PACKAGE + ".database."
                + (recorder820 ? "v" : "q"));
        SQLiteOpenHelper helper = (SQLiteOpenHelper) type.getMethod(recorder820 ? "e" : "c", Context.class)
                .invoke(null, context);
        SQLiteDatabase db = helper.getWritableDatabase();
        int removed = 0;
        db.beginTransaction();
        try {
            for (String hash : hashes) {
                String[] args = {hash};
                // Results are shared by SHA-1 across recordings with identical audio.
                if (DatabaseUtils.queryNumEntries(db, "records", "sha1=?", args) != 1
                        || DatabaseUtils.queryNumEntries(db, "ai_recognize_queue", "sha1=? AND state=0", args) != 0
                        || DatabaseUtils.queryNumEntries(db, "summary", "sha1=? AND state=1", args) != 0
                        || (recorder820 && hasActiveDerivedTask(db, args))) {
                    continue;
                }
                if (db.delete("recognition_sentence", "sha1=?", args) == 0) {
                    continue;
                }
                db.delete("translation_sentence", "sha1=?", args);
                db.delete("summary", "sha1=?", args);
                db.delete("ai_recognize_queue", "sha1=?", args);
                if (recorder820) {
                    clearDerivedResults(db, args);
                }
                removed++;
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        if (removed > 0) {
            context.getContentResolver().notifyChange(Uri.parse("content://records/recognition_sentence"), null, ContentResolver.NOTIFY_DELETE);
            context.getContentResolver().notifyChange(Uri.parse("content://records/records"), null,
                    ContentResolver.NOTIFY_UPDATE);
        }
        return removed;
    }

    private static boolean hasActiveDerivedTask(SQLiteDatabase db, String[] args) {
        return DatabaseUtils.queryNumEntries(db, "outline_summary", "sha1=? AND state=1", args) != 0
                || DatabaseUtils.queryNumEntries(db, "polish_status", "file_sha1=? AND state=1", args) != 0
                || DatabaseUtils.queryNumEntries(db, "mark_points", "file_sha1=? AND mark_summary_state=1", args) != 0;
    }

    private static void clearDerivedResults(SQLiteDatabase db, String[] args) {
        db.delete("outline_summary", "sha1=?", args);
        for (String table : new String[] {"transcription_content", "transcription_records", "polish_result", "polish_status"}) {
            db.delete(table, "file_sha1=?", args);
        }
        ContentValues reset = new ContentValues();
        reset.putNull("mark_summary_result");
        reset.put("mark_summary_state", 0);
        db.update("mark_points", reset, "file_sha1=? AND (mark_summary_result IS NOT NULL OR mark_summary_state!=0)", args);
    }
}
