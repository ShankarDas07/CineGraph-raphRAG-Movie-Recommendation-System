package com.tanti.movie_recommendation_system.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongConsumer;

import com.tanti.movie_recommendation_system.config.IndexingProperties;
import com.tanti.movie_recommendation_system.dto.response.IndexStatusResponse;
import com.tanti.movie_recommendation_system.entity.ExtractedMovie;
import com.tanti.movie_recommendation_system.exception.ConflictException;
import com.tanti.movie_recommendation_system.exception.PdfValidationException;
import com.tanti.movie_recommendation_system.indexing.Backoff;
import com.tanti.movie_recommendation_system.indexing.CheckpointStore;
import com.tanti.movie_recommendation_system.indexing.CheckpointStore.IdentityState;
import com.tanti.movie_recommendation_system.indexing.CheckpointStore.JobPatch;
import com.tanti.movie_recommendation_system.indexing.CheckpointStore.JobState;
import com.tanti.movie_recommendation_system.indexing.CheckpointStore.RecordSeed;
import com.tanti.movie_recommendation_system.indexing.CheckpointStore.RecordState;
import com.tanti.movie_recommendation_system.indexing.CheckpointStore.RecordUpdate;
import com.tanti.movie_recommendation_system.indexing.ErrorClassifier;
import com.tanti.movie_recommendation_system.indexing.Fingerprints;
import com.tanti.movie_recommendation_system.indexing.MovieIdentity;
import com.tanti.movie_recommendation_system.indexing.MovieJsonMapper;
import com.tanti.movie_recommendation_system.indexing.MovieRecordParser;
import com.tanti.movie_recommendation_system.indexing.MovieValidator;
import com.tanti.movie_recommendation_system.indexing.ParsedMovie;
import com.tanti.movie_recommendation_system.indexing.PdfUploadChecks;
import com.tanti.movie_recommendation_system.indexing.TextExtractor;
import com.tanti.movie_recommendation_system.indexing.ValidationReport;
import com.tanti.movie_recommendation_system.util.JsonUtil;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * PDF -> (local parse + validation) -> checkpoint -> next max-N pending movies -> Neo4j + Pinecone -> stop.
 * No Gemini call happens before the embedding step, and the embedding step only sees the selected batch.
 */
@Service
public class PdfIndexingService {

    private static final Logger log = LoggerFactory.getLogger(PdfIndexingService.class);

    private final TextExtractor extractor;
    private final MovieValidator validator;
    private final CheckpointStore store;
    private final GraphBuilderService graph;
    private final VectorStoreService vectors;
    private final EmbeddingUsageTracker usage;
    private final IndexingProperties props;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Executor executor = worker;
    private LongConsumer sleeper = PdfIndexingService::sleepMillis;
    private final Random random = new Random();
    private final AtomicBoolean busy = new AtomicBoolean(false);
    private final AtomicReference<IndexStatusResponse> live = new AtomicReference<>();

    public PdfIndexingService(TextExtractor extractor, MovieValidator validator, CheckpointStore store,
                              GraphBuilderService graph, VectorStoreService vectors, EmbeddingUsageTracker usage,
                              IndexingProperties props) {
        this.extractor = extractor;
        this.validator = validator;
        this.store = store;
        this.graph = graph;
        this.vectors = vectors;
        this.usage = usage;
        this.props = props;
    }

    /** Test hooks. */
    public void useExecutor(Executor e) {
        this.executor = e;
    }

    public void useSleeper(LongConsumer s) {
        this.sleeper = s;
    }

    public boolean isRunning() {
        return busy.get();
    }

    // ------------------------------------------------------------------ public API

    /** Validate + parse only: no database writes, no embeddings. */
    public IndexStatusResponse validateOnly(String filename, String contentType, byte[] bytes) {
        Prepared p = prepare(filename, contentType, bytes);
        Optional<JobState> existing = store.job(p.documentId);
        IndexStatusResponse.IndexStatusResponseBuilder b = IndexStatusResponse.builder()
                .state("DONE").stage("VALIDATED").status("VALIDATED").filename(filename).documentId(p.documentId)
                .totalMovies(p.movies.size()).pdfMovieBlocks(p.movies.size()).batchLimit(props.maxMoviesPerUpload())
                .pdfFingerprint(p.pdfFp).datasetFingerprint(p.datasetFp).validation(validation(p.report))
                .message("The PDF is valid: " + p.movies.size() + " movie records found. Nothing was indexed.");
        existing.ifPresent(js -> b.completedMovies(js.completedMovies()).remainingMovies(js.remainingMovies())
                .nextPendingMovie(js.nextPendingMovieIndex()).canResume(js.remainingMovies() > 0));
        return b.build();
    }

