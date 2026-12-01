package com.tanti.movie_recommendation_system.indexing;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Decides whether an embedding / vector-store failure should be retried, paused or treated as permanent. */
public final class ErrorClassifier {

    public enum Kind { QUOTA_EXHAUSTED, RATE_LIMITED, AUTH, TRANSIENT, DIMENSION, OTHER }

    private static final Pattern HTTP_429 = Pattern.compile("(?<![0-9])429(?![0-9])");
    private static final Pattern HTTP_5XX = Pattern.compile("(?<![0-9])5(00|02|03|04)(?![0-9])");
    private static final Pattern HTTP_AUTH = Pattern.compile("(?<![0-9])40[13](?![0-9])");
    private static final Pattern RETRY_HINT = Pattern.compile(
            "retry(?:delay|[ _-]?after| in)?[\"':= ]+(\\d+(?:\\.\\d+)?)\\s*s", Pattern.CASE_INSENSITIVE);

    private ErrorClassifier() {
    }

    public static Kind classify(Throwable t) {
        String msg = describe(t);
        for (Throwable c = t; c != null; c = c.getCause() == c ? null : c.getCause()) {
            if (c instanceof EmbeddingDimensionException) {
                return Kind.DIMENSION;
            }
        }
        if (contains(msg, "api key not valid", "api_key_invalid", "permission_denied", "unauthenticated",
                "invalid api key", "invalid_api_key") || HTTP_AUTH.matcher(msg).find()) {
            return Kind.AUTH;
        }
        if (HTTP_429.matcher(msg).find() || contains(msg, "resource_exhausted", "resource exhausted", "rate limit",
                "quota", "too many requests")) {
            return contains(msg, "perday", "per day", "daily", "per_day") ? Kind.QUOTA_EXHAUSTED : Kind.RATE_LIMITED;
        }
        if (HTTP_5XX.matcher(msg).find() || contains(msg, "timeout", "timed out", "unavailable", "connection reset",
                "connection refused", "unknownhost", "sockettimeout", "temporarily")) {
            return Kind.TRANSIENT;
        }
        return Kind.OTHER;
    }

    /** Provider "retry in 31s" hint in milliseconds, or -1 when absent. */
    public static long retryHintMillis(Throwable t) {
        Matcher m = RETRY_HINT.matcher(describe(t));
        return m.find() ? (long) (Double.parseDouble(m.group(1)) * 1000) : -1;
    }

    /** Message safe to store / return: secrets masked, length limited. */
    public static String safeMessage(Throwable t) {
        String m = t == null ? "" : String.valueOf(t.getMessage());
        m = m.replaceAll("(?i)(key|token|authorization|password)([=:\"' ]+)[A-Za-z0-9_\\-.]{8,}", "$1$2***");
        m = m.replaceAll("\\s+", " ").trim();
        String name = t == null ? "" : t.getClass().getSimpleName() + ": ";
        String out = name + m;
        return out.length() > 300 ? out.substring(0, 300) + "..." : out;
    }

    private static String describe(Throwable t) {
        StringBuilder sb = new StringBuilder();
        int depth = 0;
        for (Throwable c = t; c != null && depth++ < 8; c = c.getCause() == c ? null : c.getCause()) {
            sb.append(c.getClass().getSimpleName()).append(' ').append(c.getMessage()).append(' ');
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    private static boolean contains(String text, String... needles) {
        for (String n : needles) {
            if (text.contains(n)) {
                return true;
            }
        }
        return false;
    }
}
