package com.tanti.movie_recommendation_system.service;

import java.util.List;
import java.util.function.Supplier;

import com.tanti.movie_recommendation_system.indexing.EmbeddingDimensionException;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

/**
 * Decorator around the auto-configured Gemini EmbeddingModel. It does not change what is embedded: it counts the
 * calls and rejects vectors whose length differs from the configured dimension before they reach Pinecone.
 */
public class TrackingEmbeddingModel implements EmbeddingModel {

    private final EmbeddingModel delegate;
    private final Supplier<EmbeddingUsageTracker> tracker;
    private final int expectedDimensions;

    public TrackingEmbeddingModel(EmbeddingModel delegate, Supplier<EmbeddingUsageTracker> tracker, int expectedDimensions) {
        this.delegate = delegate;
        this.tracker = tracker;
        this.expectedDimensions = expectedDimensions;
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        int inputs = request.getInstructions() == null ? 0 : request.getInstructions().size();
        EmbeddingUsageTracker t = tracker.get();
        try {
            EmbeddingResponse response = delegate.call(request);
            if (expectedDimensions > 0) {
                for (Embedding e : response.getResults()) {
                    int len = e.getOutput() == null ? 0 : e.getOutput().length;
                    if (len != expectedDimensions) {
                        throw new EmbeddingDimensionException(expectedDimensions, len);
                    }
                }
            }
            t.recordCall(inputs, totalTokens(response), true);
            return response;
        } catch (RuntimeException ex) {
            t.recordCall(inputs, -1, false);
            throw ex;
        }
    }

    @Override
    public float[] embed(Document document) {
        EmbeddingResponse r = call(new EmbeddingRequest(List.of(document.getText()), null));
        return r.getResults().get(0).getOutput();
    }

    @Override
    public int dimensions() {
        return delegate.dimensions();
    }

    private static long totalTokens(EmbeddingResponse r) {
        try {
            Integer v = r.getMetadata().getUsage().getTotalTokens();
            return v == null ? -1 : v;
        } catch (RuntimeException e) {
            return -1;
        }
    }
}
