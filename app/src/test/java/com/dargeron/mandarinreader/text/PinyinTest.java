package com.dargeron.mandarinreader.text;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public class PinyinTest {
    static Annotator annotator;

    /** The compiled dictionary, or the reason that it is missing. */
    public static Annotator load() throws IOException {
        Path file = Path.of("src/main/assets/lexicon.bin");
        assertTrue("Run scripts/fetch-dictionary.sh first", Files.exists(file));
        try (FileChannel channel = FileChannel.open(file)) {
            return new Annotator(new Lexicon(channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size())));
        }
    }

    @BeforeClass public static void open() throws IOException {
        annotator = load();
    }

    private static double accuracy(String name) throws IOException {
        int right = 0;
        int total = 0;
        for (String line : Files.readAllLines(Path.of("src/test/resources/" + name))) {
            if (line.startsWith("#")) continue;
            String[] fields = line.split("\t");
            String[] got = annotator.syllables(fields[0]).split(" ");
            String[] want = fields[1].split(" ");
            for (int i = 0; i < want.length; i++) {
                total++;
                if (i < got.length && Arrays.asList(want[i].split("/")).contains(got[i].replace("u:", "v"))) right++;
                else System.out.println(fields[0] + " wants " + want[i] + ": " + String.join(" ", got));
            }
        }
        return right / (double) total;
    }

    @Test public void readsDialogue() throws IOException {
        assertTrue(accuracy("dialogue.tsv") > 0.99);
        assertTrue(accuracy("dialogue-heldout.tsv") > 0.98);
    }

    private static String line(String text, boolean glosses) {
        return Lines.reading(annotator.annotate(text, Map.of(), false), glosses);
    }

    @Test public void writesTheExportLines() {
        assertEquals("wǒmen chī jiǎozi ba！", line("我们吃饺子吧！", false));
        assertEquals("wǒmen [we] chī [eat] jiǎozi [dumpling] ba！", line("我们吃饺子吧！", true));
        assertEquals("「nǐ [you] chī [eat] jǐge [how many]？」", line("「你吃几个？」", true));
        assertEquals("nǚ’ér, OK, 3.5 zhāng", line("女儿, OK, 3.5张", false).replace("， ", ", "));
        assertEquals("a counter after a number needs no gloss", "sān [three] zhāng zhǐ [paper]", line("三张纸", true));
    }

    @Test public void givesTraditionalTextTheSameReadings() {
        assertEquals(line("你怎么还在这儿？", false), line("你怎麼還在這兒？", false));
        assertEquals(line("我觉得他长得很帅。", false), line("我覺得他長得很帥。", false));
    }

    @Test public void spokenTonesAreOptional() {
        assertEquals("bù shì yī gè", Pinyin.spaced("bu4 shi4 yi1 ge4"));
        List<Token> plain = annotator.annotate("我不去，不好。一起走，一定，第一", Map.of(), false);
        List<Token> spoken = annotator.annotate("我不去，不好。一起走，一定，第一", Map.of(), true);
        assertEquals("wǒ bù qù， bùhǎo。 yīqǐ zǒu， yīdìng， dìyī", Lines.reading(plain, false));
        assertEquals("wǒ bú qù， bùhǎo。 yìqǐ zǒu， yídìng， dìyī", Lines.reading(spoken, false));
    }

    @Test public void joinsNames() {
        assertEquals("Lǐ Xiǎomíng", Pinyin.join("Li3 Xiao3 ming2"));
        assertEquals("Li Xiaoming", Annotator.plain("Li3 Xiao3 ming2"));
        assertEquals("Lǐ lǎoshī", line("李老师", false));
        assertEquals("Shàn [Shan] xiānsheng [Mr]", line("单先生", true));
    }

    @Test public void findsNamesThatComeBack() {
        List<String> lines = List.of("陆小冉来了。", "陆小冉，你在哪儿？", "我找陆小冉。", "陆小冉不在。", "陆小冉说他忙。",
                "王总是这样。", "王总是对的。", "王总是说谎。", "王总是迟到。", "王总是忘。", "你知道吗？", "李知道。", "李知道。", "李知道。", "李知道。");
        Map<String, String> names = new NameFinder(annotator).find(List.of(lines));
        assertEquals("{陆小冉=Lu4 Xiao3 ran3}", names.toString());
        assertEquals("Lù Xiǎorǎn lái le。", Lines.reading(annotator.annotate(lines.get(0), names, false), false));
    }

    @Test public void isFast() {
        String text = "我觉得你应该先把这件事情说清楚，然后我们再决定怎么办。";
        for (int i = 0; i < 2_000; i++) annotator.annotate(text, Map.of(), false);
        long start = System.nanoTime();
        for (int i = 0; i < 1_000; i++) annotator.annotate(text, Map.of(), false);
        long millis = (System.nanoTime() - start) / 1_000_000;
        assertTrue("1000 lines took " + millis + " ms", millis < 2_000);
    }

    @Test public void knowsValidReadings() {
        assertTrue(annotator.isReading("行", "háng"));
        assertTrue(!annotator.isReading("行", "hǎo"));
    }
}
