package com.tanti.movie_recommendation_system.indexing;

import java.nio.charset.StandardCharsets;

import com.tanti.movie_recommendation_system.config.IndexingProperties;

final class TestData {

    private TestData() {
    }

    static IndexingProperties props(int maxPerUpload) {
        return new IndexingProperties(maxPerUpload, 10_485_760L, 200, 5000, 1888, 5, 300, 2000, 3072, 3, 0, 0,
                120_000, 900, true, "", true, new IndexingProperties.Quota(0, 0, 0));
    }

    static IndexingProperties propsWithQuota(long dailyRequests) {
        return new IndexingProperties(10, 10_485_760L, 200, 5000, 1888, 5, 300, 2000, 3072, 3, 0, 0,
                120_000, 900, true, "", true, new IndexingProperties.Quota(dailyRequests, 0, 0));
    }

    static String movie(String title, int year) {
        return "Movie Title: " + title + "\nRelease Year: " + year + "\nDirector: Director " + title
                + "\nActors: Actor A, Actor B\nGenres: Drama, Adventure\nThemes: Hope, Courage\nAwards: None\n\n"
                + "----------------------------------------\n\n";
    }

    /** "Test Movie 1" ... "Test Movie n" with years 2000+i. */
    static String movies(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= n; i++) {
            sb.append(movie("Test Movie " + i, 2000 + i));
        }
        return sb.toString();
    }

    /** Stand-in for a PDF in tests that replace PDFBox with a fake text extractor. */
    static byte[] pdf(String text) {
        return ("%PDF-1.7\n" + text).getBytes(StandardCharsets.UTF_8);
    }

    static final TextExtractor FAKE_EXTRACTOR = bytes -> {
        String all = new String(bytes, StandardCharsets.UTF_8);
        return new TextExtractor.ExtractedText(all.substring(all.indexOf('\n') + 1), 1);
    };
}
