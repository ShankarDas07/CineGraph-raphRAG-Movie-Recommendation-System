package com.tanti.movie_recommendation_system.indexing;

import java.util.Locale;
import java.util.Set;

import com.tanti.movie_recommendation_system.config.IndexingProperties;
import com.tanti.movie_recommendation_system.exception.BadRequestException;

/** Cheap checks done before any PDF parsing: emptiness, extension, MIME type, size and the %PDF- signature. */
public final class PdfUploadChecks {

    private static final Set<String> OK_TYPES = Set.of("application/pdf", "application/x-pdf",
            "application/octet-stream", "binary/octet-stream");

    private PdfUploadChecks() {
    }

    public static void check(String filename, String contentType, byte[] bytes, IndexingProperties p) {
        if (bytes == null || bytes.length == 0) {
            throw new BadRequestException("The uploaded file is empty. Please upload a non-empty PDF in form-data key 'file'.");
        }
        String name = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        if (!name.endsWith(".pdf")) {
            throw new BadRequestException("Only .pdf files are supported.");
        }
        if (contentType != null && !contentType.isBlank()) {
            String ct = contentType.toLowerCase(Locale.ROOT).split(";")[0].trim();
            if (!OK_TYPES.contains(ct)) {
                throw new BadRequestException("Invalid PDF format: unsupported content type '" + ct + "'.");
            }
        }
        if (bytes.length > p.maxFileSizeBytes()) {
            throw new BadRequestException("The PDF is too large (" + bytes.length / 1024 + " KB). The maximum is "
                    + p.maxFileSizeBytes() / 1024 + " KB.");
        }
        boolean signature = bytes.length >= 5 && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D'
                && bytes[3] == 'F' && bytes[4] == '-';
        if (!signature) {
            throw new BadRequestException("Invalid PDF format: the file does not start with a PDF signature.");
        }
    }
}
