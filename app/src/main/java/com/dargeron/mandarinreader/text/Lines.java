package com.dargeron.mandarinreader.text;

import java.util.List;

/** Writes tokens as one line of text, as the exported files show them. */
public final class Lines {
    private Lines() {}

    /** "nǐ [you] chī [eat]", or without the glosses. A second sense after ";" stays out: lines must be short. */
    public static String reading(List<Token> tokens, boolean glosses) {
        StringBuilder line = new StringBuilder();
        boolean afterOpening = false;
        for (Token token : tokens) {
            boolean mark = token.isMark();
            boolean opening = Chars.isOpening(token.text());
            if (line.length() > 0 && !afterOpening && (!mark || opening)) line.append(' ');
            line.append(mark ? token.text() : token.pinyin());
            if (glosses && !mark) {
                String gloss = shortGloss(token.gloss());
                if (!gloss.isEmpty()) line.append(" [").append(gloss).append(']');
            }
            afterOpening = opening;
        }
        return line.toString();
    }

    public static String shortGloss(String gloss) {
        int end = gloss.indexOf(';');
        return (end < 0 ? gloss : gloss.substring(0, end)).trim();
    }
}
