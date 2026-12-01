package com.tanti.movie_recommendation_system.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import com.tanti.movie_recommendation_system.indexing.CheckpointStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Record;
import org.neo4j.driver.Session;
import org.neo4j.driver.Value;
import org.neo4j.driver.types.Node;
import org.springframework.stereotype.Service;

/**
 * Persists indexing progress in the existing Neo4j database under separate labels
 * (IdxJob, IdxMovie, IdxMovieIdentity, IdxUsageDay) with NO relationships to the movie graph.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class Neo4jCheckpointStore implements CheckpointStore {

    private final Driver driver;
    private final AtomicBoolean schemaReady = new AtomicBoolean(false);

    private void ensureSchema() {
        if (schemaReady.get()) {
            return;
        }
        String[] ddl = {
                "CREATE CONSTRAINT idx_job_id IF NOT EXISTS FOR (j:IdxJob) REQUIRE j.documentId IS UNIQUE",
                "CREATE CONSTRAINT idx_movie_rec IF NOT EXISTS FOR (r:IdxMovie) REQUIRE (r.documentId, r.recordIndex) IS UNIQUE",
                "CREATE CONSTRAINT idx_identity IF NOT EXISTS FOR (i:IdxMovieIdentity) REQUIRE i.movieId IS UNIQUE",
                "CREATE CONSTRAINT idx_usage_day IF NOT EXISTS FOR (u:IdxUsageDay) REQUIRE u.day IS UNIQUE"};
        try (Session s = driver.session()) {
            for (String q : ddl) {
                try {
                    s.run(q).consume();
                } catch (Exception e) {
                    log.warn("Checkpoint schema statement failed (continuing): {}", e.getMessage());
                }
            }
        }
        schemaReady.set(true);
    }

    private static String now() {
        return Instant.now().toString();
    }

    @Override
    public JobState ensureJob(String documentId, String pdfFp, String datasetFp, String filename, List<RecordSeed> seeds) {
        ensureSchema();
        List<Map<String, Object>> seedMaps = new ArrayList<>();
        for (RecordSeed s : seeds) {
            Map<String, Object> m = new HashMap<>();
            m.put("index", s.index());
            m.put("movieId", s.movieId());
            m.put("title", s.title());
            m.put("year", s.year());
            m.put("fp", s.contentFingerprint());
            seedMaps.add(m);
        }
        String now = now();
        long nowMs = System.currentTimeMillis();
        try (Session session = driver.session()) {
            session.executeWrite(tx -> {
                Map<String, Object> p = new HashMap<>();
                p.put("id", documentId);
                p.put("pdf", pdfFp);
                p.put("ds", datasetFp);
                p.put("fn", filename);
                p.put("total", seeds.size());
                p.put("now", now);
                p.put("nowMs", nowMs);
                tx.run("""
                        MERGE (j:IdxJob {documentId: $id})
                        ON CREATE SET j.createdAt = $now, j.status = 'NEW', j.completedMovies = 0, j.lockedUntilMs = 0
                        SET j.pdfFingerprint = $pdf, j.datasetFingerprint = $ds, j.originalFilename = $fn,
                            j.totalMovies = $total, j.updatedAt = $now, j.updatedAtMs = coalesce(j.updatedAtMs, $nowMs)""", p).consume();
                Map<String, Object> q = new HashMap<>();
                q.put("id", documentId);
                q.put("seeds", seedMaps);
                q.put("now", now);
                tx.run("""
                        UNWIND $seeds AS s
                        MERGE (r:IdxMovie {documentId: $id, recordIndex: s.index})
                        ON CREATE SET r.graphStatus = 'PENDING', r.vectorStatus = 'PENDING', r.embeddingStatus = 'PENDING',
                                      r.validationStatus = 'VALID', r.retryCount = 0, r.createdAt = $now
                        SET r.movieId = s.movieId, r.title = s.title, r.year = s.year, r.contentFingerprint = s.fp,
                            r.updatedAt = $now""", q).consume();
                return null;
            });
        }
        // recompute counters without changing status
        return saveJob(documentId, new JobPatch());
    }

    @Override
    public List<RecordState> records(String documentId) {
        ensureSchema();
        try (Session s = driver.session()) {
            return s.executeRead(tx -> tx.run("MATCH (r:IdxMovie {documentId: $id}) RETURN r ORDER BY r.recordIndex",
                    Map.of("id", documentId)).list(rec -> toRecord(rec.get("r").asNode())));
        }
    }

    @Override
    public boolean tryLock(String documentId, String owner, long leaseMs) {
        ensureSchema();
        long now = System.currentTimeMillis();
        try (Session s = driver.session()) {
            return s.executeWrite(tx -> {
                // The first SET takes the node write lock, so the WHERE that follows sees the latest committed lease.
                Record r = tx.run("""
                        MATCH (j:IdxJob {documentId: $id})
                        SET j.lockTouch = $now
                        WITH j WHERE coalesce(j.lockedUntilMs, 0) < $now OR j.lockOwner = $owner
                        SET j.lockOwner = $owner, j.lockedUntilMs = $until
                        RETURN count(j) AS n""",
                        Map.of("id", documentId, "owner", owner, "now", now, "until", now + leaseMs)).single();
                return r.get("n").asLong() == 1;
            });
        }
    }

    @Override
    public void unlock(String documentId, String owner) {
        try (Session s = driver.session()) {
            s.executeWrite(tx -> tx.run("""
                    MATCH (j:IdxJob {documentId: $id}) WHERE j.lockOwner = $owner
                    SET j.lockedUntilMs = 0, j.lockOwner = null""",
                    Map.of("id", documentId, "owner", owner)).consume());
        } catch (Exception e) {
            log.warn("Could not release lock for {}: {}", documentId, e.getMessage());
        }
    }

    @Override
    public void updateRecord(String documentId, int index, RecordUpdate u) {
        Map<String, Object> props = new HashMap<>();
        if (u.graphStatus != null) props.put("graphStatus", u.graphStatus);
        if (u.vectorStatus != null) props.put("vectorStatus", u.vectorStatus);
        if (u.embeddingStatus != null) props.put("embeddingStatus", u.embeddingStatus);
        if (u.setError) props.put("lastError", u.lastError);
        props.put("updatedAt", now());
        try (Session s = driver.session()) {
            s.executeWrite(tx -> tx.run("""
                    MATCH (r:IdxMovie {documentId: $id, recordIndex: $idx})
                    SET r += $props, r.retryCount = coalesce(r.retryCount, 0) + $inc""",
                    Map.of("id", documentId, "idx", index, "props", props, "inc", u.incrementRetry ? 1 : 0)).consume());
        }
    }

    @Override
    public JobState saveJob(String documentId, JobPatch p) {
        Map<String, Object> props = new HashMap<>();
        if (p.status != null) {
            props.put("status", p.status);
            if ("COMPLETED".equals(p.status) || "ALREADY_COMPLETED".equals(p.status)
                    || "COMPLETED_WITH_CONFLICTS".equals(p.status)) {
                props.put("completedAt", now());
            }
        }
        if (p.message != null) props.put("message", p.message);
        if (p.batchStart != null) props.put("currentBatchStart", p.batchStart);
        if (p.batchEnd != null) props.put("currentBatchEnd", p.batchEnd);
        if (p.lastProcessed != null) props.put("lastProcessed", p.lastProcessed);
        if (p.previouslyCompleted != null) props.put("previouslyCompleted", p.previouslyCompleted);
        if (p.lastBatchJson != null) props.put("lastBatchJson", p.lastBatchJson);
        if (p.usage != null) {
            props.put("lastEmbeddingInputs", p.usage[0]);
            props.put("lastEmbeddingRequests", p.usage[1]);
            props.put("lastFailedRequests", p.usage[2]);
            props.put("lastRetries", p.usage[3]);
            props.put("lastTokens", p.usage[4]);
        }
        if (p.status != null || p.message != null) {
            props.put("updatedAtMs", System.currentTimeMillis());
        }
        try (Session s = driver.session()) {
            return s.executeWrite(tx -> {
                Record r = tx.run("""
                        MATCH (j:IdxJob {documentId: $id})
                        OPTIONAL MATCH (r:IdxMovie {documentId: $id})
                        WITH j, collect(r) AS rs
                        WITH j, rs,
                             size([x IN rs WHERE x.graphStatus = 'DONE' AND x.vectorStatus = 'DONE']) AS done,
                             size([x IN rs WHERE x.graphStatus = 'CONFLICT']) AS conflicts,
                             size([x IN rs WHERE x.graphStatus = 'DONE']) AS g,
                             size([x IN rs WHERE x.vectorStatus = 'DONE']) AS v,
                             size([x IN rs WHERE (x.graphStatus = 'FAILED' OR x.vectorStatus = 'FAILED')
                                   AND NOT (x.graphStatus = 'DONE' AND x.vectorStatus = 'DONE')]) AS failed,
                             [x IN rs WHERE NOT (x.graphStatus = 'DONE' AND x.vectorStatus = 'DONE')
                                   AND x.graphStatus <> 'CONFLICT' | x.recordIndex] AS pending
                        SET j += $props,
                            j.completedMovies = done, j.conflictMovies = conflicts, j.graphCompletedMovies = g,
                            j.vectorCompletedMovies = v, j.failedMovies = failed, j.remainingMovies = size(pending),
                            j.nextPendingMovieIndex = CASE WHEN size(pending) = 0 THEN null
                                ELSE reduce(m = pending[0], i IN pending | CASE WHEN i < m THEN i ELSE m END) END,
                            j.updatedAt = $now
                        RETURN j""", Map.of("id", documentId, "props", props, "now", now())).single();
                return toJob(r.get("j").asNode());
            });
        }
    }

    @Override
    public Optional<JobState> job(String documentId) {
        ensureSchema();
        try (Session s = driver.session()) {
            return s.executeRead(tx -> tx.run("MATCH (j:IdxJob {documentId: $id}) RETURN j",
                    Map.of("id", documentId)).list(r -> toJob(r.get("j").asNode())).stream().findFirst());
        }
    }

    @Override
    public Optional<JobState> latestJob() {
        ensureSchema();
        try (Session s = driver.session()) {
            return s.executeRead(tx -> tx.run("""
                    MATCH (j:IdxJob) WHERE j.status <> 'NEW'
                    RETURN j ORDER BY j.updatedAtMs DESC LIMIT 1""").list(r -> toJob(r.get("j").asNode())).stream().findFirst());
        }
    }

    @Override
    public Optional<IdentityState> identity(String movieId) {
        ensureSchema();
        try (Session s = driver.session()) {
            return s.executeRead(tx -> tx.run("MATCH (i:IdxMovieIdentity {movieId: $id}) RETURN i",
                    Map.of("id", movieId)).list(r -> {
                Node n = r.get("i").asNode();
                return new IdentityState(movieId, n.get("title").asString(""), n.get("year").asInt(0),
                        n.get("contentFingerprint").asString(""), n.get("graphStatus").asString(PENDING),
                        n.get("vectorStatus").asString(PENDING));
            }).stream().findFirst());
        }
    }

    @Override
    public void saveIdentity(IdentityState i) {
        ensureSchema();
        try (Session s = driver.session()) {
            Map<String, Object> p = new HashMap<>();
            p.put("id", i.movieId());
            p.put("title", i.title());
            p.put("year", i.year());
            p.put("fp", i.contentFingerprint());
            p.put("g", i.graphStatus());
            p.put("v", i.vectorStatus());
            p.put("now", now());
            s.executeWrite(tx -> tx.run("""
                    MERGE (i:IdxMovieIdentity {movieId: $id})
                    SET i.title = $title, i.year = $year, i.contentFingerprint = $fp,
                        i.graphStatus = $g, i.vectorStatus = $v, i.updatedAt = $now""", p).consume());
        }
    }

    @Override
    public DailyUsage addUsage(String day, String purpose, long requests, long inputs, long tokens, long failed) {
        ensureSchema();
        boolean indexing = "INDEXING".equals(purpose);
        Map<String, Object> p = new HashMap<>();
        p.put("day", day);
        p.put("ir", indexing ? requests : 0L);
        p.put("ii", indexing ? inputs : 0L);
        p.put("it", indexing ? Math.max(tokens, 0) : 0L);
        p.put("or", indexing ? 0L : requests);
        p.put("oi", indexing ? 0L : inputs);
        p.put("ot", indexing ? 0L : Math.max(tokens, 0));
        p.put("f", failed);
        try (Session s = driver.session()) {
            return s.executeWrite(tx -> toUsage(day, tx.run("""
                    MERGE (u:IdxUsageDay {day: $day})
                    SET u.indexingRequests = coalesce(u.indexingRequests, 0) + $ir,
                        u.indexingInputs = coalesce(u.indexingInputs, 0) + $ii,
                        u.indexingTokens = coalesce(u.indexingTokens, 0) + $it,
                        u.otherRequests = coalesce(u.otherRequests, 0) + $or,
                        u.otherInputs = coalesce(u.otherInputs, 0) + $oi,
                        u.otherTokens = coalesce(u.otherTokens, 0) + $ot,
                        u.failedRequests = coalesce(u.failedRequests, 0) + $f
                    RETURN u""", p).single().get("u")));
        }
    }

    @Override
    public DailyUsage usage(String day) {
        ensureSchema();
        try (Session s = driver.session()) {
            return s.executeRead(tx -> {
                List<Record> rs = tx.run("MATCH (u:IdxUsageDay {day: $day}) RETURN u", Map.of("day", day)).list();
                return rs.isEmpty() ? new DailyUsage(day, 0, 0, 0, 0, 0, 0, 0) : toUsage(day, rs.get(0).get("u"));
            });
        }
    }

    @Override
    public Optional<ExistingGraphMovie> existingGraphMovie(String title) {
        try (Session s = driver.session()) {
            return s.executeRead(tx -> tx.run("""
                    MATCH (m:Movie {title: $t})
                    OPTIONAL MATCH (d:Director)-[:DIRECTED]->(m)
                    RETURN m.year AS year, collect(d.name) AS directors LIMIT 1""",
                    Map.of("t", title)).list(r -> new ExistingGraphMovie(title, r.get("year").asInt(0),
                    r.get("directors").asList(Value::asString))).stream().findFirst());
        }
    }

    // ---- mapping helpers ----

    private static DailyUsage toUsage(String day, Value v) {
        Node n = v.asNode();
        return new DailyUsage(day, n.get("indexingRequests").asLong(0), n.get("indexingInputs").asLong(0),
                n.get("indexingTokens").asLong(0), n.get("otherRequests").asLong(0), n.get("otherInputs").asLong(0),
                n.get("otherTokens").asLong(0), n.get("failedRequests").asLong(0));
    }

    private static RecordState toRecord(Node n) {
        return new RecordState(n.get("recordIndex").asInt(), n.get("movieId").asString(""), n.get("title").asString(""),
                n.get("year").asInt(0), n.get("contentFingerprint").asString(""), n.get("validationStatus").asString("VALID"),
                n.get("graphStatus").asString(PENDING), n.get("vectorStatus").asString(PENDING),
                n.get("embeddingStatus").asString(PENDING), n.get("retryCount").asInt(0), n.get("lastError").asString(null));
    }

    private static Integer optInt(Node n, String k) {
        return n.get(k).isNull() ? null : n.get(k).asInt();
    }

    private static JobState toJob(Node n) {
        return new JobState(n.get("documentId").asString(), n.get("pdfFingerprint").asString(""),
                n.get("datasetFingerprint").asString(""), n.get("originalFilename").asString(""),
                n.get("totalMovies").asInt(0), n.get("completedMovies").asInt(0), n.get("remainingMovies").asInt(0),
                n.get("conflictMovies").asInt(0), n.get("failedMovies").asInt(0), n.get("graphCompletedMovies").asInt(0),
                n.get("vectorCompletedMovies").asInt(0), optInt(n, "nextPendingMovieIndex"),
                optInt(n, "currentBatchStart"), optInt(n, "currentBatchEnd"), n.get("status").asString("NEW"),
                n.get("message").asString(""), n.get("lastProcessed").asInt(0), n.get("previouslyCompleted").asInt(0),
                n.get("lastBatchJson").asString(null), n.get("lastEmbeddingInputs").asLong(0),
                n.get("lastEmbeddingRequests").asLong(0), n.get("lastFailedRequests").asLong(0),
                n.get("lastRetries").asLong(0), n.get("lastTokens").asLong(-1), n.get("createdAt").asString(""),
                n.get("updatedAt").asString(""), n.get("completedAt").asString(null), n.get("lockedUntilMs").asLong(0));
    }
}
