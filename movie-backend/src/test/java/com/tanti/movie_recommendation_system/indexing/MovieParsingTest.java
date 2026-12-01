package com.tanti.movie_recommendation_system.indexing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import com.tanti.movie_recommendation_system.dto.pdf.MovieRecordDto;
import com.tanti.movie_recommendation_system.indexing.MovieValidator.ValidationResult;
import org.junit.jupiter.api.Test;

class MovieParsingTest {

    private final MovieValidator validator = new MovieValidator(TestData.props(10));

    private ValidationResult run(String text) {
        return validator.validate(MovieRecordParser.parse(text));
    }

    private static boolean hasMessage(ValidationResult r, String part) {
        return r.report().issues().stream().anyMatch(i -> i.message().contains(part));
    }

    private static final String CHARLIE = """
            Movie Title: 777 Charlie
            Release Year: 2022
            Director: Kiranraj K
            Actors: Raj B. Shetty, Rakshit Shetty, Sangeetha Sringeri, Bobby Simha
            Genres: Drama, Adventure, Comedy
            Themes: Friendship, Love, Healing, Companionship
            Awards: None

            ----------------------------------------

            Movie Title: Interstellar
            Release Year: 2014
            Director: Christopher Nolan
            Actors: Matthew McConaughey, Anne Hathaway
            Genres: Science Fiction, Adventure
            Themes: Space Exploration, Time, Survival
            Awards: Oscar (Best Visual Effects)

            ----------------------------------------
            """;

    @Test
    void parsesTheDocumentedFormatAndProducesTheRequiredJson() {
        ValidationResult r = run(CHARLIE);
        assertTrue(r.ok());
        assertEquals(2, r.movies().size());
        MovieRecordDto dto = MovieJsonMapper.toRecord(r.movies().get(0));
        assertEquals("movie-777-charlie", dto.id());
        assertEquals("", dto.metadata().awards());
        assertEquals(2022, dto.metadata().year());
        assertEquals("Raj B. Shetty, Rakshit Shetty, Sangeetha Sringeri, Bobby Simha", dto.metadata().actors());
        assertEquals("Title: 777 Charlie\nRelease Year: 2022\nDirector: Kiranraj K\n"
                + "Actors: Raj B. Shetty, Rakshit Shetty, Sangeetha Sringeri, Bobby Simha\n"
                + "Genres: Drama, Adventure, Comedy\nThemes: Friendship, Love, Healing, Companionship\nAwards: None",
                dto.metadata().text());
        assertEquals("movie-interstellar", MovieJsonMapper.toRecord(r.movies().get(1)).id());
    }

    @Test
    void parsingIsDeterministicAndKeepsOrder() {
        assertEquals(run(CHARLIE).movies(), run(CHARLIE).movies());
        assertEquals(List.of("777 Charlie", "Interstellar"), run(CHARLIE).movies().stream().map(ParsedMovie::title).toList());
    }

    @Test
    void acceptsLabelVariantsCaseSpacingAndWindowsLineEndings() {
        String t = "  TITLE :   Heat  \r\n year:1995\r\nDIRECTOR : Michael Mann\r\nactors: Al Pacino ,  Robert De Niro\r\n"
                + "GENRES: Crime\r\nThemes:\r\nAwards: N/A\r\n----\r\n";
        ValidationResult r = run(t);
        assertTrue(r.ok(), r.report().summary());
        ParsedMovie m = r.movies().get(0);
        assertEquals("Heat", m.title());
        assertEquals(1995, m.year());
        assertEquals(List.of("Al Pacino", "Robert De Niro"), m.actors());
        assertEquals(List.of(), m.themes());
        assertEquals(List.of(), m.awards());
    }

