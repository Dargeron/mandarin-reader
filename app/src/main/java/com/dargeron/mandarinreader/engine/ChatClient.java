package com.dargeron.mandarinreader.engine;

import com.dargeron.mandarinreader.engine.EngineFailure.Kind;
import com.dargeron.mandarinreader.engine.EngineSpec.Protocol;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Sends one prompt and streams the answer back, for Gemini and for anything that speaks OpenAI's chat format.
 * Streaming means that a dropped connection or a reply cut short costs only the lines not yet received.
 * Connections go back to the platform's pool, so later requests skip the TLS handshake.
 */
public final class ChatClient {
    /** @param complete the model finished by itself, rather than at a length limit */
    public record Outcome(boolean complete, boolean declined, int inputTokens, int outputTokens) {}

    private static final int CONNECT_TIMEOUT = 15_000;
    /** Longest silence within a reply. */
    private static final int READ_TIMEOUT = 60_000;
    private static final int MAX_REPLY = 4_000_000;

    /** Engines that refused the optional fields; they get the plain request from then on. */
    private final Set<String> plain = ConcurrentHashMap.newKeySet();
    private final Set<HttpURLConnection> active = ConcurrentHashMap.newKeySet();

    public Outcome send(EngineSpec engine, String key, String system, String user, int maxOutput,
                        Consumer<String> text) throws EngineFailure {
        String variant = engine.id() + ' ' + engine.model();
        boolean tryPlain = plain.contains(variant);
        try {
            return request(engine, key, body(engine, system, user, maxOutput, tryPlain), text);
        } catch (Rejected rejected) {
            if (!tryPlain) {
                try {
                    Outcome outcome = request(engine, key, body(engine, system, user, maxOutput, true), text);
                    plain.add(variant);
                    return outcome;
                } catch (Rejected again) {
                    throw again.failure;
                }
            }
            throw rejected.failure;
        }
    }

    /** Ends every request in flight; their threads then see a network failure. */
    public void cancelAll() {
        for (HttpURLConnection connection : active) connection.disconnect();
    }

    private static String body(EngineSpec engine, String system, String user, int maxOutput, boolean plain) {
        try {
            JSONObject extras = new JSONObject(plain ? "{}" : engine.extras());
            // Without the field that turns reasoning off, leave room for it.
            int limit = plain ? maxOutput + 6_000 : maxOutput;
            JSONObject body = new JSONObject();
            if (engine.protocol() == Protocol.GEMINI) {
                JSONObject config = new JSONObject().put("maxOutputTokens", Math.max(limit, 2_000));
                if (extras.has("thinkingLevel")) {
                    config.put("thinkingConfig", new JSONObject().put("thinkingLevel", extras.getString("thinkingLevel")));
                }
                body.put("systemInstruction", parts(system))
                        .put("contents", new JSONArray().put(parts(user).put("role", "user")))
                        .put("generationConfig", config);
                if (!plain) {
                    // Crime dramas are full of threats and blood; the default filters drop such lines.
                    JSONArray safety = new JSONArray();
                    for (String category : new String[]{"HARASSMENT", "HATE_SPEECH", "SEXUALLY_EXPLICIT", "DANGEROUS_CONTENT"}) {
                        safety.put(new JSONObject().put("category", "HARM_CATEGORY_" + category)
                                .put("threshold", "BLOCK_NONE"));
                    }
                    body.put("safetySettings", safety);
                }
            } else {
                body.put("model", engine.model()).put("stream", true)
                        .put(engine.key().equals("luna") ? "max_completion_tokens" : "max_tokens", limit)
                        .put("messages", new JSONArray()
                                .put(new JSONObject().put("role", "system").put("content", system))
                                .put(new JSONObject().put("role", "user").put("content", user)));
                for (Iterator<String> names = extras.keys(); names.hasNext(); ) {
                    String name = names.next();
                    body.put(name, extras.get(name));
                }
            }
            return body.toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JSONObject parts(String text) throws JSONException {
        return new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", text)));
    }

    private Outcome request(EngineSpec engine, String key, String body, Consumer<String> text)
            throws EngineFailure, Rejected {
        HttpURLConnection connection = null;
        try {
            boolean gemini = engine.protocol() == Protocol.GEMINI;
            URL url = new URL(gemini ? engine.url() + "/models/" + engine.model() + ":streamGenerateContent?alt=sse"
                    : engine.url() + "/chat/completions");
            connection = (HttpURLConnection) url.openConnection();
            active.add(connection);
            // A redirect could carry the key to another host.
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(CONNECT_TIMEOUT);
            connection.setReadTimeout(READ_TIMEOUT);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "text/event-stream, application/json");
            // Compression would hold lines back until a block is full.
            connection.setRequestProperty("Accept-Encoding", "identity");
            if (gemini) connection.setRequestProperty("x-goog-api-key", key);
            else connection.setRequestProperty("Authorization", "Bearer " + key);
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(bytes);
            }
            int status = connection.getResponseCode();
            if (status != 200) {
                String answer = drain(connection.getErrorStream());
                EngineFailure failure = Failures.fromStatus(engine, status, answer, connection.getHeaderField("Retry-After"),
                        connection.getHeaderField("X-RateLimit-Reset"), System.currentTimeMillis());
                if ((status == 400 || status == 422) && failure.kind != Kind.SETUP) throw new Rejected(failure);
                throw failure;
            }
            Parser parser = new Parser(engine, text);
            String type = connection.getContentType();
            try (InputStream in = connection.getInputStream()) {
                if (type != null && type.contains("event-stream")) events(in, parser);
                else parser.whole(drain(in));
            }
            return parser.outcome();
        } catch (EngineFailure failure) {
            throw failure;
        } catch (IOException | RuntimeException e) {
            if (connection != null) connection.disconnect();
            throw new EngineFailure(Kind.NETWORK, "The connection to " + engine.name() + " failed.", 0, String.valueOf(e));
        } finally {
            if (connection != null) active.remove(connection);
        }
    }

