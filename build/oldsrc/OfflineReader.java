package com.dargeron.mandarinreader;

import android.content.Context;
import android.icu.text.BreakIterator;
import android.icu.text.Transliterator;
import android.os.Build;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.model.DownloadConditions;
import com.google.mlkit.nl.translate.TranslateLanguage;
import com.google.mlkit.nl.translate.Translation;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.nl.translate.TranslatorOptions;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

final class OfflineReader implements AutoCloseable {
    private static final Pattern DEFINITION = Pattern.compile("^([^ ]+) ([^ ]+) \\[([^\\]]+)] /(.*)/$");
    private static final Pattern SYLLABLE = Pattern.compile("^([A-Za-züÜ:êÊ]+)([1-5])$");
    private static final String[] MARK = {"", "\u0304", "\u0301", "\u030c", "\u0300", ""};
    private static final String PARTICLES = "的地得了着著过過吗嗎呢吧嘛啊呀喔哦啦呗唄罢罷";
    private static final String CLASSIFIERS = "个個本条條张張只隻台臺位件辆輛把支间間杯块塊种種头頭朵";
    private static final String NUMERALS = "零〇一二三四五六七八九十百千万萬两兩几幾多每这這那哪0123456789";
    private final Context context;
    private final Translator translator;
    private final Map<String, Word> dictionary = new HashMap<>();
    private boolean downloaded;

