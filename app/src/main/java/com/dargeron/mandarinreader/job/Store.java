package com.dargeron.mandarinreader.job;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Everything that must survive: imported texts, each translated line, the cache and used-up quotas.
 * A line is written as soon as its request ends, so a killed process loses at most what was in flight.
 */
public final class Store extends SQLiteOpenHelper {
    /** @param section index of the chapter in a book, 0 for subtitles; @param fixes glosses corrected in context */
    public record Line(int index, int section, String text, String english, String fixes) {}

    public record Result(int index, String key, String english) {}

    private static final String ITEM_COLUMNS =
            "id, kind, title, state, lines, done, missing, position, engines, outputs, error, read_at, names";
    private static final int CACHE_LIMIT = 200_000;

    public Store(Context context) {
        this(context, "reader.db");
    }

    public Store(Context context, String name) {
        super(context, name, null, 1);
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE items(id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, title TEXT NOT NULL,"
                + " state TEXT NOT NULL, lines INTEGER NOT NULL DEFAULT 0, done INTEGER NOT NULL DEFAULT 0,"
                + " missing INTEGER NOT NULL DEFAULT 0, position INTEGER NOT NULL, engines TEXT NOT NULL DEFAULT '{}',"
                + " outputs TEXT NOT NULL DEFAULT '{}', error TEXT, read_at INTEGER NOT NULL DEFAULT 0, names TEXT, source BLOB)");
        db.execSQL("CREATE TABLE lines(item INTEGER NOT NULL REFERENCES items(id) ON DELETE CASCADE, idx INTEGER NOT NULL,"
                + " section INTEGER NOT NULL, text TEXT NOT NULL, english TEXT, fixes TEXT, PRIMARY KEY(item, idx)) WITHOUT ROWID");
        db.execSQL("CREATE TABLE cache(key TEXT NOT NULL, engine TEXT NOT NULL, english TEXT NOT NULL, used INTEGER NOT NULL,"
                + " PRIMARY KEY(key, engine)) WITHOUT ROWID");
        db.execSQL("CREATE TABLE quota(engine TEXT PRIMARY KEY, until INTEGER NOT NULL DEFAULT 0, day TEXT, requests INTEGER"
                + " NOT NULL DEFAULT 0)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) {
        throw new IllegalStateException("No upgrade from " + from);
    }

    // Items

    /** @param sections index of the chapter for each line, or null when there is only one */
    public long add(String kind, String title, String source, List<String> lines, int[] sections) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues values = new ContentValues();
            values.put("kind", kind);
            values.put("title", title);
            values.put("state", Item.NEW);
            values.put("lines", lines.size());
            values.put("position", (int) number("SELECT COALESCE(MAX(position), 0) + 1 FROM items"));
            values.put("source", pack(source));
            long id = db.insertOrThrow("items", null, values);
            insertLines(db, id, lines, sections);
            db.setTransactionSuccessful();
            return id;
        } finally {
            db.endTransaction();
        }
    }

    private static void insertLines(SQLiteDatabase db, long id, List<String> lines, int[] sections) {
        try (SQLiteStatement insert = db.compileStatement("INSERT INTO lines(item, idx, section, text) VALUES(?,?,?,?)")) {
            insert.bindLong(1, id);
            for (int i = 0; i < lines.size(); i++) {
                insert.bindLong(2, i);
                insert.bindLong(3, sections == null ? 0 : sections[i]);
                insert.bindString(4, lines.get(i));
                insert.executeInsert();
            }
        }
    }

    public List<Item> items() {
        List<Item> items = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT " + ITEM_COLUMNS + " FROM items ORDER BY position, id", null)) {
            while (cursor.moveToNext()) items.add(item(cursor));
        }
        return items;
    }

    public Item item(long id) {
        try (Cursor cursor = getReadableDatabase().rawQuery(
                "SELECT " + ITEM_COLUMNS + " FROM items WHERE id = " + id, null)) {
            return cursor.moveToNext() ? item(cursor) : null;
        }
    }

    private static Item item(Cursor cursor) {
        Item item = new Item();
        item.id = cursor.getLong(0);
        item.kind = cursor.getString(1);
        item.title = cursor.getString(2);
        item.state = cursor.getString(3);
        item.lines = cursor.getInt(4);
        item.done = cursor.getInt(5);
        item.missing = cursor.getInt(6);
        item.position = cursor.getInt(7);
        item.engines = cursor.getString(8);
        item.outputs = cursor.getString(9);
        item.error = cursor.getString(10);
        item.readAt = cursor.getInt(11);
        item.names = cursor.getString(12);
        return item;
    }

    /** Stores an edited text, or the lines made from it. Null leaves either as it is. */
    public void replace(long id, String source, List<String> lines, int[] sections) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues values = new ContentValues();
            if (source != null) values.put("source", pack(source));
            if (lines != null) {
                db.delete("lines", "item = " + id, null);
                insertLines(db, id, lines, sections);
                values.put("lines", lines.size());
                values.put("done", 0);
                values.put("missing", 0);
                values.put("engines", "{}");
                values.put("read_at", 0);
            }
            db.update("items", values, "id = " + id, null);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public void set(long id, String column, Object value) {
        ContentValues values = new ContentValues();
        if (value == null) values.putNull(column);
        else if (value instanceof Number number) values.put(column, number.longValue());
        else values.put(column, value.toString());
        getWritableDatabase().update("items", values, "id = " + id, null);
    }

    public void setState(long id, String state, String error) {
        ContentValues values = new ContentValues();
        values.put("state", state);
        values.put("error", error);
        getWritableDatabase().update("items", values, "id = " + id, null);
    }

    public void remove(long id) {
        getWritableDatabase().delete("items", "id = " + id, null);
    }

    /** Puts the given items first, in this order; the others follow as they were. */
    public void order(long[] ids) {
        LinkedHashSet<Long> order = new LinkedHashSet<>();
        for (long id : ids) order.add(id);
        for (Item item : items()) order.add(item.id);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            int position = 0;
            for (long id : order) set(id, "position", ++position);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public String source(long id) {
        // Read in slices: a cursor window holds only 2 MB.
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        long size = number("SELECT COALESCE(LENGTH(source), 0) FROM items WHERE id = " + id);
        for (long at = 1; at <= size; at += 500_000) {
            try (Cursor cursor = getReadableDatabase().rawQuery(
                    "SELECT SUBSTR(source, " + at + ", 500000) FROM items WHERE id = " + id, null)) {
                if (cursor.moveToNext()) {
                    byte[] slice = cursor.getBlob(0);
                    all.write(slice, 0, slice.length);
                }
            }
        }
        return unpack(all.toByteArray());
    }

    // Lines

    public List<Line> lines(long item, int from, int count) {
        List<Line> lines = new ArrayList<>(Math.min(count, 4096));
        // Page through: a long book does not fit into one cursor window.
        int at = from;
        while (lines.size() < count) {
            int page = Math.min(1_000, count - lines.size());
            int before = lines.size();
            try (Cursor cursor = getReadableDatabase().rawQuery("SELECT idx, section, text, english, fixes FROM lines"
                    + " WHERE item = " + item + " AND idx >= " + at + " ORDER BY idx LIMIT " + page, null)) {
                while (cursor.moveToNext()) {
                    lines.add(new Line(cursor.getInt(0), cursor.getInt(1), cursor.getString(2), cursor.getString(3),
                            cursor.getString(4)));
                }
            }
            if (lines.size() - before < page) break;
            at = lines.get(lines.size() - 1).index() + 1;
        }
        return lines;
    }

    /** Saves finished lines, remembers them for next time, and brings the item's count up to date. */
    public void save(long item, String engine, List<Result> results) {
        if (results.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        long now = System.currentTimeMillis();
        db.beginTransaction();
        try (SQLiteStatement line = db.compileStatement("UPDATE lines SET english = ?, fixes = NULL WHERE item = ? AND idx = ?");
             SQLiteStatement cache = db.compileStatement("INSERT OR REPLACE INTO cache VALUES(?,?,?,?)")) {
            for (Result result : results) {
                line.bindString(1, result.english());
                line.bindLong(2, item);
                line.bindLong(3, result.index());
                line.executeUpdateDelete();
                if (result.key() == null) continue;
                cache.bindString(1, result.key());
                cache.bindString(2, engine);
                cache.bindString(3, result.english());
                cache.bindLong(4, now);
                cache.executeInsert();
            }
            db.execSQL("UPDATE items SET done = (SELECT COUNT(*) FROM lines WHERE item = " + item
                    + " AND english IS NOT NULL) WHERE id = " + item);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public void saveFixes(long item, Map<Integer, String> fixes) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try (SQLiteStatement line = db.compileStatement("UPDATE lines SET fixes = ? WHERE item = ? AND idx = ?")) {
            for (Map.Entry<Integer, String> fix : fixes.entrySet()) {
                line.bindString(1, fix.getValue());
                line.bindLong(2, item);
                line.bindLong(3, fix.getKey());
                line.executeUpdateDelete();
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    /** Forgets the translation of an item so that it can be made again. */
    public void clearLines(long item) {
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("UPDATE lines SET english = NULL, fixes = NULL WHERE item = " + item);
        db.execSQL("UPDATE items SET done = 0, missing = 0, engines = '{}', outputs = '{}', error = NULL WHERE id = " + item);
    }

    // Cache

    public Map<String, String> cached(String engine, List<String> keys) {
        Map<String, String> found = new HashMap<>();
        for (int from = 0; from < keys.size(); from += 400) {
            List<String> part = keys.subList(from, Math.min(keys.size(), from + 400));
            String marks = "?" + ",?".repeat(part.size() - 1);
            String[] args = new String[part.size() + 1];
            args[0] = engine;
            for (int i = 0; i < part.size(); i++) args[i + 1] = part.get(i);
            try (Cursor cursor = getReadableDatabase().rawQuery(
                    "SELECT key, english FROM cache WHERE engine = ? AND key IN (" + marks + ")", args)) {
                while (cursor.moveToNext()) found.put(cursor.getString(0), cursor.getString(1));
            }
        }
        return found;
    }

    public void forget(String engine, List<String> keys) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (String key : keys) db.delete("cache", "engine = ? AND key = ?", new String[]{engine, key});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public void trimCache() {
        long extra = number("SELECT COUNT(*) FROM cache") - CACHE_LIMIT;
        if (extra > 0) {
            getWritableDatabase().execSQL("DELETE FROM cache WHERE used <= (SELECT used FROM cache ORDER BY used LIMIT 1 OFFSET "
                    + extra + ")");
        }
    }

    // Quota

    public long exhaustedUntil(String engine) {
        try (Cursor cursor = getReadableDatabase().rawQuery("SELECT until FROM quota WHERE engine = ?", new String[]{engine})) {
            return cursor.moveToNext() ? cursor.getLong(0) : 0;
        }
    }

    public void setExhausted(String engine, long until) {
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("INSERT OR IGNORE INTO quota(engine) VALUES(?)", new Object[]{engine});
        db.execSQL("UPDATE quota SET until = ? WHERE engine = ?", new Object[]{until, engine});
    }

    /** Counts a request towards the day, which is named in the provider's own time zone. */
    public void countRequest(String engine, String day) {
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("INSERT OR IGNORE INTO quota(engine) VALUES(?)", new Object[]{engine});
        db.execSQL("UPDATE quota SET requests = CASE WHEN day = ? THEN requests + 1 ELSE 1 END, day = ? WHERE engine = ?",
                new Object[]{day, day, engine});
    }

    public int requests(String engine, String day) {
        try (Cursor cursor = getReadableDatabase().rawQuery("SELECT requests FROM quota WHERE engine = ? AND day = ?",
                new String[]{engine, day})) {
            return cursor.moveToNext() ? cursor.getInt(0) : 0;
        }
    }

    private long number(String sql) {
        try (Cursor cursor = getReadableDatabase().rawQuery(sql, null)) {
            return cursor.moveToNext() ? cursor.getLong(0) : 0;
        }
    }

    private static byte[] pack(String text) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
            gzip.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return bytes.toByteArray();
    }

    private static String unpack(byte[] bytes) {
        if (bytes.length == 0) return "";
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16_384];
            for (int n; (n = gzip.read(buffer)) != -1; ) out.write(buffer, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
