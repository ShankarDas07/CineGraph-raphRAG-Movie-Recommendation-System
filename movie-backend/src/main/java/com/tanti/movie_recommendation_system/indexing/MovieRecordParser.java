package com.tanti.movie_recommendation_system.indexing;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic line-based state machine: extracted PDF text -> raw movie records. No AI, no network.
 * A record ends at a dashed separator OR when the next "Movie Title:" label starts, so a missing separator never
 * merges two movies. Malformed input is reported as issues, never silently dropped.
 */
public final class MovieRecordParser {

    public static final String TITLE = "title";
    public static final String YEAR = "year";
    public static final String DIRECTOR = "director";
    public static final String ACTORS = "actors";
    public static final String GENRES = "genres";
    public static final String THEMES = "themes";
    public static final String AWARDS = "awards";

    public record ParseOutput(List<RawMovieRecord> records, List<ValidationIssue> issues) {
    }

    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final Pattern LABEL = Pattern.compile(
            "^\\s*(movie\\s+title|title|release\\s+year|year|director|actors?|genres?|themes?|awards?)\\s*:\\s*(.*)$", FLAGS);
    private static final Pattern SEPARATOR = Pattern.compile("^\\s*[-\u2013\u2014_=*]{3,}\\s*$");
    private static final Pattern PAGE_MARK = Pattern.compile(
            "^\\s*(?:page\\s+\\d+(?:\\s*(?:of|/)\\s*\\d+)?|\\d+\\s*(?:of|/)\\s*\\d+)\\s*$", FLAGS);

    private MovieRecordParser() {
    }

    public static ParseOutput parse(String text) {
        List<RawMovieRecord> records = new ArrayList<>();
        List<ValidationIssue> issues = new ArrayList<>();
        String normalized = (text == null ? "" : text).replace("\r\n", "\n").replace('\r', '\n').replace('\f', '\n');

        RawMovieRecord current = null;
        String lastField = null;        // field that continuation lines are appended to
        boolean sinkActive = false;     // false after a repeated label: its text is ignored
        Set<String> reported = new HashSet<>();

        for (String line : normalized.split("\n", -1)) {
            if (TextNorm.clean(line).isEmpty() || PAGE_MARK.matcher(line).matches()) {
                continue;
            }
            if (SEPARATOR.matcher(line).matches()) {
                if (current != null) {
                    records.add(current);
                }
                current = null;
                lastField = null;
                continue;
            }
            Matcher m = LABEL.matcher(line);
            if (m.matches()) {
                String field = canonical(m.group(1));
                String value = TextNorm.clean(m.group(2));
                if (TITLE.equals(field) && current != null && !current.fields().isEmpty()) {
                    records.add(current);   // next title starts a new record even without a separator
                    current = null;
                }
                if (current == null) {
                    current = new RawMovieRecord(records.size() + 1);
                }
                if (current.fields().containsKey(field)) {
                    if (reported.add(current.number() + ":" + field)) {
                        issues.add(new ValidationIssue(current.number(), field, "REPEATED_FIELD",
                                "Movie " + current.number() + " repeats the field '" + field + "'"));
                    }
                    sinkActive = false;
                } else {
                    current.fields().put(field, value);
                    sinkActive = true;
                }
                lastField = field;
            } else if (current != null && lastField != null) {
                if (sinkActive) {
                    current.fields().merge(lastField, TextNorm.clean(line), (a, b) -> a.isEmpty() ? b : a + " " + b);
                }
            } else {
                String snippet = TextNorm.clean(line);
                issues.add(new ValidationIssue(0, null, "UNEXPECTED_TEXT",
                        "Unsupported layout: text outside a movie record near '"
                                + snippet.substring(0, Math.min(40, snippet.length())) + "'"));
            }
        }
        if (current != null) {
            records.add(current);
        }
        return new ParseOutput(records, issues);
    }

    private static String canonical(String label) {
        String l = label.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (l.equals("movie title") || l.equals("title")) return TITLE;
        if (l.equals("release year") || l.equals("year")) return YEAR;
        if (l.equals("director")) return DIRECTOR;
        if (l.startsWith("actor")) return ACTORS;
        if (l.startsWith("genre")) return GENRES;
        if (l.startsWith("theme")) return THEMES;
        return AWARDS;
    }
}