    @Test
    void multilineFieldValuesAreJoined() {
        String t = "Movie Title: Big Cast\nRelease Year: 2010\nDirector: Someone\nActors: Anna One, Ben Two,\n   Carl Three,\nDana Four\n"
                + "Genres: Drama\nThemes: A,\nB\nAwards: None\n-----\n";
        ValidationResult r = run(t);
        assertTrue(r.ok(), r.report().summary());
        assertEquals(List.of("Anna One", "Ben Two", "Carl Three", "Dana Four"), r.movies().get(0).actors());
        assertEquals(List.of("A", "B"), r.movies().get(0).themes());
    }

    @Test
    void missingSeparatorsDoNotMergeTwoMovies() {
        String t = TestData.movie("First", 2001).replace("----------------------------------------", "")
                + TestData.movie("Second", 2002).replace("----------------------------------------", "");
        ValidationResult r = run(t);
        assertTrue(r.ok(), r.report().summary());
        assertEquals(List.of("First", "Second"), r.movies().stream().map(ParsedMovie::title).toList());
    }

    @Test
    void awardCategoriesWithCommasStayInOneAward() {
        String t = TestData.movie("Awarded", 2015).replace("Awards: None",
                "Awards: Oscar (Best Actor, Best Director), BAFTA (Best Film), Oscar (Best Actor, Best Director)");
        ParsedMovie m = run(t).movies().get(0);
        assertEquals(List.of("Oscar (Best Actor, Best Director)", "BAFTA (Best Film)"), m.awards());
    }

    @Test
    void duplicateActorsAndGenresAreRemovedKeepingOrder() {
        String t = TestData.movie("Dupes", 2015).replace("Actors: Actor A, Actor B", "Actors: Zed, Amy, zed, Amy , Bob")
                .replace("Genres: Drama, Adventure", "Genres: Drama, drama, Action");
        ParsedMovie m = run(t).movies().get(0);
        assertEquals(List.of("Zed", "Amy", "Bob"), m.actors());
        assertEquals(List.of("Drama", "Action"), m.genres());
    }

    @Test
    void unicodeTitlesAndNamesArePreserved() {
        String t = TestData.movie("\u30d1\u30e9\u30b5\u30a4\u30c8 \u534a\u5730\u4e0b\u306e\u5bb6\u65cf", 2019)
                .replace("Actor A, Actor B", "Song Kang-ho, Chlo\u00e9 Zhao, Jos\u00e9 \u00c1lvarez");
        ValidationResult r = run(t);
        assertTrue(r.ok(), r.report().summary());
        assertEquals("\u30d1\u30e9\u30b5\u30a4\u30c8 \u534a\u5730\u4e0b\u306e\u5bb6\u65cf", r.movies().get(0).title());
        assertEquals(List.of("Song Kang-ho", "Chlo\u00e9 Zhao", "Jos\u00e9 \u00c1lvarez"), r.movies().get(0).actors());
        assertTrue(MovieIdentity.exportId(r.movies().get(0).title()).startsWith("movie-"));
    }

    @Test
    void movieSpanningPageBreaksIsStillOneRecord() {
        String t = "Movie Title: Split Across Pages\nRelease Year: 2012\nDirector: Page Turner\n\f Page 2 of 3\nActors: A One, B Two\n"
                + "Genres: Drama\n\f2 / 3\nThemes: Time\nAwards: None\n-----\n";
        ValidationResult r = run(t);
        assertTrue(r.ok(), r.report().summary());
        assertEquals(1, r.movies().size());
        assertEquals(List.of("Time"), r.movies().get(0).themes());
    }

    @Test
    void missingTitleIsReported() {
        ValidationResult r = run("Release Year: 2000\nDirector: D\nActors: A\nGenres: G\n-----\n");
        assertFalse(r.ok());
        assertTrue(hasMessage(r, "Movie 1 is missing its title"));
    }

    @Test
    void missingAndInvalidYearsAreReportedPerRecord() {
        String t = TestData.movies(3).replace("Release Year: 2002\n", "").replace("Release Year: 2003", "Release Year: 20x3");
        ValidationResult r = run(t);
        assertFalse(r.ok());
        assertTrue(hasMessage(r, "Movie 2 is missing its release year"));
        assertTrue(hasMessage(r, "Movie 3 contains an invalid release year"));
        assertEquals(1, r.report().totalValid());
        assertEquals(2, r.report().totalInvalid());
        assertEquals(3, r.report().totalDetected());
    }

