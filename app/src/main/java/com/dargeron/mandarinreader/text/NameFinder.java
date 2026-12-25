package com.dargeron.mandarinreader.text;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Finds personal names that recur in a job, so that every episode spells them the same way and the pinyin
 * treats them as one word. Looks for a surname and one or two characters that the dictionary does not know
 * as a word, seen often and in varied company. Deliberately strict: a missed name costs little.
 */
public final class NameFinder {
    private static final int OFTEN = 4;
    /** Characters that are rarely part of a given name but often follow a surname used as a plain word. */
    private static final String NOT_IN_NAMES = "的了是不我你他她它们們这這那个個吗嗎吧呢啊在有就都也很要会會能说說来來去到上下里裡过過着著得"
            + "地把被让讓给給和跟与與什么麼怎谁誰没沒还還再又才只人事点點些时時候看想对對为為从從可以先生姐哥总總老师師样樣后後前"
            + "一二三四五六七八九十两兩几幾多少太真好话話请請叫做走吃喝听聽见見知道回家";
    /** Surnames that are far commoner as ordinary words. */
    private static final String WEAK = "的是不有和从從时時于於那都都能要会會和东東方向明成安常平高白黄黃金水年时時左右单單应應车車空路全别連连过過同干乾"
            + "从万萬红紅边邊因相正任归歸元多所查包门門台后後生海宝寶冷热熱管经經把将將强強请請应且且";

    private final Lexicon lexicon;

    public NameFinder(Lexicon lexicon) {
        this.lexicon = lexicon;
    }

    public NameFinder(Annotator annotator) {
        this(annotator.lexicon());
    }

    /** @return names mapped to numbered pinyin such as "Li3 Xiao3 ming2" */
    public Map<String, String> find(Iterable<List<String>> files) {
        Map<String, int[]> counts = new HashMap<>();
        Map<String, StringBuilder> after = new HashMap<>();
        for (List<String> lines : files) {
            for (String line : lines) {
                for (int i = 0; i + 2 <= line.length(); i++) {
                    if (!isSurname(line, i)) continue;
                    for (int length = 2; length <= 3 && i + length <= line.length(); length++) {
                        char last = line.charAt(i + length - 1);
                        if (!Chars.isHan(last) || NOT_IN_NAMES.indexOf(last) >= 0) break;
                        String candidate = line.substring(i, i + length);
                        if (lexicon.find(line, i, i + length) != Lexicon.NONE) continue;
                        counts.computeIfAbsent(candidate, k -> new int[1])[0]++;
                        StringBuilder company = after.computeIfAbsent(candidate, k -> new StringBuilder());
                        char next = i + length < line.length() ? line.charAt(i + length) : '。';
                        if (company.indexOf(String.valueOf(next)) < 0) company.append(next);
                    }
                }
            }
        }
        Map<String, String> names = new TreeMap<>();
        for (Map.Entry<String, int[]> entry : counts.entrySet()) {
            String name = entry.getKey();
            int count = entry.getValue()[0];
            if (count < OFTEN || after.get(name).length() < 2) continue;
            if (name.length() == 2) {
                // 李晓 is only the start of 李晓明 if one longer form accounts for most of it.
                if (partOfLonger(name, count, counts)) continue;
                // Two characters that the dictionary splits into common words are usually not a name.
                if (count < OFTEN * 2 && !followedByEdge(after.get(name))) continue;
            } else if (hasWordInside(name)) {
                continue;
            }
            names.put(name, reading(name));
        }
        return names;
    }

    private boolean isSurname(String line, int at) {
        char c = line.charAt(at);
        if (!Chars.isHan(c) || WEAK.indexOf(c) >= 0) return false;
        int record = lexicon.find(line, at, at + 1);
        if (record == Lexicon.NONE || !lexicon.isSurname(record)) return false;
        // Not in the middle of a known word: 小李子, 老王八.
        return at == 0 || lexicon.find(line, at - 1, at + 1) == Lexicon.NONE;
    }

    private static boolean partOfLonger(String name, int count, Map<String, int[]> counts) {
        for (Map.Entry<String, int[]> other : counts.entrySet()) {
            if (other.getKey().length() == 3 && other.getKey().startsWith(name) && other.getValue()[0] * 2 > count) return true;
        }
        return false;
    }

    private static boolean followedByEdge(StringBuilder company) {
        for (int i = 0; i < company.length(); i++) {
            if (Chars.isMark(company.charAt(i))) return true;
        }
        return false;
    }

    /** 王 + 总是, 李 + 知道: a common word after the surname means a sentence, not a name. */
    private boolean hasWordInside(String name) {
        int record = lexicon.find(name, 1, 3);
        return record != Lexicon.NONE && lexicon.cost(record) < 1250;
    }

    private String reading(String name) {
        StringBuilder reading = new StringBuilder(Annotator.surname(lexicon, lexicon.find(name, 0, 1)));
        for (int i = 1; i < name.length(); i++) {
            int record = lexicon.find(name, i, i + 1);
            String syllable = record == Lexicon.NONE ? "" : lexicon.pinyin(record, 0).toLowerCase(java.util.Locale.ROOT);
            if (i == 1 && !syllable.isEmpty()) syllable = Character.toUpperCase(syllable.charAt(0)) + syllable.substring(1);
            reading.append(' ').append(syllable);
        }
        return reading.toString().trim();
    }
}
