package com.dargeron.mandarinreader.job;

import com.dargeron.mandarinreader.engine.Batch;
import com.dargeron.mandarinreader.engine.ChatTranslator;
import com.dargeron.mandarinreader.engine.EngineFailure;
import com.dargeron.mandarinreader.engine.EngineSpec;
import com.dargeron.mandarinreader.engine.Engines;
import com.dargeron.mandarinreader.engine.Throttle;
import com.dargeron.mandarinreader.engine.Translator;
import com.dargeron.mandarinreader.text.Annotator;
import com.dargeron.mandarinreader.text.NameFinder;
import com.dargeron.mandarinreader.text.Token;

import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Works through the queued items. All of them share one pool of requests, so the last slow request of one
 * episode never holds up the next. Every result is stored before it counts, and a new runner started on the
 * same store carries on from there.
 */
public final class Runner {
    /** What the runner needs from the app around it. */
    public interface Host {
        /** The engine with the user's own address and model filled in, or null if it is not set up. */
        EngineSpec ready(String engineId);

        Translator translator(EngineSpec engine);

        /** For checking glosses in context; null if the engine cannot do that. */
        ChatTranslator checker(EngineSpec engine);

        Annotator annotator() throws Exception;

        /** Writes one output ("pinyin", "gloss" or "english") of an item to the chosen folder. */
        void write(long item, String output, Options options) throws Exception;

        boolean connected();

        /** Something worth showing has changed. May be called often and from any thread. */
        void changed();
    }

    public enum Phase {IDLE, PREPARING, WORKING, WAITING, PAUSED}

    /** @param until when work goes on by itself, or 0; @param detail technical text for a Details control */
    public record Status(Phase phase, String engine, String message, String detail, long until) {}

    private static final int MAX_ATTEMPTS = 6;
    private static final int DOWN_AFTER = 4;
    private static final long DOWN_FOR = 3 * 60_000;
    /** Requests in a row without one usable line, after which the engine, not the text, is at fault. */
    private static final int USELESS_AFTER = 8;
    private static final long GIVE_UP_AFTER = 12 * 60_000;
    private static final long OFFLINE_FOR = 30 * 60_000;
    /** A quota that comes back within this time is waited for; a longer wait pauses the run. */
    private static final long WORTH_WAITING = 15 * 60_000;

    private static final class EngineState {
        final EngineSpec spec;
        final Throttle throttle;
        String problem;
        String detail = "";
        long exhaustedUntil;
        long downUntil;
        int useless;

        EngineState(EngineSpec spec) {
            this.spec = spec;
            throttle = new Throttle(spec);
        }
    }

