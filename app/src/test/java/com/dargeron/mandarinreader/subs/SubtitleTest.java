package com.dargeron.mandarinreader.subs;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.dargeron.mandarinreader.text.Passages;
import com.dargeron.mandarinreader.text.TextDecoder;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class SubtitleTest {
    private static final String SOURCE = "\uFEFF7\r\n00:00:01,001 --> 00:00:02,002 X1:0 X2:99\r\n<i>你好</i>\r\n朋友！\r\n\r\n"
            + "10\r\n00:00:02,005 --> 00:00:03,000\r\n[Music]\r\n\r\n"
            + "10\r\n00:00:04,000 --> 00:00:05,000\r\n吃饭了。\r\n";

    @Test public void keepsNumbersTimesAndOrder() throws IOException {
        Track track = new Track(SubtitleReader.read(SOURCE));
        assertEquals(List.of("你好 朋友！", "吃饭了。"), track.lines());
        String english = track.write(i -> i == 0 ? "Hello,\n\nfriend!" : "Time to eat.");
        assertEquals("7\n00:00:01,001 --> 00:00:02,002 X1:0 X2:99\nHello, friend!\n\n10\n00:00:02,005 --> 00:00:03,000\n[Music]\n\n"
                + "10\n00:00:04,000 --> 00:00:05,000\nTime to eat.\n", english);
        assertArrayEquals(new String[]{"00:00:01", "00:00:04"}, track.times());
    }

    @Test public void keepsALongCueInOneSlot() throws IOException {
        Track track = new Track(SubtitleReader.read("1\n00:00:00,000 --> 00:00:01,000\n" + "我".repeat(800)));
        assertEquals(800, String.join("", track.lines()).length());
        assertTrue(track.lines().stream().allMatch(line -> line.length() <= 380));
        assertEquals("I I I", SubtitleReader.read(track.write(i -> "I")).get(0).text());
    }

    @Test public void forgivesSmallFaults() throws IOException {
        List<Cue> cues = SubtitleReader.read("1\n0:00:01.5 --> 0:00:02.000\n一\n二\n\n三\n2\n00:00:03,000-->00:00:04,000\n3\n\n"
                + "00:00:05,000 --> 00:00:06,000\n没有号码\n\n4\n00:00:07,000 --> 00:00:08,000\n\n5\n00:00:09,000 --> 00:00:10,000\n完");
        assertEquals(5, cues.size());
        assertEquals("00:00:01,500 --> 00:00:02,000", cues.get(0).time());
        assertEquals("一\n二\n三", cues.get(0).text());
        assertEquals("3", cues.get(1).text());
        assertEquals("没有号码", cues.get(2).text());
        assertEquals("", cues.get(3).text());
        assertEquals("5", cues.get(4).number());
        assertThrows(IOException.class, () -> SubtitleReader.read(" "));
        assertThrows(IOException.class, () -> SubtitleReader.read("1\nnot a time\n你好"));
    }

    @Test public void readsWebVtt() throws IOException {
        List<Cue> cues = SubtitleReader.read("WEBVTT - x\n\nNOTE hidden\n\nintro\n00:01.000 --> 00:02.500 align:start\n<v 李明>你好 &amp; 再见\n\n"
                + "01:00:03.000 --> 01:00:04.000\n<c.yellow>走</c>吧\n");
        assertEquals(new Cue("1", "00:00:01,000 --> 00:00:02,500", "你好 & 再见"), cues.get(0));
        assertEquals(new Cue("2", "01:00:03,000 --> 01:00:04,000", "走吧"), cues.get(1));
    }

    @Test public void readsAss() throws IOException {
        List<Cue> cues = SubtitleReader.read("[Script Info]\nTitle: x\n\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n"
                + "Dialogue: 0,0:00:05.10,0:00:06.00,Default,,0,0,0,,{\\an8}第二句，有逗号\\N下一行\n"
                + "Dialogue: 1,0:00:05.10,0:00:06.00,Outline,,0,0,0,,第二句，有逗号\\N下一行\n"
                + "Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,第一句\n"
                + "Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,{\\p1}m 0 0 l 1 1{\\p0}\n"
                + "Comment: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,不要\n");
        assertEquals(2, cues.size());
        assertEquals(new Cue("1", "00:00:01,000 --> 00:00:02,000", "第一句"), cues.get(0));
        assertEquals(new Cue("2", "00:00:05,100 --> 00:00:06,000", "第二句，有逗号\n下一行"), cues.get(1));
    }

    @Test public void findsTheEncoding() {
        String simplified = "你说的是真的吗？我不知道他们在哪里。";
        String traditional = "你說的是真的嗎？我不知道他們在哪裡。";
        for (Charset charset : new Charset[]{StandardCharsets.UTF_8, StandardCharsets.UTF_16LE, StandardCharsets.UTF_16BE,
                StandardCharsets.UTF_16, Charset.forName("GB18030")}) {
            String text = "1\n00:00:01,000 --> 00:00:02,000\n" + simplified + "\n";
            assertEquals(charset.name(), text, TextDecoder.decode(text.getBytes(charset)));
        }
        assertEquals(traditional, TextDecoder.decode(traditional.getBytes(Charset.forName("Big5"))));
        assertEquals("你好", TextDecoder.decode("\uFEFF你好".getBytes(StandardCharsets.UTF_8)));
    }

    @Test public void dividesTextIntoSentences() {
        assertEquals(List.of("我们吃饺子吧！", "「你吃几个？」", "我想吃三个。"),
                Passages.of("我们吃饺子吧！\nEnglish-only material.\n「你吃几个？」\n我想吃三个。"));
        assertEquals(1000, String.join("", Passages.of("鹅".repeat(1000))).length());
    }
}
