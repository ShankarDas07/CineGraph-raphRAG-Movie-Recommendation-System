package com.tanti.movie_recommendation_system.indexing;

/** Lets tests in other packages reuse the fake text extractor from TestData (which is package-private). */
public final class TestDataBridge {
    private TestDataBridge() {
    }

    public static TextExtractor extractor() {
        return TestData.FAKE_EXTRACTOR;
    }
}
