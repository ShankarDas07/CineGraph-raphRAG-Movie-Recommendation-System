package com.tanti.movie_recommendation_system.controller;

import com.tanti.movie_recommendation_system.dto.request.IndexMoviesRequest;
import com.tanti.movie_recommendation_system.dto.response.IndexMoviesResponse;
import com.tanti.movie_recommendation_system.dto.response.IndexStatusResponse;
import com.tanti.movie_recommendation_system.exception.BadRequestException;
import com.tanti.movie_recommendation_system.service.IndexingService;
import com.tanti.movie_recommendation_system.service.PdfIndexingService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/index")
@RequiredArgsConstructor
public class IndexController {

    private final IndexingService indexingService;
    private final PdfIndexingService pdfIndexing;

    /**
     * POST /api/v1/index/pdf (form-data, key "file"). Validates locally, then indexes the next max-N pending movies of
     * this PDF and stops. 202 while the batch runs, 200 when nothing was started (e.g. already completed).
     */
    @PostMapping(value = "/pdf", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<IndexStatusResponse> indexPdf(@RequestParam("file") MultipartFile file) {
        IndexStatusResponse r = indexingService.startPdfIndexing(file);
        return "RUNNING".equals(r.state()) ? ResponseEntity.accepted().body(r) : ResponseEntity.ok(r);
    }

    /** POST /api/v1/index/pdf/validate - dry run: validation report only, no database writes, no embeddings. */
    @PostMapping(value = "/pdf/validate", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public IndexStatusResponse validatePdf(@RequestParam("file") MultipartFile file) {
        return indexingService.validatePdf(file);
    }

    /** GET /api/v1/index/documents/{documentId} - persisted progress of one PDF dataset. */
    @GetMapping("/documents/{documentId}")
    public ResponseEntity<IndexStatusResponse> document(@PathVariable String documentId) {
        return pdfIndexing.status(documentId).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.notFound().build());
    }

    /** GET /api/v1/index/documents/{documentId}/batch-json - JSON of the last processed batch (download). */
    @GetMapping(value = "/documents/{documentId}/batch-json", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> batchJson(@PathVariable String documentId) {
        String json = pdfIndexing.batchJson(documentId).orElseThrow(() -> new BadRequestException("No batch found for this document."));
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("processed-batch.json").build().toString())
                .body(json);
    }

    /** POST /api/v1/index/json?graph=true&vectors=true -> index from src/main/resources/data/movies.json */
    @PostMapping("/json")
    public ResponseEntity<IndexStatusResponse> indexJson(
            @RequestParam(defaultValue = "true") boolean graph,
            @RequestParam(defaultValue = "true") boolean vectors) {
        return ResponseEntity.accepted().body(indexingService.startJsonIndexing(graph, vectors));
    }

    /** GET /api/v1/index/status -> progress of the PDF job */
    @GetMapping("/status")
    public IndexStatusResponse status() {
        return indexingService.status();
    }

    /** POST /api/v1/index/movies (raw JSON) -> index a few movies directly, no PDF / extraction needed */
    @PostMapping("/movies")
    public IndexMoviesResponse indexMovies(@Valid @RequestBody IndexMoviesRequest request) {
        return indexingService.indexMovies(request.movies());
    }
}
