package com.tanti.movie_recommendation_system.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import com.tanti.movie_recommendation_system.config.IndexingProperties;
import com.tanti.movie_recommendation_system.dto.response.IndexStatusResponse;
import com.tanti.movie_recommendation_system.entity.ExtractedMovie;
import com.tanti.movie_recommendation_system.exception.BadRequestException;
import com.tanti.movie_recommendation_system.exception.ConflictException;
import com.tanti.movie_recommendation_system.exception.PdfValidationException;
import com.tanti.movie_recommendation_system.indexing.CheckpointStore;
import com.tanti.movie_recommendation_system.indexing.EmbeddingDimensionException;
import com.tanti.movie_recommendation_system.indexing.InMemoryCheckpointStore;
import com.tanti.movie_recommendation_system.indexing.MovieValidator;
import org.junit.jupiter.api.Test;

/** Drives the real orchestrator with fake Neo4j/Pinecone/Gemini so no external service or quota is touched. */
class PdfIndexingServiceTest {

    // ---- helpers (same package as the indexing test data would be nicer, so they are repeated here) ----

    static String movie(String title, int year) {
        return "Movie Title: " + title + "\nRelease Year: " + year + "\nDirector: Director " + title
                + "\nActors: Actor A, Actor B\nGenres: Drama, Adventure\nThemes: Hope, Courage\nAwards: None\n\n"
                + "----------------------------------------\n\n";
    }

