package com.dargeron.mandarinreader.job;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.dargeron.mandarinreader.engine.ChatClient;
import com.dargeron.mandarinreader.engine.ChatTranslator;
import com.dargeron.mandarinreader.engine.EngineSpec;
import com.dargeron.mandarinreader.engine.MockModel;
import com.dargeron.mandarinreader.engine.MockModel.Answer;
import com.dargeron.mandarinreader.engine.Translator;
import com.dargeron.mandarinreader.job.Runner.Phase;
import com.dargeron.mandarinreader.text.Annotator;
import com.dargeron.mandarinreader.text.PinyinTest;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public class RunnerTest {
    private Store store;
    private MockModel first;
    private MockModel second;
    private Runner runner;
    private final List<String> written = Collections.synchronizedList(new ArrayList<>());
    private final AtomicBoolean online = new AtomicBoolean(true);
    private volatile String unwritable = "";

    @Before public void open() throws Exception {
        store = new Store(RuntimeEnvironment.getApplication(), null);
        first = new MockModel((n, lines) -> Answer.good(lines));
        second = new MockModel((n, lines) -> Answer.good(lines));
        runner = runner();
    }

    @After public void close() throws Exception {
        runner.close();
        first.close();
        second.close();
        store.close();
    }

    private Runner runner() {
        ChatClient client = new ChatClient();
        ChatTranslator translator = new ChatTranslator(client, provider -> "test-key");
        return new Runner(store, new Runner.Host() {
            @Override public EngineSpec ready(String id) {
                boolean primary = id.equals("groq");
                if (!primary && !id.equals("mistral")) return null;
                return new EngineSpec(id, primary ? "First" : "Second", EngineSpec.Protocol.CHAT, id,
                        (primary ? first : second).url(), "mock", "{\"temperature\":0.2}", 40, 4, 0, 0, 0,
                        EngineSpec.Reset.MIDNIGHT_UTC, true);
            }

            @Override public Translator translator(EngineSpec engine) {
                return translator;
            }

            @Override public ChatTranslator checker(EngineSpec engine) {
                return translator;
            }

            @Override public Annotator annotator() throws Exception {
                return PinyinTest.load();
            }

            @Override public void write(long item, String output, Options options) throws Exception {
                if (store.item(item).title.equals(unwritable)) throw new java.io.IOException("The folder is gone.");
                written.add(store.item(item).title + "." + output);
            }

            @Override public boolean connected() {
                return online.get();
            }

            @Override public void changed() {}
        });
    }

    private static Options options(String fallback) throws Exception {
        return new Options(new JSONObject().put("engine", "groq").put("fallback", fallback));
    }

    /** Long lines, all different unless the seed repeats. */
    private static List<String> lines(int count, int seed) {
        String characters = "我你他说好走来看想吃喝买卖开关门窗天地山水火风云雨雪花草树木鸟鱼车船路桥城";
        Random random = new Random(seed);
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            StringBuilder line = new StringBuilder();
            for (int c = 0; c < 8; c++) line.append(characters.charAt(random.nextInt(characters.length())));
            lines.add(line.append('。').toString());
        }
        return lines;
    }

    private long add(String title, List<String> lines) {
        long id = store.add(Item.SUBTITLES, title, "source", lines, null);
        store.setState(id, Item.QUEUED, null);
        return id;
    }

    private void await(Phase phase) throws Exception {
        long deadline = System.currentTimeMillis() + 60_000;
        while (runner.active() || runner.status().phase() != phase) {
            assertTrue("still " + runner.status(), System.currentTimeMillis() < deadline);
            Thread.sleep(10);
        }
    }

    private int check(long id) {
        int missing = 0;
        for (Store.Line line : store.lines(id, 0, 100_000)) {
            if (line.english() == null) missing++;
            else assertEquals("under the wrong line", MockModel.english(line.text()), line.english());
        }
        return missing;
    }

    @Test public void translatesSeveralFilesThroughOnePool() throws Exception {
        first.script((n, lines) -> Answer.good(lines).delay(30));
        long a = add("a", lines(210, 1));
        long b = add("b", lines(190, 2));
        long c = add("c", lines(90, 3));
        runner.start(options(Options.ONLINE));
        await(Phase.IDLE);
        for (long id : new long[]{a, b, c}) {
            assertEquals(0, check(id));
            assertEquals(Item.DONE, store.item(id).state);
            assertEquals(store.item(id).lines, store.item(id).done);
        }
        assertEquals("even parts of at most 40", 6 + 5 + 3, first.requests.get());
        assertEquals(4, first.mostAtOnce.get());
        assertTrue("connections are reused: " + first.connections, first.connections.get() <= 6);
        assertEquals(9, written.size());
        assertTrue("pinyin does not wait for the network", written.indexOf("c.pinyin") < written.indexOf("a.english"));
        assertEquals("{\"groq\":210}", store.item(a).engines);
        assertFalse("the key stays out of the body", first.bodies.get(0).split("\r\n\r\n", 2)[1].contains("test-key"));
    }

    @Test public void sendsRepeatedLinesOnceAndRemembersThem() throws Exception {
        List<String> song = lines(30, 9);
        List<String> one = new ArrayList<>(lines(50, 1));
        one.addAll(song);
        List<String> two = new ArrayList<>(song);
        two.addAll(lines(50, 2));
        two.addAll(song);
        long a = add("a", one);
        long b = add("b", two);
        runner.start(options(Options.ONLINE));
        await(Phase.IDLE);
        assertEquals(0, check(a) + check(b));
        assertEquals(130, first.linesAsked.get());

        long again = add("again", one);
        runner.start(options(Options.ONLINE));
        await(Phase.IDLE);
        assertEquals(0, check(again));
        assertEquals("a second run costs nothing", 130, first.linesAsked.get());
    }

    @Test public void survivesEveryKindOfTrouble() throws Exception {
        Random random = new Random(5);
        first.script((n, lines) -> {
            int kind;
            synchronized (random) {
                kind = random.nextInt(9);
            }
            Answer good = Answer.good(lines);
            if (lines.size() < 4) return good;
            String[] all = good.body().split("\n");
            switch (kind) {
                case 0: return Answer.error(429, "Retry-After: 0.2\r\n", "{}");
                case 1: return good.cut("length", lines.size() / 2);
                case 2: return good.dropAfter(good.body().length() / 2);
                case 3: {
                    // Two lines merged, and every number after them wrong by one.
                    StringBuilder shifted = new StringBuilder();
                    int at = lines.size() / 2;
                    for (int i = 0; i < lines.size() - 1; i++) {
                        String line = i < at ? all[i] : i == at ? all[i] + " " + MockModel.english(lines.get(at + 1)[1])
                                : (i + 1) + all[i + 1].substring(all[i + 1].indexOf('|'));
                        shifted.append(line).append('\n');
                    }
                    return Answer.text(shifted.toString());
                }
                case 4: return Answer.text(good.body().replaceFirst("(?m)^3\\|.*\n", ""));
                case 5: return Answer.error(200, "", "");
                default: return good;
            }
        });
        long a = add("a", lines(400, 11));
        long b = add("b", lines(300, 12));
        runner.start(options(Options.NONE));
        await(Phase.IDLE);
        assertEquals(0, check(a) + check(b));
        assertEquals(0, store.item(a).missing + store.item(b).missing);
    }

    @Test public void movesToTheNextEngineWhenTheDayIsUsedUp() throws Exception {
        first.script((n, lines) -> n <= 2 ? Answer.good(lines)
                : Answer.error(429, "", "Rate limit: free-models-per-day"));
        long a = add("a", lines(400, 21));
        runner.start(options(Options.ONLINE));
        await(Phase.IDLE);
        assertEquals(0, check(a));
        JSONObject engines = new JSONObject(store.item(a).engines);
        assertEquals(80, engines.getInt("groq"));
        assertEquals(320, engines.getInt("mistral"));
        assertTrue(store.exhaustedUntil("groq") > System.currentTimeMillis());

        int asked = first.requests.get();
        add("b", lines(40, 22));
        runner.start(options(Options.ONLINE));
        await(Phase.IDLE);
        assertEquals("a used-up engine is left alone until it resets", asked, first.requests.get());
    }

    @Test public void pausesForOneEngineAndGoesOnInANewProcess() throws Exception {
        first.script((n, lines) -> n <= 3 ? Answer.good(lines) : Answer.error(429, "Retry-After: 7200\r\n", "{}"));
        long a = add("a", lines(400, 31));
        runner.start(options(Options.NONE));
        await(Phase.PAUSED);
        assertTrue(runner.status().until() > System.currentTimeMillis());
        assertTrue(runner.status().message(), runner.status().message().contains("quota"));
        assertEquals(280, check(a));
        assertEquals(Item.QUEUED, store.item(a).state);
        assertEquals(0, second.requests.get());

        store.setExhausted("groq", 0);
        first.script((n, lines) -> Answer.good(lines));
        first.linesAsked.set(0);
        runner.close();
        runner = runner();
        runner.start(options(Options.NONE));
        await(Phase.IDLE);
        assertEquals(0, check(a));
        assertEquals("only what was missing", 280, first.linesAsked.get());
    }

    @Test public void pauseKeepsWhatHadArrived() throws Exception {
        first.script((n, lines) -> Answer.good(lines).perLine(20));
        long a = add("a", lines(160, 41));
        runner.start(options(Options.ONLINE));
        Thread.sleep(500);
        runner.pause();
        await(Phase.PAUSED);
        int left = check(a);
        assertTrue("some lines were kept, " + left + " are left", left > 0 && left < 160);
        first.script((n, lines) -> Answer.good(lines));
        runner.start(options(Options.ONLINE));
        await(Phase.IDLE);
        assertEquals(0, check(a));
    }

    @Test public void aBadKeyStopsWithAReasonAndLosesNothing() throws Exception {
        first.script((n, lines) -> Answer.error(401, "", "{\"error\":\"nope\"}"));
        long a = add("a", lines(100, 51));
        runner.start(options(Options.NONE));
        await(Phase.PAUSED);
        assertEquals("First did not accept the API key.", runner.status().message());
        assertEquals(Item.QUEUED, store.item(a).state);
    }

    @Test public void aModelThatIgnoresTheFormatIsNotTrusted() throws Exception {
        first.script((n, lines) -> {
            StringBuilder prose = new StringBuilder();
            for (String[] line : lines) prose.append(MockModel.english(line[1])).append('\n');
            return Answer.text(prose.toString());
        });
        long a = add("a", lines(100, 61));
        runner.start(options(Options.NONE));
        await(Phase.PAUSED);
        assertTrue(runner.status().message(), runner.status().message().contains("Choose another"));
        assertEquals(100, check(a));
        assertEquals(Item.QUEUED, store.item(a).state);
    }

    @Test public void oneStubbornLineIsReportedAndTheRestIsDone() throws Exception {
        List<String> lines = lines(100, 71);
        String stubborn = lines.get(50);
        first.script((n, asked) -> {
            StringBuilder reply = new StringBuilder();
            for (String line : Answer.good(asked).body().split("\n")) {
                if (!line.endsWith(MockModel.english(stubborn))) reply.append(line).append('\n');
            }
            return Answer.text(reply.toString());
        });
        long a = add("a", lines);
        long b = add("b", lines(40, 72));
        runner.start(options(Options.ONLINE));
        await(Phase.IDLE);
        assertEquals(1, check(a));
        assertEquals(1, store.item(a).missing);
        assertNull(store.lines(a, 50, 1).get(0).english());
        assertEquals(0, check(b));
    }

    @Test public void aFileThatCannotBeWrittenDoesNotStopTheOthers() throws Exception {
        unwritable = "a";
        long a = add("a", lines(50, 81));
        long b = add("b", lines(50, 82));
        runner.start(options(Options.ONLINE));
        await(Phase.IDLE);
        assertEquals("The folder is gone.", store.item(a).error);
        assertEquals(0, check(a) + check(b));
        assertNull(store.item(b).error);
        assertTrue(written.contains("b.english"));
    }

    @Test public void pinyinAloneNeedsNoEngineAndNoConnection() throws Exception {
        online.set(false);
        long a = add("a", lines(50, 98));
        runner.start(new Options(options(Options.NONE).json().put("english", false)));
        await(Phase.IDLE);
        assertEquals(Item.DONE, store.item(a).state);
        assertEquals(List.of("a.pinyin", "a.gloss"), written);
        assertEquals(0, first.requests.get());
    }

    @Test public void waitsForTheConnection() throws Exception {
        online.set(false);
        long a = add("a", lines(50, 91));
        runner.start(options(Options.ONLINE));
        Thread.sleep(300);
        assertEquals(Phase.WAITING, runner.status().phase());
        assertEquals(0, first.requests.get());
        online.set(true);
        runner.nudge();
        await(Phase.IDLE);
        assertEquals(0, check(a));
    }

    @Test public void aRemovedFileLeavesItsSharedLinesToTheOther() throws Exception {
        first.script((n, lines) -> Answer.good(lines).delay(300));
        List<String> shared = lines(300, 95);
        long a = add("a", shared);
        long b = add("b", shared);
        runner.start(options(Options.ONLINE));
        Thread.sleep(150);
        runner.drop(a);
        store.remove(a);
        await(Phase.IDLE);
        assertEquals(0, check(b));
        assertEquals(Item.DONE, store.item(b).state);
    }

    @Test public void checksGlossesAfterAllTheEnglish() throws Exception {
        first.script((n, lines) -> {
            if (lines.get(0).length < 3) return Answer.good(lines);
            StringBuilder fixes = new StringBuilder();
            for (String[] line : lines) fixes.append(line[0]).append("|1=better|99=nonsense|2=中文\n");
            return Answer.text(fixes.toString());
        });
        long a = add("a", lines(100, 96));
        runner.start(new Options(options(Options.ONLINE).json().put("checkGlosses", true)));
        await(Phase.IDLE);
        assertEquals(0, check(a));
        assertEquals("{\"0\":\"better\"}", store.lines(a, 0, 1).get(0).fixes());
        assertEquals(List.of("a.pinyin", "a.gloss", "a.english"), written);
    }

    @Test public void storeOrdersCachesAndForgets() {
        long a = add("a", lines(3, 1));
        long b = add("b", lines(3, 2));
        long c = add("c", lines(3, 3));
        store.order(new long[]{c, a, b});
        List<String> titles = new ArrayList<>();
        for (Item item : store.items()) titles.add(item.title);
        assertEquals(List.of("c", "a", "b"), titles);
        store.save(b, "x", List.of(new Store.Result(1, "key", "one")));
        assertEquals(1, store.item(b).done);
        assertEquals(new HashMap<>(Map.of("key", "one")), store.cached("x", List.of("key", "none")));
        assertTrue(store.cached("y", List.of("key")).isEmpty());
        StringBuilder noise = new StringBuilder("长".repeat(1_000));
        Random random = new Random(1);
        // Barely compressible, so the stored form is larger than one cursor window.
        while (noise.length() < 1_500_000) noise.append((char) (0x4e00 + random.nextInt(20_000)));
        String big = noise.toString();
        assertEquals(big, store.source(store.add(Item.TEXT, "big", big, List.of(), null)));
        store.remove(a);
        assertTrue(store.lines(a, 0, 10).isEmpty());
        store.countRequest("x", "2026-12-24");
        store.countRequest("x", "2026-12-24");
        assertEquals(2, store.requests("x", "2026-12-24"));
        store.countRequest("x", "2026-12-25");
        assertEquals(1, store.requests("x", "2026-12-25"));
    }
}