    OfflineReader(Context context) {
        this.context = context.getApplicationContext();
        translator = Translation.getClient(new TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.CHINESE)
                .setTargetLanguage(TranslateLanguage.ENGLISH)
                .build());
    }

    void prepare() throws Exception {
        if (dictionary.isEmpty()) loadDictionary();
        if (!downloaded) {
            Tasks.await(translator.downloadModelIfNeeded(new DownloadConditions.Builder().build()),
                    5, TimeUnit.MINUTES);
            downloaded = true;
        }
    }

    String localPinyin(String json) throws Exception {
        if (dictionary.isEmpty()) loadDictionary();
        JSONArray source = new JSONArray(json);
        JSONArray readings = new JSONArray();
        for (int i = 0; i < source.length(); i++) {
            readings.put(tokenize(source.getString(i)));
        }
        return readings.toString();
    }

    String annotate(String json) throws Exception {
        if (!downloaded) prepare();
        JSONArray source = new JSONArray(json);
        JSONArray rows = new JSONArray();
        for (int i = 0; i < source.length(); i++) {
            JSONObject entry = source.getJSONObject(i);
            String text = entry.getString("text");
            String english = Tasks.await(translator.translate(text), 40, TimeUnit.SECONDS);
            if (english.trim().isEmpty()) throw new IOException("The offline translation was empty.");
            rows.put(new JSONObject().put("id", entry.getInt("id"))
                    .put("tokens", tokenize(text)).put("english", english));
        }
        return new JSONObject().put("rows", rows).toString();
    }

    private void loadDictionary() throws IOException {
        Map<String, Word> loaded = new HashMap<>();
        try (BufferedReader lines = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(context.getAssets().open("cedict.data")), StandardCharsets.UTF_8))) {
            for (String line; (line = lines.readLine()) != null; ) {
                Matcher match = DEFINITION.matcher(line);
                if (!match.matches()) continue;
                String gloss = bestGloss(match.group(4));
                if (gloss.isEmpty()) continue;
                Word word = new Word(pinyin(match.group(3)), gloss);
                String traditional = match.group(1);
                String simplified = match.group(2);
                if (hasHan(traditional)) loaded.putIfAbsent(traditional, word);
                if (hasHan(simplified)) loaded.putIfAbsent(simplified, word);
            }
        }
        if (loaded.isEmpty()) throw new IOException("The bundled dictionary could not be read.");
        dictionary.putAll(loaded);
    }

    private static String bestGloss(String definitions) {
        String fallback = "";
        for (String item : definitions.split("/")) {
            String gloss = item.trim();
            String lower = gloss.toLowerCase(Locale.ROOT);
            if (gloss.isEmpty() || gloss.startsWith("CL:") || lower.startsWith("variant of")
                    || lower.startsWith("see ") || lower.startsWith("surname ")) continue;
            if (fallback.isEmpty()) fallback = gloss;
            if (!gloss.startsWith("(") && gloss.length() <= 48) return gloss;
        }
        return fallback;
    }

    private JSONArray tokenize(String text) throws JSONException {
        BreakIterator words = BreakIterator.getWordInstance(Locale.SIMPLIFIED_CHINESE);
        words.setText(text);
        JSONArray tokens = new JSONArray();
        for (int start = words.first(), end = words.next(); end != BreakIterator.DONE;
             start = end, end = words.next()) {
            String unit = text.substring(start, end);
            if (unit.trim().isEmpty()) continue;
            if (hasHan(unit) && dictionary.get(unit) == null && unit.codePointCount(0, unit.length()) > 1) {
                for (int sub = start; sub < end; ) {
                    int limit = sub + Character.charCount(text.codePointAt(sub));
                    addToken(tokens, text.substring(sub, limit), text, sub);
                    sub = limit;
                }
            } else {
                addToken(tokens, unit, text, start);
            }
        }
        return tokens;
    }

    private void addToken(JSONArray tokens, String unit, String source, int start) throws JSONException {
        String pronunciation = unit;
        String gloss = "";
        if (hasHan(unit)) {
            Word word = dictionary.get(unit);
            pronunciation = word == null ? fallbackPinyin(unit) : word.pinyin;
            gloss = word == null ? "" : word.gloss;
            if (unit.length() == 1 && PARTICLES.contains(unit)) {
                switch (unit) {
                    case "的", "地", "得" -> pronunciation = "de";
                    case "了" -> pronunciation = "le";
                    case "着", "著" -> pronunciation = "zhe";
                    case "过", "過" -> pronunciation = "guo";
                    case "吗", "嗎" -> pronunciation = "ma";
                    case "呢" -> pronunciation = "ne";
                    case "吧" -> pronunciation = "ba";
                    default -> { }
                }
                gloss = "";
            } else if (unit.length() == 1 && CLASSIFIERS.contains(unit)
                    && start > 0 && NUMERALS.indexOf(source.codePointBefore(start)) >= 0) {
                gloss = "";
            }
        }
        tokens.put(new JSONObject().put("text", unit).put("pinyin", pronunciation).put("gloss", gloss));
    }

    private static String fallbackPinyin(String unit) {
        if (Build.VERSION.SDK_INT >= 29) {
            String reading = Transliterator.getInstance("Han-Latin").transliterate(unit);
            if (!hasHan(reading)) return reading;
        }
        return "⟨?⟩";
    }

    private static boolean hasHan(String value) {
        return value.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN);
    }

    static String pinyin(String cedict) {
        StringBuilder word = new StringBuilder();
        for (String original : cedict.split("\\s+")) {
            Matcher tone = SYLLABLE.matcher(original.replace("u:", "ü").replace("U:", "Ü"));
            if (!tone.matches()) {
                word.append(original);
                continue;
            }
            String letters = tone.group(1);
            String lower = letters.toLowerCase(Locale.ROOT);
            if (word.length() > 0 && "aeo".indexOf(lower.charAt(0)) >= 0) word.append('’');
            int accent = lower.indexOf('a');
            if (accent < 0) accent = lower.indexOf('e');
            if (accent < 0) accent = lower.indexOf('ê');
            if (accent < 0) accent = lower.indexOf("ou");
            if (accent < 0) {
                for (int i = lower.length() - 1; i >= 0; i--) {
                    if ("iouü".indexOf(lower.charAt(i)) >= 0) {
                        accent = i;
                        break;
                    }
                }
            }
            if (accent < 0) accent = letters.length() - 1;
            word.append(letters, 0, accent + 1);
            word.append(MARK[Integer.parseInt(tone.group(2))]);
            word.append(letters.substring(accent + 1));
        }
        return Normalizer.normalize(word, Normalizer.Form.NFC);
    }

    @Override public void close() {
        translator.close();
    }

    private record Word(String pinyin, String gloss) {}
}
