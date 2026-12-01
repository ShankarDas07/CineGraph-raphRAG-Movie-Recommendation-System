package com.tanti.movie_recommendation_system.service;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

import com.tanti.movie_recommendation_system.config.IndexingProperties;
import com.tanti.movie_recommendation_system.dto.response.IndexStatusResponse.ApiUsage;
import com.tanti.movie_recommendation_system.indexing.CheckpointStore;
import com.tanti.movie_recommendation_system.indexing.CheckpointStore.DailyUsage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Counts embedding model calls made by this application. "requests" are calls to the Spring AI EmbeddingModel
 * (one call can contain many inputs); the number of raw HTTP requests the provider SDK makes underneath is not
 * visible here. Daily totals are persisted in Neo4j so they survive restarts. Day boundary = UTC.
 */
@Slf4j
@Component
public class EmbeddingUsageTracker {

    /** Per-batch counters. tokens stays -1 until the provider reports usage. */
    public static final class Scope {
        final AtomicLong inputs = new AtomicLong();
        final AtomicLong requests = new AtomicLong();
        final AtomicLong failed = new AtomicLong();
        final AtomicLong retries = new AtomicLong();
        final AtomicLong tokens = new AtomicLong(-1);

        /** inputs, requests, failedRequests, retries, tokens (-1 = unknown) */
        public long[] snapshot() {
            return new long[]{inputs.get(), requests.get(), failed.get(), retries.get(), tokens.get()};
        }
    }

    private final ThreadLocal<Scope> current = new ThreadLocal<>();
    private final CheckpointStore store;
    private final IndexingProperties props;

    public EmbeddingUsageTracker(CheckpointStore store, IndexingProperties props) {
        this.store = store;
        this.props = props;
    }

    /** Start counting for the calling thread (the indexing worker). */
    public Scope begin() {
        Scope s = new Scope();
        current.set(s);
        return s;
    }

    public void end() {
        current.remove();
    }

    public void recordCall(int inputs, long tokens, boolean success) {
        Scope s = current.get();
        if (s != null) {
            s.requests.incrementAndGet();
            if (success) {
                s.inputs.addAndGet(inputs);
                if (tokens > 0) {
                    s.tokens.updateAndGet(v -> v < 0 ? tokens : v + tokens);
                }
            } else {
                s.failed.incrementAndGet();
            }
        }
        try {
            store.addUsage(today(), s != null ? "INDEXING" : "OTHER", 1, success ? inputs : 0, tokens,
                    success ? 0 : 1);
        } catch (Exception e) {
            log.warn("Could not persist embedding usage: {}", e.getMessage());
        }
    }

    public void recordRetry() {
        Scope s = current.get();
        if (s != null) {
            s.retries.incrementAndGet();
        }
    }

    /** Builds the API usage block. snapshot == null means embedding tracking is switched off. */
    public ApiUsage usage(long[] snapshot, int moviesSentForEmbedding) {
        DailyUsage d = null;
        try {
            d = store.usage(today());
        } catch (Exception e) {
            log.warn("Could not read daily usage: {}", e.getMessage());
        }
        IndexingProperties.Quota q = props.quota();
        ApiUsage.ApiUsageBuilder b = ApiUsage.builder()
                .embeddingInputs(snapshot != null ? snapshot[0] : (long) moviesSentForEmbedding)
                .embeddingRequests(snapshot != null ? snapshot[1] : null)
                .failedRequests(snapshot != null ? snapshot[2] : null)
                .retryAttempts(snapshot != null ? snapshot[3] : null)
                .tokensConsumed(snapshot != null && snapshot[4] >= 0 ? snapshot[4] : null);
        if (d != null && snapshot != null) {
            b.dailyRequestsUsed(d.totalRequests()).dailyIndexingRequests(d.indexingRequests())
                    .dailyInputsUsed(d.totalInputs()).dailyTokensUsed(d.totalTokens());
        }
        Long used = null;
        Long limit = null;
        if (d != null && snapshot != null) {
            if (q.dailyRequestLimit() > 0) {
                used = d.totalRequests();
                limit = q.dailyRequestLimit();
            } else if (q.dailyInputLimit() > 0) {
                used = d.totalInputs();
                limit = q.dailyInputLimit();
            } else if (q.dailyTokenLimit() > 0) {
                used = d.totalTokens();
                limit = q.dailyTokenLimit();
            }
        }
        b.dailyRequestLimit(q.dailyRequestLimit() > 0 ? q.dailyRequestLimit() : null)
                .dailyInputLimit(q.dailyInputLimit() > 0 ? q.dailyInputLimit() : null)
                .dailyTokenLimit(q.dailyTokenLimit() > 0 ? q.dailyTokenLimit() : null);
        if (used != null) {
            b.quotaUsagePercentage(Math.round(used * 1000.0 / limit) / 10.0)
                    .estimatedRemainingRequests(q.dailyRequestLimit() > 0 ? Math.max(0, limit - used) : null)
                    .quotaSource("CONFIGURED_APPLICATION_TRACKED")
                    .note("Estimate based on calls made by this application and the limit configured in app.indexing.quota. "
                            + "Other applications using the same Google project are not included.");
        } else {
            b.quotaSource("UNKNOWN")
                    .note("Google Gemini quota usage: not available. Showing application-tracked embedding usage only.");
        }
        return b.build();
    }

    private static String today() {
        return LocalDate.now(ZoneOffset.UTC).toString();
    }
}