    public IndexStatusResponse submit(String filename, String contentType, byte[] bytes) {
        Prepared p = prepare(filename, contentType, bytes);   // throws before any database write when invalid

        if (!busy.compareAndSet(false, true)) {
            throw new ConflictException("An indexing job is already running. Check GET /api/v1/index/status.");
        }
        String owner = UUID.randomUUID().toString();
        boolean handedOff = false;
        boolean locked = false;
        try {
            List<RecordSeed> seeds = new ArrayList<>();
            for (ParsedMovie m : p.movies) {
                seeds.add(new RecordSeed(m.recordNumber(), MovieIdentity.pineconeId(m.title()), m.title(), m.year(),
                        Fingerprints.content(m)));
            }
            store.ensureJob(p.documentId, p.pdfFp, p.datasetFp, filename, seeds);
            long leaseMs = props.lockLeaseSeconds() * 1000L;
            if (!store.tryLock(p.documentId, owner, leaseMs)) {
                throw new ConflictException("This PDF is already being indexed, or a previous run was interrupted less than "
                        + props.lockLeaseSeconds() / 60 + " minutes ago. Try again shortly.");
            }
            locked = true;

            List<RecordState> recs = store.records(p.documentId);
            Selection sel = select(p, recs);
            int previously = (int) recs.stream().filter(RecordState::complete).count() + sel.autoCompleted;

            if (sel.selected.isEmpty()) {
                JobState counts = store.saveJob(p.documentId, new JobPatch());
                JobPatch patch = new JobPatch();
                patch.lastProcessed = 0;
                patch.previouslyCompleted = previously;
                patch.usage = new long[]{0, 0, 0, 0, -1};
                if (counts.remainingMovies() == 0 && counts.conflictMovies() == 0) {
                    patch.status = "ALREADY_COMPLETED";
                    patch.message = "All movies in this PDF have already been indexed. No additional embedding API requests were made.";
                } else if (counts.remainingMovies() == 0) {
                    patch.status = "COMPLETED_WITH_CONFLICTS";
                    patch.message = "No pending movies remain. " + counts.conflictMovies()
                            + " movie(s) were skipped because they conflict with existing data. No embedding API requests were made.";
                } else {
                    patch.status = "PARTIALLY_COMPLETED";
                    patch.message = "No movie could be selected for indexing. Check the failed or conflicting records.";
                }
                JobState js = store.saveJob(p.documentId, patch);
                IndexStatusResponse r = toResponse(js, legacyState(patch.status), "FINISHED", patch.status, Instant.now(),
                        Instant.now(), usage.usage(trackingOn() ? patch.usage : null, 0), validation(p.report));
                live.set(r);
                return r;
            }

            int start = sel.selected.stream().mapToInt(RecordState::index).min().orElse(0);
            int end = sel.selected.stream().mapToInt(RecordState::index).max().orElse(0);
            List<ParsedMovie> batchMovies = new ArrayList<>();
            for (RecordState r : sel.selected) {
                batchMovies.add(p.byIndex.get(r.index()));
            }
            JobPatch patch = new JobPatch();
            patch.status = "RUNNING";
            patch.message = "Indexing movies " + start + " to " + end + " of " + p.movies.size() + "...";
            patch.batchStart = start;
            patch.batchEnd = end;
            patch.lastProcessed = 0;
            patch.previouslyCompleted = previously;
            patch.lastBatchJson = JsonUtil.pretty(MovieJsonMapper.toRecords(batchMovies));
            patch.usage = new long[]{0, 0, 0, 0, -1};
            JobState js = store.saveJob(p.documentId, patch);
            Instant startedAt = Instant.now();
            IndexStatusResponse running = toResponse(js, "RUNNING", "BUILDING_GRAPH", "RUNNING", startedAt, null,
                    usage.usage(trackingOn() ? patch.usage : null, 0), validation(p.report));
            live.set(running);

            Batch batch = new Batch(p, owner, sel.selected, batchMovies, previously, startedAt);
            executor.execute(() -> runBatch(batch));
            handedOff = true;
            return running;
        } finally {
            if (!handedOff) {
                if (locked) {
                    store.unlock(p.documentId, owner);
                }
                busy.set(false);
            }
        }
    }

