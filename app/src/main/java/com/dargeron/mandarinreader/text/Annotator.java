package com.dargeron.mandarinreader.text;

import com.dargeron.mandarinreader.text.Segmenter.Word;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Words, pinyin and dictionary glosses for a passage, worked out on the device. Thread-safe. */
public final class Annotator {
    private static final String TITLES = "先生 老师 小姐 太太 女士 医生 警官 队长 主任 经理 师傅 老板 总 哥 姐 叔 姨 "
            + "爷 婶 嫂 夫人 大夫 大人 将军 公子 姑娘 局长 部长 处长 科长 校长 教授 律师 董 董事长 家 府 氏 某 "
            + "老師 醫生 隊長 經理 師傅 老闆 總 爺 嬸 將軍 局長 部長 校長 律師";
    /** 儿 is a syllable of its own after these, not the -r ending. */
    private static final String REAL_CHILD = "女孤婴嬰幼健宠寵男小生";

    private final Lexicon lexicon;
    private final Segmenter segmenter;
    private final Polyphones polyphones;

    public Annotator(Lexicon lexicon) {
        this.lexicon = lexicon;
        segmenter = new Segmenter(lexicon);
        polyphones = new Polyphones(lexicon);
    }

    Lexicon lexicon() {
        return lexicon;
    }

    List<Word> words(String text, Map<String, String> names) {
        List<Word> words = segmenter.split(text, names);
        polyphones.choose(text, words);
        return words;
    }

    /**
     * @param names names found in the job, mapped to numbered pinyin
     * @param spoken write 不 and 一 with the tones they are spoken in (bú shì, yí ge)
     */
    public List<Token> annotate(String text, Map<String, String> names, boolean spoken) {
        List<Word> words = words(text, names);
        List<String> readings = new ArrayList<>(words.size());
        for (int i = 0; i < words.size(); i++) readings.add(numbered(text, words, i));
        if (spoken) speak(text, words, readings);

        List<Token> tokens = new ArrayList<>(words.size());
        for (int i = 0; i < words.size(); i++) {
            Word word = words.get(i);
            String unit = text.substring(word.start, word.end);
            String numbered = readings.get(i);
            if (numbered == null) {
                tokens.add(new Token(unit, Chars.hasHan(unit) ? "?" : unit, ""));
                continue;
            }
            if ((unit.equals("儿") || unit.equals("兒")) && !tokens.isEmpty() && joinsAsEnding(text, word)) {
                Token previous = tokens.remove(tokens.size() - 1);
                tokens.add(new Token(previous.text() + unit, previous.pinyin() + "r", previous.gloss()));
                continue;
            }
            String pinyin = isQuestionPair(unit) ? Pinyin.spaced(numbered) : Pinyin.join(numbered);
            tokens.add(new Token(unit, pinyin, gloss(text, words, i, numbered)));
        }
        return tokens;
    }

    /** Readings as numbered syllables, for tests and for finding names. Null where there is none. */
    private String numbered(String text, List<Word> words, int i) {
        Word word = words.get(i);
        if (word.name != null) return word.name;
        if (word.record == Lexicon.NONE) return null;
        if (word.length() == 1 && lexicon.isSurname(word.record) && isSurnameHere(text, words, i)) {
            return surname(lexicon, word.record);
        }
        return lexicon.pinyin(word.record, word.reading);
    }

    static String surname(Lexicon lexicon, int record) {
        for (int r = 0, n = lexicon.readings(record); r < n; r++) {
            String pinyin = lexicon.pinyin(record, r);
            if (Character.isUpperCase(pinyin.charAt(0))) return pinyin;
        }
        String pinyin = lexicon.pinyin(record, 0);
        return Character.toUpperCase(pinyin.charAt(0)) + pinyin.substring(1);
    }

    private static boolean isSurnameHere(String text, List<Word> words, int i) {
        if (i + 1 < words.size()) {
            Word next = words.get(i + 1);
            String title = text.substring(next.start, next.end);
            if (next.start == words.get(i).end && (' ' + TITLES + ' ').contains(' ' + title + ' ')) return true;
        }
        if (i == 0 || words.get(i - 1).end != words.get(i).start || words.get(i - 1).length() != 1) return false;
        char before = text.charAt(words.get(i - 1).start);
        boolean ends = i + 1 == words.size() || Chars.isMark(text.codePointAt(words.get(i + 1).start));
        return (before == '老' || before == '小' || before == '阿') && ends;
    }

