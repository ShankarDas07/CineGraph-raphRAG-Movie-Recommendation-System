package com.tanti.movie_recommendation_system.indexing;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/** Test double that behaves like the Neo4j store, with explicit "restart" support (same instance = same database). */
public class InMemoryCheckpointStore implements CheckpointStore {

    private static final class Rec {
        int index; String movieId, title, fp, graph = PENDING, vector = PENDING, embedding = PENDING, error; int year, retry;
    }

    private static final class Job {
        String id, pdf, ds, filename, status = "NEW", message = "", batchJson, createdAt = Instant.now().toString(), completedAt;
        int total, lastProcessed, previously; Integer batchStart, batchEnd; long updatedMs = System.nanoTime(), lockedUntil;
        String owner; long[] usage = {0, 0, 0, 0, -1};
        int completed, remaining, conflicts, failed, g, v; Integer next;
    }

    private final Map<String, Job> jobs = new HashMap<>();
    private final Map<String, TreeMap<Integer, Rec>> records = new HashMap<>();
    private final Map<String, IdentityState> identities = new HashMap<>();
    private final Map<String, DailyUsage> usage = new HashMap<>();
    public final Map<String, ExistingGraphMovie> legacyGraph = new HashMap<>();

    @Override
    public synchronized JobState ensureJob(String id, String pdf, String ds, String filename, List<RecordSeed> seeds) {
        Job j = jobs.computeIfAbsent(id, k -> { Job n = new Job(); n.id = id; return n; });
        j.pdf = pdf; j.ds = ds; j.filename = filename; j.total = seeds.size();
        TreeMap<Integer, Rec> rs = records.computeIfAbsent(id, k -> new TreeMap<>());
        for (RecordSeed s : seeds) {
            Rec r = rs.computeIfAbsent(s.index(), k -> new Rec());
            r.index = s.index(); r.movieId = s.movieId(); r.title = s.title(); r.year = s.year(); r.fp = s.contentFingerprint();
        }
        return saveJob(id, new JobPatch());
    }

    @Override
    public synchronized List<RecordState> records(String id) {
        List<RecordState> out = new ArrayList<>();
        records.getOrDefault(id, new TreeMap<>()).values().forEach(r -> out.add(new RecordState(r.index, r.movieId, r.title,
                r.year, r.fp, "VALID", r.graph, r.vector, r.embedding, r.retry, r.error)));
        return out;
    }

    @Override
    public synchronized boolean tryLock(String id, String owner, long leaseMs) {
        Job j = jobs.get(id);
        long now = System.currentTimeMillis();
        if (j.lockedUntil < now || owner.equals(j.owner)) {
            j.owner = owner; j.lockedUntil = now + leaseMs;
            return true;
        }
        return false;
    }

    @Override
    public synchronized void unlock(String id, String owner) {
        Job j = jobs.get(id);
        if (j != null && owner.equals(j.owner)) { j.lockedUntil = 0; j.owner = null; }
    }

    @Override
    public synchronized void updateRecord(String id, int index, RecordUpdate u) {
        Rec r = records.get(id).get(index);
        if (u.graphStatus != null) r.graph = u.graphStatus;
        if (u.vectorStatus != null) r.vector = u.vectorStatus;
        if (u.embeddingStatus != null) r.embedding = u.embeddingStatus;
        if (u.setError) r.error = u.lastError;
        if (u.incrementRetry) r.retry++;
    }