    public IndexStatusResponse currentStatus() {
        IndexStatusResponse l = live.get();
        if (l != null) {
            return l;
        }
        return store.latestJob().map(this::fromJob).orElseGet(IndexStatusResponse::idle);
    }

    public Optional<IndexStatusResponse> status(String documentId) {
        IndexStatusResponse l = live.get();
        if (l != null && documentId.equals(l.documentId())) {
            return Optional.of(l);
        }
        return store.job(documentId).map(this::fromJob);
    }

    /** JSON of the last processed batch of a document (kept in Neo4j, not on the local disk). */
    public Optional<String> batchJson(String documentId) {
        return store.job(documentId).map(JobState::lastBatchJson);
    }

    // ------------------------------------------------------------------ preparation

    private record Prepared(String documentId, String pdfFp, String datasetFp, List<ParsedMovie> movies,
                            Map<Integer, ParsedMovie> byIndex, ValidationReport report) {
    }

    private record Selection(List<RecordState> selected, int autoCompleted) {
    }

    private record Batch(Prepared p, String owner, List<RecordState> selected, List<ParsedMovie> movies,
                         int previously, Instant startedAt) {
    }

    private Prepared prepare(String filename, String contentType, byte[] bytes) {
        PdfUploadChecks.check(filename, contentType, bytes, props);
        TextExtractor.ExtractedText et = extractor.extract(bytes);
        MovieValidator.ValidationResult vr = validator.validate(MovieRecordParser.parse(et.text()));
        if (!vr.ok()) {
            throw new PdfValidationException(vr.report());
        }
        Map<Integer, ParsedMovie> byIndex = new HashMap<>();
        vr.movies().forEach(m -> byIndex.put(m.recordNumber(), m));
        String ds = Fingerprints.dataset(vr.movies());
        return new Prepared("doc-" + ds.substring(0, 32), Fingerprints.sha256(bytes), ds, vr.movies(), byIndex, vr.report());
    }

    /** Picks the next pending records (in PDF order). Completed work is never selected again. */
    private Selection select(Prepared p, List<RecordState> recs) {
        List<RecordState> selected = new ArrayList<>();
        int auto = 0;
        for (RecordState r : recs) {
            if (selected.size() >= props.maxMoviesPerUpload()) {
                break;
            }
            if (r.complete() || r.conflict()) {
                continue;
            }
            ParsedMovie m = p.byIndex.get(r.index());
            if (m == null) {
                continue;
            }
            Optional<IdentityState> id = store.identity(r.movieId());
            if (id.isPresent()) {
                IdentityState i = id.get();
                if (!i.contentFingerprint().equals(r.contentFingerprint())) {
                    store.updateRecord(p.documentId, r.index(), RecordUpdate.graph(CheckpointStore.CONFLICT,
                            "Conflict: '" + m.title() + "' was already indexed from another PDF with different data (year "
                                    + i.year() + "). Not written."));
                    continue;
                }
                if (i.complete()) {   // same movie already fully indexed elsewhere: no API calls needed
                    RecordUpdate u = RecordUpdate.graph(CheckpointStore.DONE, null);
                    u.vectorStatus = CheckpointStore.DONE;
                    u.embeddingStatus = CheckpointStore.DONE;
                    store.updateRecord(p.documentId, r.index(), u);
                    auto++;
                    continue;
                }
            }
            if (!CheckpointStore.DONE.equals(r.graphStatus())) {
                String conflict = legacyConflict(m);
                if (conflict != null) {
                    store.updateRecord(p.documentId, r.index(), RecordUpdate.graph(CheckpointStore.CONFLICT, conflict));
                    continue;
                }
            }
            selected.add(r);
        }
        return new Selection(selected, auto);
    }

    /** Existing knowledge-graph movie with the same title but a different year or director. */
    private String legacyConflict(ParsedMovie m) {
        try {
            Optional<CheckpointStore.ExistingGraphMovie> ex = store.existingGraphMovie(m.title());
            if (ex.isEmpty()) {
                return null;
            }
            CheckpointStore.ExistingGraphMovie e = ex.get();
            if (e.year() != 0 && e.year() != m.year()) {
                return "Conflict: the graph already has '" + m.title() + "' with release year " + e.year()
                        + " (this PDF says " + m.year() + "). Not written.";
            }
            boolean directorKnown = e.directors().stream().anyMatch(d -> d != null && d.equalsIgnoreCase(m.director()));
            if (!e.directors().isEmpty() && !directorKnown) {
                return "Conflict: the graph already has '" + m.title() + "' with a different director. Not written.";
            }
            return null;
        } catch (RuntimeException ex) {
            throw new IllegalStateException("Could not check existing graph data: " + ErrorClassifier.safeMessage(ex), ex);
        }
    }

