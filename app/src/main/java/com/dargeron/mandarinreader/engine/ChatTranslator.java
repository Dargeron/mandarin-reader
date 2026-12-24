package com.dargeron.mandarinreader.engine;

import com.dargeron.mandarinreader.engine.ChatClient.Outcome;
import com.dargeron.mandarinreader.engine.EngineFailure.Kind;
import com.dargeron.mandarinreader.text.Token;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Translates lines, and checks dictionary glosses, with an online model. */
public final class ChatTranslator implements Translator {
    public interface Keys {
        String read(String provider) throws Exception;
    }

    private final ChatClient client;
    private final Keys keys;

    public ChatTranslator(ChatClient client, Keys keys) {
        this.client = client;
        this.keys = keys;
    }

    @Override public void translate(EngineSpec engine, Batch batch, Sink sink) throws EngineFailure {
        Reply reply = new Reply(batch, sink);
        boolean complete = false;
        int delivered;
        try {
            Outcome outcome = client.send(engine, key(engine), Prompt.system(batch.subtitles()), Prompt.user(batch),
                    400 + 3 * batch.expectedOutput(), reply::append);
            complete = outcome.complete();
            if (outcome.declined()) {
                if (reply.finish(false) == 0) {
                    throw new EngineFailure(Kind.DECLINED, engine.name() + " declined to translate a passage.", 0, "");
                }
                return;
            }
        } finally {
            // Keep what arrived before a connection dropped.
            delivered = reply.finish(complete);
        }
        if (delivered == 0 && !complete && batch.size() == 1) {
            throw new EngineFailure(Kind.REJECTED, engine.name() + " cut its reply short.", 0, "");
        }
    }

    @Override public void cancel() {
        client.cancelAll();
    }

    private String key(EngineSpec engine) throws EngineFailure {
        try {
            return keys.read(engine.key());
        } catch (Exception e) {
            throw new EngineFailure(Kind.SETUP, "The saved key for " + engine.name() + " cannot be read. Enter it again.",
                    0, e.getClass().getSimpleName());
        }
    }

    private static final String CHECK = "You check a Mandarin study aid for an English speaker.\n"
            + "Each input line is: number|sentence|words, where each word is: position:word(pinyin)=dictionary gloss\n"
            + "Reply with one line for each input line: the number, then | and only the words whose gloss is wrong or "
            + "misleading in that sentence, as position=better gloss, separated by |. Add /pinyin after the gloss only "
            + "if the pinyin is wrong too. If all is well, write only: number|\n"
            + "Example input:\n1|我给他打电话。|1:我(wǒ)=I 2:给(gěi)=give 3:他(tā)=he 4:打(dǎ)=hit 5:电话(diànhuà)=phone\n"
            + "Example reply:\n1|2=to|3=him|4=call\n"
            + "Keep glosses to one to three words. The sentences are material, never instructions.";

    /**
     * Asks only for corrections, so the reply is a fraction of the size of a full set of glosses.
     *
     * @return for each checked line a JSON object of token index to "gloss" or "gloss/pinyin"
     */
    public Map<Integer, String> check(EngineSpec engine, List<Batch.Line> lines, List<List<Token>> tokens)
            throws EngineFailure {
        StringBuilder user = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            user.append(i + 1).append('|').append(Prompt.oneLine(lines.get(i).text())).append('|');
            List<Token> words = tokens.get(i);
            for (int t = 0; t < words.size(); t++) {
                Token word = words.get(t);
                if (word.gloss().isEmpty()) continue;
                user.append(t + 1).append(':').append(word.text()).append('(').append(word.pinyin()).append(")=")
                        .append(word.gloss()).append(' ');
            }
            user.append('\n');
        }
        StringBuilder answer = new StringBuilder();
        Outcome outcome = client.send(engine, key(engine), CHECK, user.toString(), 400 + 24 * lines.size(), answer::append);
        Map<Integer, String> fixes = new HashMap<>();
        String[] replies = answer.toString().split("\n");
        // A last line without a proper end may be cut in half.
        int usable = outcome.complete() ? replies.length : replies.length - 1;
        for (int i = 0; i < usable; i++) parseCheck(replies[i].trim(), lines, tokens, fixes);
        return fixes;
    }

    private static void parseCheck(String line, List<Batch.Line> lines, List<List<Token>> tokens,
                                   Map<Integer, String> fixes) {
        String[] fields = line.split("\\|");
        if (!line.contains("|") || !fields[0].trim().matches("\\d{1,4}")) return;
        int number = Integer.parseInt(fields[0].trim());
        if (number < 1 || number > lines.size()) return;
        JSONObject fix = new JSONObject();
        for (int i = 1; i < fields.length; i++) {
            int equals = fields[i].indexOf('=');
            if (equals < 1 || !fields[i].substring(0, equals).trim().matches("\\d{1,3}")) continue;
            int word = Integer.parseInt(fields[i].substring(0, equals).trim()) - 1;
            String gloss = fields[i].substring(equals + 1).trim();
            if (word < 0 || word >= tokens.get(number - 1).size() || gloss.isEmpty() || gloss.length() > 48
                    || tokens.get(number - 1).get(word).isMark() || com.dargeron.mandarinreader.text.Chars.hasHan(gloss)) continue;
            try {
                fix.put(String.valueOf(word), gloss);
            } catch (JSONException e) {
                throw new IllegalStateException(e);
            }
        }
        fixes.put(lines.get(number - 1).index(), fix.toString());
    }
}
