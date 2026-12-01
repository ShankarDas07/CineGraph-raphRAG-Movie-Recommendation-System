package com.tanti.movie_recommendation_system.service;

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

import org.junit.jupiter.api.Test;

/** The PDF text/parse/validate/map classes must not even be able to reach Gemini, embeddings or the vector store. */
class NoGeminiInParsingTest {

    private static final List<String> FORBIDDEN = List.of("GeminiService", "ChatClient", "ChatModel", "EmbeddingModel",
            "VectorStore", "RestClient", "HttpClient");

    private static final List<String> PARSING_CLASSES = List.of(
            "com.tanti.movie_recommendation_system.service.PdfBoxTextExtractor",
            "com.tanti.movie_recommendation_system.indexing.MovieRecordParser",
            "com.tanti.movie_recommendation_system.indexing.MovieValidator",
            "com.tanti.movie_recommendation_system.indexing.MovieJsonMapper",
            "com.tanti.movie_recommendation_system.indexing.PdfUploadChecks",
            "com.tanti.movie_recommendation_system.indexing.Fingerprints");

    @Test
    void parsingClassesHaveNoDependencyOnGeminiOrVectorStore() throws Exception {
        for (String name : PARSING_CLASSES) {
            Class<?> c = Class.forName(name);
            for (Field f : c.getDeclaredFields()) {
                assertClean(name, f.getType().getName());
            }
            for (Constructor<?> k : c.getDeclaredConstructors()) {
                for (Class<?> p : k.getParameterTypes()) assertClean(name, p.getName());
            }
            for (Method m : c.getDeclaredMethods()) {
                for (Class<?> p : m.getParameterTypes()) assertClean(name, p.getName());
            }
        }
    }

    private static void assertClean(String owner, String type) {
        for (String bad : FORBIDDEN) {
            assertFalse(type.contains(bad), owner + " depends on " + type);
        }
    }
}
