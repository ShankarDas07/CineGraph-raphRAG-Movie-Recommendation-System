package com.tanti.movie_recommendation_system.indexing;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Small, deterministic text helpers used by the PDF parser and validator (no external calls). */
public final class TextNorm {

    private static final Set<String> EMPTY_MARKERS = Set.of("none", "n/a", "na", "null", "nil", "-", "\u2013", "\u2014");

    private TextNorm() {
    }

    /** NFC-normalise, replace odd whitespace, collapse runs of spaces, trim. Keeps case, punctuation and Unicode. */
    public static String clean(String s) {
        if (s == null) {
            return "";
        }
        String t = Normalizer.normalize(s, Normalizer.Form.NFC)
                .replace('\u00A0', ' ').replace("\u200B", "").replace("\uFEFF", "").replace("\u00AD", "");
        return t.replaceAll("[\\t\\x0B\\f\\r ]+", " ").trim();
    }

    /** True for blank text and for the markers None / N/A / null / "-". */
    public static boolean isEmptyValue(String s) {
        String t = clean(s);
        return t.isEmpty() || EMPTY_MARKERS.contains(t.toLowerCase(Locale.ROOT));
    }

    /**
     * Splits on commas that are NOT inside parentheses/brackets, so "Oscar (Best Actor, Best Director)" stays one
     * item. Drops empty / placeholder items and removes case-insensitive duplicates while keeping the first spelling.
     */
    public static List<String> splitList(String s) {
        List<String> out = new ArrayList<>();
        if (isEmptyValue(s)) {
            return out;
        }
        Set<String> seen = new HashSet<>();
        StringBuilder cur = new StringBuilder();
        int depth = 0;
        String text = clean(s);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(' || c == '[') {
                depth++;
            } else if ((c == ')' || c == ']') && depth > 0) {
                depth--;
            }
            if ((c == ',' || c == '\uFF0C') && depth == 0) {
                add(out, seen, cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        add(out, seen, cur.toString());
        return out;
    }

    private static void add(List<String> out, Set<String> seen, String raw) {
        String item = clean(raw);
        if (item.isEmpty() || isEmptyValue(item)) {
            return;
        }
        if (seen.add(item.toLowerCase(Locale.ROOT))) {
            out.add(item);
        }
    }

    public static boolean hasControlChars(String s) {
        return s != null && s.chars().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\t');
    }
}
