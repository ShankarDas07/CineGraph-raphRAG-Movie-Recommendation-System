package com.tanti.movie_recommendation_system.dto.pdf;

/** One exported movie: {"id": "...", "metadata": {...}}. Contains no vectors and no credentials. */
public record MovieRecordDto(String id, MovieMetadataDto metadata) {
}
