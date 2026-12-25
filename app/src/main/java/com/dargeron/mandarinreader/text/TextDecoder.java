package com.dargeron.mandarinreader.text;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** Works out the encoding of a Chinese text file: UTF-8 or UTF-16, else GB18030 or Big5. */
public final class TextDecoder {
    /** The commonest characters in either script. Text decoded with the wrong table has almost none of them. */
    private static final String COMMON = "的一是不了我在人有他这這个個们們来來大你说說到就那要出会會也好看过過没沒么麼什吗嗎"
            + "还還都对對去能想知道吧呢子里裡后後为為生自己可以时時得着著样樣事";

    private TextDecoder() {}

    /** @return the text without a byte-order mark, or null if no encoding fits */
    public static String decode(byte[] bytes) {
        String text = null;
        if (starts(bytes, 0xFF, 0xFE)) text = strict(bytes, StandardCharsets.UTF_16LE);
        else if (starts(bytes, 0xFE, 0xFF)) text = strict(bytes, StandardCharsets.UTF_16BE);
        else {
            Charset wide = withoutMark(bytes);
            if (wide != null) text = strict(bytes, wide);
            if (text == null) text = strict(bytes, StandardCharsets.UTF_8);
            if (text == null) {
                String simplified = strict(bytes, Charset.forName("GB18030"));
                String traditional = strict(bytes, Charset.forName("Big5"));
                text = traditional == null || simplified != null && common(simplified) >= common(traditional)
                        ? simplified : traditional;
            }
            // A single damaged byte should not reject a whole UTF-8 file.
            if (text == null && mostlyUtf8(bytes)) text = new String(bytes, StandardCharsets.UTF_8).replace("\uFFFD", "");
        }
        if (text == null || text.indexOf('\0') >= 0) return null;
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    private static boolean starts(byte[] bytes, int first, int second) {
        return bytes.length >= 2 && (bytes[0] & 0xff) == first && (bytes[1] & 0xff) == second;
    }

    /** UTF-16 without a mark: digits and line breaks leave a zero in every second byte. */
    private static Charset withoutMark(byte[] bytes) {
        int even = 0;
        int odd = 0;
        int length = Math.min(bytes.length, 4000);
        for (int i = 0; i < length; i++) {
            if (bytes[i] == 0) {
                if (i % 2 == 0) even++;
                else odd++;
            }
        }
        if (odd > length / 20 && even == 0) return StandardCharsets.UTF_16LE;
        if (even > length / 20 && odd == 0) return StandardCharsets.UTF_16BE;
        return null;
    }

    private static String strict(byte[] bytes, Charset charset) {
        try {
            return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private static int common(String text) {
        int count = 0;
        for (int i = 0, n = Math.min(text.length(), 20_000); i < n; i++) {
            if (COMMON.indexOf(text.charAt(i)) >= 0) count++;
        }
        return count;
    }

    private static boolean mostlyUtf8(byte[] bytes) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        int bad = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\uFFFD') bad++;
        }
        return bad * 200 < text.length();
    }
}
