package com.dargeron.mandarinreader.subs;

import com.dargeron.mandarinreader.text.Chars;
import com.dargeron.mandarinreader.text.Passages;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import java.util.regex.Pattern;

/**
 * A subtitle file divided into the lines that need work. A cue without Chinese keeps its text. A cue is
 * usually one line; only a very long one is split, and its parts go back into the same cue.
 */
public final class Track {
    private static final Pattern STYLING = Pattern.compile("(?i)</?(?:i|b|u|s|font)\\b[^>]*>|\\{\\\\[^}]*}");

    private final List<Cue> cues;
    /** For each cue, the index of each line in it, or null when the cue stays as it is. */
    private final List<int[]> parts = new ArrayList<>();
    private final List<String> lines = new ArrayList<>();

    public Track(List<Cue> cues) {
        this.cues = cues;
        for (Cue cue : cues) {
            String plain = STYLING.matcher(cue.text()).replaceAll("").replaceAll("\\s+", " ").trim();
            if (!Chars.hasHan(plain)) {
                parts.add(null);
                continue;
            }
            List<String> pieces = Passages.splitLong(plain);
            int[] indexes = new int[pieces.size()];
            for (int i = 0; i < indexes.length; i++) {
                indexes[i] = lines.size();
                lines.add(pieces.get(i));
            }
            parts.add(indexes);
        }
    }

    public List<String> lines() {
        return lines;
    }

    public List<Cue> cues() {
        return cues;
    }

    /** Start time of the cue that holds each line, for the preview. */
    public String[] times() {
        String[] times = new String[lines.size()];
        for (int c = 0; c < cues.size(); c++) {
            if (parts.get(c) == null) continue;
            String time = cues.get(c).time();
            int end = time.indexOf("-->");
            String start = (end < 0 ? time : time.substring(0, end)).trim();
            for (int line : parts.get(c)) times[line] = start.replaceFirst("[,.]\\d+$", "");
        }
        return times;
    }

    /** An SRT with the same numbers, times and order, and new text for every line. */
    public String write(IntFunction<String> render) {
        StringBuilder out = new StringBuilder(cues.size() * 72);
        for (int c = 0; c < cues.size(); c++) {
            Cue cue = cues.get(c);
            if (c > 0) out.append("\n\n");
            out.append(cue.number()).append('\n').append(cue.time()).append('\n');
            int[] indexes = parts.get(c);
            if (indexes == null) {
                out.append(cue.text());
                continue;
            }
            for (int i = 0; i < indexes.length; i++) {
                if (i > 0) out.append(' ');
                out.append(render.apply(indexes[i]).replaceAll("\\s+", " ").trim());
            }
        }
        return out.append('\n').toString();
    }
}
