package com.tanti.movie_recommendation_system.exception;

import com.tanti.movie_recommendation_system.indexing.ValidationReport;

/** The PDF was readable but its movie records are invalid. Nothing was embedded or written. */
public class PdfValidationException extends BadRequestException {

    private final transient ValidationReport report;

    public PdfValidationException(ValidationReport report) {
        super(report.summary());
        this.report = report;
    }

    public ValidationReport report() {
        return report;
    }
}
