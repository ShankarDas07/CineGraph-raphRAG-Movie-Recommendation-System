package com.tanti.movie_recommendation_system.indexing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

public final class Fingerprints {

    private Fingerprints() {
    }

    public static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    public static String sha256(String text) {
        return sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    /** Fingerprint of one normalised movie (independent of record position). */
    public static String content(ParsedMovie m) {
        return sha256(String.join("\u001f", m.title(), String.valueOf(m.year()), m.director(),
                String.join("|", m.actors()), String.join("|", m.genres()),
                String.join("|", m.themes()), String.join("|", m.awards())));
    }

    /** Fingerprint of the ordered, normalised movie list: same data in a re-exported PDF gives the same value. */
    public static String dataset(List<ParsedMovie> movies) {
        StringBuilder sb = new StringBuilder();
        for (ParsedMovie m : movies) {
            sb.append(content(m)).append('\n');
        }
        return sha256(sb.toString());
    }
}
