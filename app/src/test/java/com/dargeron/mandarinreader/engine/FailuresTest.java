package com.dargeron.mandarinreader.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.dargeron.mandarinreader.engine.EngineFailure.Kind;

import org.junit.Test;

import java.time.Instant;

public class FailuresTest {
    private static final long NOW = Instant.parse("2026-12-24T06:25:00Z").toEpochMilli();

    private static EngineFailure read(String engine, int status, String body, String retryAfter) {
        return Failures.fromStatus(Engines.get(engine), status, body, retryAfter, null, NOW);
    }

    @Test public void tellsABusyMinuteFromAnEmptyDay() {
        EngineFailure minute = read("gemini", 429, "{\"error\":{\"details\":[{\"quotaId\":\"GenerateRequestsPerMinutePerProjectPerModel-FreeTier\"},"
                + "{\"retryDelay\": \"23s\"}]}}", null);
        assertEquals(Kind.BUSY, minute.kind);
        assertEquals(23_000, minute.waitMillis);

        EngineFailure day = read("gemini", 429, "{\"error\":{\"details\":[{\"quotaId\":\"GenerateRequestsPerDayPerProjectPerModel-FreeTier\"}]}}", null);
        assertEquals(Kind.EXHAUSTED, day.kind);
        // Midnight in California is 08:00 UTC in winter, plus a minute.
        assertEquals(Instant.parse("2026-12-24T08:01:00Z").toEpochMilli(), NOW + day.waitMillis);
    }

    @Test public void readsEveryWayOfSayingWait() {
        assertEquals(7_000, read("groq", 429, "", "7").waitMillis);
        assertEquals(60_000, read("groq", 429, "", "Thu, 24 Dec 2026 06:26:00 GMT").waitMillis);
        EngineFailure groq = read("groq", 429, "Rate limit reached on tokens per day (TPD). Please try again in 7m12.5s.", null);
        assertEquals(Kind.EXHAUSTED, groq.kind);
        assertEquals(432_500, groq.waitMillis);
        assertEquals(Kind.EXHAUSTED, read("cloudflare", 429, "you have used up your daily free allocation of 10,000 neurons", null).kind);
    }

    @Test public void asksForHelpOnlyWhenHelpIsNeeded() {
        assertEquals(Kind.SETUP, read("luna", 401, "bad key", null).kind);
        assertEquals(Kind.SETUP, read("gemini", 400, "API key not valid. Please pass a valid API key.", null).kind);
        assertTrue(read("gemini", 400, "User location is not supported for the API use.", null).getMessage().contains("not offered where"));
        assertEquals(Kind.SETUP, read("luna", 429, "{\"code\":\"insufficient_quota\"}", null).kind);
        assertEquals(Kind.SERVER, read("luna", 503, "overloaded", null).kind);
        assertEquals(Kind.REJECTED, read("groq", 413, "Request too large", null).kind);
    }
}
