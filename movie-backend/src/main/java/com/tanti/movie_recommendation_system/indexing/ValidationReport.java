package com.tanti.movie_recommendation_system.indexing;

import java.util.List;

public record ValidationReport(int totalDetected, int totalValid, int totalInvalid, int duplicateRecords,
                               List<ValidationIssue> issues) {

    public boolean isValid() {
        return issues.isEmpty() && totalDetected > 0 && totalInvalid == 0;
    }

    /** Short human-readable text for error responses (first few issues only). */
    public String summary() {
        if (issues.isEmpty()) {
            return "No valid movie records were found.";
        }
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (ValidationIssue i : issues) {
            if (n++ == 5) {
                sb.append(" ... and ").append(issues.size() - 5).append(" more.");
                break;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(i.message());
            if (!i.message().endsWith(".")) {
                sb.append('.');
            }
        }
        return sb.toString();
    }
}
