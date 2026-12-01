package com.tanti.movie_recommendation_system.config;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import com.tanti.movie_recommendation_system.indexing.Fingerprints;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Protects every /api/v1/index/** endpoint (they spend Gemini quota and write to Neo4j/Pinecone) with a server-side
 * secret: header X-Indexing-Token (or Authorization: Bearer) must equal INDEXING_ADMIN_TOKEN. Search endpoints stay public.
 */
@Component
public class IndexAuthInterceptor implements HandlerInterceptor {

    private final IndexingProperties props;

    public IndexAuthInterceptor(IndexingProperties props) {
        this.props = props;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod()) || !props.requireAuth()) {
            return true;
        }
        String configured = props.adminToken();
        if (configured == null || configured.isBlank()) {
            return reject(response, 503, "Service Unavailable",
                    "Indexing is disabled until the INDEXING_ADMIN_TOKEN environment variable is configured.");
        }
        String supplied = request.getHeader("X-Indexing-Token");
        if (supplied == null) {
            String auth = request.getHeader("Authorization");
            if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
                supplied = auth.substring(7).trim();
            }
        }
        boolean ok = supplied != null && MessageDigest.isEqual(
                Fingerprints.sha256(supplied).getBytes(StandardCharsets.UTF_8),
                Fingerprints.sha256(configured).getBytes(StandardCharsets.UTF_8));
        return ok || reject(response, 401, "Unauthorized", "A valid indexing token is required.");
    }

    private static boolean reject(HttpServletResponse response, int status, String title, String detail) throws Exception {
        response.setStatus(status);
        response.setContentType("application/problem+json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"type\":\"about:blank\",\"title\":\"" + title + "\",\"status\":" + status
                + ",\"detail\":\"" + detail + "\"}");
        return false;
    }
}
