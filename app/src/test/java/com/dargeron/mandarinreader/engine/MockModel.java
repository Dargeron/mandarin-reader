package com.dargeron.mandarinreader.engine;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** A local stand-in for an online model, with every kind of trouble that real ones cause. */
public final class MockModel implements Closeable {
    /** What to do with one request. */
    public interface Script {
        Answer answer(int request, List<String[]> lines);
    }

    public static final class Answer {
        int status = 200;
        String headers = "";
        String body = "";
        String finish = "stop";
        /** Close the socket after this many characters of the reply; -1 for never. */
        int dropAfter = -1;
        long delay;
        long perLine;

        public static Answer good(List<String[]> lines) {
            Answer answer = new Answer();
            StringBuilder body = new StringBuilder();
            for (String[] line : lines) body.append(line[0]).append('|').append(start(line[1])).append('|').append(english(line[1])).append('\n');
            answer.body = body.toString();
            return answer;
        }

        public static Answer text(String body) {
            Answer answer = new Answer();
            answer.body = body;
            return answer;
        }

        public static Answer error(int status, String headers, String body) {
            Answer answer = new Answer();
            answer.status = status;
            answer.headers = headers;
            answer.body = body;
            return answer;
        }

        public String body() {
            return body;
        }

        public Answer cut(String finish, int lines) {
            String[] all = body.split("\n");
            StringBuilder kept = new StringBuilder();
            for (int i = 0; i < lines; i++) kept.append(all[i]).append('\n');
            body = kept + all[lines].substring(0, all[lines].length() / 2);
            this.finish = finish;
            return this;
        }

        public Answer dropAfter(int characters) {
            dropAfter = characters;
            return this;
        }

        public Answer delay(long millis) {
            delay = millis;
            return this;
        }

        public Answer perLine(long millis) {
            perLine = millis;
            return this;
        }
    }

    public final AtomicInteger requests = new AtomicInteger();
    public final AtomicInteger linesAsked = new AtomicInteger();
    public final AtomicInteger connections = new AtomicInteger();
    public final AtomicInteger mostAtOnce = new AtomicInteger();
    public final List<String> bodies = Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger atOnce = new AtomicInteger();
    private final ServerSocket server;
    private volatile Script script;

    public MockModel(Script script) throws IOException {
        this.script = script;
        server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        Thread accept = new Thread(() -> {
            while (!server.isClosed()) {
                try {
                    Socket socket = server.accept();
                    connections.incrementAndGet();
                    Thread worker = new Thread(() -> serve(socket));
                    worker.setDaemon(true);
                    worker.start();
                } catch (IOException closed) {
                    return;
                }
            }
        });
        accept.setDaemon(true);
        accept.start();
    }

    public void script(Script next) {
        script = next;
    }

    public String url() {
        return "http://127.0.0.1:" + server.getLocalPort() + "/v1";
    }

    /** What the mock calls the English of a line: unique to it, so that any shift shows. */
    public static String english(String chinese) {
        return "EN<" + Integer.toHexString(chinese.hashCode()) + ">";
    }

    static String start(String line) {
        return line.replace(" ", "").substring(0, Math.min(2, line.replace(" ", "").length()));
    }

    private void serve(Socket socket) {
        try (socket) {
            socket.setTcpNoDelay(true);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            while (true) {
                String head = head(in);
                if (head == null) return;
                int length = Integer.parseInt(head.replaceAll("(?is).*content-length:\\s*(\\d+).*", "$1"));
                byte[] bytes = new byte[length];
                for (int at = 0; at < length; ) at += in.read(bytes, at, length - at);
                String body = new String(bytes, StandardCharsets.UTF_8);
                bodies.add(head + body);
                boolean gemini = head.contains("streamGenerateContent");
                List<String[]> lines = lines(new JSONObject(body), gemini);
                linesAsked.addAndGet(lines.size());
                int now = atOnce.incrementAndGet();
                mostAtOnce.accumulateAndGet(now, Math::max);
                try {
                    Answer answer = script.answer(requests.incrementAndGet(), lines);
                    if (answer.delay > 0) Thread.sleep(answer.delay);
                    if (!write(out, answer, gemini)) return;
                } finally {
                    atOnce.decrementAndGet();
                }
            }
        } catch (Exception ignored) {
            // The client went away, which some tests want.
        }
    }

    private static boolean write(OutputStream out, Answer answer, boolean gemini) throws Exception {
        if (answer.status != 200) {
            byte[] body = answer.body.getBytes(StandardCharsets.UTF_8);
            out.write(("HTTP/1.1 " + answer.status + " Trouble\r\nContent-Type: application/json\r\n" + answer.headers
                    + "Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(body);
            out.flush();
            return true;
        }
        out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n"
                .getBytes(StandardCharsets.UTF_8));
        int sent = 0;
        // Pieces of seven characters, so that lines and events never line up.
        for (int at = 0; at < answer.body.length(); at += 7) {
            String piece = answer.body.substring(at, Math.min(answer.body.length(), at + 7));
            if (answer.dropAfter >= 0 && sent >= answer.dropAfter) {
                out.flush();
                return false;
            }
            event(out, gemini ? new JSONObject().put("candidates", new JSONArray().put(new JSONObject().put("content",
                    new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", piece))))))
                    : new JSONObject().put("choices", new JSONArray().put(new JSONObject().put("delta",
                    new JSONObject().put("content", piece)))));
            sent += piece.length();
            if (answer.perLine > 0 && piece.contains("\n")) {
                out.flush();
                Thread.sleep(answer.perLine);
            }
        }
        event(out, gemini ? new JSONObject().put("candidates", new JSONArray().put(new JSONObject().put("finishReason",
                answer.finish.toUpperCase(java.util.Locale.ROOT))))
                : new JSONObject().put("choices", new JSONArray().put(new JSONObject().put("delta", new JSONObject())
                .put("finish_reason", answer.finish))));
        if (!gemini) chunk(out, "data: [DONE]\n\n");
        out.write("0\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        out.flush();
        return true;
    }

    private static void event(OutputStream out, JSONObject data) throws IOException {
        chunk(out, "data: " + data + "\n\n");
    }

    private static void chunk(OutputStream out, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        out.write((Integer.toHexString(bytes.length) + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    private static String head(InputStream in) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        for (int c; (c = in.read()) != -1; ) {
            head.write(c);
            if (c == '\n' && head.toString("UTF-8").endsWith("\r\n\r\n")) return head.toString("UTF-8");
        }
        return null;
    }

    private static List<String[]> lines(JSONObject body, boolean gemini) throws Exception {
        String user = gemini
                ? body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
                : body.getJSONArray("messages").getJSONObject(1).getString("content");
        List<String[]> lines = new ArrayList<>();
        for (String line : user.split("\n")) {
            if (line.matches("\\d+\\|.*")) lines.add(line.split("\\|", 3));
        }
        return lines;
    }

    @Override public void close() throws IOException {
        server.close();
    }
}
