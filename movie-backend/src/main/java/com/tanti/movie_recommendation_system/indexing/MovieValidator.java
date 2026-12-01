package com.tanti.movie_recommendation_system.indexing;

import static com.tanti.movie_recommendation_system.indexing.MovieRecordParser.ACTORS;
import static com.tanti.movie_recommendation_system.indexing.MovieRecordParser.AWARDS;
import static com.tanti.movie_recommendation_system.indexing.MovieRecordParser.DIRECTOR;
import static com.tanti.movie_recommendation_system.indexing.MovieRecordParser.GENRES;
import static com.tanti.movie_recommendation_system.indexing.MovieRecordParser.THEMES;
import static com.tanti.movie_recommendation_system.indexing.MovieRecordParser.TITLE;
import static com.tanti.movie_recommendation_system.indexing.MovieRecordParser.YEAR;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.tanti.movie_recommendation_system.config.IndexingProperties;
import org.springframework.stereotype.Service;

/** Validates every record independently, normalises it and checks duplicates / identity conflicts. */
@Service
public class MovieValidator {

    public record ValidationResult(List<ParsedMovie> movies, ValidationReport report) {
        public boolean ok() {
            return report.isValid();
        }
    }

    private static final Set<String> PLACEHOLDER_TITLES = Set.of("unknown", "untitled", "title", "movie title",
            "tbd", "n/a", "na", "none", "null", "-", "?", "movie", "xxx", "test");
    private static final Pattern YEAR_PATTERN = Pattern.compile("^\\d{4}$");

    private final IndexingProperties props;

    public MovieValidator(IndexingProperties props) {
        this.props = props;
    }

    public ValidationResult validate(MovieRecordParser.ParseOutput parsed) {
        List<ValidationIssue> issues = new ArrayList<>(parsed.issues());
        List<RawMovieRecord> raws = parsed.records();
        Map<Integer, ParsedMovie> built = new HashMap<>();
        Set<Integer> invalid = new HashSet<>();
        for (ValidationIssue i : issues) {
            if (i.recordNumber() > 0) {
                invalid.add(i.recordNumber());
            }
        }
        if (raws.isEmpty()) {
            issues.add(new ValidationIssue(0, null, "NO_RECORDS", "No valid movie records were found"));
        } else if (raws.size() > props.maxMoviesPerPdf()) {
            issues.add(new ValidationIssue(0, null, "TOO_MANY_RECORDS", "The PDF contains " + raws.size()
                    + " movie records; the maximum supported per PDF is " + props.maxMoviesPerPdf()));
        }

        for (RawMovieRecord r : raws) {
            int before = issues.size();
            ParsedMovie m = validateOne(r, issues);
            if (issues.size() > before) {
                invalid.add(r.number());
            } else {
                built.put(r.number(), m);
            }
        }

        int duplicates = detectDuplicates(raws, built, issues, invalid);

        List<ParsedMovie> movies = new ArrayList<>();
        for (RawMovieRecord r : raws) {
            if (!invalid.contains(r.number()) && built.containsKey(r.number())) {
                movies.add(built.get(r.number()));
            }
        }
        int total = raws.size();
        ValidationReport report = new ValidationReport(total, total - invalid.size(), invalid.size(), duplicates,
                List.copyOf(issues));
        return new ValidationResult(movies, report);
    }

