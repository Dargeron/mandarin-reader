package com.dargeron.mandarinreader.job;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/** The choices that apply to every file of a run. */
public final class Options {
    /** What to do when the chosen engine runs out. */
    public static final String ONLINE = "online";
    public static final String ANY = "any";
    public static final String NONE = "none";

    public final String engine;
    public final String fallback;
    public final boolean pinyin;
    public final boolean gloss;
    public final boolean english;
    public final boolean checkGlosses;
    public final boolean spoken;
    public final String terms;

    public Options(JSONObject json) {
        engine = json.optString("engine", "device");
        fallback = json.optString("fallback", ONLINE);
        pinyin = json.optBoolean("pinyin", true);
        gloss = json.optBoolean("gloss", true);
        english = json.optBoolean("english", true);
        checkGlosses = json.optBoolean("checkGlosses", false);
        spoken = json.optBoolean("spoken", false);
        terms = json.optString("terms", "");
    }

    public JSONObject json() {
        try {
            return new JSONObject().put("engine", engine).put("fallback", fallback).put("pinyin", pinyin)
                    .put("gloss", gloss).put("english", english).put("checkGlosses", checkGlosses)
                    .put("spoken", spoken).put("terms", terms);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /** "李晓明 = Li Xiaoming", one to a line. */
    public Map<String, String> termMap() {
        Map<String, String> map = new LinkedHashMap<>();
        for (String line : terms.split("\\n")) {
            int at = line.indexOf('=');
            if (at < 0) at = line.indexOf('＝');
            if (at <= 0) continue;
            String chinese = line.substring(0, at).trim();
            String english = line.substring(at + 1).trim();
            if (!chinese.isEmpty() && !english.isEmpty()) map.put(chinese, english);
        }
        return map;
    }
}
