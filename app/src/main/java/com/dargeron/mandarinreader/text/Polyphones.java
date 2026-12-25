package com.dargeron.mandarinreader.text;

import com.dargeron.mandarinreader.text.Segmenter.Word;

import java.util.List;

/**
 * Chooses the reading of a character that stands alone and has several. Hand-written rules cover the
 * characters that carry most of spoken Mandarin; rules learned from labelled sentences cover the rest.
 */
final class Polyphones {
    private static final String PRONOUN = "我你您他她它谁咱俺";
    /** Words after which 得 is děi, "must", not a complement marker. */
    private static final String BEFORE_MUST = "也就还還都可又总總只那这這必非真先咱您谁誰们們人你我他她它却倒才今天在后後";
    private static final String SPOKEN_END = "了吗嗎吧呢啊呀嘛啦的";
    private static final String MEASURE_BEFORE = "一二三四五六七八九十两兩几幾这這那哪每各某半百千万萬数數";

    private final Lexicon lexicon;

    Polyphones(Lexicon lexicon) {
        this.lexicon = lexicon;
    }

    void choose(String text, List<Word> words) {
        for (int i = 0; i < words.size(); i++) {
            Word word = words.get(i);
            if (word.length() != 1 || word.record == Lexicon.NONE || lexicon.readings(word.record) < 2) continue;
            String wanted = byHand(text, words, i);
            int reading = wanted == null ? Lexicon.NONE : lexicon.readingOf(word.record, wanted);
            word.reading = reading != Lexicon.NONE ? reading : learned(text, words, i);
        }
    }

    /** Only sentence-final particles are left in the clause. */
    private static boolean endsClause(String text, int from) {
        int i = from;
        while (in(clause(at(text, i)), SPOKEN_END)) i++;
        return clause(at(text, i)) == 0;
    }

    private static char at(String text, int index) {
        return index >= 0 && index < text.length() ? text.charAt(index) : 0;
    }

    private static boolean in(char c, String set) {
        return c != 0 && set.indexOf(c) >= 0;
    }

