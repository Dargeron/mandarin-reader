package com.dargeron.mandarinreader;

import android.net.Uri;
import android.util.Log;
import android.webkit.JavascriptInterface;

import com.dargeron.mandarinreader.engine.EngineFailure;
import com.dargeron.mandarinreader.engine.Engines;
import com.dargeron.mandarinreader.files.DocumentReader;
import com.dargeron.mandarinreader.job.Item;
import com.dargeron.mandarinreader.job.Options;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * What the page can ask for. One entry point: call(id, method, json); the answer comes back through
 * window.nativeReply(id, value, error, detail). The page never sees a key, a file path or a web address.
 */
final class Bridge {
    /** The parts that need an activity: pickers, dialogs and links. */
    interface Screen {
        void reply(String id, String json, String error, String detail);

        void pickSubtitles();

        void pickSubtitleFolder();

        void pickDocument();

        void pickOutputFolder(boolean thenStart);

        void saveEpub(long item, String name);

        void openLink(Uri address);

        void theme(String name);

        void beforeStart();
    }

    private interface Work {
        Object run() throws Exception;
    }

    private final Core core;
    private final Screen screen;
    /** Quick reads and writes, in order. */
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    /** Things that wait for the network. */
    private final ExecutorService slow = Executors.newCachedThreadPool();

    Bridge(Core core, Screen screen) {
        this.core = core;
        this.screen = screen;
    }

    void close() {
        worker.shutdown();
        slow.shutdown();
    }

    @JavascriptInterface public void call(String id, String method, String json) {
        ExecutorService lane = method.equals("test") || method.equals("prepareDevice") || method.equals("pause") ? slow : worker;
        lane.execute(() -> {
            try {
                Object result = handle(method, new JSONObject(json));
                screen.reply(id, result == null ? "null" : result instanceof String text ? JSONObject.quote(text) : result.toString(), null, null);
            } catch (EngineFailure e) {
                screen.reply(id, null, e.getMessage(), e.detail);
            } catch (java.io.IOException e) {
                screen.reply(id, null, e.getMessage(), "");
            } catch (Exception e) {
                Log.e("MandarinReader", method, e);
                screen.reply(id, null, "That did not work.", e.toString());
            }
        });
    }