    private final Store store;
    private final Host host;
    private final Object lock = new Object();
    private final ExecutorService requests = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "reader-request");
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    });
    /** Files are written one after another. */
    private final ExecutorService writer = Executors.newSingleThreadExecutor(task -> new Thread(task, "reader-writer"));

    private Thread dispatcher;
    private boolean stopping;
    private Options options;
    private List<EngineState> route = List.of();
    private final List<FileWork> files = new ArrayList<>();
    /** Line key to the places that wait for the same translation. */
    private final Map<String, List<Place>> twins = new HashMap<>();
    private Map<String, String> names = Map.of();
    private Map<String, String> terms = Map.of();
    private volatile Status status = new Status(Phase.IDLE, "", "", "", 0);
    private final Deque<long[]> pace = new ArrayDeque<>();
    private int inFlight;
    private int writing;
    private long lastSuccess;

    private record Place(FileWork file, int index) {}

    private record Outgoing(FileWork file, Batch batch, EngineState engine) {}

    public Runner(Store store, Host host) {
        this.store = store;
        this.host = host;
    }

    // Control

    /** Starts on everything that is queued, or takes in what was queued since. */
    public void start(Options chosen) {
        synchronized (lock) {
            if (dispatcher != null && !stopping) {
                addQueued();
                lock.notifyAll();
                return;
            }
            Thread previous = dispatcher;
            options = chosen;
            stopping = false;
            status = new Status(Phase.PREPARING, "", "", "", 0);
            Thread thread = new Thread(() -> run(previous), "reader-queue");
            dispatcher = thread;
            thread.start();
        }
        host.changed();
    }

    /** Stops after saving what has arrived. Nothing is lost; start() goes on from there. */
    public void pause() {
        Thread thread;
        synchronized (lock) {
            if (dispatcher == null) return;
            stopping = true;
            thread = dispatcher;
            for (EngineState engine : route) host.translator(engine.spec).cancel();
            lock.notifyAll();
        }
        host.changed();
        if (Thread.currentThread() == thread) return;
        try {
            thread.join(3_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** The connection is back, or the user wants another try now. */
    public void nudge() {
        synchronized (lock) {
            for (EngineState engine : route) {
                engine.throttle.resume();
                engine.downUntil = 0;
            }
            lastSuccess = System.currentTimeMillis();
            lock.notifyAll();
        }
    }

    /** Drops an item from the run; lines in flight for it are ignored. */
    public void drop(long id) {
        synchronized (lock) {
            for (FileWork file : files) {
                if (file.id != id) continue;
                file.finished = true;
                file.pending.clear();
                file.unchecked = null;
                // Another file may have been waiting for this one's copy of a line.
                for (List<Place> places : twins.values()) {
                    boolean owned = places.get(0).file() == file;
                    places.removeIf(place -> place.file() == file);
                    if (owned && !places.isEmpty() && !places.get(0).file().filled[places.get(0).index()]) {
                        places.get(0).file().pending.add(places.get(0).index());
                    }
                }
                twins.values().removeIf(List::isEmpty);
            }
            files.removeIf(file -> file.id == id);
            lock.notifyAll();
        }
    }

    /** Follows a new order of the queue. */
    public void reorder() {
        Map<Long, Integer> position = new HashMap<>();
        for (Item item : store.items()) position.put(item.id, item.position);
        synchronized (lock) {
            files.sort((a, b) -> Integer.compare(position.getOrDefault(a.id, 0), position.getOrDefault(b.id, 0)));
        }
    }

    public boolean active() {
        synchronized (lock) {
            return dispatcher != null;
        }
    }

    public Status status() {
        return status;
    }

    /** Lines finished so far for each item of the run, ahead of what the store holds. */
    public Map<Long, Integer> progress() {
        Map<Long, Integer> done = new LinkedHashMap<>();
        synchronized (lock) {
            for (FileWork file : files) done.put(file.id, file.englishWanted ? file.filledCount : file.text.length);
        }
        return done;
    }

    /** Milliseconds left at the current pace, or -1 while that is not known. */
    public long remaining() {
        synchronized (lock) {
            int left = 0;
            for (FileWork file : files) if (!file.translated()) left += file.text.length - file.filledCount - file.missing;
            long now = System.currentTimeMillis();
            while (pace.size() > 1 && now - pace.peekFirst()[0] > 45_000) pace.pollFirst();
            if (left == 0 || pace.size() < 2) return left == 0 ? 0 : -1;
            long lines = 0;
            for (long[] step : pace) lines += step[1];
            lines -= pace.peekFirst()[1];
            long span = Math.max(500, now - pace.peekFirst()[0]);
            return lines <= 0 ? -1 : left * span / lines;
        }
    }

    // The run

    private void run(Thread previous) {
        if (previous != null) {
            try {
                previous.join();
            } catch (InterruptedException e) {
                return;
            }
        }
        Status end = new Status(Phase.IDLE, "", "", "", 0);
        try {
            synchronized (lock) {
                files.clear();
                twins.clear();
                pace.clear();
                inFlight = 0;
                names = Map.of();
                terms = Map.of();
                lastSuccess = System.currentTimeMillis();
                route = route(options);
                addQueued();
            }
            Status paused = loop();
            if (paused != null) end = paused;
        } catch (Exception e) {
            end = new Status(Phase.PAUSED, "", "The queue stopped because of an unexpected error. What was finished is saved.",
                    String.valueOf(e), 0);
        } finally {
            drain();
            synchronized (lock) {
                if (dispatcher == Thread.currentThread()) {
                    dispatcher = null;
                    status = end;
                }
                files.clear();
                twins.clear();
                route = List.of();
                lock.notifyAll();
            }
            store.trimCache();
            host.changed();
        }
    }

    /** Lets requests store what they have, and files that are being written finish. */
    private void drain() {
        long deadline = System.currentTimeMillis() + 20_000;
        synchronized (lock) {
            while ((inFlight > 0 || writing > 0) && System.currentTimeMillis() < deadline) {
                try {
                    lock.wait(200);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private List<EngineState> route(Options options) {
        List<String> order = new ArrayList<>();
        order.add(options.engine);
        if (!options.fallback.equals(Options.NONE)) {
            for (EngineSpec spec : Engines.all()) {
                // A paid engine is used only when it is chosen, never as a silent stand-in.
                if (spec.free() && spec.online() && !order.contains(spec.id())) order.add(spec.id());
            }
            if (options.fallback.equals(Options.ANY) && !order.contains(Engines.DEVICE)) order.add(Engines.DEVICE);
        }
        List<EngineState> result = new ArrayList<>();
        for (String id : order) {
            EngineSpec spec = host.ready(id);
            if (spec == null) continue;
            EngineState state = new EngineState(spec);
            state.exhaustedUntil = store.exhaustedUntil(spec.id());
            result.add(state);
        }
        return result;
    }

    /** Loads queued items that the run does not hold yet. */
    private void addQueued() {
        List<FileWork> added = new ArrayList<>();
        terms = options.termMap();
        List<Item> queued = new ArrayList<>();
        List<List<String>> texts = new ArrayList<>();
        for (FileWork file : files) texts.add(List.of(file.text));
        for (Item item : store.items()) {
            if (!item.state.equals(Item.QUEUED)) continue;
            boolean known = false;
            for (FileWork file : files) known |= file.id == item.id;
            if (known) continue;
            queued.add(item);
        }
        if (queued.isEmpty()) return;
        String engine = options.engine;
        for (Item item : queued) {
            FileWork file = new FileWork(item, store.lines(item.id, 0, item.lines), terms);
            files.add(file);
            added.add(file);
            texts.add(List.of(file.text));
        }
        try {
            names = new NameFinder(host.annotator()).find(texts);
        } catch (Exception e) {
            // Names are a refinement; without them the text is still translated.
            names = Map.of();
        }
        String namesJson = new JSONObject(names).toString();
        for (FileWork file : added) {
            store.set(file.id, "names", namesJson);
            if (file.subtitles && !options.english) {
                // Pinyin and dictionary glosses need no engine at all.
                file.englishWanted = false;
            } else {
                fillFromCache(file, engine);
            }
            for (int i = 0; i < file.text.length; i++) {
                if (file.filled[i] || !file.englishWanted) continue;
                List<Place> places = twins.computeIfAbsent(file.key[i], k -> new ArrayList<>(1));
                places.add(new Place(file, i));
                if (places.size() == 1) file.pending.add(i);
            }
            if (file.subtitles && options.pinyin) write(file, "pinyin");
            if (options.checkGlosses) {
                file.unchecked = new TreeSet<>();
                List<Store.Line> lines = store.lines(file.id, 0, file.text.length);
                for (int i = 0; i < lines.size(); i++) {
                    if (lines.get(i).fixes() == null) file.unchecked.add(i);
                }
            } else if (file.subtitles && options.gloss) {
                write(file, "gloss");
            }
            settle(file);
        }
    }

    private void fillFromCache(FileWork file, String engine) {
        List<String> wanted = new ArrayList<>();
        for (int i = 0; i < file.text.length; i++) {
            if (!file.filled[i]) wanted.add(file.key[i]);
        }
        Map<String, String> known = store.cached(engine, wanted);
        if (known.isEmpty()) return;
        List<Store.Result> results = new ArrayList<>();
        for (int i = 0; i < file.text.length; i++) {
            String english = file.filled[i] ? null : known.get(file.key[i]);
            if (english == null) continue;
            file.filled[i] = true;
            file.filledCount++;
            results.add(new Store.Result(i, null, english));
        }
        store.save(file.id, engine, results);
        countEngine(file, engine, results.size());
    }

    /** Dispatches until everything is done; returns a status if the run has to pause. */
    private Status loop() throws InterruptedException {
        while (true) {
            Outgoing next = null;
            FileWork toCheck = null;
            EngineState checkWith = null;
            synchronized (lock) {
                if (stopping) return new Status(Phase.PAUSED, "", "", "", 0);
                boolean allDone = true;
                boolean anyPending = false;
                for (FileWork file : files) {
                    allDone &= file.finished;
                    anyPending |= !file.pending.isEmpty();
                }
                if (allDone && inFlight == 0 && writing == 0) return null;
                long now = System.currentTimeMillis();
                if (anyPending) {
                    EngineState engine = pick(now);
                    if (engine == null) {
                        if (inFlight > 0) {
                            lock.wait(1_000);
                            continue;
                        }
                        Status paused = nothingAvailable(now);
                        if (paused != null) return paused;
                        lock.wait(1_000);
                        continue;
                    }
                    if (engine.spec.online() && !host.connected()) {
                        if (now - lastSuccess > OFFLINE_FOR && inFlight == 0) {
                            return new Status(Phase.PAUSED, engine.spec.name(),
                                    "There was no internet connection for half an hour.", "", 0);
                        }
                        if (inFlight == 0) show(new Status(Phase.WAITING, engine.spec.name(), "No internet connection", "", 0));
                        lock.wait(1_000);
                        continue;
                    }
                    Outgoing candidate = nextBatch(engine);
                    long wait = engine.throttle.tryStart(
                            candidate.batch.expectedInput() + candidate.batch.expectedOutput(), now);
                    if (wait == 0) {
                        for (Batch.Line line : candidate.batch.lines()) candidate.file.pending.remove(line.index());
                        candidate.file.inFlight += candidate.batch.size();
                        inFlight++;
                        next = candidate;
                        show(new Status(Phase.WORKING, engine.spec.name(), "", "", 0));
                    } else {
                        if (wait > 0 && inFlight == 0) {
                            show(new Status(Phase.WAITING, engine.spec.name(), waitingFor(engine), engine.detail, now + wait));
                        }
                        lock.wait(wait < 0 ? 1_000 : Math.min(wait, 1_000));
                        continue;
                    }
                } else {
                    // English comes first everywhere; only then are glosses checked.
                    for (FileWork file : files) {
                        if (file.finished || file.unchecked == null || file.checking || !file.translated()) continue;
                        toCheck = file;
                        break;
                    }
                    if (toCheck != null) {
                        checkWith = pick(now);
                        if (checkWith == null || host.checker(checkWith.spec) == null) {
                            // Not worth holding up finished subtitles: the dictionary glosses stand.
                            toCheck.unchecked = null;
                            settle(toCheck);
                            continue;
                        }
                        long wait = checkWith.throttle.tryStart(3_000, now);
                        if (wait != 0) {
                            lock.wait(wait < 0 ? 1_000 : Math.min(wait, 1_000));
                            continue;
                        }
                        inFlight++;
                        toCheck.checking = true;
                        show(new Status(Phase.WORKING, checkWith.spec.name(), "Checking glosses in context", "", 0));
                    } else {
                        lock.wait(1_000);
                        continue;
                    }
                }
            }
            if (next != null) {
                Outgoing outgoing = next;
                requests.execute(() -> translate(outgoing));
            } else {
                FileWork file = toCheck;
                EngineState engine = checkWith;
                requests.execute(() -> check(file, engine));
            }
        }
    }

    private void show(Status next) {
        if (next.equals(status)) return;
        status = next;
        host.changed();
    }

    private String waitingFor(EngineState engine) {
        return engine.problem != null ? engine.problem : engine.spec.name() + " allows only so much each minute";
    }

    private EngineState pick(long now) {
        for (EngineState engine : route) {
            if (engine.spec.online() && !host.connected()) {
                // Offline is not the engine's fault. Move on only if the user allows the device to take over.
                if (route.get(route.size() - 1).spec.online() || !options.fallback.equals(Options.ANY)) return engine;
                continue;
            }
            if (now < engine.exhaustedUntil || now < engine.downUntil) continue;
            return engine;
        }
        return null;
    }

    /** Every engine is out. Waits if that will pass soon; otherwise says why the run pauses. */
    private Status nothingAvailable(long now) {
        if (route.isEmpty()) {
            return new Status(Phase.PAUSED, "", "No translation engine is ready. Set one up under Engines.", "", 0);
        }
        long soonest = Long.MAX_VALUE;
        EngineState reason = route.get(0);
        for (EngineState engine : route) {
            long back = Math.max(engine.exhaustedUntil, engine.downUntil);
            if (back < soonest) {
                soonest = back;
                reason = engine;
            }
        }
        EngineState first = route.get(0);
        if (soonest == Long.MAX_VALUE) {
            return new Status(Phase.PAUSED, first.spec.name(), first.problem, first.detail, 0);
        }
        boolean down = reason.downUntil > now && reason.downUntil >= reason.exhaustedUntil;
        if (down && now - lastSuccess > GIVE_UP_AFTER) {
            return new Status(Phase.PAUSED, reason.spec.name(), "Could not reach " + reason.spec.name()
                    + ". Check the connection, then continue.", reason.detail, 0);
        }
        if (soonest - now <= WORTH_WAITING) {
            show(new Status(Phase.WAITING, reason.spec.name(), down ? "Could not reach " + reason.spec.name()
                    : reason.spec.name() + " has reached its quota", reason.detail, soonest));
            return null;
        }
        return new Status(Phase.PAUSED, reason.spec.name(), route.size() == 1
                ? reason.spec.name() + " has used up its quota." : "Every engine you set up has used up its quota.",
                reason.detail, soonest);
    }

    /** The next lines of the first file that has any. Lines that failed before go in ever smaller groups. */
    private Outgoing nextBatch(EngineState engine) {
        FileWork file = null;
        for (FileWork candidate : files) {
            if (!candidate.pending.isEmpty()) {
                file = candidate;
                break;
            }
        }
        if (file == null) throw new IllegalStateException();
        int attempt = file.attempts[file.pending.first()];
        int most = switch (attempt) {
            case 0 -> {
                // Even parts: 210 lines go as 70 + 70 + 70, not as 100 + 100 + 10.
                int fresh = file.pending.size();
                int parts = (fresh + engine.spec.batch() - 1) / engine.spec.batch();
                yield (fresh + parts - 1) / parts;
            }
            case 1 -> Math.min(20, engine.spec.batch());
            case 2 -> 5;
            default -> 1;
        };
        List<Batch.Line> lines = new ArrayList<>(most);
        int chars = 0;
        for (int index : file.pending) {
            if (lines.size() == most || file.attempts[index] != attempt || chars > 6_000) break;
            lines.add(new Batch.Line(index, file.text[index], attempt));
            chars += file.text[index].length();
        }
        int first = lines.get(0).index();
        int last = lines.get(lines.size() - 1).index();
        Map<String, String> here = new LinkedHashMap<>();
        for (Batch.Line line : lines) {
            for (Map.Entry<String, String> term : terms.entrySet()) {
                if (line.text().contains(term.getKey())) here.put(term.getKey(), term.getValue());
            }
            for (Map.Entry<String, String> name : names.entrySet()) {
                if (here.size() < 40 && line.text().contains(name.getKey())) {
                    here.putIfAbsent(name.getKey(), Annotator.plain(name.getValue()));
                }
            }
        }
        return new Outgoing(file, new Batch(lines, file.around(first - 4, first), file.around(last + 1, last + 3), here,
                file.subtitles), engine);
    }

    private void translate(Outgoing out) {
        FileWork file = out.file;
        EngineState engine = out.engine;
        List<Store.Result> unsaved = new ArrayList<>();
        Map<FileWork, List<Store.Result>> copies = new HashMap<>();
        long[] savedAt = {System.currentTimeMillis()};
        EngineFailure failure = null;
        store.countRequest(engine.spec.id(), day(engine.spec));
        try {
            host.translator(engine.spec).translate(engine.spec, out.batch, (line, english) -> {
                synchronized (lock) {
                    accept(file, line.index(), english, unsaved, copies);
                }
                long now = System.currentTimeMillis();
                if (now - savedAt[0] > 1_500) {
                    savedAt[0] = now;
                    save(file, engine, unsaved, copies);
                }
                host.changed();
            });
        } catch (EngineFailure e) {
            failure = e;
        } catch (RuntimeException e) {
            failure = new EngineFailure(EngineFailure.Kind.SERVER, engine.spec.name() + " failed.", 0, String.valueOf(e));
        }
        try {
            save(file, engine, unsaved, copies);
        } catch (RuntimeException e) {
            synchronized (lock) {
                engine.problem = "Could not save to the app's storage. Free some space, then continue.";
                engine.detail = String.valueOf(e);
                engine.downUntil = Long.MAX_VALUE;
            }
        }
        List<FileWork> settled = new ArrayList<>(copies.keySet());
        settled.add(file);
        synchronized (lock) {
            file.inFlight -= out.batch.size();
            inFlight--;
            finishRequest(engine, failure);
            // Only the text or the reply can use up a line's attempts; an outage never does.
            boolean blame = !stopping && (failure == null || failure.kind == EngineFailure.Kind.DECLINED
                    || failure.kind == EngineFailure.Kind.REJECTED);
            if (blame && failure == null || failure != null && failure.kind == EngineFailure.Kind.REJECTED) {
                boolean useful = false;
                for (Batch.Line line : out.batch.lines()) useful |= file.filled[line.index()];
                engine.useless = useful ? 0 : engine.useless + 1;
                if (engine.useless >= USELESS_AFTER && engine.downUntil != Long.MAX_VALUE) {
                    engine.downUntil = Long.MAX_VALUE;
                    engine.problem = failure != null ? failure.getMessage()
                            : engine.spec.name() + " did not reply in the form the app needs. Choose another engine or model.";
                    engine.detail = failure != null ? failure.detail : "";
                }
            }
            for (Batch.Line line : out.batch.lines()) {
                int i = line.index();
                if (file.filled[i] || file.finished) continue;
                if (blame) file.attempts[i]++;
                if (file.attempts[i] >= MAX_ATTEMPTS) {
                    file.missing++;
                    abandonTwins(file, i);
                } else {
                    file.pending.add(i);
                }
            }
            for (FileWork each : settled) settle(each);
            lock.notifyAll();
        }
        host.changed();
    }

    private void finishRequest(EngineState engine, EngineFailure failure) {
        long now = System.currentTimeMillis();
        if (failure == null || failure.kind == EngineFailure.Kind.DECLINED || failure.kind == EngineFailure.Kind.REJECTED) {
            engine.throttle.succeeded();
            if (engine.downUntil != Long.MAX_VALUE) engine.problem = null;
            lastSuccess = now;
            return;
        }
        if (stopping) {
            engine.throttle.cancelled();
            return;
        }
        int inARow = engine.throttle.failed(failure, now);
        engine.problem = failure.getMessage();
        engine.detail = failure.detail;
        switch (failure.kind) {
            case SETUP -> engine.downUntil = Long.MAX_VALUE;
            case EXHAUSTED -> {
                engine.exhaustedUntil = now + failure.waitMillis;
                store.setExhausted(engine.spec.id(), engine.exhaustedUntil);
            }
            case NETWORK, SERVER -> {
                if (inARow >= DOWN_AFTER && host.connected()) {
                    engine.downUntil = now + DOWN_FOR;
                    engine.throttle.resume();
                }
            }
            default -> { }
        }
    }

    /** Takes in one line for every place that waits for it. */
    private void accept(FileWork file, int index, String english, List<Store.Result> unsaved,
                        Map<FileWork, List<Store.Result>> copies) {
        if (file.finished || file.filled[index]) return;
        List<Place> places = twins.remove(file.key[index]);
        fill(file, index);
        unsaved.add(new Store.Result(index, file.key[index], english));
        int count = 1;
        if (places != null) {
            for (Place place : places) {
                if (place.file() == file && place.index() == index || place.file().filled[place.index()]) continue;
                fill(place.file(), place.index());
                copies.computeIfAbsent(place.file(), k -> new ArrayList<>()).add(new Store.Result(place.index(), null, english));
                count++;
            }
        }
        pace.addLast(new long[]{System.currentTimeMillis(), count});
        if (pace.size() > 3_000) pace.pollFirst();
    }

    private static void fill(FileWork file, int index) {
        file.filled[index] = true;
        file.filledCount++;
        file.pending.remove(index);
    }

    /** A line that cannot be translated takes its copies with it. */
    private void abandonTwins(FileWork file, int index) {
        List<Place> places = twins.remove(file.key[index]);
        if (places == null) return;
        for (Place place : places) {
            if (place.file() == file && place.index() == index) continue;
            place.file().missing++;
            settle(place.file());
        }
    }

    private void save(FileWork file, EngineState engine, List<Store.Result> unsaved,
                      Map<FileWork, List<Store.Result>> copies) {
        Map<FileWork, List<Store.Result>> ready = new LinkedHashMap<>();
        synchronized (lock) {
            if (!unsaved.isEmpty()) ready.computeIfAbsent(file, k -> new ArrayList<>()).addAll(unsaved);
            unsaved.clear();
            for (Map.Entry<FileWork, List<Store.Result>> copy : copies.entrySet()) {
                if (!copy.getValue().isEmpty()) ready.computeIfAbsent(copy.getKey(), k -> new ArrayList<>()).addAll(copy.getValue());
                copy.getValue().clear();
            }
        }
        for (Map.Entry<FileWork, List<Store.Result>> entry : ready.entrySet()) {
            store.save(entry.getKey().id, engine.spec.id(), entry.getValue());
            synchronized (lock) {
                countEngine(entry.getKey(), engine.spec.id(), entry.getValue().size());
            }
        }
    }

    private void countEngine(FileWork file, String engine, int lines) {
        Item item = store.item(file.id);
        if (item == null) return;
        try {
            JSONObject engines = new JSONObject(item.engines);
            store.set(file.id, "engines", engines.put(engine, engines.optInt(engine) + lines));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private void check(FileWork file, EngineState engine) {
        List<Batch.Line> lines = new ArrayList<>();
        List<List<Token>> tokens = new ArrayList<>();
        Map<Integer, String> fixes = Map.of();
        EngineFailure failure = null;
        try {
            Annotator annotator = host.annotator();
            synchronized (lock) {
                if (file.unchecked != null) {
                    for (int index : file.unchecked) {
                        if (lines.size() == 60) break;
                        lines.add(new Batch.Line(index, file.text[index], 0));
                    }
                }
            }
            for (Batch.Line line : lines) tokens.add(annotator.annotate(line.text(), names, false));
            store.countRequest(engine.spec.id(), day(engine.spec));
            fixes = lines.isEmpty() ? Map.of() : host.checker(engine.spec).check(engine.spec, lines, tokens);
            store.saveFixes(file.id, fixes);
        } catch (EngineFailure e) {
            failure = e;
        } catch (Exception e) {
            failure = new EngineFailure(EngineFailure.Kind.SERVER, "Checking the glosses failed.", 0, String.valueOf(e));
        }
        synchronized (lock) {
            inFlight--;
            file.checking = false;
            finishRequest(engine, failure);
            if (file.unchecked != null) {
                // One try for each line. What was not answered keeps its dictionary gloss.
                boolean again = failure != null && (failure.kind == EngineFailure.Kind.BUSY || failure.kind == EngineFailure.Kind.NETWORK);
                if (!again) for (Batch.Line line : lines) file.unchecked.remove(line.index());
                if (file.unchecked.isEmpty()) file.unchecked = null;
            }
            settle(file);
            lock.notifyAll();
        }
        host.changed();
    }

    /** Writes what is ready and closes an item once nothing is left to do for it. */
    private void settle(FileWork file) {
        if (file.finished || !file.translated() || file.inFlight > 0 || file.unchecked != null) return;
        file.finished = true;
        store.set(file.id, "missing", file.missing);
        if (file.subtitles && options.checkGlosses && options.gloss) write(file, "gloss");
        if (file.subtitles && options.english) write(file, "english");
        writing++;
        writer.execute(() -> {
            Item item = store.item(file.id);
            if (item != null) store.setState(file.id, Item.DONE, item.error);
            synchronized (lock) {
                writing--;
                lock.notifyAll();
            }
            host.changed();
        });
    }

    private void write(FileWork file, String output) {
        Options chosen = options;
        writing++;
        writer.execute(() -> {
            try {
                host.write(file.id, output, chosen);
            } catch (Exception e) {
                // The translation is safe in the store; the item says that its files still have to be saved.
                store.set(file.id, "error", e.getMessage());
            }
            synchronized (lock) {
                writing--;
                lock.notifyAll();
            }
            host.changed();
        });
    }

    public static String day(EngineSpec engine) {
        ZoneId zone = engine.reset() == EngineSpec.Reset.MIDNIGHT_PACIFIC ? ZoneId.of("America/Los_Angeles") : ZoneId.of("UTC");
        return Instant.now().atZone(zone).toLocalDate().toString();
    }

    public void close() {
        pause();
        requests.shutdown();
        writer.shutdown();
    }
}
