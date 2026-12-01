package com.tanti.movie_recommendation_system.dto.pdf;

/** "metadata" block of the exported movie JSON. Property order matches the required format. */
public record MovieMetadataDto(String actors, String awards, String director, String genres, String text,
                               String themes, String title, int year) {
}
