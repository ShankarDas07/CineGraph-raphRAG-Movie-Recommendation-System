package com.tanti.movie_recommendation_system.indexing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import com.tanti.movie_recommendation_system.exception.BadRequestException;
import org.junit.jupiter.api.Test;

class ErrorHandlingTest {

    @Test
    void classifiesProviderErrors() {
        assertEquals(ErrorClassifier.Kind.QUOTA_EXHAUSTED, ErrorClassifier.classify(new RuntimeException(
                "429 RESOURCE_EXHAUSTED: Quota exceeded for metric ... PerDayPerProjectPerModel-FreeTier")));
        assertEquals(ErrorClassifier.Kind.RATE_LIMITED, ErrorClassifier.classify(new RuntimeException(
                "HTTP 429 Too Many Requests, retry in 31s")));
        assertEquals(ErrorClassifier.Kind.AUTH, ErrorClassifier.classify(new RuntimeException("API key not valid. Please pass a valid API key.")));
        assertEquals(ErrorClassifier.Kind.TRANSIENT, ErrorClassifier.classify(new RuntimeException("wrapper", new java.net.SocketTimeoutException("Read timed out"))));
        assertEquals(ErrorClassifier.Kind.DIMENSION, ErrorClassifier.classify(new RuntimeException("x", new EmbeddingDimensionException(3072, 768))));
        assertEquals(ErrorClassifier.Kind.OTHER, ErrorClassifier.classify(new IllegalArgumentException("boom")));
        assertEquals(31_000, ErrorClassifier.retryHintMillis(new RuntimeException("429 retry in 31s")));
        assertEquals(-1, ErrorClassifier.retryHintMillis(new RuntimeException("nothing")));
    }

    @Test
    void backoffGrowsIsCappedAndJittered() {
        Random fixed = new Random(1);
        long d1 = Backoff.delayMillis(1, 1000, 8000, fixed);
        long d3 = Backoff.delayMillis(3, 1000, 8000, fixed);
        long d9 = Backoff.delayMillis(9, 1000, 8000, fixed);
        assertTrue(d1 >= 500 && d1 <= 1000);
        assertTrue(d3 >= 2000 && d3 <= 4000);
        assertTrue(d9 >= 4000 && d9 <= 8000);
    }

    @Test
    void errorMessagesNeverLeakKeys() {
        String m = ErrorClassifier.safeMessage(new RuntimeException("request failed ?key=AIzaSyA1234567890abcdefgh"));
        assertFalse(m.contains("AIzaSyA1234567890"));
    }

    @Test
    void uploadChecksRejectBadFiles() {
        var p = TestData.props(10);
        assertThrows(BadRequestException.class, () -> PdfUploadChecks.check("a.pdf", "application/pdf", new byte[0], p));
        assertThrows(BadRequestException.class, () -> PdfUploadChecks.check("a.txt", "application/pdf", TestData.pdf("x"), p));
        assertThrows(BadRequestException.class, () -> PdfUploadChecks.check("a.pdf", "text/html", TestData.pdf("x"), p));
        assertThrows(BadRequestException.class, () -> PdfUploadChecks.check("fake.pdf", "application/pdf", "hello, not a pdf".getBytes(), p));
        PdfUploadChecks.check("ok.PDF", "application/pdf", TestData.pdf("x"), p);   // passes
    }
}
