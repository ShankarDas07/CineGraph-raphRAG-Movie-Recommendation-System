package com.tanti.movie_recommendation_system.service;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

import com.tanti.movie_recommendation_system.dto.response.IndexMoviesResponse;
import com.tanti.movie_recommendation_system.dto.response.IndexStatusResponse;
import com.tanti.movie_recommendation_system.entity.ExtractedMovie;
import com.tanti.movie_recommendation_system.config.IndexingProperties;
import com.tanti.movie_recommendation_system.exception.BadRequestException;
import com.tanti.movie_recommendation_system.exception.ConflictException;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * Indexing entry points. PDF uploads are handled by PdfIndexingService (local Java parsing, persistent checkpoints,
 * max N movies per upload). The JSON endpoints below are unchanged. Poll GET /api/v1/index/status.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IndexingService {

    private final PdfIndexingService pdfIndexing;
    private final IndexingProperties props;
    private final GraphBuilderService graphBuilder;
    private final VectorStoreService vectorStore;
    private final JsonMovieLoaderService jsonLoader;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicReference<IndexStatusResponse> status = new AtomicReference<>(IndexStatusResponse.idle());

    /** Latest job: the running/last JSON job, or the PDF job (live, else the latest persisted checkpoint). */
    public IndexStatusResponse status() {
        IndexStatusResponse json = status.get();
        if ("RUNNING".equals(json.state())) {
            return json;
        }
        IndexStatusResponse pdf = pdfIndexing.currentStatus();
        boolean jsonNewer = json.startedAt() != null && (pdf.startedAt() == null || json.startedAt().isAfter(pdf.startedAt()));
        return jsonNewer ? json : pdf;
    }

    public IndexStatusResponse startPdfIndexing(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BadRequestException("Please upload a non-empty PDF in form-data key 'file'.");
        }
        if (file.getSize() > props.maxFileSizeBytes()) {
            throw new BadRequestException("The PDF is too large. The maximum is " + props.maxFileSizeBytes() / 1024 + " KB.");
        }
        if ("RUNNING".equals(status.get().state())) {
            throw new ConflictException("An indexing job is already running. Check GET /api/v1/index/status.");
        }
        return pdfIndexing.submit(file.getOriginalFilename(), file.getContentType(), readBytes(file));
    }

    /** Dry run: parse and validate locally, write nothing, call no external API. */
    public IndexStatusResponse validatePdf(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BadRequestException("Please upload a non-empty PDF in form-data key 'file'.");
        }
        return pdfIndexing.validateOnly(file.getOriginalFilename(), file.getContentType(), readBytes(file));
    }

    private static byte[] readBytes(MultipartFile file) {
        try {
            return file.getBytes();   // read now - the temp upload file disappears after the request ends
        } catch (IOException e) {
            throw new BadRequestException("Could not read upload.");
        }
    }

    /** Index from the JSON file (no PDF, no Gemini extraction). Runs in background, poll /index/status. */
    public IndexStatusResponse startJsonIndexing(boolean graph, boolean vectors) {
        if (!graph && !vectors) {
            throw new BadRequestException("Nothing to do: graph=false and vectors=false.");
        }
        if ("RUNNING".equals(status.get().state()) || pdfIndexing.isRunning()) {
            throw new ConflictException("An indexing job is already running. Check GET /api/v1/index/status.");
        }
        List<ExtractedMovie> movies = jsonLoader.load();   // load now so file errors show up in Postman
        status.set(IndexStatusResponse.builder()
                .state("RUNNING").stage("LOADED_JSON").startedAt(Instant.now())
                .extractedMovies(movies.size()).message("Loaded " + movies.size() + " movies from JSON").build());
        worker.submit(() -> {
            try {
                int g = 0, v = 0;
                if (graph) {
                    update(s -> s.toBuilder().stage("BUILDING_GRAPH").message("Writing Neo4j graph...").build());
                    g = graphBuilder.buildGraph(movies);
                }
                if (vectors) {
                    update(s -> s.toBuilder().stage("BUILDING_VECTORS").message("Writing Pinecone vectors...").build());
                    v = vectorStore.storeAll(movies);
                }
                String msg = "Done. graph=" + g + " movies, vectors=" + v;
                update(s -> s.toBuilder().state("DONE").stage("FINISHED").finishedAt(Instant.now()).message(msg).build());
            } catch (Throwable t) {
                log.error("JSON indexing failed", t);
                update(s -> s.toBuilder().state("FAILED").finishedAt(Instant.now()).message(String.valueOf(t.getMessage())).build());
            }
        });
        return status.get();
    }

    /** Synchronous: index movies that are already structured JSON (good for quick Postman tests). */
    public IndexMoviesResponse indexMovies(List<ExtractedMovie> movies) {
        if (movies.size() > props.maxMoviesPerUpload()) {
            throw new BadRequestException("At most " + props.maxMoviesPerUpload() + " movies can be indexed per request.");
        }
        List<ExtractedMovie> valid = movies.stream().filter(m -> m != null && m.hasTitle()).toList();
        if (valid.isEmpty()) {
            throw new BadRequestException("No movie with a movie.title found in the request.");
        }
        int graph = graphBuilder.buildGraph(valid);
        int vectors = vectorStore.storeAll(valid);
        return new IndexMoviesResponse(movies.size(), graph, vectors);
    }

    private void update(UnaryOperator<IndexStatusResponse> fn) {
        status.updateAndGet(fn);
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }
}
