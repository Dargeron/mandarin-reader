package com.dargeron.mandarinreader.engine;

/** Something that can translate a batch of lines. */
public interface Translator {
    interface Sink {
        /** Called for each line once its English is certain to belong to it. */
        void accept(Batch.Line line, String english);
    }

    /** Lines that are not delivered count as not done; the caller sends them again. */
    void translate(EngineSpec engine, Batch batch, Sink sink) throws EngineFailure;

    /** Stops whatever is in flight. */
    void cancel();
}
