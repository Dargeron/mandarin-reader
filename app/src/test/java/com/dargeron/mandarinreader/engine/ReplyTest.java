package com.dargeron.mandarinreader.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public class ReplyTest {
    private static Batch batch(String... texts) {
        List<Batch.Line> lines = new ArrayList<>();
        for (int i = 0; i < texts.length; i++) lines.add(new Batch.Line(10 + i, texts[i], 0));
        return new Batch(lines, List.of("前面的话"), List.of("后面的话"), Map.of(), true);
    }

    private static final Batch SIX = batch("你好吗？", "我很好。", "他走了。", "别着急！", "快点来。", "再见。");

    private static Map<Integer, String> read(Batch batch, boolean complete, String... pieces) {
        Map<Integer, String> got = new TreeMap<>();
        Reply reply = new Reply(batch, (line, english) -> got.put(line.index(), english));
        for (String piece : pieces) reply.append(piece);
        reply.finish(complete);
        return got;
    }

    @Test public void readsAGoodReplyInAnyPieces() {
        String all = "1|你好|How are you?\n2|我很|I'm fine.\n3|他走|He's gone.\n4|别着|Don't worry!\n5|快点|Hurry up.\n6|再见|Bye.";
        assertEquals(6, read(SIX, true, all).size());
        assertEquals(read(SIX, true, all), read(SIX, true, all.split("(?<=.)")));
        assertEquals("Bye.", read(SIX, true, all).get(15));
    }

    @Test public void acceptsLongerEchoesAndMissingMarks() {
        assertTrue(Prompt.matches("你好吗", "你好吗？"));
        assertTrue(Prompt.matches("“你好", "“你好吗？”"));
        assertTrue(Prompt.matches("你好", "“你好吗？”"));
        assertTrue(Prompt.matches("- 你", "- 你好"));
        assertFalse(Prompt.matches("我很", "你好吗？"));
        assertFalse(Prompt.matches("", "你好吗？"));
    }

    @Test public void aMergedPairNeverShiftsWhatFollows() {
        // Lines 2 and 3 were merged under 2, and everything after moved up by one.
        Map<Integer, String> got = read(SIX, true, "1|你好|How are you?\n2|我很|I'm fine. He's gone.\n3|别着|Don't worry!\n"
                + "4|快点|Hurry up.\n5|再见|Bye.\n");
        assertTrue("nothing unconfirmed is kept: " + got, got.isEmpty());
    }

    @Test public void aSkippedNumberDropsItsNeighbours() {
        Map<Integer, String> got = read(SIX, true, "1|你好|How are you?\n2|我很|I'm fine. He's gone.\n4|别着|Don't worry!\n"
                + "5|快点|Hurry up.\n6|再见|Bye.\n");
        assertEquals("{14=Hurry up., 15=Bye.}", got.toString());
    }

    @Test public void aReplyCutShortKeepsOnlyConfirmedLines() {
        Map<Integer, String> got = read(SIX, false, "1|你好|How are you?\n2|我很|I'm fine.\n3|他走|He's gone.\n4|别着|Don't wor");
        assertEquals("{10=How are you?}", got.toString());
    }

    @Test public void ignoresChatterAndRejectsChineseLeftovers() {
        Map<Integer, String> got = read(SIX, true, "Here you go:\n1|你好|How are you?\n2|我很|I'm 很好.\n3|他走|He's gone.\n"
                + "4|别着|Don't worry!\n5|快点|Hurry up.\n6|再见|Bye.\n\nHope this helps!");
        assertEquals(5, got.size());
        assertFalse(got.containsKey(11));
    }

    @Test public void aSingleLineNeedsNoEcho() {
        assertEquals("{10=Go!}", read(batch("走！"), true, "1|Go!").toString());
        assertTrue(read(batch("走！", "来！"), true, "1|Go!\n2|Come!").isEmpty());
    }

    @Test public void theRequestCarriesContextAndNamesOnce() {
        Batch batch = new Batch(SIX.lines(), SIX.before(), SIX.after(), Map.of("李晓明", "Li Xiaoming"), true);
        String user = Prompt.user(batch);
        assertTrue(user.contains("李晓明 = Li Xiaoming"));
        assertTrue(user.contains("> 前面的话\n1|你好吗？\n"));
        assertTrue(user.endsWith("6|再见。\n> 后面的话\n"));
    }
}