    // ------------------------------------------------------------------ batch execution

    private void runBatch(Batch b) {
        String docId = b.p.documentId;
        EmbeddingUsageTracker.Scope scope = trackingOn() ? usage.begin() : null;
        try {
            Map<Integer, Boolean> graphOk = new HashMap<>();
            List<RecordState> needGraph = new ArrayList<>();
            for (RecordState r : b.selected) {
                if (CheckpointStore.DONE.equals(r.graphStatus())) {
                    graphOk.put(r.index(), true);
                } else {
                    needGraph.add(r);
                }
            }
            if (!needGraph.isEmpty()) {
                List<GraphBuilderService.GraphResult> res = graph.buildGraphDetailed(
                        needGraph.stream().map(r -> MovieJsonMapper.toExtracted(b.p.byIndex.get(r.index()))).toList());
                for (int i = 0; i < needGraph.size(); i++) {
                    RecordState r = needGraph.get(i);
                    GraphBuilderService.GraphResult g = res.get(i);
                    graphOk.put(r.index(), g.ok());
                    store.updateRecord(docId, r.index(), RecordUpdate.graph(g.ok() ? CheckpointStore.DONE
                            : CheckpointStore.FAILED, g.ok() ? null : g.error()));
                }
            }

            updateLiveStage("BUILDING_VECTORS");
            List<RecordState> needVector = new ArrayList<>();
            for (RecordState r : b.selected) {
                if (Boolean.TRUE.equals(graphOk.get(r.index())) && !CheckpointStore.DONE.equals(r.vectorStatus())) {
                    needVector.add(r);
                }
            }
            VectorOutcome vo = writeVectors(docId, b.p, needVector);

            // identity records (cross-PDF duplicate prevention) + final counters
            List<RecordState> after = store.records(docId);
            int processed = 0;
            for (RecordState r : after) {
                if (b.selected.stream().noneMatch(s -> s.index() == r.index())) {
                    continue;
                }
                if (r.complete()) {
                    processed++;
                }
                if (CheckpointStore.DONE.equals(r.graphStatus())) {
                    store.saveIdentity(new IdentityState(r.movieId(), r.title(), r.year(), r.contentFingerprint(),
                            CheckpointStore.DONE, r.complete() ? CheckpointStore.DONE : CheckpointStore.PENDING));
                }
            }
            final int processedNow = processed;
            int already = b.previously;
            JobState counts = store.saveJob(docId, new JobPatch());

            JobPatch patch = new JobPatch();
            patch.lastProcessed = processedNow;
            patch.usage = scope != null ? scope.snapshot() : new long[]{0, 0, 0, 0, -1};
            if (vo.paused) {
                patch.status = "PAUSED_QUOTA_LIMIT";
                patch.message = "The Gemini API limit was reached. Your completed indexing progress has been saved. "
                        + "Upload the same PDF again after the quota becomes available to continue. ("
                        + counts.completedMovies() + " of " + counts.totalMovies() + " movies fully indexed.)";
            } else if (vo.authFailed) {
                patch.status = "FAILED";
                patch.message = "The Gemini API rejected the request (authentication or permission error). "
                        + "Check the API key configuration. Completed progress was saved.";
            } else if (counts.remainingMovies() == 0) {
                patch.status = counts.conflictMovies() > 0 ? "COMPLETED_WITH_CONFLICTS" : "COMPLETED";
                patch.message = processedNow + " movies indexed in this upload. All " + counts.totalMovies()
                        + " movies in this PDF are now processed"
                        + (counts.conflictMovies() > 0 ? " (" + counts.conflictMovies() + " skipped due to conflicts)." : ".");
            } else if (processedNow == 0) {
                patch.status = "FAILED";
                patch.message = "No movie could be fully indexed in this upload. Completed progress was saved; "
                        + "upload the same PDF again to retry.";
            } else {
                patch.status = "PARTIALLY_COMPLETED";
                patch.message = processedNow + " movies indexed successfully. Upload the same PDF again to continue from movie "
                        + counts.nextPendingMovieIndex() + ".";
            }
            JobState js = store.saveJob(docId, patch);
            IndexStatusResponse r = toResponse(js, legacyState(patch.status), "FINISHED", patch.status, b.startedAt,
                    Instant.now(), usage.usage(scope != null ? patch.usage : null, b.selected.size()), validation(b.p.report));
            live.set(r);
            log.info("Batch finished for {}: status={}, processed={}, already={}", docId, patch.status, processedNow, already);
        } catch (Throwable t) {
            log.error("Indexing batch failed", t);
            try {
                JobPatch patch = new JobPatch();
                patch.status = "FAILED";
                patch.message = "Indexing failed: " + ErrorClassifier.safeMessage(t)
                        + ". Completed progress was saved; upload the same PDF again to retry.";
                JobState js = store.saveJob(docId, patch);
                live.set(toResponse(js, "FAILED", "FINISHED", "FAILED", b.startedAt, Instant.now(),
                        usage.usage(scope != null ? scope.snapshot() : null, b.selected.size()), validation(b.p.report)));
            } catch (Throwable inner) {
                log.error("Could not persist failure state", inner);
            }
        } finally {
            if (scope != null) {
                usage.end();
            }
            store.unlock(docId, b.owner);
            busy.set(false);
        }
    }

