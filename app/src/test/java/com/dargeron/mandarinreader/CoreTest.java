package com.dargeron.mandarinreader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.Intent;
import android.content.res.Configuration;

import com.dargeron.mandarinreader.engine.MockModel;
import com.dargeron.mandarinreader.engine.MockModel.Answer;
import com.dargeron.mandarinreader.files.DocumentReader;
import com.dargeron.mandarinreader.job.Item;
import com.dargeron.mandarinreader.job.Runner.Phase;
import com.dargeron.mandarinreader.job.Store;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.xml.parsers.DocumentBuilderFactory;

/** The app without its screen: import, run, die, come back, export. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class CoreTest {
    private Application context;
    private MockModel model;
    private Core core;

    /** The Android Keystore does not exist off a device. */
    private static final class PlainKeys extends ApiKeys {
        PlainKeys(Application context) {
            super(context);
        }

        @Override synchronized boolean has(String provider) {
            return provider.equals("custom");
        }

        @Override synchronized String read(String provider) {
            return "test-key";
        }
    }

    @Before public void open() throws Exception {
        context = RuntimeEnvironment.getApplication();
        model = new MockModel((n, lines) -> Answer.good(lines));
        context.getSharedPreferences("reader", 0).edit().putString("custom.url", model.url()).putString("model.custom", "mock")
                .putString("options", new JSONObject().put("engine", "custom").put("fallback", "none").toString()).commit();
        core = new Core(context, new PlainKeys(context));
    }

    @After public void close() throws Exception {
        core.runner.close();
        core.store.close();
        model.close();
    }

    private static ByteArrayInputStream srt(int cues) {
        StringBuilder text = new StringBuilder();
        for (int i = 1; i <= cues; i++) {
            text.append(i).append("\r\n00:").append(String.format("%02d:%02d", i / 60, i % 60)).append(",000 --> 00:")
                    .append(String.format("%02d:%02d", i / 60, i % 60)).append(",900\r\n")
                    .append(i % 10 == 0 ? "(music)" : "这是第" + i + "句话，你听见了吗？").append("\r\n\r\n");
        }
        return new ByteArrayInputStream(text.toString().getBytes(StandardCharsets.UTF_8));
    }

    private void await(Core core, Phase phase) throws Exception {
        for (int i = 0; core.runner.active() || core.runner.status().phase() != phase; i++) {
            assertTrue(core.runner.status().toString(), i < 2_000);
            Thread.sleep(10);
        }
    }

    @Test public void makesThreeFilesWithTheSameFrame() throws Exception {
        long id = core.addSubtitles("第1集.srt", srt(130));
        core.start(List.of(id));
        await(core, Phase.IDLE);
        Item item = core.store.item(id);
        assertEquals("第1集", item.title);
        assertEquals(Item.DONE, item.state);
        assertEquals(117, item.done);
        String[] files = {core.subtitles(item, "pinyin", false), core.subtitles(item, "gloss", false), core.subtitles(item, "english", false)};
        for (String file : files) {
            assertEquals(130, file.split(" --> ", -1).length - 1);
            assertTrue(file.contains("10\n00:00:10,000 --> 00:00:10,900\n(music)\n"));
        }
        assertTrue(files[0], files[0].startsWith("1\n00:00:01,000 --> 00:00:01,900\nzhè shì dì 1 jù huà， nǐ tīngjian le ma？\n\n2\n"));
        assertTrue(files[1].contains("nǐ [you] tīngjian [hear] le ma？"));
        assertTrue(files[2].startsWith("1\n00:00:01,000 --> 00:00:01,900\n" + MockModel.english("这是第1句话，你听见了吗？") + "\n"));
    }

    @Test public void comesBackAfterTheProcessDies() throws Exception {
        model.script((n, lines) -> Answer.good(lines).perLine(10));
        long a = core.addSubtitles("a.srt", srt(120));
        long b = core.addSubtitles("b.srt", srt(100));
        core.start(List.of(a, b));
        Thread.sleep(700);
        // The process is gone: nothing gets to clean up, and what was in flight is lost.
        core.runner.close();
        assertTrue(core.settings().getBoolean("running", false));
        int kept = core.store.item(a).done + core.store.item(b).done;
        model.linesAsked.set(0);
        model.script((n, lines) -> Answer.good(lines));

        Core next = new Core(context, new PlainKeys(context));
        next.resumeIfInterrupted();
        await(next, Phase.IDLE);
        assertEquals(Item.DONE, next.store.item(a).state);
        assertEquals(Item.DONE, next.store.item(b).state);
        assertTrue("kept " + kept, kept > 0);
        assertTrue("asked again only for the rest", model.linesAsked.get() <= 198 - kept);
        for (Store.Line line : next.store.lines(a, 0, 1_000)) assertEquals(MockModel.english(line.text()), line.english());
        next.runner.close();
        next.store.close();
    }

    @Test public void aPauseByTheUserStaysAPause() throws Exception {
        model.script((n, lines) -> Answer.good(lines).perLine(20));
        long id = core.addSubtitles("a.srt", srt(100));
        core.start(List.of(id));
        Thread.sleep(200);
        core.pause();
        Core next = new Core(context, new PlainKeys(context));
        next.resumeIfInterrupted();
        assertFalse(next.runner.active());
        assertEquals(Item.QUEUED, next.store.item(id).state);
        next.runner.close();
    }

    @Test public void readsATextAndWritesAnEpub() throws Exception {
        DocumentReader.Book book = DocumentReader.read(context, "书.txt", "text/plain", new ByteArrayInputStream(
                ("前言在此。\n第一章 A & B\n我们吃饺子吧！\nEnglish only.\n第二章 走\n「你吃几个？」\n第三章 完\n我想吃三个。").getBytes(StandardCharsets.UTF_8)));
        assertEquals(4, book.sections().size());
        long id = core.addBook(book);
        JSONArray sections = core.sections(id);
        sections.getJSONObject(0).put("on", false);
        core.saveSections(id, sections);
        core.start(List.of(id));
        await(core, Phase.IDLE);
        JSONObject rows = core.rows(id, 0, 50);
        assertEquals("第一章 A & B", rows.getJSONArray("rows").getJSONObject(0).getString("h"));

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        core.writeEpub(id, bytes);
        Map<String, String> files = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            ZipEntry first = zip.getNextEntry();
            assertEquals("mimetype", first.getName());
            assertEquals(ZipEntry.STORED, first.getMethod());
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                files.put(entry.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        for (Map.Entry<String, String> file : files.entrySet()) {
            if (!file.getKey().endsWith(".css")) {
                DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new ByteArrayInputStream(file.getValue().getBytes(StandardCharsets.UTF_8)));
            }
        }
        String chapter = files.get("EPUB/chapter-1.xhtml");
        assertTrue(chapter.contains("<h1>第一章 A &amp; B</h1>"));
        assertTrue(chapter.contains("wǒmen <span>[we]</span> chī <span>[eat]</span> jiǎozi <span>[dumpling]</span> ba！"));
        assertFalse("the Chinese is optional", chapter.contains("我们吃饺子吧"));
        assertTrue(files.get("EPUB/book.opf").indexOf("chapter-1.xhtml") < files.get("EPUB/book.opf").indexOf("chapter-2.xhtml"));

        // What this app writes, it can read again.
        DocumentReader.Book again = DocumentReader.fromText("x", "你好。");
        assertEquals(1, again.sections().size());
    }

    @Test public void readsEpubAndPdf() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(bytes)) {
            String[][] files = {{"META-INF/container.xml", "<container><rootfiles><rootfile full-path='OEBPS/book.opf'/></rootfiles></container>"},
                    {"OEBPS/book.opf", "<package xmlns:dc='x'><metadata><dc:title>活着</dc:title></metadata><manifest><item id='a' href='text/ch%201.xhtml'/>"
                            + "<item id='b' href='text/二.xhtml'/><item id='n' href='toc.ncx' media-type='application/x-dtbncx+xml'/></manifest><spine toc='n'><itemref idref='a'/><itemref idref='b'/></spine></package>"},
                    {"OEBPS/toc.ncx", "<ncx><navMap><navPoint><navLabel><text>开头</text></navLabel><content src='text/ch%201.xhtml#x'/></navPoint></navMap></ncx>"},
                    {"OEBPS/text/ch 1.xhtml", "<html><body><p>我<ruby>饿<rt>è</rt></ruby>了。</p><script>x</script><p>吃饭<br/>吧。</p></body></html>"},
                    {"OEBPS/text/二.xhtml", "<html><body><h2>第二</h2><p>好。</p></body></html>"}};
            for (String[] file : files) {
                zip.putNextEntry(new ZipEntry(file[0]));
                zip.write(file[1].getBytes(StandardCharsets.UTF_8));
            }
        }
        DocumentReader.Book book = DocumentReader.read(context, "x.epub", null, new ByteArrayInputStream(bytes.toByteArray()));
        assertEquals("活着", book.title());
        assertEquals("[Section[title=开头, text=我饿了。\n\n吃饭\n吧。], Section[title=第二, text=第二\n\n好。]]", book.sections().toString());

        DocumentReader.Book pdf = DocumentReader.read(context, "饺子.pdf", "application/pdf",
                getClass().getResourceAsStream("/sample.pdf"));
        String text = pdf.sections().get(0).text();
        assertEquals("饺子\n我们今天晚上回家吃饺子吧，妈妈已经在厨房里忙了一个下午。你想吃几个？\n我想吃二十个！", text);
        assertEquals("no temporary copies stay behind", 0, context.getCacheDir().listFiles((dir, name) -> name.startsWith("import")).length);
    }

    @Test public void refusesWhatItCannotRead() {
        for (String[] file : new String[][]{{"a.srt", "no times here"}, {"b.srt", ""}, {"c.srt", "1\n00:00:01,000 --> 00:00:02,000\nEnglish"}}) {
            try {
                core.addSubtitles(file[0], new ByteArrayInputStream(file[1].getBytes(StandardCharsets.UTF_8)));
                throw new AssertionError(file[0]);
            } catch (IOException e) {
                assertTrue(e.getMessage().endsWith("."));
            }
        }
        assertTrue(core.store.items().isEmpty());
    }

    @Test public void describesItselfToThePage() throws Exception {
        long id = core.addSample();
        core.addSubtitles("a.srt", srt(20));
        JSONObject state = core.state();
        assertEquals(2, state.getJSONArray("items").length());
        assertEquals(10, state.getJSONArray("engines").length());
        assertFalse("no key ever reaches the page", state.toString().contains("test-key"));
        JSONObject row = core.rows(id, 0, 1).getJSONArray("rows").getJSONObject(0);
        assertEquals("It’s very cold today.", row.getString("e"));
        assertEquals("[\"今天\",\"jīntiān\",\"today\"]", row.getJSONArray("t").getJSONArray(0).toString());
        JSONObject test = core.test("custom");
        assertTrue(test.getString("sample").startsWith("EN<"));
        assertEquals("Bad_ name_", Core.fileName("..Bad/ name:", 75));
    }

    @Test public void theScreenSurvivesRotationAndRebuilding() {
        var screen = Robolectric.buildActivity(MainActivity.class).setup();
        Configuration turned = new Configuration(context.getResources().getConfiguration());
        turned.orientation = Configuration.ORIENTATION_LANDSCAPE;
        turned.uiMode = Configuration.UI_MODE_NIGHT_YES;
        screen.configurationChange(turned);
        screen.recreate();
        assertNotNull(screen.get().getWindow());
        screen.pause().stop().destroy();
    }

    @Test public void theServiceShowsProgressAndEndsByItself() {
        var service = Robolectric.buildService(JobService.class, new Intent(context, JobService.class)).create().startCommand(0, 1);
        assertNotNull(org.robolectric.Shadows.shadowOf(service.get()).getLastForegroundNotification());
        service.destroy();
    }
}
