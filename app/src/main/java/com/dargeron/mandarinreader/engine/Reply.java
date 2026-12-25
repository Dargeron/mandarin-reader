package com.dargeron.mandarinreader.engine;

import com.dargeron.mandarinreader.text.Chars;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Reads a reply as it streams in and hands over only lines that are certain to sit under the right cue.
 *
 * <p>A line is held until the next two have checked out. If a number is missing or an echo does not match,
 * the lines around the fault are dropped too, because a merge or a shift usually starts one line early.
 * Whatever is not delivered goes back in the queue.
 */
final class Reply {

    private record Held(Batch.Line line, String english) {}

    private static final int HOLD = 2;
    private static final int LAST_TRY = 3;

    private final Batch batch;
    private final Translator.Sink sink;
    private final StringBuilder pending = new StringBuilder();
    private final Deque<Held> held = new ArrayDeque<>();
    private int last;
    private int distrustUntil;
    private int delivered;

    Reply(Batch batch, Translator.Sink sink) {
        this.batch = batch;
        this.sink = sink;
    }

    void append(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                line(pending.toString());
                pending.setLength(0);
            } else {
                pending.append(c);
            }
        }
    }

    /**
     * @param complete the service said that it had finished; otherwise the last line may be cut short
     * @return how many lines were delivered in all
     */
    int finish(boolean complete) {
        if (complete) line(pending.toString());
        pending.setLength(0);
        // Cut off, or with lines missing at the end, the tail has not been confirmed.
        if (!complete) held.clear();
        else if (last < batch.size()) held.pollLast();
        release(0);
        return delivered;
    }

    private void line(String raw) {
        String line = raw.trim();
        int first = line.indexOf('|');
        int number = first < 0 ? 0 : number(line.substring(0, first).trim());
        if (number < 1 || number > batch.size()) return;
        Batch.Line source = batch.lines().get(number - 1);
        int second = line.indexOf('|', first + 1);
        String english = line.substring((second < 0 ? first : second) + 1).trim();
        // One line on its own cannot be under the wrong number, so there the echo may be missing.
        boolean anchored = second < 0 ? batch.size() == 1
                : Prompt.matches(line.substring(first + 1, second), source.text());

        if (number <= last) {
            distrust(last + 1);
            return;
        }
        if (number != last + 1) distrust(number);
        last = number;
        if (!anchored) distrust(number + 1);
        if (number <= distrustUntil || !plausible(source, english)) return;
        held.addLast(new Held(source, english));
        release(HOLD);
    }

    private static int number(String digits) {
        if (digits.isEmpty() || digits.length() > 4) return 0;
        int value = 0;
        for (int i = 0; i < digits.length(); i++) {
            int digit = digits.charAt(i) - '0';
            if (digit < 0 || digit > 9) return 0;
            value = value * 10 + digit;
        }
        return value;
    }

    /** Drops what is unconfirmed, and everything up to and including this number. */
    private void distrust(int number) {
        held.clear();
        distrustUntil = Math.max(distrustUntil, number);
    }

    private static boolean plausible(Batch.Line source, String english) {
        if (english.isEmpty()) return false;
        if (source.attempt() >= LAST_TRY) return true;
        return !Chars.hasHan(english) && english.length() <= 60 + 14 * source.text().length();
    }

    private void release(int keep) {
        while (held.size() > keep) {
            Held next = held.pollFirst();
            sink.accept(next.line(), next.english());
            delivered++;
        }
    }
}