    private record VectorOutcome(boolean paused, boolean authFailed) {
    }

    /** Embeds + upserts the movies. Retries retryable errors with backoff; never retries daily quota or auth errors. */
    private VectorOutcome writeVectors(String docId, Prepared p, List<RecordState> needs) {
        if (needs.isEmpty()) {
            return new VectorOutcome(false, false);
        }
        List<ExtractedMovie> movies = needs.stream().map(r -> MovieJsonMapper.toExtracted(p.byIndex.get(r.index()))).toList();
        int attempt = 0;
        while (true) {
            try {
                vectors.storeAll(movies);
                needs.forEach(r -> store.updateRecord(docId, r.index(), RecordUpdate.vector(CheckpointStore.DONE, null, false)));
                return new VectorOutcome(false, false);
            } catch (Throwable t) {
                ErrorClassifier.Kind kind = ErrorClassifier.classify(t);
                String err = ErrorClassifier.safeMessage(t);
                attempt++;
                log.warn("Vector write failed ({}), attempt {}: {}", kind, attempt, err);
                if (kind == ErrorClassifier.Kind.QUOTA_EXHAUSTED) {
                    markVectorFailed(docId, needs, err);
                    return new VectorOutcome(true, false);
                }
                if (kind == ErrorClassifier.Kind.AUTH) {
                    markVectorFailed(docId, needs, err);
                    return new VectorOutcome(false, true);
                }
                if ((kind == ErrorClassifier.Kind.RATE_LIMITED || kind == ErrorClassifier.Kind.TRANSIENT)
                        && attempt <= props.embeddingRetries()) {
                    long hint = ErrorClassifier.retryHintMillis(t);
                    if (hint > props.maxProviderWaitMs()) {
                        markVectorFailed(docId, needs, err);
                        return new VectorOutcome(kind == ErrorClassifier.Kind.RATE_LIMITED, false);
                    }
                    long delay = hint > 0 ? hint + random.nextInt(500)
                            : Backoff.delayMillis(attempt, props.retryBaseDelayMs(), props.retryMaxDelayMs(), random);
                    usage.recordRetry();
                    sleeper.accept(delay);
                    continue;
                }
                if (kind == ErrorClassifier.Kind.RATE_LIMITED) {
                    markVectorFailed(docId, needs, err);
                    return new VectorOutcome(true, false);
                }
                if ((kind == ErrorClassifier.Kind.DIMENSION || kind == ErrorClassifier.Kind.OTHER) && needs.size() > 1) {
                    return writeVectorsOneByOne(docId, p, needs);
                }
                markVectorFailed(docId, needs, err);
                return new VectorOutcome(false, false);
            }
        }
    }

    /** Isolates a bad record after a batch failure that is neither retryable nor a quota/auth problem. */
    private VectorOutcome writeVectorsOneByOne(String docId, Prepared p, List<RecordState> needs) {
        for (int i = 0; i < needs.size(); i++) {
            RecordState r = needs.get(i);
            try {
                vectors.storeAll(List.of(MovieJsonMapper.toExtracted(p.byIndex.get(r.index()))));
                store.updateRecord(docId, r.index(), RecordUpdate.vector(CheckpointStore.DONE, null, false));
            } catch (Throwable t) {
                ErrorClassifier.Kind kind = ErrorClassifier.classify(t);
                String err = ErrorClassifier.safeMessage(t);
                if (kind == ErrorClassifier.Kind.QUOTA_EXHAUSTED || kind == ErrorClassifier.Kind.RATE_LIMITED
                        || kind == ErrorClassifier.Kind.AUTH) {
                    markVectorFailed(docId, needs.subList(i, needs.size()), err);
                    return new VectorOutcome(kind != ErrorClassifier.Kind.AUTH, kind == ErrorClassifier.Kind.AUTH);
                }
                store.updateRecord(docId, r.index(), RecordUpdate.vector(CheckpointStore.FAILED, err, true));
            }
        }
        return new VectorOutcome(false, false);
    }