    static String movies(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= n; i++) {
            sb.append(movie("Test Movie " + i, 2000 + i));
        }
        return sb.toString();
    }

    static byte[] pdf(String text) {
        return ("%PDF-1.7\n" + text).getBytes(StandardCharsets.UTF_8);
    }

    static IndexingProperties props(int max, long quotaRequests) {
        return new IndexingProperties(max, 10_485_760L, 200, 5000, 1888, 5, 300, 2000, 3072, 3, 0, 0,
                120_000, 900, true, "", true, new IndexingProperties.Quota(quotaRequests, 0, 0));
    }

    /** Fake Pinecone/Gemini: records every call; "failure" decides whether a call throws. */
    static class FakeVectors extends VectorStoreService {
        final List<List<String>> calls = new ArrayList<>();
        Function<List<ExtractedMovie>, RuntimeException> failure = m -> null;
        EmbeddingUsageTracker tracker;

        FakeVectors() {
            super(null);
        }

        @Override
        public int storeAll(List<ExtractedMovie> movies) {
            calls.add(movies.stream().map(ExtractedMovie::title).toList());
            RuntimeException f = failure.apply(movies);
            if (f != null) {
                tracker.recordCall(movies.size(), -1, false);
                throw f;
            }
            tracker.recordCall(movies.size(), 100L * movies.size(), true);   // one embedding request per call
            return movies.size();
        }

        List<String> allTitles() {
            return calls.stream().flatMap(List::stream).toList();
        }
    }

    static class FakeGraph extends GraphBuilderService {
        final List<String> written = new ArrayList<>();

        FakeGraph() {
            super(null);
        }

        @Override
        public List<GraphResult> buildGraphDetailed(List<ExtractedMovie> movies) {
            List<GraphResult> out = new ArrayList<>();
            for (ExtractedMovie m : movies) {
                written.add(m.title());
                out.add(new GraphResult(m.title(), true, null));
            }
            return out;
        }
    }

    static class Env {
        final InMemoryCheckpointStore store;
        final FakeVectors vectors = new FakeVectors();
        final FakeGraph graph = new FakeGraph();
        final PdfIndexingService svc;
        final List<Long> sleeps = new ArrayList<>();
        final List<Runnable> deferred = new ArrayList<>();

        Env(InMemoryCheckpointStore store, int max, long quota, boolean deferExecution) {
            this.store = store;
            this.deferred_ = deferExecution;
            IndexingProperties p = props(max, quota);
            EmbeddingUsageTracker tracker = new EmbeddingUsageTracker(store, p);
            vectors.tracker = tracker;
            svc = new PdfIndexingService(com.tanti.movie_recommendation_system.indexing.TestDataBridge.extractor(),
                    new MovieValidator(p), store, graph, vectors, tracker, p);
            svc.useSleeper(sleeps::add);
            svc.useExecutor(deferExecution ? deferred::add : Runnable::run);
        }

        Env(InMemoryCheckpointStore store, int max) {
            this(store, max, 0, false);
        }

        boolean deferred_;

        /** In production submit() returns the initial RUNNING snapshot; with the synchronous test executor the final state is read back. */
        IndexStatusResponse upload(String name, String text) {
            IndexStatusResponse r = svc.submit(name, "application/pdf", pdf(text));
            return deferred_ ? r : svc.currentStatus();
        }
    }

    // ---- validation: nothing is embedded or written for bad input ----

    @Test
    void invalidInputNeverTouchesGeminiGraphOrCheckpoints() {
        Env e = new Env(new InMemoryCheckpointStore(), 10);
        assertThrows(BadRequestException.class, () -> e.svc.submit("a.pdf", "application/pdf", new byte[0]));
        assertThrows(BadRequestException.class, () -> e.svc.submit("a.txt", "application/pdf", pdf(movies(2))));
        assertThrows(BadRequestException.class, () -> e.svc.submit("a.pdf", "application/pdf", "not a pdf".getBytes()));
        assertThrows(PdfValidationException.class, () -> e.upload("a.pdf", "plain prose, no movie records"));
        assertThrows(PdfValidationException.class,
                () -> e.upload("a.pdf", movies(3).replace("Release Year: 2002\n", "")));
        assertTrue(e.vectors.calls.isEmpty());
        assertTrue(e.graph.written.isEmpty());
        assertTrue(e.store.latestJob().isEmpty());
        assertEquals(0, e.store.usage(java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString()).totalRequests());
    }

    @Test
    void validateOnlyParsesLocallyWithoutAnyExternalCall() {
        Env e = new Env(new InMemoryCheckpointStore(), 10);
        IndexStatusResponse r = e.svc.validateOnly("m.pdf", "application/pdf", pdf(movies(20)));
        assertEquals("VALIDATED", r.status());
        assertEquals(20, r.totalMovies());
        assertTrue(e.vectors.calls.isEmpty());
        assertTrue(e.graph.written.isEmpty());
        assertTrue(e.store.latestJob().isEmpty());
    }

    // ---- the acceptance scenario ----

    @Test
    void twentyMoviePdfIsIndexedTenAtATimeAndThenReportedAsCompleted() {
        InMemoryCheckpointStore store = new InMemoryCheckpointStore();
        Env e = new Env(store, 10);
        String text = movies(20);

        IndexStatusResponse first = e.upload("movies.pdf", text);
        assertEquals("PARTIALLY_COMPLETED", first.status());
        assertEquals("DONE", first.state());
        assertEquals(20, first.totalMovies());
        assertEquals(0, first.previouslyCompleted());
        assertEquals(1, first.batchStart());
        assertEquals(10, first.batchEnd());
        assertEquals(10, first.processedThisUpload());
        assertEquals(10, first.completedMovies());
        assertEquals(10, first.remainingMovies());
        assertEquals(11, first.nextPendingMovie());
        assertEquals(50, first.progressPercentage());
        assertEquals(10, first.graphCompletedMovies());
        assertEquals(10, first.vectorCompletedMovies());
        assertTrue(first.canResume());
        assertEquals(1, e.vectors.calls.size());          // one batched embedding call for 10 movies
        assertEquals(10, e.vectors.allTitles().size());
        assertFalse(e.vectors.allTitles().contains("Test Movie 11"));
        assertEquals(10L, first.apiUsage().embeddingInputs());
        assertEquals(1L, first.apiUsage().embeddingRequests());
        assertTrue(first.message().contains("continue from movie 11"));

        // the batch JSON can be downloaded afterwards
        String json = e.svc.batchJson(first.documentId()).orElseThrow();
        assertTrue(json.contains("movie-test-movie-1") && !json.contains("movie-test-movie-11\""));

        // backend restart: new service instance, same database
        Env restarted = new Env(store, 10);
        IndexStatusResponse persisted = restarted.svc.currentStatus();
        assertEquals("PARTIALLY_COMPLETED", persisted.status());
        assertEquals(10, persisted.completedMovies());

        // different filename, same content
        IndexStatusResponse second = restarted.upload("renamed-copy.pdf", text);
        assertEquals("COMPLETED", second.status());
        assertEquals(10, second.previouslyCompleted());
        assertEquals(11, second.batchStart());
        assertEquals(20, second.batchEnd());
        assertEquals(20, second.completedMovies());
        assertEquals(0, second.remainingMovies());
        assertEquals(100, second.progressPercentage());
        assertFalse(restarted.vectors.allTitles().contains("Test Movie 1"));
        assertEquals(10, restarted.vectors.allTitles().size());
        assertEquals(first.documentId(), second.documentId());

        // third upload: nothing to do, zero embedding calls
        Env again = new Env(store, 10);
        IndexStatusResponse third = again.upload("movies.pdf", text);
        assertEquals("ALREADY_COMPLETED", third.status());
        assertEquals(0, third.processedThisUpload());
        assertEquals(20, third.completedMovies());
        assertTrue(again.vectors.calls.isEmpty());
        assertTrue(again.graph.written.isEmpty());
        assertEquals("All movies in this PDF have already been indexed. No additional embedding API requests were made.", third.message());
    }

    @Test
    void twentyFiveMoviesAreIndexedInBatchesOfTenTenAndFive() {
        InMemoryCheckpointStore store = new InMemoryCheckpointStore();
        String text = movies(25);
        List<IndexStatusResponse> rs = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            rs.add(new Env(store, 10).upload("m.pdf", text));
        }
        assertEquals(List.of(10, 10, 5, 0), rs.stream().map(IndexStatusResponse::processedThisUpload).toList());
        assertEquals(List.of("PARTIALLY_COMPLETED", "PARTIALLY_COMPLETED", "COMPLETED", "ALREADY_COMPLETED"),
                rs.stream().map(IndexStatusResponse::status).toList());
        assertEquals(21, rs.get(1).nextPendingMovie());
    }

    @Test
    void smallPdfsAreProcessedInOneUpload() {
        assertEquals(5, new Env(new InMemoryCheckpointStore(), 10).upload("m.pdf", movies(5)).processedThisUpload());
        IndexStatusResponse ten = new Env(new InMemoryCheckpointStore(), 10).upload("m.pdf", movies(10));
        assertEquals(10, ten.processedThisUpload());
        assertEquals("COMPLETED", ten.status());
    }

    @Test
    void sameDataWithDifferentPdfBytesIsRecognisedButDifferentDataIsNot() {
        InMemoryCheckpointStore store = new InMemoryCheckpointStore();
        IndexStatusResponse a = new Env(store, 10).upload("a.pdf", movies(20));
        IndexStatusResponse b = new Env(store, 10).upload("b.pdf", movies(20) + "\n\n");   // different bytes, same records
        assertNotEquals(a.pdfFingerprint(), b.pdfFingerprint());
        assertEquals(a.documentId(), b.documentId());
        assertEquals(10, b.previouslyCompleted());
        IndexStatusResponse other = new Env(store, 10).upload("a.pdf", movies(12));   // same filename, different data
        assertNotEquals(a.documentId(), other.documentId());
    }

    @Test
    void batchLimitComesFromConfiguration() {
        IndexStatusResponse r = new Env(new InMemoryCheckpointStore(), 4).upload("m.pdf", movies(9));
        assertEquals(4, r.processedThisUpload());
        assertEquals(4, r.batchLimit());
    }

    // ---- partial failures and resume ----

    @Test
    void graphDoneVectorFailedRecordIsResumedWithoutRepeatingCompletedWork() {
        InMemoryCheckpointStore store = new InMemoryCheckpointStore();
        Env e = new Env(store, 10);
        // batch call fails for the whole batch, then only "Test Movie 7" keeps failing when sent alone
        e.vectors.failure = m -> m.stream().anyMatch(x -> x.title().equals("Test Movie 7")) ? new IllegalStateException("boom") : null;
        IndexStatusResponse r1 = e.upload("m.pdf", movies(20));
        assertEquals("PARTIALLY_COMPLETED", r1.status());
        assertEquals(9, r1.completedMovies());
        assertEquals(10, r1.graphCompletedMovies());
        assertEquals(1, r1.failedMovies());
        assertEquals(7, r1.nextPendingMovie());
        var rec7 = store.records(r1.documentId()).get(6);
        assertEquals(CheckpointStore.DONE, rec7.graphStatus());
        assertEquals(CheckpointStore.FAILED, rec7.vectorStatus());
        assertNotNull(rec7.lastError());

        Env e2 = new Env(store, 10);   // restart
        IndexStatusResponse r2 = e2.upload("m.pdf", movies(20));
        assertTrue(e2.vectors.calls.get(0).contains("Test Movie 7"));
        assertFalse(e2.graph.written.contains("Test Movie 7"), "graph write must not be repeated");
        for (int i = 1; i <= 6; i++) {
            assertFalse(e2.vectors.allTitles().contains("Test Movie " + i), "no new embedding for movie " + i);
            assertFalse(e2.graph.written.contains("Test Movie " + i));
        }
        assertEquals(19, r2.completedMovies());
        assertEquals(1, r2.remainingMovies());   // movie 20 is the last one left
    }

    @Test
    void dailyQuotaExhaustionPausesSafelyAndResumes() {
        InMemoryCheckpointStore store = new InMemoryCheckpointStore();
        Env e = new Env(store, 10);
        e.vectors.failure = m -> new RuntimeException("429 RESOURCE_EXHAUSTED Quota exceeded ... PerDayPerProjectPerModel");
        IndexStatusResponse r = e.upload("m.pdf", movies(20));
        assertEquals("PAUSED_QUOTA_LIMIT", r.status());
        assertEquals(1, e.vectors.calls.size());   // not retried: a daily quota will not recover in seconds
        assertTrue(e.sleeps.isEmpty());
        assertEquals(0, r.completedMovies());
        assertEquals(10, r.graphCompletedMovies());
        assertTrue(r.canResume());
        assertTrue(r.message().contains("Upload the same PDF again"));

        Env e2 = new Env(store, 10);
        IndexStatusResponse r2 = e2.upload("m.pdf", movies(20));
        assertTrue(e2.graph.written.isEmpty(), "graph already written for 1-10; nothing new selected");
        assertEquals(10, r2.completedMovies());
        assertEquals("PARTIALLY_COMPLETED", r2.status());
    }

    @Test
    void perMinuteRateLimitIsRetriedWithBackoffThenSucceeds() {
        Env e = new Env(new InMemoryCheckpointStore(), 10);
        int[] n = {0};
        e.vectors.failure = m -> n[0]++ < 2 ? new RuntimeException("429 Too Many Requests, retry in 2s") : null;
        IndexStatusResponse r = e.upload("m.pdf", movies(10));
        assertEquals("COMPLETED", r.status());
        assertEquals(3, e.vectors.calls.size());
        assertEquals(2, e.sleeps.size());
        assertEquals(2L, r.apiUsage().retryAttempts());
        assertEquals(2L, r.apiUsage().failedRequests());
    }

    @Test
    void invalidEmbeddingDimensionIsNeverStored() {
        Env e = new Env(new InMemoryCheckpointStore(), 10);
        e.vectors.failure = m -> new EmbeddingDimensionException(3072, 768);
        IndexStatusResponse r = e.upload("m.pdf", movies(3));
        assertEquals("FAILED", r.status());
        assertEquals(0, r.vectorCompletedMovies());
        assertEquals(3, r.failedMovies());
    }

    @Test
    void authErrorsAreNotRetried() {
        Env e = new Env(new InMemoryCheckpointStore(), 10);
        e.vectors.failure = m -> new RuntimeException("API key not valid. Please pass a valid API key.");
        IndexStatusResponse r = e.upload("m.pdf", movies(3));
        assertEquals("FAILED", r.status());
        assertEquals(1, e.vectors.calls.size());
        assertTrue(e.sleeps.isEmpty());
    }

    // ---- concurrency ----

    @Test
    void secondUploadWhileABatchIsRunningIsRejectedAndCannotDuplicateWork() {
        InMemoryCheckpointStore store = new InMemoryCheckpointStore();
        Env e = new Env(store, 10, 0, true);   // execution is deferred: the batch stays RUNNING
        IndexStatusResponse started = e.upload("m.pdf", movies(20));
        assertEquals("RUNNING", started.state());
        assertEquals(1, e.deferred.size());
        assertThrows(ConflictException.class, () -> e.upload("m.pdf", movies(20)));
        assertThrows(ConflictException.class, () -> e.upload("other.pdf", movies(5)));
        // another backend instance sees the lease in the shared database
        Env other = new Env(store, 10);
        assertThrows(ConflictException.class, () -> other.upload("m.pdf", movies(20)));
        assertTrue(other.vectors.calls.isEmpty());

        e.deferred.get(0).run();   // batch finishes
        assertEquals("PARTIALLY_COMPLETED", e.svc.currentStatus().status());
        assertEquals(10, e.vectors.allTitles().size());
        e.upload("m.pdf", movies(20));
        e.deferred.get(1).run();   // second batch
        assertEquals("COMPLETED", e.svc.currentStatus().status());
        assertEquals(20, e.vectors.allTitles().size());
    }

    @Test
    void runInterruptedByACrashIsReportedAndCanBeResumed() {
        InMemoryCheckpointStore store = new InMemoryCheckpointStore();
        Env e = new Env(store, 10, 0, true);
        IndexStatusResponse started = e.upload("m.pdf", movies(20));   // reserved, never executed = "crash"
        store.forceStatus(started.documentId(), "RUNNING", 0);          // lease has expired
        Env restarted = new Env(store, 10);
        IndexStatusResponse s = restarted.svc.currentStatus();
        assertEquals("FAILED", s.status());
        assertTrue(s.message().contains("interrupted"));
        assertEquals("PARTIALLY_COMPLETED", restarted.upload("m.pdf", movies(20)).status());
    }

    // ---- identity and duplicates across PDFs / existing data ----

    @Test
    void sameMovieInAnotherPdfIsNotEmbeddedAgain() {
        InMemoryCheckpointStore store = new InMemoryCheckpointStore();
        new Env(store, 10).upload("a.pdf", movies(5));
        Env e = new Env(store, 10);
        String text = movies(3) + movie("Brand New 1", 2011) + movie("Brand New 2", 2012);
        IndexStatusResponse r = e.upload("b.pdf", text);
        assertEquals(List.of("Brand New 1", "Brand New 2"), e.vectors.allTitles());
        assertEquals(3, r.previouslyCompleted());
        assertEquals("COMPLETED", r.status());
        assertEquals(5, r.completedMovies());
    }

    @Test
    void sameTitleWithDifferentContentIsReportedAsConflictAndNotOverwritten() {
        InMemoryCheckpointStore store = new InMemoryCheckpointStore();
        new Env(store, 10).upload("a.pdf", movies(3));
        Env e = new Env(store, 10);
        IndexStatusResponse r = e.upload("b.pdf", movie("Test Movie 1", 1950) + movie("Another", 2001));
        assertEquals(List.of("Another"), e.vectors.allTitles());
        assertEquals(1, r.conflictMovies());
        assertEquals("COMPLETED_WITH_CONFLICTS", r.status());
        assertTrue(e.graph.written.stream().noneMatch(t -> t.equals("Test Movie 1")));
    }

    @Test
    void existingGraphMovieWithAnotherYearIsAConflict() {
        InMemoryCheckpointStore store = new InMemoryCheckpointStore();
        store.legacyGraph.put("Test Movie 2", new CheckpointStore.ExistingGraphMovie("Test Movie 2", 1999, List.of("Someone Else")));
        Env e = new Env(store, 10);
        IndexStatusResponse r = e.upload("a.pdf", movies(3));
        assertEquals(1, r.conflictMovies());
        assertEquals(List.of("Test Movie 1", "Test Movie 3"), e.vectors.allTitles());
    }

    // ---- usage tracking ----

    @Test
    void quotaPercentageIsNeverFabricated() {
        IndexStatusResponse unknown = new Env(new InMemoryCheckpointStore(), 10).upload("m.pdf", movies(10));
        assertNull(unknown.apiUsage().quotaUsagePercentage());
        assertNull(unknown.apiUsage().dailyRequestLimit());
        assertEquals("UNKNOWN", unknown.apiUsage().quotaSource());
        assertEquals(10L, unknown.apiUsage().embeddingInputs());

        IndexStatusResponse known = new Env(new InMemoryCheckpointStore(), 10, 4, false).upload("m.pdf", movies(10));
        assertEquals("CONFIGURED_APPLICATION_TRACKED", known.apiUsage().quotaSource());
        assertEquals(25.0, known.apiUsage().quotaUsagePercentage());   // 1 request of a configured limit of 4
        assertEquals(3L, known.apiUsage().estimatedRemainingRequests());
    }
}
