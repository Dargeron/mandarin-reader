package com.dargeron.mandarinreader.subs;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads SRT, WebVTT and ASS/SSA into cues. Forgives the small faults that players forgive. */
public final class SubtitleReader {
    private static final String CLOCK = "(?:\\d{1,3}:)?\\d{1,2}:\\d{1,2}[,.:]\\d{1,3}";
    private static final Pattern TIMING = Pattern.compile("^\\s*(" + CLOCK + ")\\s*-{1,2}>\\s*(" + CLOCK + ")(\\s.*)?$");
    private static final Pattern STRICT = Pattern.compile(
            "^\\s*\\d{2,}:[0-5]\\d:[0-5]\\d,\\d{3}\\s*-->\\s*\\d{2,}:[0-5]\\d:[0-5]\\d,\\d{3}(\\s.*)?$");
    private static final Pattern NUMBER = Pattern.compile("^\\s*\\d+\\s*$");

    private SubtitleReader() {}

    public static boolean isSubtitleName(String name) {
        return name.toLowerCase(Locale.ROOT).matches(".*\\.(srt|ass|ssa|vtt)$");
    }

    public static List<Cue> read(String source) throws IOException {
        String text = source.replaceFirst("^\\uFEFF", "").replace("\r\n", "\n").replace('\r', '\n');
        String head = text.stripLeading();
        List<Cue> cues;
        if (head.startsWith("WEBVTT")) cues = vtt(text);
        else if (head.startsWith("[Script Info]") || text.contains("\n[Events]")) cues = ass(text);
        else cues = srt(text);
        if (cues.isEmpty()) {
            throw new IOException(head.isEmpty() ? "The file is empty."
                    : "No timed subtitles were found. The file should be SRT, ASS, SSA or VTT.");
        }
        return cues;
    }

    private static List<Cue> srt(String text) {
        String[] lines = text.split("\n", -1);
        List<Cue> cues = new ArrayList<>();
        int[] timed = new int[lines.length];
        int count = 0;
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].contains(">") && TIMING.matcher(lines[i]).matches()) timed[count++] = i;
        }
        for (int c = 0; c < count; c++) {
            int at = timed[c];
            boolean numbered = at > 0 && NUMBER.matcher(lines[at - 1]).matches()
                    && (c == 0 || timed[c - 1] < at - 1);
            int end = c + 1 < count ? timed[c + 1] : lines.length;
            // The next cue's number belongs to it, not to this text, unless it touches the text and nothing else does.
            if (c + 1 < count && end - 1 > at && NUMBER.matcher(lines[end - 1]).matches()) end--;
            String time = STRICT.matcher(lines[at]).matches() ? lines[at].strip() : normalTime(lines[at]);
            cues.add(new Cue(numbered ? lines[at - 1].strip() : String.valueOf(c + 1), time, body(lines, at + 1, end)));
        }
        return cues;
    }

    private static String body(String[] lines, int from, int to) {
        while (from < to && lines[from].isBlank()) from++;
        while (to > from && lines[to - 1].isBlank()) to--;
        StringBuilder text = new StringBuilder();
        for (int i = from; i < to; i++) {
            // A blank line would end the cue early in every player.
            if (lines[i].isBlank()) continue;
            if (text.length() > 0) text.append('\n');
            text.append(lines[i]);
        }
        return text.toString();
    }

    private static String normalTime(String line) {
        Matcher match = TIMING.matcher(line);
        if (!match.matches()) return line;
        return clock(match.group(1)) + " --> " + clock(match.group(2));
    }

    /** "1:02.5" becomes "00:01:02,500". */
    private static String clock(String value) {
        Matcher parts = Pattern.compile("(?:(\\d+):)?(\\d+):(\\d+)[,.:](\\d+)").matcher(value);
        if (!parts.matches()) return value;
        String fraction = (parts.group(4) + "00").substring(0, 3);
        int hours = parts.group(1) == null ? 0 : Integer.parseInt(parts.group(1));
        return String.format(Locale.ROOT, "%02d:%02d:%02d,%s", hours, Integer.parseInt(parts.group(2)),
                Integer.parseInt(parts.group(3)), fraction);
    }

    private static List<Cue> vtt(String text) {
        List<Cue> cues = new ArrayList<>();
        for (String block : text.split("\n[ \t]*\n+")) {
            String[] lines = block.strip().split("\n");
            int at = lines[0].contains("-->") ? 0 : lines.length > 1 && lines[1].contains("-->") ? 1 : -1;
            if (at < 0 || lines[0].startsWith("NOTE") || !TIMING.matcher(lines[at]).matches()) continue;
            String body = body(lines, at + 1, lines.length)
                    .replaceAll("</?(?:c|v|lang|ruby|rt)(?:[.\\s][^>]*)?>|<\\d[\\d:.]*>", "")
                    .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace("&amp;", "&");
            cues.add(new Cue(String.valueOf(cues.size() + 1), normalTime(lines[at]), body));
        }
        return cues;
    }

    private record Event(int start, int end, String text) {}

    private static List<Cue> ass(String text) {
        List<Event> events = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Map<String, Integer> columns = new HashMap<>();
        int count = 10;
        boolean inEvents = false;
        columns.put("start", 1);
        columns.put("end", 2);
        for (String line : text.split("\n")) {
            String trimmed = line.strip();
            if (trimmed.startsWith("[")) {
                inEvents = trimmed.equalsIgnoreCase("[Events]");
            } else if (inEvents && trimmed.regionMatches(true, 0, "Format:", 0, 7)) {
                String[] names = trimmed.substring(7).split(",");
                count = names.length;
                for (int i = 0; i < count; i++) columns.put(names[i].strip().toLowerCase(Locale.ROOT), i);
            } else if (inEvents && trimmed.regionMatches(true, 0, "Dialogue:", 0, 9)) {
                String[] fields = trimmed.substring(9).split(",", count);
                if (fields.length < count) continue;
                int start = assTime(fields[columns.get("start")]);
                int end = assTime(fields[columns.get("end")]);
                String raw = fields[count - 1];
                if (start < 0 || end <= start || raw.matches("(?s).*\\{[^}]*\\\\p[1-9].*")) continue;
                String body = raw.replaceAll("\\{[^}]*}", "").replaceAll("\\\\[Nn]", "\n").replace("\\h", " ");
                body = body(body.split("\n"), 0, body.split("\n").length);
                // Layered styles repeat a line for its outline or shadow.
                if (!body.isBlank() && seen.add(start + " " + end + " " + body)) events.add(new Event(start, end, body));
            }
        }
        events.sort(Comparator.comparingInt(Event::start));
        List<Cue> cues = new ArrayList<>(events.size());
        for (Event event : events) {
            cues.add(new Cue(String.valueOf(cues.size() + 1), time(event.start()) + " --> " + time(event.end()), event.text()));
        }
        return cues;
    }

    private static int assTime(String value) {
        Matcher match = Pattern.compile("(\\d+):(\\d+):(\\d+)[.:](\\d+)").matcher(value.strip());
        if (!match.matches()) return -1;
        int millis = Integer.parseInt((match.group(4) + "00").substring(0, 3));
        return ((Integer.parseInt(match.group(1)) * 60 + Integer.parseInt(match.group(2))) * 60
                + Integer.parseInt(match.group(3))) * 1000 + millis;
    }

    private static String time(int millis) {
        return String.format(Locale.ROOT, "%02d:%02d:%02d,%03d", millis / 3_600_000, millis / 60_000 % 60,
                millis / 1000 % 60, millis % 1000);
    }
}
