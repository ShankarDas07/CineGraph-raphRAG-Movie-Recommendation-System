package com.tanti.movie_recommendation_system.indexing;

import java.util.List;

/** One fully validated and normalised movie record, in original PDF order (recordNumber is 1-based). */
public record ParsedMovie(int recordNumber, String title, int year, String director,
                          List<String> actors, List<String> genres, List<String> themes, List<String> awards) {
}
