package com.tanti.movie_recommendation_system.indexing;

import java.util.Locale;

/**
 * Single source of truth for movie ids.
 * pineconeId  = the id the existing pipeline already uses (slug of the title, no prefix) -> no duplicate vectors.
 * exportId    = "movie-" + slug, used only in the exported JSON.
 */
public final class MovieIdentity {

    private MovieIdentity() {
    }

    /** "The Dark Knight" -> "the-dark-knight"; empty when the title has no ASCII letters/digits. */
    public static String slugOrEmpty(String title) {
        return title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
    }

    /** Same behaviour as the original VectorStoreService.slug (including the hash fallback). */
    public static String pineconeId(String title) {
        String s = slugOrEmpty(title);
        return s.isEmpty() ? "movie-" + Math.abs(title.hashCode()) : s;
    }

    public static String exportId(String title) {
        String s = slugOrEmpty(title);
        return s.isEmpty() ? "movie-" + Math.abs(title.hashCode()) : "movie-" + s;
    }

    /** Case/whitespace-insensitive title key. */
    public static String titleKey(String title) {
        return TextNorm.clean(title).toLowerCase(Locale.ROOT);
    }

    /** Title + release year. */
    public static String identityKey(String title, int year) {
        return titleKey(title) + "|" + year;
    }
}
