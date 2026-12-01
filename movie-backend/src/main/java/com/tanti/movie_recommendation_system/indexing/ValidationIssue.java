package com.tanti.movie_recommendation_system.indexing;

/** recordNumber is 1-based in PDF order; 0 means the issue belongs to the whole document. */
public record ValidationIssue(int recordNumber, String field, String code, String message) {
}
