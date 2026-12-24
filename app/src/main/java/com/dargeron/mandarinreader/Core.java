package com.dargeron.mandarinreader;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.dargeron.mandarinreader.engine.Batch;
import com.dargeron.mandarinreader.engine.ChatClient;
import com.dargeron.mandarinreader.engine.ChatTranslator;
import com.dargeron.mandarinreader.engine.DeviceTranslator;
import com.dargeron.mandarinreader.engine.EngineFailure;
import com.dargeron.mandarinreader.engine.EngineSpec;
import com.dargeron.mandarinreader.engine.Engines;
import com.dargeron.mandarinreader.engine.Translator;
import com.dargeron.mandarinreader.files.DocumentReader;
import com.dargeron.mandarinreader.files.EpubWriter;
import com.dargeron.mandarinreader.files.OutputFolder;
import com.dargeron.mandarinreader.job.Item;
import com.dargeron.mandarinreader.job.Options;
import com.dargeron.mandarinreader.job.Runner;
import com.dargeron.mandarinreader.job.Runner.Phase;
import com.dargeron.mandarinreader.job.Store;
import com.dargeron.mandarinreader.subs.SubtitleReader;
import com.dargeron.mandarinreader.subs.Track;
import com.dargeron.mandarinreader.text.Annotator;
import com.dargeron.mandarinreader.text.Lexicon;
import com.dargeron.mandarinreader.text.Lines;
import com.dargeron.mandarinreader.text.NameFinder;
import com.dargeron.mandarinreader.text.Passages;
import com.dargeron.mandarinreader.text.TextDecoder;
import com.dargeron.mandarinreader.text.Token;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The one object that owns the texts, the settings and the running job. Screens and the service come and go
 * around it. Everything here may touch the disk, so nothing here is called on the main thread except
 * {@link #listen} and {@link #busy}.
 */
public final class Core implements Runner.Host {
    public interface Listener {
        /** Something changed; called on the main thread, at most a few times a second. */
        void changed();
    }

    private static final String TAG = "MandarinReader";
    private static final int MAX_SUBTITLE = 8_000_000;
    private static final long CHANGE_INTERVAL = 250;
    private static Core instance;

    private final Context context;
    private final SharedPreferences settings;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private final ChatTranslator online;
    private final DeviceTranslator device = new DeviceTranslator();
    private final Object changeLock = new Object();
    final ApiKeys keys;
    final Store store;
    final Runner runner;
    private Annotator annotator;
    private volatile boolean connected = true;
    private volatile String deviceState = "";
    private boolean changePending;
    private long lastChange;
    private long parsedId = -1;
    private Track parsed;

    public static synchronized Core get(Context context) {
        if (instance == null) instance = new Core(context.getApplicationContext(), new ApiKeys(context));
        return instance;
    }

    Core(Context context, ApiKeys keys) {
        this.context = context;
        this.keys = keys;
        settings = context.getSharedPreferences("reader", Context.MODE_PRIVATE);
        store = new Store(context);
        online = new ChatTranslator(new ChatClient(), keys::read);
        runner = new Runner(store, this);
        watchConnection();
    }

    private void watchConnection() {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        if (manager == null) return;
        connected = manager.getActiveNetwork() != null;
        try {
            // Any network counts. Android marks many working networks in China as "without internet",
            // because its own test address is blocked there.
            manager.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    connected = true;
                    runner.nudge();
                    changed();
                }

                @Override public void onLost(Network network) {
                    connected = false;
                    changed();
                }
            });
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot watch the connection", e);
        }
    }

    // Listening

    public void listen(Listener listener) {
        listeners.add(listener);
    }

    public void unlisten(Listener listener) {
        listeners.remove(listener);
    }

    @Override public void changed() {
        synchronized (changeLock) {
            if (changePending) return;
            changePending = true;
            long wait = Math.max(0, lastChange + CHANGE_INTERVAL - System.currentTimeMillis());
            main.postDelayed(this::announce, wait);
        }
    }

    private void announce() {
        synchronized (changeLock) {
            changePending = false;
            lastChange = System.currentTimeMillis();
        }
        for (Listener listener : listeners) listener.changed();
    }

    // Runner.Host

    @Override public EngineSpec ready(String id) {
        EngineSpec spec = configured(id);
        if (spec == null) return null;
        if (!spec.online()) return spec;
        return problem(spec).isEmpty() ? spec : null;
    }

    /** The engine with the user's own address, account and model filled in. */
    EngineSpec configured(String id) {
        EngineSpec spec = Engines.get(id);
        if (spec == null || !spec.online()) return spec;
        String url = id.equals(Engines.CUSTOM) ? settings.getString("custom.url", "")
                : spec.url().replace("{account}", settings.getString("cloudflare.account", ""));
        return spec.at(url.replaceFirst("/+$", ""), settings.getString("model." + id, spec.model()));
    }

    /** What is missing before the engine can be used, or an empty text. */
    private String problem(EngineSpec spec) {
        if (!spec.online()) return "";
        if (spec.id().equals("cloudflare") && settings.getString("cloudflare.account", "").isEmpty()) return "Needs your account ID";
        if (spec.url().isEmpty()) return "Needs an address";
        if (spec.model().isEmpty()) return "Needs a model name";
        return keys.has(spec.key()) ? "" : "Needs a key";
    }

    @Override public Translator translator(EngineSpec engine) {
        if (engine.online()) return online;
        return new Translator() {
            @Override public void translate(EngineSpec spec, Batch batch, Sink sink) throws EngineFailure {
                prepareDevice();
                device.translate(spec, batch, sink);
            }

            @Override public void cancel() {
                device.cancel();
            }
        };
    }

    /** Fetches the on-device model if need be, and shows that it is doing so. */
    void prepareDevice() throws EngineFailure {
        if (deviceState.equals("ready")) return;
        deviceState = "downloading";
        changed();
        try {
            device.prepare();
            deviceState = "ready";
        } catch (EngineFailure e) {
            deviceState = "";
            throw e;
        } finally {
            changed();
        }
    }

    @Override public ChatTranslator checker(EngineSpec engine) {
        return engine.online() ? online : null;
    }

    @Override public synchronized Annotator annotator() throws IOException {
        if (annotator == null) {
            ByteBuffer data;
            try (AssetFileDescriptor asset = context.getAssets().openFd("lexicon.bin");
                 FileInputStream in = asset.createInputStream()) {
                data = in.getChannel().map(FileChannel.MapMode.READ_ONLY, asset.getStartOffset(), asset.getLength());
            } catch (IOException compressed) {
                // Only if the package was built without the noCompress rule.
                try (InputStream in = context.getAssets().open("lexicon.bin")) {
                    data = ByteBuffer.wrap(DocumentReader.bytes(in, 40_000_000));
                }
            }
            annotator = new Annotator(new Lexicon(data));
        }
        return annotator;
    }

    @Override public boolean connected() {
        return connected;
    }

    @Override public void write(long id, String output, Options options) throws Exception {
        String folder = settings.getString("folder", "");
        // Without a folder the results wait in the app until they are saved by hand.
        if (folder.isEmpty()) return;
        Item item = store.item(id);
        if (item == null) return;
        JSONObject outputs = new JSONObject(item.outputs);
        JSONObject before = outputs.optJSONObject(output);
        String name = fileName(item.title, 75) + "." + (output.equals("gloss") ? "pinyin-gloss" : output) + ".srt";
        Uri previous = before == null ? null : Uri.parse(before.optString("uri"));
        Uri written = new OutputFolder(context, Uri.parse(folder)).write(name, subtitles(item, output, options.spoken), previous);
        store.set(id, "outputs", outputs.put(output, new JSONObject().put("name", name).put("uri", written.toString())));
        store.set(id, "error", null);
    }

    // Making the files

    private synchronized Track track(long id) throws IOException {
        if (parsedId != id) {
            parsed = new Track(SubtitleReader.read(store.source(id)));
            parsedId = id;
        }
        return parsed;
    }

    /** One of the three SRT files. Lines without a translation keep their Chinese, so that no cue is empty. */
    String subtitles(Item item, String output, boolean spoken) throws IOException {
        List<Store.Line> lines = store.lines(item.id, 0, item.lines);
        if (output.equals("english")) {
            return track(item.id).write(i -> lines.get(i).english() == null ? lines.get(i).text() : lines.get(i).english());
        }
        Annotator reader = annotator();
        Map<String, String> names = names(item);
        boolean glosses = output.equals("gloss");
        return track(item.id).write(i -> Lines.reading(tokens(reader, lines.get(i), names, spoken), glosses));
    }

    private static List<Token> tokens(Annotator reader, Store.Line line, Map<String, String> names, boolean spoken) {
        List<Token> tokens = reader.annotate(line.text(), names, spoken);
        if (line.fixes() == null) return tokens;
        try {
            JSONObject fixes = new JSONObject(line.fixes());
            for (Iterator<String> keys = fixes.keys(); keys.hasNext(); ) {
                String key = keys.next();
                int index = Integer.parseInt(key);
                if (index >= tokens.size()) continue;
                Token token = tokens.get(index);
                String gloss = fixes.getString(key);
                int slash = gloss.lastIndexOf('/');
                String pinyin = token.pinyin();
                if (slash >= 0) {
                    // A new reading counts only if the dictionary knows it for this word.
                    String marked = gloss.substring(slash + 1).trim();
                    if (reader.isReading(token.text(), marked)) pinyin = marked;
                    if (reader.isReading(token.text(), marked) || !isPlain(marked)) gloss = gloss.substring(0, slash).trim();
                }
                tokens.set(index, new Token(token.text(), pinyin, gloss));
            }
        } catch (JSONException | NumberFormatException e) {
            Log.w(TAG, "Unreadable gloss corrections", e);
        }
        return tokens;
    }

    private static boolean isPlain(String text) {
        return text.chars().allMatch(c -> c < 128);
    }

    private Map<String, String> names(Item item) throws IOException {
        Map<String, String> names = new HashMap<>();
        if (item.names == null) {
            List<String> texts = new ArrayList<>();
            for (Store.Line line : store.lines(item.id, 0, 4_000)) texts.add(line.text());
            return new NameFinder(annotator()).find(Collections.singleton(texts));
        }
        try {
            JSONObject json = new JSONObject(item.names);
            for (Iterator<String> keys = json.keys(); keys.hasNext(); ) {
                String key = keys.next();
                names.put(key, json.getString(key));
            }
        } catch (JSONException e) {
            Log.w(TAG, "Unreadable names", e);
        }
        return names;
    }

    /** Writes the finished part of a text as a study EPUB. */
    void writeEpub(long id, OutputStream out) throws Exception {
        Item item = store.item(id);
        if (item == null) throw new IOException("This text is no longer in the app.");
        boolean original = settings.getBoolean("original", false);
        boolean spoken = options().spoken;
        String note = new JSONObject(item.engines).has(Engines.DEVICE) ? "Translated by Google" : "";
        List<String> titles = sectionTitles(id);
        Annotator reader = annotator();
        Map<String, String> names = names(item);
        try (EpubWriter epub = new EpubWriter(out, item.title)) {
            int section = -1;
            for (int from = 0; from < item.lines; from += 1_000) {
                for (Store.Line line : store.lines(id, from, 1_000)) {
                    if (line.english() == null) continue;
                    if (line.section() != section) {
                        section = line.section();
                        epub.chapter(section < titles.size() ? titles.get(section) : "", note);
                    }
                    List<Token> tokens = tokens(reader, line, names, spoken);
                    epub.sentence(original ? line.text() : null, Lines.reading(tokens, false), Lines.reading(tokens, true), line.english());
                }
            }
            epub.finish();
        }
    }

    static String fileName(String title, int longest) {
        String name = title.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]", "_").strip().replaceFirst("^\\.+", "");
        if (name.length() > longest) name = name.substring(0, longest);
        if (!name.isEmpty() && Character.isHighSurrogate(name.charAt(name.length() - 1))) name = name.substring(0, name.length() - 1);
        return name.isEmpty() ? "Mandarin Reader" : name;
    }

    // Bringing texts in

    /** Imports one subtitle file. While a run is going, the file joins it. */
    long addSubtitles(String name, InputStream in) throws IOException {
        String text = TextDecoder.decode(DocumentReader.bytes(in, MAX_SUBTITLE));
        if (text == null) throw new IOException("The encoding of this file is not known. Save it as UTF-8 and add it again.");
        Track track = new Track(SubtitleReader.read(text));
        if (track.lines().isEmpty()) throw new IOException("No Chinese was found in these subtitles.");
        long id = store.add(Item.SUBTITLES, name.replaceFirst("(?i)\\.(srt|ass|ssa|vtt)$", ""), text, track.lines(), null);
        if (runner.active()) {
            store.setState(id, Item.QUEUED, null);
            runner.start(options());
        }
        return id;
    }

    long addBook(DocumentReader.Book book) throws JSONException {
        return store.add(Item.TEXT, book.title(), bookJson(book.sections()).toString(), List.of(), null);
    }

    /** A short finished text, to see the layout and the EPUB without setting anything up. */
    long addSample() throws IOException, JSONException {
        String[][] sample = {{"今天天气很冷。", "It’s very cold today."}, {"我们回家吃饺子吧！", "Let’s go home and have dumplings!"},
                {"你想吃几个？", "How many would you like?"}, {"越多越好！", "The more the better!"}};
        List<String> lines = new ArrayList<>();
        List<Store.Result> english = new ArrayList<>();
        for (String[] pair : sample) {
            english.add(new Store.Result(lines.size(), null, pair[1]));
            lines.add(pair[0]);
        }
        long id = addBook(DocumentReader.fromText("Dumplings for dinner", String.join("\n", lines)));
        store.replace(id, null, lines, null);
        store.save(id, "", english);
        store.setState(id, Item.DONE, null);
        return id;
    }

    private static JSONObject bookJson(List<DocumentReader.Section> sections) throws JSONException {
        JSONArray list = new JSONArray();
        for (DocumentReader.Section section : sections) {
            list.put(new JSONObject().put("title", section.title()).put("text", section.text())
                    .put("on", true));
        }
        return new JSONObject().put("sections", list);
    }

    JSONArray sections(long id) throws JSONException {
        return new JSONObject(store.source(id)).getJSONArray("sections");
    }

    void saveSections(long id, JSONArray sections) throws JSONException {
        store.replace(id, new JSONObject().put("sections", sections).toString(), null, null);
    }

    private List<String> sectionTitles(long id) throws JSONException {
        List<String> titles = new ArrayList<>();
        JSONArray sections = sections(id);
        for (int i = 0; i < sections.length(); i++) titles.add(sections.getJSONObject(i).getString("title"));
        return titles;
    }

    // Running

    Options options() {
        try {
            JSONObject json = new JSONObject(settings.getString("options", "{}"));
            if (!json.has("engine")) json.put("engine", defaultEngine());
            return new Options(json);
        } catch (JSONException e) {
            return new Options(new JSONObject());
        }
    }

    /** The best engine that is ready: people who used the app before keep the provider they had set up. */
    private String defaultEngine() {
        if (keys.has("gemini")) return "gemini-lite";
        if (keys.has("luna")) return "luna";
        return Engines.DEVICE;
    }

    void saveOptions(JSONObject json) {
        settings.edit().putString("options", new Options(json).json().toString()).apply();
        changed();
    }

    SharedPreferences settings() {
        return settings;
    }

    /** Queues the items and starts the service that keeps the run alive. */
    void start(List<Long> ids) throws JSONException {
        for (long id : ids) {
            Item item = store.item(id);
            if (item == null) continue;
            if (item.kind.equals(Item.TEXT) && item.lines == 0) prepareText(item);
            store.setState(id, Item.QUEUED, null);
        }
        settings.edit().putBoolean("running", true).apply();
        runner.start(options());
        launchService();
    }

    private void prepareText(Item item) throws JSONException {
        List<String> lines = new ArrayList<>();
        List<Integer> places = new ArrayList<>();
        JSONArray sections = sections(item.id);
        for (int i = 0; i < sections.length(); i++) {
            if (!sections.getJSONObject(i).optBoolean("on", true)) continue;
            for (String passage : Passages.of(sections.getJSONObject(i).getString("text"))) {
                lines.add(passage);
                places.add(i);
            }
        }
        store.replace(item.id, null, lines, places.stream().mapToInt(Integer::intValue).toArray());
    }

    private void launchService() {
        main.post(() -> {
            try {
                context.startForegroundService(new Intent(context, JobService.class));
            } catch (RuntimeException e) {
                // Not allowed from the background. The run goes on while the app is open, and resumes when it is opened.
                Log.w(TAG, "Cannot start the service now", e);
            }
        });
    }

    void pause() {
        settings.edit().putBoolean("running", false).apply();
        runner.pause();
    }

    /** Goes on with a run that the system cut short, or that waited for a quota that is back by now. */
    void resumeIfInterrupted() {
        if (runner.active() || !settings.getBoolean("running", false)) return;
        boolean waiting = false;
        for (Item item : store.items()) waiting |= item.state.equals(Item.QUEUED);
        if (!waiting) {
            settings.edit().putBoolean("running", false).apply();
            return;
        }
        if (runner.status().phase() == Phase.PAUSED && runner.status().until() > System.currentTimeMillis()) return;
        runner.start(options());
        launchService();
    }

    boolean busy() {
        return runner.active();
    }

    /** Called when the run ends by itself. A run that paused for a reason stays marked, so that it can resume. */
    void ended() {
        if (runner.status().phase() == Phase.IDLE) settings.edit().putBoolean("running", false).apply();
    }

    // What the screen shows

    JSONObject state() throws JSONException {
        Map<Long, Integer> progress = runner.progress();
        JSONArray items = new JSONArray();
        long runLines = 0;
        long runDone = 0;
        for (Item item : store.items()) {
            if (progress.containsKey(item.id)) {
                runLines += item.lines;
                runDone += progress.get(item.id);
            }
            JSONObject outputs = new JSONObject(item.outputs);
            JSONObject names = new JSONObject();
            for (Iterator<String> keys = outputs.keys(); keys.hasNext(); ) {
                String key = keys.next();
                names.put(key, outputs.getJSONObject(key).getString("name"));
            }
            items.put(new JSONObject().put("id", item.id).put("kind", item.kind).put("title", item.title)
                    .put("state", item.state).put("lines", item.lines)
                    .put("done", Math.max(item.done, progress.getOrDefault(item.id, 0))).put("missing", item.missing)
                    .put("engines", new JSONObject(item.engines)).put("outputs", names).put("readAt", item.readAt)
                    .put("error", item.error == null ? "" : item.error));
        }
        Runner.Status status = runner.status();
        JSONObject run = new JSONObject().put("active", runner.active()).put("phase", status.phase().name().toLowerCase(java.util.Locale.ROOT))
                .put("engine", status.engine()).put("message", status.message()).put("detail", status.detail())
                .put("until", status.until()).put("remaining", runner.active() ? runner.remaining() : -1)
                .put("device", deviceState).put("lines", runLines).put("done", runDone);
        return new JSONObject().put("items", items).put("run", run).put("options", options().json())
                .put("original", settings.getBoolean("original", false))
                .put("engines", engines()).put("folder", folderName()).put("connected", connected);
    }

    private JSONArray engines() throws JSONException {
        JSONArray list = new JSONArray();
        long now = System.currentTimeMillis();
        for (EngineSpec preset : Engines.all()) {
            EngineSpec spec = configured(preset.id());
            long until = store.exhaustedUntil(spec.id());
            list.put(new JSONObject().put("id", spec.id()).put("name", spec.name()).put("free", spec.free())
                    .put("online", spec.online()).put("problem", problem(spec)).put("key", spec.key())
                    .put("keySaved", spec.online() && keys.has(spec.key())).put("model", spec.model())
                    .put("presetModel", preset.model()).put("batch", spec.batch())
                    .put("url", spec.id().equals(Engines.CUSTOM) ? spec.url() : "")
                    .put("account", spec.id().equals("cloudflare") ? settings.getString("cloudflare.account", "") : "")
                    .put("until", until > now ? until : 0).put("perDay", spec.perDay())
                    .put("today", store.requests(spec.id(), Runner.day(spec))));
        }
        return list;
    }

    private String folderName() {
        return settings.getString("folder", "").isEmpty() ? "" : settings.getString("folderName", "Chosen folder");
    }

    /** A window of lines for the reading view. */
    JSONObject rows(long id, int from, int count) throws Exception {
        Item item = store.item(id);
        if (item == null) return new JSONObject().put("lines", 0).put("rows", new JSONArray());
        Annotator reader = annotator();
        Map<String, String> names = names(item);
        boolean spoken = options().spoken;
        String[] times = item.kind.equals(Item.SUBTITLES) ? track(id).times() : null;
        List<String> titles = times == null ? sectionTitles(id) : List.of();
        JSONArray rows = new JSONArray();
        int previous = -1;
        if (times == null && from > 0) {
            List<Store.Line> before = store.lines(id, from - 1, 1);
            if (!before.isEmpty()) previous = before.get(0).section();
        }
        for (Store.Line line : store.lines(id, Math.max(0, from), Math.min(count, 200))) {
            JSONArray tokens = new JSONArray();
            for (Token token : tokens(reader, line, names, spoken)) {
                JSONArray cell = new JSONArray().put(token.text());
                if (!token.isMark()) cell.put(token.pinyin()).put(token.gloss());
                tokens.put(cell);
            }
            JSONObject row = new JSONObject().put("i", line.index()).put("t", tokens).put("e", line.english() == null ? "" : line.english());
            if (times != null) row.put("at", times[line.index()]);
            else if (line.section() != previous && titles.size() > 1) row.put("h", titles.get(line.section()));
            previous = line.section();
            rows.put(row);
        }
        return new JSONObject().put("lines", item.lines).put("rows", rows);
    }

    /** Sends three lines to an engine and reports what came back and how long it took. */
    JSONObject test(String id) throws Exception {
        EngineSpec spec = configured(id);
        String missing = problem(spec);
        if (!missing.isEmpty()) throw new IOException(missing + ".");
        List<Batch.Line> lines = List.of(new Batch.Line(0, "你怎么还在这儿？", 0), new Batch.Line(1, "我在等你啊。", 0),
                new Batch.Line(2, "走吧，回家吃饭。", 0));
        Map<Integer, String> english = new LinkedHashMap<>();
        long start = System.currentTimeMillis();
        translator(spec).translate(spec, new Batch(lines, List.of(), List.of(), Map.of(), true),
                (line, text) -> english.put(line.index(), text));
        long took = System.currentTimeMillis() - start;
        store.setExhausted(id, 0);
        if (english.isEmpty()) throw new IOException(spec.name() + " answered, but not in the form the app needs. Try another model.");
        return new JSONObject().put("millis", took).put("sample", String.join(" ", english.values()));
    }

    static List<Long> longs(JSONArray array) throws JSONException {
        List<Long> list = new ArrayList<>();
        for (int i = 0; array != null && i < array.length(); i++) list.add(array.getLong(i));
        return list;
    }

    static long[] array(List<Long> list) {
        long[] result = new long[list.size()];
        Arrays.setAll(result, list::get);
        return result;
    }
}
