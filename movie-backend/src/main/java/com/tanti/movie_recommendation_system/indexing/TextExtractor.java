package com.tanti.movie_recommendation_system.indexing;

/** PDF bytes -> plain text. Implemented with Apache PDFBox; no network access. */
public interface TextExtractor {

    record ExtractedText(String text, int pages) {
    }

    /** @throws com.tanti.movie_recommendation_system.exception.BadRequestException for unreadable PDFs */
    ExtractedText extract(byte[] pdf);
}
