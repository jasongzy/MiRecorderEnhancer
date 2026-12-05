package com.jasongzy.mirecorderenhancer;

import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Message;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedModule;

final class TranscriptionCancellation {
    private static final String TAG = "MiRecorderEnhancer";
    private static final Uri QUEUE = Uri.parse("content://records/ai_recognize_queue");
    private static final String PENDING = "state<1 AND COALESCE(externalUrl,'')='' AND sha1<>''";
    private static final String TOKEN = "com.jasongzy.mirecorderenhancer.cancelTranscription";
    private static final String SERVICE = "com.android.soundrecorder.newrecognize.service.AsrService";
    private static final int CANCEL = IBinder.FIRST_CALL_TRANSACTION;
    private static final int BATCH_SIZE = 32;

    private TranscriptionCancellation() {}

    private static String existingResult() {
        String sentence = "(length(content)>0 OR length(NULLIF(trim(sentence),'[]'))>0)";
        String risk = "COALESCE(resultFlag,0)>0"
                + exists("recognition_sentence", "sha1", sentence)
                + exists("translation_sentence", "sha1", "length(translation_result)>0")
                + exists("summary", "sha1", "length(summary_result)>0");
        if (RecorderSymbols.isRecorder820()) {
            // The recorder stores even an empty transcript as a 20-byte gzip stream.
            risk += exists("polish_result", "file_sha1", sentence)
                    + exists("transcription_content", "file_sha1", "seq=0 AND length(chunk)>20")
                    + exists("transcription_records", "file_sha1", "length(original_content)>0")
                    + exists("outline_summary", "sha1", "length(outline_result)>0");
        }
        return "(" + risk + ")";
    }

    private static String exists(String table, String column, String condition) {
        return " OR EXISTS (SELECT 1 FROM " + table + " WHERE " + column + "=ai_recognize_queue.sha1 AND "
                + condition + ")";
    }

    private record Target(long id, String hash, boolean atRisk) {}

    record Snapshot(List<Target> targets, int atRisk) {
        int size() {
            return targets.size();
        }
    }

    record Result(int cancelled, int skipped, int failed) {}

    static boolean hasPending(Context context) {
        try (Cursor cursor = context.getContentResolver().query(
                QUEUE, new String[] {"_id"}, PENDING, null, "_id LIMIT 1")) {
            return Objects.requireNonNull(cursor).moveToFirst();
        }
    }

    static Snapshot snapshot(Context context) {
        List<Target> targets = new ArrayList<>();
        int atRisk = 0;
        try (Cursor cursor = context.getContentResolver().query(
                QUEUE, new String[] {"_id", "sha1", existingResult()}, PENDING, null, "_id")) {
            while (Objects.requireNonNull(cursor).moveToNext()) {
                boolean risk = cursor.getInt(2) != 0;
                targets.add(new Target(cursor.getLong(0), cursor.getString(1), risk));
                if (risk) {
                    atRisk++;
                }
            }
        }
        return new Snapshot(List.copyOf(targets), atRisk);
    }

    static Result cancel(Context context, Snapshot snapshot) {
        Context app = context.getApplicationContext();
        CompletableFuture<IBinder> connected = new CompletableFuture<>();
        ServiceConnection connection = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                connected.complete(service);
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                connected.completeExceptionally(new IllegalStateException("Recorder service disconnected"));
            }

            @Override
            public void onNullBinding(ComponentName name) {
                onServiceDisconnected(name);
            }

