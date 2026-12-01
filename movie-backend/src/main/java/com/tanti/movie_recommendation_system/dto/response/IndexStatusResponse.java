package com.tanti.movie_recommendation_system.dto.response;

import java.time.Instant;
import java.util.List;

import lombok.Builder;

/**
 * Backward compatible: the original fields keep their meaning and "state" keeps the old vocabulary
 * (IDLE | RUNNING | DONE | FAILED). The detailed outcome is in "status":
 * IDLE | VALIDATING | RUNNING | PARTIALLY_COMPLETED | COMPLETED | COMPLETED_WITH_CONFLICTS | ALREADY_COMPLETED |
 * PAUSED_QUOTA_LIMIT | FAILED.   stage: VALIDATING | BUILDING_GRAPH | BUILDING_VECTORS | FINISHED.
 */
@Builder(toBuilder = true)
public record IndexStatusResponse(
        String state,
        String stage,
        int pdfMovieBlocks,
        int batchesDone,
        int batchesTotal,
        int failedBatches,
        int extractedMovies,
        String message,
        Instant startedAt,
        Instant finishedAt,
        // ---- checkpoint based fields ----
        String documentId,
        String filename,
        String status,
        Integer totalMovies,
        Integer previouslyCompleted,
        Integer batchLimit,
        Integer batchStart,
        Integer batchEnd,
        Integer processedThisUpload,
        Integer completedMovies,
        Integer remainingMovies,
        Integer nextPendingMovie,
        Integer progressPercentage,
        Integer graphCompletedMovies,
        Integer vectorCompletedMovies,
        Integer failedMovies,
        Integer conflictMovies,
        Boolean canResume,
        String pdfFingerprint,
        String datasetFingerprint,
        ApiUsage apiUsage,
        Validation validation) {

    public static IndexStatusResponse idle() {
        return IndexStatusResponse.builder().state("IDLE").status("IDLE").message("No indexing job has run yet.").build();
    }

    /**
     * Application-tracked Gemini embedding usage. Values are null when they cannot be measured. This is NOT the
     * Google project's total usage: other apps on the same project are not visible here.
     */
    @Builder(toBuilder = true)
    public record ApiUsage(
            Long embeddingInputs,
            Long embeddingRequests,
            Long failedRequests,
            Long retryAttempts,
            Long tokensConsumed,
            Long dailyRequestsUsed,
            Long dailyIndexingRequests,
            Long dailyInputsUsed,
            Long dailyTokensUsed,
            Long dailyRequestLimit,
            Long dailyInputLimit,
            Long dailyTokenLimit,
            Double quotaUsagePercentage,
            Long estimatedRemainingRequests,
            String quotaSource,
            String note) {
    }

    public record Validation(int totalDetected, int totalValid, int totalInvalid, int duplicateRecords,
                             List<Issue> errors) {
    }

    public record Issue(int recordNumber, String field, String message) {
    }
}
