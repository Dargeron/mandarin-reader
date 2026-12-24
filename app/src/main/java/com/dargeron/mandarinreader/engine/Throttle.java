package com.dargeron.mandarinreader.engine;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Decides when the next request to one engine may start. Starts from the documented limits and then
 * follows the service: a 429 halves the number of requests in flight and sets a pause; a run of
 * successes raises it again.
 */
public final class Throttle {
    private static final long WINDOW = 61_000;
    private record Sent(long at, int tokens) {}

    private final EngineSpec engine;
    private final Deque<Sent> recent = new ArrayDeque<>();
    private int tokens;
    private int inFlight;
    private double limit;
    private int streak;
    private int failures;
    private long pausedUntil;

    public Throttle(EngineSpec engine) {
        this.engine = engine;
        limit = engine.parallel();
    }

    /** Starts a request and returns 0, or returns how long to wait; -1 means until one of them finishes. */
    public synchronized long tryStart(int estimate, long now) {
        if (now < pausedUntil) return pausedUntil - now;
        if (inFlight >= Math.max(1, (int) limit)) return -1;
        while (!recent.isEmpty() && now - recent.peekFirst().at() >= WINDOW) tokens -= recent.pollFirst().tokens();
        if (engine.perMinute() > 0 && recent.size() >= engine.perMinute()) {
            return recent.peekFirst().at() + WINDOW - now;
        }
        if (engine.tokensPerMinute() > 0 && !recent.isEmpty() && tokens + estimate > engine.tokensPerMinute()) {
            int excess = tokens + estimate - engine.tokensPerMinute();
            for (Sent sent : recent) {
                excess -= sent.tokens();
                if (excess <= 0) return sent.at() + WINDOW - now;
            }
            return recent.peekLast().at() + WINDOW - now;
        }
        recent.addLast(new Sent(now, estimate));
        tokens += estimate;
        inFlight++;
        return 0;
    }

    public synchronized void succeeded() {
        inFlight--;
        failures = 0;
        if (++streak >= 4 && limit < engine.parallel()) {
            limit = Math.min(engine.parallel(), limit + 1);
            streak = 0;
        }
    }

    /** @return how many requests in a row have now failed for want of a connection or a working service */
    public synchronized int failed(EngineFailure failure, long now) {
        inFlight--;
        streak = 0;
        switch (failure.kind) {
            case BUSY -> {
                limit = Math.max(1, limit / 2);
                failures++;
                pause(failure.waitMillis > 0 ? failure.waitMillis + 250 : backoff(), now);
            }
            case SERVER, NETWORK -> {
                failures++;
                pause(Math.max(failure.waitMillis, backoff()), now);
            }
            default -> { }
        }
        return failures;
    }

    public synchronized void cancelled() {
        inFlight--;
    }

    public synchronized long pausedFor(long now) {
        return Math.max(0, pausedUntil - now);
    }

    /** Forget the pause, for when the connection comes back or the user asks to go on. */
    public synchronized void resume() {
        pausedUntil = 0;
        failures = 0;
    }

    private void pause(long millis, long now) {
        pausedUntil = Math.max(pausedUntil, now + millis);
    }

    private long backoff() {
        long base = Math.min(60_000, 1_000L << Math.min(6, Math.max(0, failures - 1)));
        return base / 2 + (long) (Math.random() * base / 2);
    }
}
