package com.tanti.movie_recommendation_system.indexing;

import java.util.LinkedHashMap;
import java.util.Map;

/** Field text exactly as read from the PDF (multi-line values already joined with single spaces). */
public record RawMovieRecord(int number, Map<String, String> fields) {
    public RawMovieRecord(int number) {
        this(number, new LinkedHashMap<>());
    }
}
