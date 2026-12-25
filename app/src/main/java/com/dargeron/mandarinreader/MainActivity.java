package com.dargeron.mandarinreader;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import com.dargeron.mandarinreader.files.DocumentReader;
import com.dargeron.mandarinreader.files.OutputFolder;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A window onto {@link Core}: a web view for the typography, and the system's pickers. Holds no work of its own. */
public final class MainActivity extends Activity implements Bridge.Screen, Core.Listener {
    private static final String HOME = "file:///android_asset/index.html";
    private static final int PICK_SUBTITLES = 1;
    private static final int PICK_SUBTITLE_FOLDER = 2;
    private static final int PICK_DOCUMENT = 3;
    private static final int PICK_OUTPUT = 4;
    private static final int SAVE_EPUB = 5;
    private static final int ASK_NOTIFICATIONS = 6;

    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private Core core;
    private Bridge bridge;
    private FrameLayout root;
    private WebView web;
    /** What the open picker is for; kept across process death. */
    private long epubItem = -1;
    private boolean startAfterFolder;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        core = Core.get(this);
        bridge = new Bridge(core, this);
        if (state != null) {
            epubItem = state.getLong("epubItem", -1);
            startAfterFolder = state.getBoolean("startAfterFolder");
        }
        root = new FrameLayout(this);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                Insets keyboard = insets.getInsets(WindowInsets.Type.ime());
                view.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, keyboard.bottom));
            }
            return insets;
        });
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        setContentView(root);
        paintBars();
        openPage();
        core.listen(this);
        files.execute(core::resumeIfInterrupted);
    }

    private void openPage() {
        web = new WebView(this);
        web.setBackgroundColor(paper());
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setBlockNetworkLoads(true);
        settings.setGeolocationEnabled(false);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !HOME.equals(request.getUrl().toString());
            }

            @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                // The page can be rebuilt from the store; letting this pass would end the whole app, and the run with it.
                root.removeView(view);
                view.destroy();
                web = null;
                openPage();
                return true;
            }
        });
        web.addJavascriptInterface(bridge, "MandarinAndroid");
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        web.loadUrl(HOME + "#" + (dark() ? "dark" : "light"));
    }

    // Appearance

    private boolean dark() {
        String theme = core.settings().getString("theme", "system");
        if (theme.equals("light")) return false;
        if (theme.equals("dark")) return true;
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    /** The cover colour of the page: it runs on behind the system bars. */
    private int paper() {
        return Color.parseColor(dark() ? "#1A2420" : "#1F3A5F");
    }

    private void paintBars() {
        root.setBackgroundColor(paper());
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT < 30) {
            getWindow().setStatusBarColor(paper());
            getWindow().setNavigationBarColor(paper());
            return;
        }
        // Both covers are dark, so the icons on the bars stay light.
        WindowInsetsController bars = getWindow().getInsetsController();
        if (bars != null) {
            bars.setSystemBarsAppearance(0, WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
        }
    }

    @Override public void onConfigurationChanged(Configuration changed) {
        super.onConfigurationChanged(changed);
        applyTheme();
    }

    private void applyTheme() {
        paintBars();
        if (web == null) return;
        web.setBackgroundColor(paper());
        web.evaluateJavascript("window.nativeTheme&&nativeTheme('" + (dark() ? "dark" : "light") + "')", null);
    }

    @Override public void theme(String name) {
        runOnUiThread(this::applyTheme);
    }

    // To the page

    @Override public void reply(String id, String json, String error, String detail) {
        runOnUiThread(() -> {
            if (web == null || isDestroyed()) return;
            web.evaluateJavascript("window.nativeReply(" + JSONObject.quote(id) + "," + (json == null ? "null" : script(json)) + ","
                    + (error == null ? "null" : JSONObject.quote(error)) + "," + JSONObject.quote(detail == null ? "" : detail) + ")", null);
        });
    }

    /** JSON is JavaScript but for two line separators that older engines refuse inside a string. */
    private static String script(String json) {
        return json.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
    }

    private void event(String name, String text) {
        runOnUiThread(() -> {
            if (web == null || isDestroyed()) return;
            web.evaluateJavascript("window.nativeEvent&&nativeEvent(" + JSONObject.quote(name) + "," + JSONObject.quote(text) + ")", null);
        });
    }

    @Override public void changed() {
        if (JobService.onScreen) event("changed", "");
    }

    // Pickers

    private void pick(Intent intent, int request) {
        runOnUiThread(() -> {
            try {
                startActivityForResult(intent, request);
            } catch (ActivityNotFoundException e) {
                event("error", "This device has no file picker.");
            }
        });
    }

    @Override public void pickSubtitles() {
        // Few file managers know a type for subtitles, so all files are offered and checked afterwards.
        pick(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), PICK_SUBTITLES);
    }

    @Override public void pickSubtitleFolder() {
        pick(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), PICK_SUBTITLE_FOLDER);
    }

    @Override public void pickDocument() {
        pick(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/plain", "application/epub+zip", "application/pdf",
                        "application/octet-stream"}), PICK_DOCUMENT);
    }

    @Override public void pickOutputFolder(boolean thenStart) {
        startAfterFolder = thenStart;
        pick(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION), PICK_OUTPUT);
    }

    @Override public void saveEpub(long item, String name) {
        epubItem = item;
        pick(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/epub+zip").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_TITLE, name), SAVE_EPUB);
    }

    @Override public void openLink(Uri address) {
        runOnUiThread(() -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, address));
            } catch (ActivityNotFoundException e) {
                event("error", "This device has no browser. The address is " + address);
            }
        });
    }

    @Override public void beforeStart() {
        runOnUiThread(() -> {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    && !core.settings().getBoolean("askedNotifications", false)) {
                core.settings().edit().putBoolean("askedNotifications", true).apply();
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, ASK_NOTIFICATIONS);
            }
        });
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || data == null) {
            startAfterFolder = false;
            return;
        }
        Uri uri = data.getData();
        switch (request) {
            case PICK_SUBTITLES -> {
                List<Uri> picked = new ArrayList<>();
                ClipData many = data.getClipData();
                if (many != null) for (int i = 0; i < many.getItemCount(); i++) picked.add(many.getItemAt(i).getUri());
                else if (uri != null) picked.add(uri);
                files.execute(() -> {
                    List<OutputFolder.Entry> entries = new ArrayList<>();
                    for (Uri each : picked) entries.add(new OutputFolder.Entry(each, name(each), null));
                    entries.sort((a, b) -> OutputFolder.compareNatural(a.name(), b.name()));
                    addSubtitles(entries);
                });
            }
            case PICK_SUBTITLE_FOLDER -> files.execute(() -> {
                try {
                    List<OutputFolder.Entry> entries = new OutputFolder(this, uri).subtitles();
                    if (entries.isEmpty()) event("error", "No SRT, ASS, SSA or VTT files were found in that folder.");
                    else addSubtitles(entries);
                } catch (IOException e) {
                    event("error", e.getMessage());
                }
            });
            case PICK_DOCUMENT -> files.execute(() -> addDocument(uri));
            case PICK_OUTPUT -> {
                boolean start = startAfterFolder;
                startAfterFolder = false;
                files.execute(() -> keepFolder(uri, start));
            }
            case SAVE_EPUB -> {
                long item = epubItem;
                epubItem = -1;
                files.execute(() -> writeEpub(uri, item));
            }
            default -> { }
        }
    }

    private void addSubtitles(List<OutputFolder.Entry> entries) {
        List<String> problems = new ArrayList<>();
        long first = -1;
        int added = 0;
        for (OutputFolder.Entry entry : entries) {
            event("busy", entries.size() == 1 ? "Reading " + entry.name() : "Reading " + (added + problems.size() + 1) + " of " + entries.size());
            try (InputStream in = getContentResolver().openInputStream(entry.uri())) {
                if (in == null) throw new IOException("The file could not be opened.");
                long id = core.addSubtitles(entry.name(), in);
                if (first < 0) first = id;
                added++;
            } catch (IOException e) {
                problems.add(entry.name() + ": " + (e instanceof java.io.FileNotFoundException ? "The file could not be opened." : e.getMessage()));
            } catch (RuntimeException e) {
                problems.add(entry.name() + ": The file could not be opened.");
            }
        }
        core.changed();
        try {
            event("added", new JSONObject().put("kind", "sub").put("first", first).put("count", added)
                    .put("problems", new org.json.JSONArray(problems)).toString());
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private void addDocument(Uri uri) {
        String name = name(uri);
        event("busy", "Reading " + name);
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("The file could not be opened.");
            if (com.dargeron.mandarinreader.subs.SubtitleReader.isSubtitleName(name)) {
                addSubtitles(List.of(new OutputFolder.Entry(uri, name, null)));
                return;
            }
            long id = core.addBook(DocumentReader.read(this, name, getContentResolver().getType(uri), in));
            core.changed();
            event("added", new JSONObject().put("kind", "text").put("first", id).put("count", 1)
                    .put("problems", new org.json.JSONArray()).toString());
        } catch (IOException e) {
            event("error", e instanceof DocumentReader.ImportException ? e.getMessage() : name + " could not be read.");
        } catch (Exception | OutOfMemoryError e) {
            event("error", name + " could not be read. It may be damaged or too complex.");
        }
    }

    private void keepFolder(Uri uri, boolean start) {
        try {
            int access = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
            getContentResolver().takePersistableUriPermission(uri, access);
            String before = core.settings().getString("folder", "");
            if (!before.isEmpty() && !before.equals(uri.toString())) {
                try {
                    getContentResolver().releasePersistableUriPermission(Uri.parse(before), access);
                } catch (SecurityException gone) {
                    // Already withdrawn by the user.
                }
            }
            String name = name(DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri)));
            core.settings().edit().putString("folder", uri.toString()).putString("folderName", name).apply();
            core.changed();
            event("folder", start ? "start" : "");
        } catch (RuntimeException e) {
            event("error", "Android did not allow writing to that folder. Choose another, such as a folder inside Documents.");
        }
    }

    private void writeEpub(Uri uri, long item) {
        event("busy", "Writing the EPUB");
        try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
            if (out == null) throw new IOException();
            core.writeEpub(item, out);
            event("saved", "EPUB saved");
        } catch (Exception e) {
            try {
                DocumentsContract.deleteDocument(getContentResolver(), uri);
            } catch (Exception cannotDelete) {
                // Leave it: some places do not allow deleting.
            }
            event("error", "The EPUB could not be written there. Try another folder.");
        }
    }

    private String name(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) return cursor.getString(0);
        } catch (RuntimeException e) {
            // Fall through to a neutral name.
        }
        return "Untitled";
    }

    // Lifecycle

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putLong("epubItem", epubItem);
        state.putBoolean("startAfterFolder", startAfterFolder);
    }

    @Override protected void onStart() {
        super.onStart();
        JobService.onScreen = true;
        event("changed", "");
        files.execute(core::resumeIfInterrupted);
    }

    @Override protected void onStop() {
        JobService.onScreen = false;
        event("hidden", "");
        super.onStop();
    }

    @Override public void onBackPressed() {
        if (web == null) {
            super.onBackPressed();
            return;
        }
        // The page closes a sheet or a book first; only then does the app close.
        web.evaluateJavascript("window.nativeBack?nativeBack():false", handled -> {
            if (!"true".equals(handled)) finishAfterTransition();
        });
    }

    @Override protected void onDestroy() {
        core.unlisten(this);
        bridge.close();
        files.shutdown();
        if (web != null) {
            root.removeView(web);
            web.removeJavascriptInterface("MandarinAndroid");
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