    private Object handle(String method, JSONObject in) throws Exception {
        switch (method) {
            case "state" -> {
                return core.state();
            }
            case "rows" -> {
                return core.rows(in.getLong("id"), in.getInt("from"), in.getInt("count"));
            }
            case "readAt" -> core.store.set(in.getLong("id"), "read_at", in.getInt("at"));
            case "ui" -> {
                if (in.has("save")) core.settings().edit().putString("ui", in.getString("save")).apply();
                return core.settings().getString("ui", "");
            }
            case "theme" -> {
                core.settings().edit().putString("theme", in.getString("name")).apply();
                screen.theme(in.getString("name"));
            }

            case "addSubtitles" -> screen.pickSubtitles();
            case "addFolder" -> screen.pickSubtitleFolder();
            case "addDocument" -> screen.pickDocument();
            case "addText" -> {
                String text = in.getString("text");
                String title = in.optString("title").strip();
                if (title.isEmpty()) title = "Pasted text";
                long id = core.addBook(DocumentReader.fromText(title, text));
                core.changed();
                return id;
            }
            case "sample" -> {
                long id = core.addSample();
                core.changed();
                return id;
            }
            case "rename" -> {
                String title = in.getString("title").strip();
                if (!title.isEmpty()) core.store.set(in.getLong("id"), "title", title);
                core.changed();
            }
            case "remove" -> {
                for (long id : Core.longs(in.getJSONArray("ids"))) {
                    core.runner.drop(id);
                    core.store.remove(id);
                }
                core.changed();
            }
            case "order" -> {
                core.store.order(Core.array(Core.longs(in.getJSONArray("ids"))));
                core.runner.reorder();
                core.changed();
            }

            case "sections" -> {
                JSONArray sections = core.sections(in.getLong("id"));
                JSONArray list = new JSONArray();
                for (int i = 0; i < sections.length(); i++) {
                    JSONObject section = sections.getJSONObject(i);
                    list.put(new JSONObject().put("title", section.getString("title")).put("on", section.optBoolean("on", true))
                            .put("length", section.getString("text").length()));
                }
                return list;
            }
            case "section" -> {
                return core.sections(in.getLong("id")).getJSONObject(in.getInt("n")).getString("text");
            }
            case "saveSection" -> {
                JSONArray sections = core.sections(in.getLong("id"));
                if (in.has("on")) {
                    JSONArray on = in.getJSONArray("on");
                    for (int i = 0; i < sections.length(); i++) sections.getJSONObject(i).put("on", on.getBoolean(i));
                }
                if (in.has("text")) sections.getJSONObject(in.getInt("n")).put("text", in.getString("text"));
                core.saveSections(in.getLong("id"), sections);
            }
            case "reopen" -> {
                // Back to choosing sections; the cache still has every translated line.
                long id = in.getLong("id");
                core.runner.drop(id);
                core.store.replace(id, null, List.of(), null);
                core.store.setState(id, Item.NEW, null);
                core.changed();
            }

            case "options" -> core.saveOptions(in);
            case "original" -> {
                core.settings().edit().putBoolean("original", in.getBoolean("on")).apply();
                core.changed();
            }
            case "start" -> {
                screen.beforeStart();
                List<Long> ids = Core.longs(in.optJSONArray("ids"));
                if (ids.isEmpty()) {
                    for (Item item : core.store.items()) {
                        if (item.kind.equals(Item.SUBTITLES) && !item.state.equals(Item.DONE)) ids.add(item.id);
                    }
                }
                core.start(ids);
            }
            case "pause" -> core.pause();
            case "again" -> {
                // Only the lines that are missing, or everything with the engine that is chosen now.
                long id = in.getLong("id");
                if (in.optBoolean("all")) core.store.clearLines(id);
                core.store.set(id, "missing", 0);
                screen.beforeStart();
                core.start(new ArrayList<>(List.of(id)));
            }

            case "chooseFolder" -> screen.pickOutputFolder(in.optBoolean("start"));
            case "forgetFolder" -> {
                core.settings().edit().remove("folder").remove("folderName").apply();
                core.changed();
            }
            case "saveSubtitles" -> {
                Options options = core.options();
                Item item = core.store.item(in.getLong("id"));
                boolean all = !options.pinyin && !options.gloss && !options.english;
                if (options.pinyin || all) core.write(item.id, "pinyin", options);
                if (options.gloss || all) core.write(item.id, "gloss", options);
                if ((options.english || all) && item.done > 0) core.write(item.id, "english", options);
                core.changed();
            }
            case "saveEpub" -> {
                Item item = core.store.item(in.getLong("id"));
                if (item != null) screen.saveEpub(item.id, Core.fileName(item.title, 100) + ".epub");
            }

            case "key" -> {
                String provider = in.getString("provider");
                if (in.optBoolean("forget")) {
                    core.keys.forget(provider);
                } else {
                    String value = in.getString("value").strip();
                    if (!value.matches("[!-~]{8,4096}")) throw new java.io.IOException("That does not look like an API key.");
                    core.keys.save(provider, value);
                    for (var engine : Engines.all()) if (engine.key().equals(provider)) core.store.setExhausted(engine.id(), 0);
                }
                core.changed();
            }
            case "engine" -> {
                configure(in);
                core.changed();
            }
            case "test" -> {
                try {
                    return core.test(in.getString("id"));
                } finally {
                    core.changed();
                }
            }
            case "prepareDevice" -> core.prepareDevice();
            case "link" -> screen.openLink(link(in.getString("to")));
            default -> throw new IllegalArgumentException(method);
        }
        return null;
    }

    private void configure(JSONObject in) throws Exception {
        String id = in.getString("id");
        if (Engines.get(id) == null) throw new IllegalArgumentException(id);
        var edit = core.settings().edit();
        if (in.has("model")) {
            String model = in.getString("model").strip();
            if (!model.matches("[\\w@./:+-]{0,200}")) throw new java.io.IOException("That does not look like a model name.");
            if (model.isEmpty() || model.equals(Engines.get(id).model())) edit.remove("model." + id);
            else edit.putString("model." + id, model);
        }
        if (in.has("account")) {
            String account = in.getString("account").strip();
            if (!account.matches("[0-9a-fA-F]{32}|")) throw new java.io.IOException("An account ID has 32 letters and digits.");
            edit.putString("cloudflare.account", account);
        }
        if (in.has("url")) {
            String url = in.getString("url").strip().replaceFirst("/chat/completions/?$", "");
            if (!url.isEmpty() && !url.matches("https://[\\w.-]+(:\\d+)?(/[\\w./~%-]*)?")) {
                throw new java.io.IOException("The address has to start with https://");
            }
            edit.putString("custom.url", url);
        }
        edit.apply();
    }

    /** Only these pages can be opened, whatever the page asks for. */
    private static Uri link(String name) {
        return Uri.parse(switch (name) {
            case "gemini" -> "https://aistudio.google.com/apikey";
            case "luna" -> "https://platform.openai.com/api-keys";
            case "luna-credits" -> "https://developers.openai.com/api/docs/guides/chatgpt-api-credits";
            case "mistral" -> "https://console.mistral.ai/api-keys";
            case "groq" -> "https://console.groq.com/keys";
            case "cloudflare" -> "https://dash.cloudflare.com/profile/api-tokens";
            case "zhipu" -> "https://open.bigmodel.cn/usercenter/apikeys";
            case "openrouter" -> "https://openrouter.ai/settings/keys";
            default -> throw new IllegalArgumentException(name);
        });
    }
}