            @Override
            public void onBindingDied(ComponentName name) {
                onServiceDisconnected(name);
            }
        };
        Intent intent = new Intent(TOKEN).setClassName(RecorderSymbols.PACKAGE, SERVICE);
        try {
            if (!app.bindService(intent, connection, Context.BIND_AUTO_CREATE)) {
                throw new IllegalStateException("Unable to bind recorder cancellation service");
            }
            IBinder binder = connected.get(15, TimeUnit.SECONDS);
            if (!TOKEN.equals(binder.getInterfaceDescriptor())) {
                throw new IllegalStateException("Recorder cancellation hook is unavailable");
            }
            return cancel(binder, snapshot);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Recorder cancellation interrupted", exception);
        } catch (ExecutionException | TimeoutException | RemoteException exception) {
            throw new IllegalStateException("Unable to connect to recorder cancellation service", exception);
        } finally {
            app.unbindService(connection);
        }
    }

    private static Result cancel(IBinder binder, Snapshot snapshot) {
        int cancelled = 0;
        int skipped = 0;
        for (int start = 0; start < snapshot.size(); start += BATCH_SIZE) {
            List<Target> batch = snapshot.targets.subList(start, Math.min(snapshot.size(), start + BATCH_SIZE));
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(TOKEN);
                data.writeInt(batch.size());
                for (Target target : batch) {
                    data.writeLong(target.id);
                    data.writeString(target.hash);
                    data.writeBoolean(target.atRisk);
                }
                if (!binder.transact(CANCEL, data, reply, 0)) {
                    throw new IllegalStateException("Recorder cancellation hook is unavailable");
                }
                reply.readException();
                cancelled += reply.readInt();
                skipped += reply.readInt();
            } catch (RemoteException | RuntimeException exception) {
                Log.e(TAG, "Transcription cancellation request failed", exception);
                break;
            } finally {
                reply.recycle();
                data.recycle();
            }
        }
        return new Result(cancelled, skipped, snapshot.size() - cancelled - skipped);
    }

    static void install(XposedModule module, ClassLoader loader) throws ReflectiveOperationException {
        Class<?> serviceClass = loader.loadClass(SERVICE);
        Field handlerField = serviceClass.getField("a");
        Field managerField = loader.loadClass(RecorderSymbols.isRecorder820() ? "t1.u" : "v1.l").getField("a");
        Field queueField = managerField.getType().getField("a");
        Field currentField = managerField.getType().getField("g");
        Class<?> taskClass = loader.loadClass(RecorderSymbols.RECOGNITION_TASK_CLASS);
        Field hashField = taskClass.getField("f");
        Field uriField = taskClass.getField("b");
        Field statusField = taskClass.getField("d");
        Class<?> messages = loader.loadClass(SERVICE + "HandlerMsgType");
        int stop = ((Enum<?>) messages.getField("STOP_ASR_TASK").get(null)).ordinal();
        int reload = ((Enum<?>) messages.getField("LOAD_ASR_TASKS").get(null)).ordinal();
        Method bind = serviceClass.getDeclaredMethod("onBind", Intent.class);
        module.hook(bind).intercept(chain -> {
            Intent intent = (Intent) chain.getArg(0);
            if (intent == null || !TOKEN.equals(intent.getAction())) {
                return chain.proceed();
            }
            Service service = (Service) chain.getThisObject();
            Handler handler = (Handler) handlerField.get(service);
            return new Binder(TOKEN) {
                @Override
                protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
                    if (code != CANCEL) {
                        return super.onTransact(code, data, reply, flags);
                    }
                    return receive(data, reply, handler, targets -> cancelTargets(
                            service, handler, managerField.get(null), queueField, currentField, hashField, uriField,
                            statusField, stop, reload, targets));
                }
            };
        });
    }

    @FunctionalInterface
    private interface BatchOperation {
        Result cancel(List<Target> targets) throws ReflectiveOperationException;
    }

    private static boolean receive(Parcel data, Parcel reply, Handler handler, BatchOperation operation) {
        if (Binder.getCallingUid() != Process.myUid()) {
            throw new SecurityException("Cancellation requires the recorder UID");
        }
        data.enforceInterface(TOKEN);
        int count = data.readInt();
        if (count < 1 || count > BATCH_SIZE) {
            throw new IllegalArgumentException("Invalid cancellation batch size");
        }
        List<Target> targets = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            targets.add(new Target(data.readLong(), data.readString(), data.readBoolean()));
        }
        data.enforceNoDataAvail();
        AtomicBoolean started = new AtomicBoolean();
        FutureTask<Result> work = new FutureTask<>(() -> {
            if (!started.compareAndSet(false, true)) {
                return new Result(0, 0, count);
            }
            return operation.cancel(targets);
        });
        if (!handler.post(work)) {
            throw new IllegalStateException("Recorder transcription handler has stopped");
        }
        Result result;
        try {
            try {
                result = work.get(30, TimeUnit.SECONDS);
            } catch (TimeoutException exception) {
                if (started.compareAndSet(false, true)) {
                    handler.removeCallbacks(work);
                    throw new IllegalStateException("Recorder transcription handler did not respond", exception);
                }
                result = work.get();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Cancellation interrupted", exception);
        } catch (ExecutionException exception) {
            throw new IllegalStateException("Recorder cancellation failed", exception.getCause());
        }
        reply.writeNoException();
        reply.writeInt(result.cancelled);
        reply.writeInt(result.skipped);
        return true;
    }

    private static Result cancelTargets(Service service, Handler handler, Object manager, Field queueField,
            Field currentField, Field hashField, Field uriField, Field statusField, int stop, int reload,
            List<Target> targets) throws ReflectiveOperationException {
        BlockingQueue<?> queue = (BlockingQueue<?>) queueField.get(manager);
        Object active = currentField.get(manager);
        if (active != null) {
            Object activeHash = hashField.get(active);
            targets.sort(Comparator.comparing(target -> target.hash.equals(activeHash)));
        }
        int cancelled = 0;
        int skipped = 0;
        for (Target target : targets) {
            try {
                Object current = currentField.get(manager);
                if (current != null && target.hash.equals(hashField.get(current))
                        && (uriField.get(current) != null || statusField.getInt(current) == 2)) {
                    skipped++;
                    continue;
                }
                List<Object> waiting = new ArrayList<>();
                boolean external = false;
                for (Object task : queue) {
                    if (target.hash.equals(hashField.get(task))) {
                        external |= uriField.get(task) != null;
                        waiting.add(task);
                    }
                }
                // The host stops by SHA-1 only. Never stop a shared task or a newly completed one.
                String where = PENDING + " AND _id=? AND sha1=?"
                        + " AND NOT EXISTS (SELECT 1 FROM ai_recognize_queue other"
                        + " WHERE other.sha1=ai_recognize_queue.sha1 AND other._id<>ai_recognize_queue._id)"
                        + (target.atRisk ? "" : " AND NOT " + existingResult());
                if (external || service.getContentResolver().delete(QUEUE, where,
                        new String[] {Long.toString(target.id), target.hash}) != 1) {
                    skipped++;
                    continue;
                }
                // STOP_ASR_TASK only removes one queued copy and prioritizes the current task.
                queue.removeAll(waiting);
                Message message = Message.obtain(handler, stop, target.hash);
                try {
                    handler.dispatchMessage(message);
                } finally {
                    message.recycle();
                }
                cancelled++;
            } catch (ReflectiveOperationException | RuntimeException exception) {
                Log.e(TAG, "Unable to cancel a transcription", exception);
            }
        }
        if (cancelled > 0) {
            handler.sendEmptyMessage(reload);
        }
        return new Result(cancelled, skipped, targets.size() - cancelled - skipped);
    }
}
