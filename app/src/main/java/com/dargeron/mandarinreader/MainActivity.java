package com.dargeron.mandarinreader;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final String HOME = "file:///android_asset/index.html";
    private static final int OPEN_DOCUMENT = 101;
    private static final int SAVE_DOCUMENT = 102;
    private static final int SAVE_SUBTITLES = 103;
    private static final String SUBRIP_MIME = "application/x-subrip";
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private WebView web;
    private final ExecutorService network = Executors.newFixedThreadPool(4);
    private OfflineReader offline;
    private ApiKeys keys;
    private String importId;
    private String exportId;
    private byte[] exportData;
    private String subtitleExportId;
    private String subtitleExportData;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        keys = new ApiKeys(this);
        int paper = Color.rgb(250, 246, 238);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(paper);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                android.graphics.Insets keyboard = insets.getInsets(WindowInsets.Type.ime());
                view.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, keyboard.bottom));
            }
            return insets;
        });
        if (android.os.Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        getWindow().setStatusBarColor(paper);
        getWindow().setNavigationBarColor(paper);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);

        web = new WebView(this);
        web.setBackgroundColor(paper);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setAllowFileAccessFromFileURLs(false);
        web.getSettings().setAllowUniversalAccessFromFileURLs(false);
        web.getSettings().setBlockNetworkLoads(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !HOME.equals(request.getUrl().toString());
            }
        });
        web.addJavascriptInterface(new ReaderBridge(), "MandarinAndroid");
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        web.loadUrl(HOME);
    }

    private final class ReaderBridge {
        @JavascriptInterface public void chooseFile(String id) {
            runOnUiThread(() -> {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .putExtra(Intent.EXTRA_MIME_TYPES,
                                new String[]{"text/plain", "application/epub+zip", "application/pdf",
                                        SUBRIP_MIME, "text/srt", "application/octet-stream"});
                try {
                    importId = id;
                    startActivityForResult(intent, OPEN_DOCUMENT);
                } catch (ActivityNotFoundException e) {
                    importId = null;
                    reply(id, null, "Android’s file picker is unavailable.");
                }
            });
        }

        @JavascriptInterface public void save(String id, String name, String contents) {
            runOnUiThread(() -> {
                try {
                    exportData = Base64.decode(contents, Base64.DEFAULT);
                    exportId = id;
                    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                            .setType("application/epub+zip").addCategory(Intent.CATEGORY_OPENABLE)
                            .putExtra(Intent.EXTRA_TITLE, name);
                    startActivityForResult(intent, SAVE_DOCUMENT);
                } catch (ActivityNotFoundException | IllegalArgumentException e) {
                    exportData = null;
                    exportId = null;
                    reply(id, null, "Android could not open a destination for the EPUB.");
                }
            });
        }

        @JavascriptInterface public void saveSubtitles(String id, String contents) {
            runOnUiThread(() -> {
                try {
                    subtitleExportId = id;
                    subtitleExportData = contents;
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    startActivityForResult(intent, SAVE_SUBTITLES);
                } catch (ActivityNotFoundException e) {
                    subtitleExportId = null;
                    subtitleExportData = null;
                    reply(id, null, "Android’s folder picker is unavailable.");
                }
            });
        }


        @JavascriptInterface public void prepareOffline(String id) {
            worker.execute(() -> {
                try {
                    offlineReader().prepare();
                    reply(id, "ready", null);
                } catch (Exception e) {
                    reply(id, null, "Could not set up offline translation. Try again with access to Google’s model download servers.");
                }
            });
        }

        @JavascriptInterface public void localPinyin(String id, String payload) {
            worker.execute(() -> {
                try {
                    reply(id, offlineReader().localPinyin(payload), null);
                } catch (Exception e) {
                    reply(id, null, "Could not read local pinyin. Try switching to online pinyin.");
                }
            });
        }

        @JavascriptInterface public void annotateOffline(String id, String payload) {
            worker.execute(() -> {
                try {
                    reply(id, offlineReader().annotate(payload), null);
                } catch (Exception e) {
                    reply(id, null, "The offline translator could not finish this group of sentences. Try again.");
                }
            });
        }

        @JavascriptInterface public void manageKey(String id, String provider, String action, String value) {
            worker.execute(() -> {
                try {
                    switch (action) {
                        case "save" -> keys.save(provider, value);
                        case "forget" -> keys.forget(provider);
                        case "status" -> { }
                        default -> throw new IllegalArgumentException();
                    }
                    reply(id, keys.has(provider) ? "saved" : "empty", null);
                } catch (Exception e) {
                    reply(id, null, "Could not " + action + " the API key. Check the key and device storage.");
                }
            });
        }

        @JavascriptInterface public void annotate(String id, String payload) {
            annotateOnline(id, payload, false);
        }

        @JavascriptInterface public void annotateGemini(String id, String payload) {
            annotateOnline(id, payload, true);
        }

        private void annotateOnline(String id, String payload, boolean gemini) {
            network.execute(() -> {
                String key;
                try {
                    key = keys.read(gemini ? "gemini" : "luna");
                } catch (Exception e) {
                    reply(id, null, "Cannot read the saved API key. Forget it and enter it again.");
                    return;
                }
                try {
                    reply(id, requestAnnotation(key, payload, gemini), null);
                } catch (Exception e) {
                    String provider = gemini ? "Gemini" : "OpenAI";
                    reply(id, null, e instanceof ApiException ? e.getMessage()
                            : "Could not reach " + provider + ". Check your internet connection and try again.");
                }
            });
        }

        @JavascriptInterface public void openSetup(String id, String page) {
            String address = switch (page) {
                case "get-gemini-key" -> "https://aistudio.google.com/apikey";
                case "openai-credits" -> "https://developers.openai.com/api/docs/guides/chatgpt-api-credits";
                case "get-luna-key" -> "https://platform.openai.com/api-keys";
                default -> null;
            };
            if (address == null) {
                reply(id, null, "Setup page unavailable.");
                return;
            }
            runOnUiThread(() -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(address)));
                    reply(id, "opened", null);
                } catch (ActivityNotFoundException e) {
                    reply(id, null, "Android could not open the setup page.");
                }
            });
        }
    }


    private synchronized OfflineReader offlineReader() {
        if (offline == null) offline = new OfflineReader(this);
        return offline;
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        Uri uri = result == RESULT_OK && data != null ? data.getData() : null;
        if (request == OPEN_DOCUMENT && importId != null) {
            String id = importId;
            importId = null;
            if (uri == null) {
                reply(id, null, null);
                return;
            }
            worker.execute(() -> {
                try (InputStream input = getContentResolver().openInputStream(uri)) {
                    if (input == null) throw new IOException("Could not open the selected file.");
                    String name = displayName(uri);
                    JSONObject description = DocumentImport.read(this, name,
                            getContentResolver().getType(uri), input);
                    reply(id, description.toString(), null);
                } catch (Exception e) {
                    String message = e instanceof DocumentImport.ImportException
                            ? e.getMessage() : "Could not read the selected file.";
                    reply(id, null, message);
                }
            });
        } else if (request == SAVE_DOCUMENT && exportId != null) {
            String id = exportId;
            byte[] contents = exportData;
            exportId = null;
            exportData = null;
            if (uri == null) {
                reply(id, null, null);
                return;
            }
            worker.execute(() -> {
                try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                    if (out == null) throw new IOException();
                    out.write(contents);
                    out.flush();
                    reply(id, "saved", null);
                } catch (Exception e) {
                    reply(id, null, "Android could not write the EPUB to that location.");
                }
            });
        } else if (request == SAVE_SUBTITLES && subtitleExportId != null) {
            String id = subtitleExportId;
            String contents = subtitleExportData;
            subtitleExportId = null;
            subtitleExportData = null;
            if (uri == null) {
                reply(id, null, null);
                return;
            }
            worker.execute(() -> writeSubtitles(id, uri, contents));
        }
    }

    private void writeSubtitles(String id, Uri tree, String contents) {
        ArrayList<Uri> created = new ArrayList<>();
        try {
            JSONArray files = new JSONArray(contents);
            if (files.length() != 3) throw new IOException("Expected three subtitle files");
            Uri folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
            for (int i = 0; i < files.length(); i++) {
                JSONObject file = files.getJSONObject(i);
                String name = file.getString("name");
                if (!name.endsWith(".srt") || name.contains("/") || name.contains("\\")) {
                    throw new IOException("Invalid subtitle filename");
                }
                Uri document = DocumentsContract.createDocument(getContentResolver(), folder, SUBRIP_MIME, name);
                if (document == null) throw new IOException("Could not create " + name);
                created.add(document);
                try (OutputStream out = getContentResolver().openOutputStream(document, "wt")) {
                    if (out == null) throw new IOException("Could not open " + name);
                    out.write(file.getString("text").getBytes(StandardCharsets.UTF_8));
                }
            }
            reply(id, "saved", null);
        } catch (Exception e) {
            boolean cleaned = true;
            for (Uri document : created) {
                try {
                    cleaned &= DocumentsContract.deleteDocument(getContentResolver(), document);
                } catch (Exception cleanupError) {
                    cleaned = false;
                }
            }
            reply(id, null, cleaned ? "Could not save the subtitles. Try a different folder."
                    : "Could not save all three subtitles. Check the folder for partial files before retrying.");
        }
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) {
                return cursor.getString(0);
            }
        }
        return "Imported text";
    }

    private String requestAnnotation(String key, String payload, boolean gemini) throws IOException {
        URL url = new URL(gemini
                ? "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent"
                : "https://api.openai.com/v1/chat/completions");
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(20_000);
        connection.setReadTimeout(90_000);
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Content-Type", "application/json");
        if (gemini) connection.setRequestProperty("x-goog-api-key", key);
        else connection.setRequestProperty("Authorization", "Bearer " + key);
        connection.setDoOutput(true);
        byte[] body = payload.getBytes(StandardCharsets.UTF_8);
        connection.setFixedLengthStreamingMode(body.length);
        try {
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body);
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                throw new ApiException(annotationError(status, gemini));
            }
            try (InputStream in = connection.getInputStream()) {
                return new String(DocumentImport.readBytes(in, 2_000_000), StandardCharsets.UTF_8);
            }
        } finally {
            connection.disconnect();
        }
    }

    private String annotationError(int status, boolean gemini) {
        String provider = gemini ? "Gemini" : "OpenAI";
        return switch (status) {
            case 400 -> provider + " rejected the request (HTTP 400). Check the API key and project settings.";
            case 401, 403 -> provider + " rejected the API key or denied access to the model.";
            case 404 -> provider + " did not make this model available to your project.";
            case 429 -> gemini
                    ? "Gemini reached a project rate or quota limit. Check AI Studio or resume when the quota resets."
                    : "OpenAI reached a rate or quota limit. Check your API credits or try again shortly.";
            case 503 -> provider + " is temporarily unavailable. Try resuming in a moment.";
            default -> provider + " returned an error (HTTP " + status + ").";
        };
    }

    private void reply(String id, String value, String error) {
        runOnUiThread(() -> {
            if (web == null || isDestroyed()) return;
            web.evaluateJavascript("window.nativeReply(" + JSONObject.quote(id) + ","
                    + (value == null ? "null" : JSONObject.quote(value)) + ","
                    + (error == null ? "null" : JSONObject.quote(error)) + ")", null);
        });
    }

    @Override protected void onDestroy() {
        network.shutdownNow();
        worker.shutdownNow();
        synchronized (this) {
            if (offline != null) offline.close();
        }
        if (web != null) {
            web.removeJavascriptInterface("MandarinAndroid");
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    private static final class ApiException extends IOException {
        ApiException(String message) { super(message); }
    }
}