    @Override
    public synchronized JobState saveJob(String id, JobPatch p) {
        Job j = jobs.get(id);
        if (p.status != null) { j.status = p.status; j.updatedMs = System.nanoTime(); if (p.status.startsWith("COMPLETED") || p.status.equals("ALREADY_COMPLETED")) j.completedAt = Instant.now().toString(); }
        if (p.message != null) j.message = p.message;
        if (p.batchStart != null) j.batchStart = p.batchStart;
        if (p.batchEnd != null) j.batchEnd = p.batchEnd;
        if (p.lastProcessed != null) j.lastProcessed = p.lastProcessed;
        if (p.previouslyCompleted != null) j.previously = p.previouslyCompleted;
        if (p.lastBatchJson != null) j.batchJson = p.lastBatchJson;
        if (p.usage != null) j.usage = p.usage.clone();
        List<Rec> rs = new ArrayList<>(records.getOrDefault(id, new TreeMap<>()).values());
        j.completed = (int) rs.stream().filter(r -> DONE.equals(r.graph) && DONE.equals(r.vector)).count();
        j.conflicts = (int) rs.stream().filter(r -> CONFLICT.equals(r.graph)).count();
        j.g = (int) rs.stream().filter(r -> DONE.equals(r.graph)).count();
        j.v = (int) rs.stream().filter(r -> DONE.equals(r.vector)).count();
        j.failed = (int) rs.stream().filter(r -> (FAILED.equals(r.graph) || FAILED.equals(r.vector)) && !(DONE.equals(r.graph) && DONE.equals(r.vector))).count();
        List<Integer> pending = rs.stream().filter(r -> !(DONE.equals(r.graph) && DONE.equals(r.vector)) && !CONFLICT.equals(r.graph)).map(r -> r.index).toList();
        j.remaining = pending.size();
        j.next = pending.stream().min(Comparator.naturalOrder()).orElse(null);
        return snapshot(j);
    }

    private JobState snapshot(Job j) {
        return new JobState(j.id, j.pdf, j.ds, j.filename, j.total, j.completed, j.remaining, j.conflicts, j.failed, j.g, j.v, j.next,
                j.batchStart, j.batchEnd, j.status, j.message, j.lastProcessed, j.previously, j.batchJson, j.usage[0], j.usage[1],
                j.usage[2], j.usage[3], j.usage[4], j.createdAt, Instant.now().toString(), j.completedAt, j.lockedUntil);
    }

    @Override public synchronized Optional<JobState> job(String id) { return Optional.ofNullable(jobs.get(id)).map(this::snapshot); }

    @Override
    public synchronized Optional<JobState> latestJob() {
        return jobs.values().stream().filter(j -> !"NEW".equals(j.status)).max(Comparator.comparingLong(j -> j.updatedMs)).map(this::snapshot);
    }

    @Override public synchronized Optional<IdentityState> identity(String movieId) { return Optional.ofNullable(identities.get(movieId)); }
    @Override public synchronized void saveIdentity(IdentityState i) { identities.put(i.movieId(), i); }

    @Override
    public synchronized DailyUsage addUsage(String day, String purpose, long requests, long inputs, long tokens, long failed) {
        DailyUsage d = usage(day);
        boolean ix = "INDEXING".equals(purpose);
        DailyUsage n = new DailyUsage(day, d.indexingRequests() + (ix ? requests : 0), d.indexingInputs() + (ix ? inputs : 0),
                d.indexingTokens() + (ix ? Math.max(tokens, 0) : 0), d.otherRequests() + (ix ? 0 : requests),
                d.otherInputs() + (ix ? 0 : inputs), d.otherTokens() + (ix ? 0 : Math.max(tokens, 0)), d.failedRequests() + failed);
        usage.put(day, n);
        return n;
    }

    @Override public synchronized DailyUsage usage(String day) { return usage.getOrDefault(day, new DailyUsage(day, 0, 0, 0, 0, 0, 0, 0)); }

    @Override public synchronized Optional<ExistingGraphMovie> existingGraphMovie(String title) { return Optional.ofNullable(legacyGraph.get(title)); }

    /** Test helper: simulate a crash that left a stale RUNNING job and a held lease. */
    public synchronized void forceStatus(String id, String status, long lockedUntil) { Job j = jobs.get(id); j.status = status; j.lockedUntil = lockedUntil; }
}
