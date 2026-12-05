package com.jasongzy.mirecorderenhancer;

import android.content.ContentResolver;
import android.content.Context;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;

import java.util.Set;

final class TranscriptRemoval {
    private TranscriptRemoval() {}

    static int remove(Context context, Set<String> hashes) throws ReflectiveOperationException {
        Class<?> type = context.getClassLoader().loadClass("com.android.soundrecorder.database.q");
        SQLiteOpenHelper helper = (SQLiteOpenHelper) type.getMethod("c", Context.class).invoke(null, context);
        SQLiteDatabase db = helper.getWritableDatabase();
        int removed = 0;
        db.beginTransaction();
        try {
            for (String hash : hashes) {
                String[] args = {hash};
                // Results are shared by SHA-1 across recordings with identical audio.
                if (DatabaseUtils.queryNumEntries(db, "records", "sha1=?", args) != 1
                        || DatabaseUtils.queryNumEntries(db, "ai_recognize_queue", "sha1=? AND state=0", args) != 0
                        || DatabaseUtils.queryNumEntries(db, "summary", "sha1=? AND state=1", args) != 0) {
                    continue;
                }
                if (db.delete("recognition_sentence", "sha1=?", args) == 0) {
                    continue;
                }
                db.delete("translation_sentence", "sha1=?", args);
                db.delete("summary", "sha1=?", args);
                db.delete("ai_recognize_queue", "sha1=?", args);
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
}