    private static void events(InputStream in, Parser parser) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        int total = 0;
        for (String line; (line = reader.readLine()) != null; ) {
            total += line.length();
            if (total > 4 * MAX_REPLY) throw new IOException("The reply was far too long.");
            if (!line.startsWith("data:")) continue;
            String data = line.substring(5).trim();
            if (data.equals("[DONE]")) parser.done = true;
            else if (!data.isEmpty()) parser.chunk(data);
        }
    }

    private static String drain(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream input = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int n; (n = input.read(buffer)) != -1; ) {
                if (out.size() + n > MAX_REPLY) throw new IOException("The reply was far too long.");
                out.write(buffer, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /** A 400 that may only mean that the service does not know one of the optional fields. */
    private static final class Rejected extends Exception {
        final EngineFailure failure;

        Rejected(EngineFailure failure) {
            super(failure);
            this.failure = failure;
        }
    }

    private static final class Parser {
        private final EngineSpec engine;
        private final Consumer<String> text;
        private final StringBuilder opening = new StringBuilder();
        private boolean opened;
        private boolean thinking;
        private String finish = "";
        private int input;
        private int output;
        boolean done;

        Parser(EngineSpec engine, Consumer<String> text) {
            this.engine = engine;
            this.text = text;
        }

        void whole(String json) throws EngineFailure {
            chunk(json);
            if (finish.isEmpty()) done = true;
        }

        void chunk(String json) throws EngineFailure {
            JSONObject data;
            try {
                data = new JSONObject(json);
            } catch (JSONException e) {
                throw new EngineFailure(Kind.SERVER, engine.name() + " sent a reply that could not be read.", 0, json);
            }
            if (data.optJSONObject("error") != null) {
                JSONObject error = data.optJSONObject("error");
                throw Failures.fromStatus(engine, error.optInt("code", 500), json, null, null, System.currentTimeMillis());
            }
            if (engine.protocol() == Protocol.GEMINI) gemini(data);
            else chat(data);
        }

        private void gemini(JSONObject data) {
            JSONObject feedback = data.optJSONObject("promptFeedback");
            if (feedback != null && !feedback.optString("blockReason").isEmpty()) finish = "SAFETY";
            JSONObject candidate = first(data.optJSONArray("candidates"));
            if (candidate != null) {
                JSONObject content = candidate.optJSONObject("content");
                JSONArray parts = content == null ? null : content.optJSONArray("parts");
                for (int i = 0; parts != null && i < parts.length(); i++) {
                    JSONObject part = parts.optJSONObject(i);
                    if (part != null && !part.optBoolean("thought")) emit(part.optString("text"));
                }
                if (!candidate.isNull("finishReason")) finish = candidate.optString("finishReason");
            }
            JSONObject usage = data.optJSONObject("usageMetadata");
            if (usage != null) {
                input = usage.optInt("promptTokenCount", input);
                output = usage.optInt("candidatesTokenCount") + usage.optInt("thoughtsTokenCount");
            }
        }

        private void chat(JSONObject data) {
            JSONObject choice = first(data.optJSONArray("choices"));
            if (choice != null) {
                JSONObject message = choice.optJSONObject("delta");
                if (message == null) message = choice.optJSONObject("message");
                if (message != null && !message.isNull("content")) emit(message.optString("content"));
                if (!choice.isNull("finish_reason")) finish = choice.optString("finish_reason");
            }
            JSONObject usage = data.optJSONObject("usage");
            if (usage != null) {
                input = usage.optInt("prompt_tokens", input);
                output = usage.optInt("completion_tokens", output);
            }
        }

        private static JSONObject first(JSONArray list) {
            return list == null ? null : list.optJSONObject(0);
        }

        /** Passes text on, without a leading <think> block that some open models put into the answer. */
        private void emit(String piece) {
            if (piece.isEmpty()) return;
            if (opened) {
                text.accept(piece);
                return;
            }
            opening.append(piece);
            String soFar = opening.toString().trim();
            if (!thinking && soFar.length() < 7 && "<think>".startsWith(soFar)) return;
            if (soFar.startsWith("<think>")) {
                thinking = true;
                int end = soFar.indexOf("</think>");
                if (end < 0) return;
                soFar = soFar.substring(end + 8).trim();
            }
            opened = true;
            if (!thinking) text.accept(opening.toString());
            else if (!soFar.isEmpty()) text.accept(soFar);
        }

        Outcome outcome() {
            if (!opened && !thinking && opening.length() > 0) text.accept(opening.toString());
            String reason = finish.toLowerCase(java.util.Locale.ROOT);
            boolean stopped = reason.equals("stop") || reason.isEmpty() && done;
            boolean declined = switch (reason) {
                case "safety", "prohibited_content", "blocklist", "recitation", "spii", "content_filter", "sensitive" -> true;
                default -> false;
            };
            return new Outcome(stopped, declined, input, output);
        }
    }
}
