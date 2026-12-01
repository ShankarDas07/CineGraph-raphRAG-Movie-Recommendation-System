package com.tanti.movie_recommendation_system.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * app.indexing.* settings for PDF indexing. Existing keys (batch-size, concurrency, max-retries, json-path) are
 * still read elsewhere via @Value and are ignored here.
 */
@ConfigurationProperties(prefix = "app.indexing")
public record IndexingProperties(
        @DefaultValue("10") int maxMoviesPerUpload,
        @DefaultValue("10485760") long maxFileSizeBytes,
        @DefaultValue("200") int maxPages,
        @DefaultValue("5000") int maxMoviesPerPdf,
        @DefaultValue("1888") int minYear,
        @DefaultValue("5") int maxYearOffset,
        @DefaultValue("300") int maxTitleLength,
        @DefaultValue("2000") int maxFieldLength,
        @DefaultValue("3072") int embeddingDimensions,
        @DefaultValue("3") int embeddingRetries,
        @DefaultValue("2000") long retryBaseDelayMs,
        @DefaultValue("60000") long retryMaxDelayMs,
        @DefaultValue("120000") long maxProviderWaitMs,
        @DefaultValue("900") int lockLeaseSeconds,
        @DefaultValue("true") boolean requireAuth,
        @DefaultValue("") String adminToken,
        @DefaultValue("true") boolean trackEmbeddings,
        @DefaultValue Quota quota) {

    /** 0 = unknown. Never hardcode provider limits: set these from your own Google AI Studio / Cloud console values. */
    public record Quota(@DefaultValue("0") long dailyRequestLimit,
                        @DefaultValue("0") long dailyInputLimit,
                        @DefaultValue("0") long dailyTokenLimit) {
    }

    public static IndexingProperties defaults() {
        return new IndexingProperties(10, 10_485_760L, 200, 5000, 1888, 5, 300, 2000, 3072, 3, 2000, 60_000,
                120_000, 900, true, "", true, new Quota(0, 0, 0));
    }

    public int maxYear() {
        return java.time.Year.now().getValue() + maxYearOffset;
    }

    @Override
    public String toString() {   // never print the admin token
        return "IndexingProperties[maxMoviesPerUpload=" + maxMoviesPerUpload + ", requireAuth=" + requireAuth + "]";
    }
}
