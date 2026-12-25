package com.dargeron.mandarinreader.engine;

import com.dargeron.mandarinreader.engine.EngineFailure.Kind;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.common.model.RemoteModelManager;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.TranslateRemoteModel;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.TranslatorOptions;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Google ML Kit. Needs no account; the model is downloaded once and then works without a connection. */
public final class DeviceTranslator implements Translator {
    /** Lines handed over ahead of time, so that the model never waits for the next one. */
    private static final int AHEAD = 6;
    private static final TranslateRemoteModel CHINESE = new TranslateRemoteModel.Builder(TranslateLanguage.CHINESE).build();

    private com.google.mlkit.nl.translate.Translator translator;
    private boolean ready;
    private volatile boolean cancelled;

    private record Pending(Batch.Line line, Task<String> result) {}

    public static Task<Boolean> downloaded() {
        return RemoteModelManager.getInstance().isModelDownloaded(CHINESE);
    }

    /** Downloads the model if it is not here yet, and loads it. */
    public synchronized void prepare() throws EngineFailure {
        if (ready) return;
        try {
            if (translator == null) {
                translator = Translation.getClient(new TranslatorOptions.Builder()
                        .setSourceLanguage(TranslateLanguage.CHINESE).setTargetLanguage(TranslateLanguage.ENGLISH).build());
            }
            Tasks.await(translator.downloadModelIfNeeded(new DownloadConditions.Builder().build()), 10, TimeUnit.MINUTES);
            // The first translation loads the model; do that before the clock starts.
            Tasks.await(translator.translate("你好。"), 60, TimeUnit.SECONDS);
            ready = true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new EngineFailure(Kind.NETWORK, "The download was interrupted.", 0, "");
        } catch (ExecutionException | TimeoutException | RuntimeException e) {
            throw new EngineFailure(Kind.SETUP, "The on-device model could not be set up. The first download needs about 30 MB "
                    + "of space and a connection to Google’s servers.", 0, String.valueOf(e));
        }
    }

    @Override public void translate(EngineSpec engine, Batch batch, Sink sink) throws EngineFailure {
        cancelled = false;
        prepare();
        Deque<Pending> pending = new ArrayDeque<>();
        int next = 0;
        while (next < batch.size() || !pending.isEmpty()) {
            if (cancelled) throw new EngineFailure(Kind.NETWORK, "Stopped.", 0, "");
            while (next < batch.size() && pending.size() < AHEAD) {
                Batch.Line line = batch.lines().get(next++);
                pending.addLast(new Pending(line, translator.translate(line.text())));
            }
            Pending first = pending.pollFirst();
            try {
                String english = Tasks.await(first.result(), 40, TimeUnit.SECONDS);
                if (english != null && !english.isBlank()) sink.accept(first.line(), english.trim());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new EngineFailure(Kind.NETWORK, "Stopped.", 0, "");
            } catch (ExecutionException | TimeoutException e) {
                throw new EngineFailure(Kind.REJECTED, "The on-device translator failed on a line.", 0, String.valueOf(e));
            }
        }
    }

    @Override public void cancel() {
        cancelled = true;
    }
}
