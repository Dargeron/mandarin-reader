package com.dargeron.mandarinreader.text;

/** One word of a passage. Pinyin and gloss are ready to show; punctuation repeats itself as its own pinyin. */
public record Token(String text, String pinyin, String gloss) {
    public Token withGloss(String value) {
        return new Token(text, pinyin, value);
    }

    /** True for punctuation and symbols, which take no reading and no gloss. */
    public boolean isMark() {
        return Chars.isMark(text);
    }
}