    private ParsedMovie validateOne(RawMovieRecord r, List<ValidationIssue> issues) {
        int n = r.number();
        Map<String, String> f = r.fields();

        String title = TextNorm.clean(f.get(TITLE));
        if (!f.containsKey(TITLE) || title.isEmpty()) {
            issues.add(new ValidationIssue(n, TITLE, "MISSING_FIELD", "Movie " + n + " is missing its title"));
        } else if (PLACEHOLDER_TITLES.contains(title.toLowerCase(Locale.ROOT))) {
            issues.add(new ValidationIssue(n, TITLE, "PLACEHOLDER", "Movie " + n + " has a placeholder title ('" + title + "')"));
        } else if (title.length() > props.maxTitleLength()) {
            issues.add(new ValidationIssue(n, TITLE, "TOO_LONG", "Movie " + n + " has a title longer than " + props.maxTitleLength() + " characters"));
        }

        int year = 0;
        String yearText = TextNorm.clean(f.get(YEAR));
        if (!f.containsKey(YEAR) || yearText.isEmpty()) {
            issues.add(new ValidationIssue(n, YEAR, "MISSING_FIELD", "Movie " + n + " is missing its release year"));
        } else if (!YEAR_PATTERN.matcher(yearText).matches()) {
            issues.add(new ValidationIssue(n, YEAR, "INVALID_YEAR", "Movie " + n + " contains an invalid release year ('" + abbreviate(yearText) + "')"));
        } else {
            year = Integer.parseInt(yearText);
            if (year < props.minYear() || year > props.maxYear()) {
                issues.add(new ValidationIssue(n, YEAR, "INVALID_YEAR", "Movie " + n + " contains an invalid release year (" + year
                        + "; allowed " + props.minYear() + "-" + props.maxYear() + ")"));
            }
        }

        String director = TextNorm.clean(f.get(DIRECTOR));
        if (!f.containsKey(DIRECTOR) || TextNorm.isEmptyValue(director)) {
            issues.add(new ValidationIssue(n, DIRECTOR, "MISSING_FIELD", "Movie " + n + " is missing its director"));
        }

        List<String> actors = TextNorm.splitList(f.get(ACTORS));
        if (!f.containsKey(ACTORS)) {
            issues.add(new ValidationIssue(n, ACTORS, "MISSING_FIELD", "Movie " + n + " is missing the Actors field"));
        } else if (actors.isEmpty()) {
            issues.add(new ValidationIssue(n, ACTORS, "EMPTY_FIELD", "Movie " + n + " lists no actors"));
        }

        List<String> genres = TextNorm.splitList(f.get(GENRES));
        if (!f.containsKey(GENRES)) {
            issues.add(new ValidationIssue(n, GENRES, "MISSING_FIELD", "Movie " + n + " is missing the Genres field"));
        } else if (genres.isEmpty()) {
            issues.add(new ValidationIssue(n, GENRES, "EMPTY_FIELD", "Movie " + n + " lists no genres"));
        }

        List<String> themes = TextNorm.splitList(f.get(THEMES));   // optional
        List<String> awards = TextNorm.splitList(f.get(AWARDS));   // optional

        for (Map.Entry<String, String> e : f.entrySet()) {
            String v = e.getValue();
            if (v.length() > props.maxFieldLength()) {
                issues.add(new ValidationIssue(n, e.getKey(), "TOO_LONG", "Movie " + n + " has an excessively long '" + e.getKey() + "' value"));
            }
            if (TextNorm.hasControlChars(v)) {
                issues.add(new ValidationIssue(n, e.getKey(), "INVALID_CHARACTERS", "Movie " + n + " has invalid characters in '" + e.getKey() + "'"));
            }
        }
        return new ParsedMovie(n, title, year, director, actors, genres, themes, awards);
    }

    private int detectDuplicates(List<RawMovieRecord> raws, Map<Integer, ParsedMovie> built,
                                 List<ValidationIssue> issues, Set<Integer> invalid) {
        Map<String, Integer> byIdentity = new HashMap<>();
        Map<String, Integer> byTitle = new HashMap<>();
        Map<String, Integer> byId = new HashMap<>();
        int duplicates = 0;
        for (RawMovieRecord r : raws) {
            ParsedMovie m = built.get(r.number());
            if (m == null) {
                continue;
            }
            Integer first = byIdentity.putIfAbsent(MovieIdentity.identityKey(m.title(), m.year()), r.number());
            if (first != null) {
                duplicates++;
                invalid.add(r.number());
                issues.add(new ValidationIssue(r.number(), TITLE, "DUPLICATE_RECORD",
                        "Duplicate movie records detected: Movie " + r.number() + " repeats Movie " + first
                                + " ('" + m.title() + "', " + m.year() + ")"));
                continue;
            }
            Integer sameTitle = byTitle.putIfAbsent(MovieIdentity.titleKey(m.title()), r.number());
            if (sameTitle != null) {
                invalid.add(r.number());
                issues.add(new ValidationIssue(r.number(), YEAR, "IDENTITY_CONFLICT",
                        "Movie " + r.number() + " has the same title as Movie " + sameTitle + " but a different release year; "
                                + "the graph stores one movie per title, so this cannot be indexed safely"));
                continue;
            }
            Integer sameId = byId.putIfAbsent(MovieIdentity.pineconeId(m.title()), r.number());
            if (sameId != null) {
                invalid.add(r.number());
                issues.add(new ValidationIssue(r.number(), TITLE, "ID_COLLISION",
                        "Movie " + r.number() + " ('" + m.title() + "') maps to the same vector id as Movie " + sameId));
            }
        }
        return duplicates;
    }

    private static String abbreviate(String s) {
        return s.length() > 20 ? s.substring(0, 20) + "..." : s;
    }
}
