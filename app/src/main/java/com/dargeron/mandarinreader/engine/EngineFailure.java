package com.dargeron.mandarinreader.engine;

import java.io.IOException;

/** A request that did not work, sorted by what the queue should do about it. */
public final class EngineFailure extends IOException {
    public enum Kind {
        /** Slow down and try again after waitMillis. */
        BUSY,
        /** Nothing more from this engine until waitMillis has passed: a daily or monthly quota. */
        EXHAUSTED,
        /** The key, account or model needs the user's attention. */
        SETUP,
        /** The service refused this request, but might take a smaller or different one. */
        REJECTED,
        /** The service failed; worth trying again. */
        SERVER,
        /** No usable connection. */
        NETWORK,
        /** The service declined to process this text. */
        DECLINED
    }

    public final Kind kind;
    public final long waitMillis;
    /** What the service said, for the Details control. */
    public final String detail;

    public EngineFailure(Kind kind, String message, long waitMillis, String detail) {
        super(message);
        this.kind = kind;
        this.waitMillis = waitMillis;
        this.detail = detail == null ? "" : detail.length() > 600 ? detail.substring(0, 600) : detail;
    }
}