    private String byHand(String text, List<Word> words, int i) {
        Word word = words.get(i);
        // Neighbours within the same clause; 0 at its edges.
        char before = clause(at(text, word.start - 1));
        char before2 = before == 0 ? 0 : clause(at(text, word.start - 2));
        char after = clause(at(text, word.end));
        char after2 = after == 0 ? 0 : clause(at(text, word.end + 1));
        boolean last = endsClause(text, word.end);
        boolean previousIsWord = i > 0 && words.get(i - 1).length() > 1 && before != 0;
        switch (text.charAt(word.start)) {
            case '得' -> {
                if (before == 0) return "dei3";
                if (after == '了') return subject(text, words, i) ? "de2" : "de5";
                if (after == 0) return in(before, "不") || subject(text, words, i) ? "de2" : "de5";
                if (after == '到' || after == '过' || after == '過') return "de2";
                return subject(text, words, i) || in(before, BEFORE_MUST) ? "dei3" : "de5";
            }
            case '了' -> {
                // 吃不了, 忘得了: liǎo after a verb with 不 or 得, but 不了 alone is a refusal.
                if (before == '得' && !subjectBefore(text, words, i - 1)) return "liao3";
                if (before == '不' && before2 != 0 && !in(before2, PRONOUN)) return "liao3";
                return "le5";
            }
            case '着', '著' -> {
                if (in(before, "睡猜逮") || before == '不' || before == '得' || before == '找' && last) return "zhao2";
                return text.charAt(word.start) == '着' ? "zhe5" : null;
            }
            case '地' -> {
                if (before == 0 || after == 0 || in(after, "上下里裡面方图址板的是有")) return "di4";
                if (in(before, "这這那此本哪每各块塊片一两兩满滿在扫掃拖落种種耕倒坐躺跪")) return "di4";
                return previousIsWord || before == before2 || in(before, "慢快轻輕静靜悄狠猛") ? "de5" : null;
            }
            case '还', '還' -> {
                if (after == 0 || in(after, "给給钱錢债債账賬帐清") || last && after != '的') return "huan2";
                if (before == 0 && in(after, PRONOUN) && !in(after2, "是在有没不想要会能")) return "huan2";
                if (in(after, PRONOUN) && in(after2, "钱錢命公清")) return "huan2";
                return "hai2";
            }
            case '长', '長' -> {
                if (in(after, "得大高成出胖老满滿了着")) return in(before, "太很多真好") ? "chang2" : "zhang3";
                if (after == '什' || after == '这' && after2 == '么') return "zhang3";
                if (in(before, "太很多真好这這那么麼更最不够")) return "chang2";
                return null;
            }
            case '行' -> {
                if (before == '一' && (in(before2, "这這那") || last) || in(before, "同内外各本转轉改入几幾哪两兩")) return "hang2";
                return in(before, "这這那") && in(after, "的里很") ? "hang2" : "xing2";
            }
            case '重' -> {
                return in(after, "来來做说說写寫拍建回返逢归歸启啟装裝组組修演试試") ? "chong2" : "zhong4";
            }
            case '觉', '覺' -> {
                return in(before, "睡个個午懒懶场場一好") ? "jiao4" : "jue2";
            }
            case '都' -> {
                return "dou1";
            }
            case '只' -> {
                return in(before, MEASURE_BEFORE) && !in(after, "是有要能会會想剩不好") ? "zhi1" : "zhi3";
            }
            case '种', '種' -> {
                if (in(before, MEASURE_BEFORE)) return "zhong3";
                return in(after, "花树樹菜地田草下了过過着点點些") ? "zhong4" : null;
            }
            case '教' -> {
                return in(after, PRONOUN + "人书書会會过過了得孩出") || last ? "jiao1" : null;
            }
            case '干', '幹' -> {
                if (text.charAt(word.start) == '幹') return "gan4";
                if (last && in(before, "没沒晒曬吹擦烘口嘴弄很太不晾")) return "gan1";
                return "gan4";
            }
            case '看' -> {
                return in(after, "家孩") || after == '好' && in(after2, "他她它门門孩家东你") && before != 0
                        && !in(before, "很最不") ? "kan1" : "kan4";
            }
            case '空' -> {
                if (before == '没' || before == '沒' || in(before, "有抽得") && last) return "kong4";
                return null;
            }
            case '倒' -> {
                if (in(before, "摔跌晕暈推打病累") || in(after, "霉在下地塌闭閉")) return "dao3";
                return in(after, "水茶酒车車垃退数數计計背是也没沒不想要") ? "dao4" : last ? "dao3" : null;
            }
            case '量' -> {
                return before == 0 || in(before, "我你他她来來去给給") || in(after, "一体體了过過血") ? "liang2" : null;
            }
            case '供' -> {
                return in(after, "出认認词詞") ? "gong4" : null;
            }
            case '中' -> {
                if (in(after, "了计計毒弹彈枪槍奖獎招邪标標箭")) return "zhong4";
                return in(before, "打射猜击擊选選说說命刺") && last ? "zhong4" : "zhong1";
            }
            case '背' -> {
                if (after == '着' || after == '著') return in(after2, PRONOUN) ? "bei4" : "bei1";
                return in(after, PRONOUN + "起上得") ? "bei1" : "bei4";
            }
            case '吐' -> {
                return in(after, "口唾舌出苦丝") || in(after, "了着") && in(after2, "口唾舌") ? "tu3" : "tu4";
            }
            case '假' -> {
                return in(before, "请請放休度病事长長寒暑产產婚天") || last && in(before, "个個") ? "jia4" : "jia3";
            }
            case '过', '過' -> {
                if (before == 0 || in(before, PRONOUN + "们們不没沒就能可以会會要想让讓在日月年天生难也都走")) return "guo4";
                return "guo5";
            }
            case '转', '轉' -> {
                if (in(after, "圈悠")) return "zhuan4";
                return last && in(text, word.start, "绕繞围圍") ? "zhuan4" : "zhuan3";
            }
            case '数', '數' -> {
                if (in(after, "一到着了完清钱錢") || in(before, "一来來你")) return "shu3";
                return null;
            }
            case '调', '調' -> {
                return in(after, "到走回查动動离離去来來头頭") || before == '被' ? "diao4" : "tiao2";
            }
            case '结', '結' -> {
                return in(after, "了满滿") && in(text, word.start, "树樹果花") ? "jie1" : null;
            }
            case '啊', '哇', '呀' -> {
                String neutral = switch (text.charAt(word.start)) {
                    case '啊' -> "a";
                    case '哇' -> "wa";
                    default -> "ya";
                };
                return neutral + (before == 0 ? "1" : "5");
            }
            case '为', '為' -> {
                if (in(before, "以称稱视視分变變改尊定选選拜化当當封作成列立") || in(after, "王首主师師止难難")) return "wei2";
                return in(after, PRONOUN + "财財钱錢") || before == 0 ? "wei4" : null;
            }
            case '落' -> {
                return after == '在' && in(text, word.start, "把忘") || last && in(text, word.start, "把忘")
                        || in(before, "丢丟") ? "la4" : null;
            }
            case '朝' -> {
                return in(after, "着我你他她它那这這前后後左右东東西南北上下外里裡") ? "chao2" : null;
            }
            case '发', '發' -> {
                return in(before, "头頭理长長短金黑白染剪洗") && text.charAt(word.start) == '发' ? "fa4" : "fa1";
            }
            default -> {
                return null;
            }
        }
    }

