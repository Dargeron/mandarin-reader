package com.dargeron.mandarinreader.engine;

import java.util.List;
import java.util.Map;

/**
 * Lines of one file to translate together.
 *
 * @param before    what comes just before, as context only
 * @param after     what comes just after, as context only
 * @param terms     names and terms that occur here, Chinese to English
 * @param subtitles dialogue with a time limit, rather than running text
 */
public record Batch(List<Line> lines, List<String> before, List<String> after, Map<String, String> terms,
                    boolean subtitles) {

    /** @param index position in the file; @param attempt how often this line was sent before */
    public record Line(int index, String text, int attempt) {}

    public int size() {
        return lines.size();
    }

    private static int length(List<String> texts) {
        int chars = 0;
        for (String text : texts) chars += text.length();
        return chars;
    }

    private int sourceLength() {
        int chars = 0;
        for (Line line : lines) chars += line.text().length();
        return chars;
    }

    /** Rough size of the reply in tokens. Dialogue measures 11 to 15 a line at 8 characters a line. */
    public int expectedOutput() {
        return 8 * size() + sourceLength();
    }

    public int expectedInput() {
        int chars = sourceLength() + length(before) + length(after);
        for (String term : terms.values()) chars += 4 + term.length() / 3;
        return Prompt.INSTRUCTION_TOKENS + 4 * size() + chars * 11 / 10;
    }
}
