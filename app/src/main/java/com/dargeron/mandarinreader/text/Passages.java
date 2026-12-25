package com.dargeron.mandarinreader.text;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Divides running text into sentences to translate and read one at a time. */
public final class Passages {
    private static final Pattern SENTENCE_END = Pattern.compile("[。！？!?；;…]+[”’」』】）》〉]*");
    private static final int LONGEST = 380;
    private static final int CUT = 360;
    private static final int EARLIEST = 140;

    private Passages() {}

    /** The sentences that contain Chinese, in order. */
    public static List<String> of(String source) {
        List<String> result = new ArrayList<>();
        for (String line : source.split("\\r?\\n")) {
            int start = 0;
            Matcher end = SENTENCE_END.matcher(line);
            while (end.find()) {
                add(result, line.substring(start, end.end()));
                start = end.end();
            }
            add(result, line.substring(start));
        }
        return result;
    }

    private static void add(List<String> result, String sentence) {
        for (String part : splitLong(sentence)) {
            if (Chars.hasHan(part)) result.add(part);
        }
    }

    /** Text without punctuation still has to fit into one request. */
    public static List<String> splitLong(String passage) {
        List<String> parts = new ArrayList<>(1);
        String rest = passage.strip();
        while (rest.length() > LONGEST) {
            String head = rest.substring(0, CUT);
            int comma = Math.max(Math.max(head.lastIndexOf('，'), head.lastIndexOf('、')),
                    Math.max(head.lastIndexOf('：'), head.lastIndexOf(' ')));
            int end = comma >= EARLIEST ? comma + 1 : CUT;
            if (Character.isHighSurrogate(rest.charAt(end - 1))) end--;
            String part = rest.substring(0, end).strip();
            if (!part.isEmpty()) parts.add(part);
            rest = rest.substring(end).strip();
        }
        if (!rest.isEmpty()) parts.add(rest);
        return parts;
    }
}