    @Test
    void yearOutsideTheConfiguredRangeIsRejectedNotReplacedByZero() {
        assertFalse(run(TestData.movie("Too Old", 1700)).ok());
        assertFalse(run(TestData.movie("Far Future", 2999)).ok());
    }

    @Test
    void missingDirectorActorsAndGenresAreErrorsThemesAndAwardsAreOptional() {
        assertTrue(hasMessage(run(TestData.movie("X", 2000).replace("Director: Director X\n", "")), "missing its director"));
        assertTrue(hasMessage(run(TestData.movie("X", 2000).replace("Actors: Actor A, Actor B\n", "")), "missing the Actors field"));
        assertTrue(hasMessage(run(TestData.movie("X", 2000).replace("Genres: Drama, Adventure", "Genres: None")), "lists no genres"));
        assertTrue(run(TestData.movie("X", 2000).replace("Themes: Hope, Courage\n", "").replace("Awards: None\n", "")).ok());
    }

    @Test
    void placeholderTitlesAreRejected() {
        assertTrue(hasMessage(run(TestData.movie("Untitled", 2000)), "placeholder title"));
    }

    @Test
    void repeatedFieldLabelsAreReported() {
        ValidationResult r = run(TestData.movie("Rep", 2000).replace("Genres:", "Director: Another\nGenres:"));
        assertFalse(r.ok());
        assertTrue(hasMessage(r, "repeats the field"));
    }

    @Test
    void duplicateMovieInPdfIsDetected() {
        ValidationResult r = run(TestData.movie("Same", 2001) + TestData.movie("Same", 2001));
        assertFalse(r.ok());
        assertEquals(1, r.report().duplicateRecords());
        assertTrue(hasMessage(r, "Duplicate movie records detected"));
    }

    @Test
    void sameTitleWithDifferentYearIsAnIdentityConflict() {
        ValidationResult r = run(TestData.movie("Remake", 1990) + TestData.movie("Remake", 2020));
        assertFalse(r.ok());
        assertTrue(r.report().issues().stream().anyMatch(i -> "IDENTITY_CONFLICT".equals(i.code())));
    }

    @Test
    void documentsWithoutMovieRecordsOrWithStrayTextAreRejected() {
        assertTrue(hasMessage(run("Just some prose about movies.\nNothing structured."), "No valid movie records"));
        ValidationResult r = run("My Movie Collection\n\n" + TestData.movie("A", 2000));
        assertFalse(r.ok());
        assertTrue(hasMessage(r, "Unsupported layout"));
    }

    @Test
    void exportIdsAreStableAndPineconeIdsStayBackwardCompatible() {
        assertEquals("movie-the-dark-knight", MovieIdentity.exportId("The Dark Knight"));
        assertEquals("the-dark-knight", MovieIdentity.pineconeId("The Dark Knight"));   // unchanged legacy id
        assertEquals("movie-777-charlie", MovieIdentity.exportId("777 Charlie"));
        assertEquals("movie-wall-e", MovieIdentity.exportId("WALL\u00b7E"));
        assertNotEquals(MovieIdentity.pineconeId("\u30d1\u30e9\u30b5\u30a4\u30c8"), MovieIdentity.pineconeId("\u8a95\u751f"));
    }

    @Test
    void fingerprintsIgnoreFilenameButNotContent() {
        List<ParsedMovie> a = run(TestData.movies(3)).movies();
        List<ParsedMovie> b = run(TestData.movies(3)).movies();
        List<ParsedMovie> c = run(TestData.movies(4)).movies();
        assertEquals(Fingerprints.dataset(a), Fingerprints.dataset(b));
        assertNotEquals(Fingerprints.dataset(a), Fingerprints.dataset(c));
        assertEquals(64, Fingerprints.sha256(TestData.pdf("x")).length());
    }
}