    private void markVectorFailed(String docId, List<RecordState> rs, String err) {
        rs.forEach(r -> store.updateRecord(docId, r.index(), RecordUpdate.vector(CheckpointStore.FAILED, err, true)));
    }

    // ------------------------------------------------------------------ status mapping

    private void updateLiveStage(String stage) {
        live.updateAndGet(l -> l == null ? null : l.toBuilder().stage(stage).build());
    }

    private boolean trackingOn() {
        return props.trackEmbeddings();
    }

    private static String legacyState(String status) {
        return switch (status) {
            case "RUNNING", "VALIDATING" -> "RUNNING";
            case "FAILED", "PAUSED_QUOTA_LIMIT" -> "FAILED";
            case "IDLE" -> "IDLE";
            default -> "DONE";
        };
    }

    private IndexStatusResponse fromJob(JobState js) {
        String status = js.status();
        String message = js.message();
        if ("RUNNING".equals(status) && js.lockedUntilMs() < System.currentTimeMillis() && !busy.get()) {
            status = "FAILED";
            message = "The previous indexing run was interrupted (for example by a restart). Completed progress was saved; "
                    + "upload the same PDF again to continue.";
        }
        long[] snap = trackingOn() ? new long[]{js.lastEmbeddingInputs(), js.lastEmbeddingRequests(),
                js.lastFailedRequests(), js.lastRetries(), js.lastTokens()} : null;
        IndexStatusResponse r = toResponse(js, legacyState(status), "FINISHED", status, null, null, usage.usage(snap, 0), null);
        return r.toBuilder().message(message).build();
    }

    private IndexStatusResponse toResponse(JobState js, String state, String stage, String status, Instant startedAt,
                                           Instant finishedAt, IndexStatusResponse.ApiUsage apiUsage,
                                           IndexStatusResponse.Validation validation) {
        int total = js.totalMovies();
        int completed = js.completedMovies();
        int progress = total == 0 ? 0 : (completed >= total ? 100 : Math.min(99, (int) Math.round(completed * 100.0 / total)));
        boolean canResume = js.remainingMovies() > 0 && !"RUNNING".equals(status);
        return IndexStatusResponse.builder()
                .state(state).stage(stage).status(status)
                .pdfMovieBlocks(total).batchesDone("RUNNING".equals(status) ? 0 : 1).batchesTotal(1)
                .failedBatches(js.failedMovies() > 0 ? 1 : 0).extractedMovies(js.lastProcessed())
                .message(js.message()).startedAt(startedAt).finishedAt(finishedAt)
                .documentId(js.documentId()).filename(js.originalFilename()).totalMovies(total)
                .previouslyCompleted(js.previouslyCompleted()).batchLimit(props.maxMoviesPerUpload())
                .batchStart(js.currentBatchStart()).batchEnd(js.currentBatchEnd())
                .processedThisUpload(js.lastProcessed()).completedMovies(completed)
                .remainingMovies(js.remainingMovies()).nextPendingMovie(js.nextPendingMovieIndex())
                .progressPercentage(progress).graphCompletedMovies(js.graphCompletedMovies())
                .vectorCompletedMovies(js.vectorCompletedMovies()).failedMovies(js.failedMovies())
                .conflictMovies(js.conflictMovies()).canResume(canResume)
                .pdfFingerprint(js.pdfFingerprint()).datasetFingerprint(js.datasetFingerprint())
                .apiUsage(apiUsage).validation(validation).build();
    }

    private static IndexStatusResponse.Validation validation(ValidationReport r) {
        return new IndexStatusResponse.Validation(r.totalDetected(), r.totalValid(), r.totalInvalid(), r.duplicateRecords(),
                r.issues().stream().limit(100)
                        .map(i -> new IndexStatusResponse.Issue(i.recordNumber(), i.field(), i.message())).toList());
    }

    private static void sleepMillis(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @PreDestroy
    void shutdown() {
        worker.shutdownNow();
    }
}
