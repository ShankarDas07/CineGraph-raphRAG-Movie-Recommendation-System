package com.tanti.movie_recommendation_system.indexing;

import java.util.List;

import com.tanti.movie_recommendation_system.dto.pdf.MovieMetadataDto;
import com.tanti.movie_recommendation_system.dto.pdf.MovieRecordDto;
import com.tanti.movie_recommendation_system.entity.ExtractedMovie;

/** Adapter: validated movie -> required export JSON DTO, and -> the existing internal ExtractedMovie. */
public final class MovieJsonMapper {

    private MovieJsonMapper() {
    }

    public static MovieRecordDto toRecord(ParsedMovie m) {
        String actors = String.join(", ", m.actors());
        String genres = String.join(", ", m.genres());
        String themes = String.join(", ", m.themes());
        String awards = String.join(", ", m.awards());
        String text = "Title: " + m.title()
                + "\nRelease Year: " + m.year()
                + "\nDirector: " + m.director()
                + "\nActors: " + actors
                + "\nGenres: " + genres
                + "\nThemes: " + (themes.isEmpty() ? "None" : themes)
                + "\nAwards: " + (awards.isEmpty() ? "None" : awards);
        return new MovieRecordDto(MovieIdentity.exportId(m.title()),
                new MovieMetadataDto(actors, awards, m.director(), genres, text, themes, m.title(), m.year()));
    }

    public static List<MovieRecordDto> toRecords(List<ParsedMovie> movies) {
        return movies.stream().map(MovieJsonMapper::toRecord).toList();
    }

    public static ExtractedMovie toExtracted(ParsedMovie m) {
        return new ExtractedMovie(new ExtractedMovie.MovieInfo(m.title(), m.year()),
                new ExtractedMovie.DirectorInfo(m.director()), m.actors(), m.genres(), m.themes(), m.awards());
    }
}