    /** Whether any of these characters comes earlier in the same clause. */
    private static boolean in(String text, int before, String set) {
        for (int i = before - 1; i >= 0 && clause(text.charAt(i)) != 0; i--) {
            if (set.indexOf(text.charAt(i)) >= 0) return true;
        }
        return false;
    }

    private static char clause(char c) {
        return c == 0 || Chars.isMark(c) || Character.isWhitespace(c) ? 0 : c;
    }

    private boolean subject(String text, List<Word> words, int i) {
        return subjectBefore(text, words, i);
    }

    /** The word before words[i] is a pronoun or a time, so what follows is a verb and not a complement. */
    private boolean subjectBefore(String text, List<Word> words, int i) {
        if (i <= 0) return true;
        Word previous = words.get(i - 1);
        if (previous.name != null) return true;
        String word = text.substring(previous.start, previous.end);
        if (word.length() == 1) return PRONOUN.contains(word) || Chars.isMark(word);
        return in(word.charAt(word.length() - 1), "们們天在后後定须須别")
                || PRONOUN.indexOf(word.charAt(word.length() - 1)) >= 0;
    }

    private int learned(String text, List<Word> words, int i) {
        Word word = words.get(i);
        String c = text.substring(word.start, word.end);
        int start = word.start;
        int end = word.end;
        int best = 0;
        if (start > 0) best = Math.max(best, lexicon.rule(c + 'a' + text.charAt(start - 1)));
        if (end < text.length()) best = Math.max(best, lexicon.rule(c + 'b' + text.charAt(end)));
        if (start > 1) best = Math.max(best, lexicon.rule(c + 'c' + text.substring(start - 2, start)));
        if (end + 1 < text.length()) best = Math.max(best, lexicon.rule(c + 'd' + text.substring(end, end + 2)));
        if (start > 0 && end < text.length()) {
            best = Math.max(best, lexicon.rule(c + 'e' + text.charAt(start - 1) + text.charAt(end)));
        }
        if (i > 0 && words.get(i - 1).length() > 1) {
            best = Math.max(best, lexicon.rule(c + 'w' + text.substring(words.get(i - 1).start, words.get(i - 1).end)));
        }
        if (i + 1 < words.size() && words.get(i + 1).length() > 1) {
            best = Math.max(best, lexicon.rule(c + 'x' + text.substring(words.get(i + 1).start, words.get(i + 1).end)));
        }
        int reading = best & 0xff;
        return reading < lexicon.readings(word.record) ? reading : 0;
    }
}
