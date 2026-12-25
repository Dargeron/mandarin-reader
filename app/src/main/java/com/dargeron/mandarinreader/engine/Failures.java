package com.dargeron.mandarinreader.engine;

import com.dargeron.mandarinreader.engine.EngineFailure.Kind;
import com.dargeron.mandarinreader.engine.EngineSpec.Reset;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads an HTTP error the way the queue needs it: wait a little, wait for the quota, or ask the user. */
final class Failures {
    private static final Pattern RETRY_DELAY = Pattern.compile("\"retryDelay\"\\s*:\\s*\"([\\d.]+)s\"");
    private static final Pattern TRY_AGAIN = Pattern.compile("try again in (?:(\\d+)h)?(?:(\\d+)m(?!s))?(?:([\\d.]+)s)?");
    private static final Pattern DAILY = Pattern.compile(
            "per ?day|perday|per-day|\\((?:tpd|rpd)\\)|daily|per month|monthly|neurons", Pattern.CASE_INSENSITIVE);
    /** A wait longer than this is a used-up quota, not a busy minute. */
    private static final long LONG_WAIT = 10 * 60_000L;

    private Failures() {}

    static EngineFailure fromStatus(EngineSpec engine, int status, String answer, String retryAfter,
                                    String resetHeader, long now) {
        String name = engine.name();
        String lower = answer.toLowerCase(Locale.ROOT);
        String detail = "HTTP " + status + "\n" + answer.trim();
        if (lower.contains("location is not supported") || lower.contains("unsupported_country")) {
            return new EngineFailure(Kind.SETUP, name + " is not offered where you are connecting from.", 0, detail);
        }
        if (status == 402 || lower.contains("insufficient_quota") || lower.contains("insufficient balance")) {
            return new EngineFailure(Kind.SETUP, name + " reports that the account has no credit left.", 0, detail);
        }
        if (status == 429) {
            long wait = wait(lower, answer, retryAfter, resetHeader, now);
            if (DAILY.matcher(lower).find() || wait > LONG_WAIT) {
                long reset = engine.reset() == Reset.ROLLING ? (wait > 0 ? wait : 60 * 60_000L) : untilReset(engine.reset(), now);
                return new EngineFailure(Kind.EXHAUSTED, name + " has reached its quota.", reset, detail);
            }
            return new EngineFailure(Kind.BUSY, name + " asked for a pause.", wait, detail);
        }
        if (status == 401 || status == 403 || lower.contains("api_key_invalid") || lower.contains("api key not valid")) {
            return new EngineFailure(Kind.SETUP, name + " did not accept the API key.", 0, detail);
        }
        if (status == 404) {
            return new EngineFailure(Kind.SETUP, name + " could not find the model “" + engine.model() + "”.", 0, detail);
        }
        if (status == 408 || status == 409 || status >= 500) {
            return new EngineFailure(Kind.SERVER, name + " is having trouble (HTTP " + status + ").",
                    wait(lower, answer, retryAfter, null, now), detail);
        }
        boolean mayPassSmaller = status == 400 || status == 413 || status == 422;
        return new EngineFailure(mayPassSmaller ? Kind.REJECTED : Kind.SETUP,
                name + " rejected the request (HTTP " + status + ").", 0, detail);
    }

    private static long wait(String lower, String answer, String retryAfter, String resetHeader, long now) {
        if (retryAfter != null) {
            String value = retryAfter.trim();
            try {
                return Math.max(0, Math.round(Double.parseDouble(value) * 1000));
            } catch (NumberFormatException notSeconds) {
                try {
                    Instant at = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                    return Math.max(0, at.toEpochMilli() - now);
                } catch (DateTimeParseException ignored) {
                    // Neither form: fall through to the body.
                }
            }
        }
        Matcher delay = RETRY_DELAY.matcher(answer);
        if (delay.find()) return Math.round(Double.parseDouble(delay.group(1)) * 1000);
        Matcher again = TRY_AGAIN.matcher(lower);
        if (again.find()) {
            double seconds = part(again.group(1)) * 3600 + part(again.group(2)) * 60 + part(again.group(3));
            if (seconds > 0) return Math.round(seconds * 1000);
        }
        if (resetHeader != null) {
            try {
                long at = Long.parseLong(resetHeader.trim());
                if (at > now) return at - now;
            } catch (NumberFormatException ignored) {
                // Some services send a duration here; the body or the throttle's own back-off covers those.
            }
        }
        return 0;
    }

    private static double part(String number) {
        return number == null || number.isEmpty() ? 0 : Double.parseDouble(number);
    }

    static long untilReset(Reset reset, long now) {
        ZoneId zone = ZoneId.of(reset == Reset.MIDNIGHT_PACIFIC ? "America/Los_Angeles" : "UTC");
        ZonedDateTime local = Instant.ofEpochMilli(now).atZone(zone);
        long midnight = local.toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        // A minute of grace: clocks differ, and a quota that is not quite back would cost a whole day.
        return midnight - now + 60_000;
    }
}
