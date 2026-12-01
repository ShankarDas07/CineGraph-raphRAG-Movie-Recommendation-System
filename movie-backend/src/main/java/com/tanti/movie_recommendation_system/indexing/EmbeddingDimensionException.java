package com.tanti.movie_recommendation_system.indexing;

public class EmbeddingDimensionException extends IllegalStateException {
    public EmbeddingDimensionException(int expected, int actual) {
        super("Invalid embedding dimension: expected " + expected + " but received " + actual);
    }
}