    private static boolean joinsAsEnding(String text, Word word) {
        char before = word.start > 0 ? text.charAt(word.start - 1) : 0;
        return Chars.isHan(before) && REAL_CHILD.indexOf(before) < 0;
    }

    /** 是不是, 有没有. */
    private static boolean isQuestionPair(String unit) {
        return unit.length() == 3 && unit.charAt(0) == unit.charAt(2)
                && (unit.charAt(1) == '不' || unit.charAt(1) == '没' || unit.charAt(1) == '沒');
    }

    private String gloss(String text, List<Word> words, int i, String numbered) {
        Word word = words.get(i);
        if (word.name != null || word.length() == 1 && Character.isUpperCase(numbered.charAt(0))) {
            return plain(numbered);
        }
        if (word.length() == 1 && word.start > 0 && Chars.isNumeral(text.charAt(word.start - 1))
                && lexicon.isClassifier(word.record)) {
            return "";
        }
        return lexicon.gloss(word.record, word.reading);
    }

    /** "Li3 Xiao3 ming2" as it is written in English: "Li Xiaoming". */
    public static String plain(String numbered) {
        StringBuilder name = new StringBuilder();
        for (String syllable : numbered.split(" ")) {
            String letters = syllable.replaceAll("[1-5]$", "").replace("u:", "ü");
            if (name.length() > 0 && Character.isUpperCase(letters.charAt(0))) name.append(' ');
            name.append(letters);
        }
        return name.toString();
    }

    private void speak(String text, List<Word> words, List<String> readings) {
        for (int i = 0; i < words.size(); i++) {
            String reading = readings.get(i);
            if (reading == null || !(reading.contains("yi1") || reading.contains("bu4"))) continue;
            String[] syllables = reading.split(" ");
            char before = words.get(i).start > 0 ? text.charAt(words.get(i).start - 1) : 0;
            for (int s = 0; s < syllables.length; s++) {
                char c = text.charAt(Math.min(words.get(i).start + s, words.get(i).end - 1));
                if (c != '一' && c != '不') continue;
                int next = 0;
                if (s + 1 < syllables.length) {
                    next = Pinyin.tone(syllables[s + 1]);
                } else if (i + 1 < words.size() && words.get(i + 1).start == words.get(i).end
                        && readings.get(i + 1) != null) {
                    next = Pinyin.tone(readings.get(i + 1).split(" ")[0]);
                    if (text.charAt(words.get(i + 1).start) == '个') next = 4;
                }
                char previous = s > 0 ? text.charAt(words.get(i).start + s - 1) : before;
                boolean ordinal = previous == '第' || Chars.isNumeral(previous)
                        || s + 1 < syllables.length && Chars.isNumeral(text.charAt(words.get(i).start + s + 1))
                        && "两几半".indexOf(text.charAt(words.get(i).start + s + 1)) < 0;
                syllables[s] = Pinyin.spokenTone(syllables[s], next, ordinal);
            }
            readings.set(i, String.join(" ", syllables));
        }
    }

    /** Whether this marked pinyin, such as "háng", is a reading that the dictionary knows for the word. */
    public boolean isReading(String word, String marked) {
        int record = lexicon.find(word, 0, word.length());
        if (record == Lexicon.NONE) return false;
        for (int i = 0, n = lexicon.readings(record); i < n; i++) {
            if (Pinyin.join(lexicon.pinyin(record, i)).equalsIgnoreCase(marked)) return true;
        }
        return false;
    }

    /** Numbered syllables of the whole passage, for the accuracy tests. */
    String syllables(String text) {
        List<Word> words = words(text, Map.of());
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < words.size(); i++) {
            String reading = numbered(text, words, i);
            if (reading == null) continue;
            if (text.substring(words.get(i).start, words.get(i).end).matches("[儿兒]") && joinsAsEnding(text, words.get(i))) {
                reading = "r5";
            }
            line.append(line.length() == 0 ? "" : " ").append(reading.toLowerCase(java.util.Locale.ROOT));
        }
        return line.toString().replaceAll("([1-5]) r5", "r$1");
    }
}
