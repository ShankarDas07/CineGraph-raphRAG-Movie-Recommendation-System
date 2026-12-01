package com.tanti.movie_recommendation_system.indexing;

import java.util.List;
import java.util.Optional;

/** Persistent indexing state (authoritative; survives restarts). Implemented on Neo4j with isolated Idx* labels. */
public interface CheckpointStore {

    String PENDING = "PENDING";
    String DONE = "DONE";
    String FAILED = "FAILED";
    String CONFLICT = "CONFLICT";

    record RecordSeed(int index, String movieId, String title, int year, String contentFingerprint) {
    }

    record RecordState(int index, String movieId, String title, int year, String contentFingerprint,
                       String validationStatus, String graphStatus, String vectorStatus, String embeddingStatus,
                       int retryCount, String lastError) {
        public boolean complete() {
            return DONE.equals(graphStatus) && DONE.equals(vectorStatus);
        }

        public boolean conflict() {
            return CONFLICT.equals(graphStatus);
        }
    }

    /** Fields to change on one movie checkpoint; null = leave unchanged. */
    final class RecordUpdate {
        public String graphStatus;
        public String vectorStatus;
        public String embeddingStatus;
        public boolean setError;
        public String lastError;
        public boolean incrementRetry;

        public static RecordUpdate graph(String status, String error) {
            RecordUpdate u = new RecordUpdate();
            u.graphStatus = status;
            u.setError = true;
            u.lastError = error;
            return u;
        }

        public static RecordUpdate vector(String status, String error, boolean retry) {
            RecordUpdate u = new RecordUpdate();
            u.vectorStatus = status;
            u.embeddingStatus = status;
            u.setError = true;
            u.lastError = error;
            u.incrementRetry = retry;
            return u;
        }
    }

    record JobState(String documentId, String pdfFingerprint, String datasetFingerprint, String originalFilename,
                    int totalMovies, int completedMovies, int remainingMovies, int conflictMovies, int failedMovies,
                    int graphCompletedMovies, int vectorCompletedMovies, Integer nextPendingMovieIndex,
                    Integer currentBatchStart, Integer currentBatchEnd, String status, String message,
                    int lastProcessed, int previouslyCompleted, String lastBatchJson,
                    long lastEmbeddingInputs, long lastEmbeddingRequests, long lastFailedRequests, long lastRetries,
                    long lastTokens, String createdAt, String updatedAt, String completedAt, long lockedUntilMs) {
    }

    /** Values written when a job state changes; counters (completed/remaining/...) are recomputed from records. */
    final class JobPatch {
        public String status;
        public String message;
        public Integer batchStart;
        public Integer batchEnd;
        public Integer lastProcessed;
        public Integer previouslyCompleted;
        public String lastBatchJson;
        public long[] usage;   // inputs, requests, failedRequests, retries, tokens(-1 = unknown)
    }

    record IdentityState(String movieId, String title, int year, String contentFingerprint, String graphStatus,
                         String vectorStatus) {
        public boolean complete() {
            return DONE.equals(graphStatus) && DONE.equals(vectorStatus);
        }
    }

    record DailyUsage(String day, long indexingRequests, long indexingInputs, long indexingTokens,
                      long otherRequests, long otherInputs, long otherTokens, long failedRequests) {
        public long totalRequests() {
            return indexingRequests + otherRequests;
        }

        public long totalInputs() {
            return indexingInputs + otherInputs;
        }

        public long totalTokens() {
            return indexingTokens + otherTokens;
        }
    }

    JobState ensureJob(String documentId, String pdfFingerprint, String datasetFingerprint, String filename,
                       List<RecordSeed> seeds);

    List<RecordState> records(String documentId);

    /** Atomic reservation with a lease; true when this owner now holds the job. */
    boolean tryLock(String documentId, String owner, long leaseMs);

    void unlock(String documentId, String owner);

    void updateRecord(String documentId, int index, RecordUpdate update);

    JobState saveJob(String documentId, JobPatch patch);

    Optional<JobState> job(String documentId);

    Optional<JobState> latestJob();

    Optional<IdentityState> identity(String movieId);

    void saveIdentity(IdentityState identity);

    /** Adds to today's counters; purpose is "INDEXING" or anything else (counted as other). */
    DailyUsage addUsage(String day, String purpose, long requests, long inputs, long tokens, long failedRequests);

    DailyUsage usage(String day);

    /** Existing movie in the knowledge graph with the same title (legacy data), if any. */
    Optional<ExistingGraphMovie> existingGraphMovie(String title);

    record ExistingGraphMovie(String title, int year, List<String> directors) {
    }
}
