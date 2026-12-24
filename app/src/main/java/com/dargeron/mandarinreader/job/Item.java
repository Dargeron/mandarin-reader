package com.dargeron.mandarinreader.job;

/** A file or a text in the app: a row of the items table. */
public final class Item {
    public static final String SUBTITLES = "sub";
    public static final String TEXT = "text";

    /** Imported, not started. */
    public static final String NEW = "new";
    /** Part of the current run. */
    public static final String QUEUED = "queued";
    public static final String DONE = "done";
    public static final String FAILED = "failed";

    public long id;
    public String kind;
    public String title;
    public String state;
    public int lines;
    public int done;
    public int missing;
    public int position;
    /** JSON: engine id to number of lines. */
    public String engines;
    /** JSON: output kind to {name, uri}. */
    public String outputs;
    public String error;
    /** First line on screen when the reader was last open. */
    public int readAt;
    /** JSON: names found in the run that made this item, to numbered pinyin; null before that. */
    public String names;
}
