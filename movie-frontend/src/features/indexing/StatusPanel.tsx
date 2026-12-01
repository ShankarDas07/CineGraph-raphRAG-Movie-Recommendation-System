import { CheckCircle2, CircleDot, Download, Loader2, RefreshCw, XCircle } from "lucide-react";
import { useEffect, useState } from "react";
import { toast } from "sonner";
import { api } from "@/api/endpoints";
import type { IndexStatus, IndexStatusCode } from "@/api/types";
import { ErrorState } from "@/components/common/ErrorState";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { Progress } from "@/components/ui/progress";
import { formatDateTime, formatDuration, formatNumber } from "@/lib/format";
import { errorMessage } from "@/lib/errors";
import { cn } from "@/lib/utils";
import { useAppDispatch, useAppSelector } from "@/store/hooks";
import { fetchIndexStatus } from "@/store/slices/indexSlice";

/** PDF jobs are parsed and validated before the job starts, so that step is always finished while a job is visible. */
const PDF_STAGES = [
  { key: "VALIDATED", label: "Validate PDF" },
  { key: "BUILDING_GRAPH", label: "Neo4j graph" },
  { key: "BUILDING_VECTORS", label: "Pinecone vectors" },
  { key: "FINISHED", label: "Finished" },
];
const JSON_STAGES = [
  { key: "LOADED_JSON", label: "Load JSON" },
  { key: "BUILDING_GRAPH", label: "Neo4j graph" },
  { key: "BUILDING_VECTORS", label: "Pinecone vectors" },
  { key: "FINISHED", label: "Finished" },
];

type BadgeVariant = "outline" | "warning" | "success" | "destructive" | "default";
const STATUS_BADGE: Record<IndexStatusCode, { variant: BadgeVariant; label: string }> = {
  IDLE: { variant: "outline", label: "Idle" },
  VALIDATING: { variant: "warning", label: "Validating" },
  VALIDATED: { variant: "default", label: "Validated" },
  RUNNING: { variant: "warning", label: "Running" },
  PARTIALLY_COMPLETED: { variant: "default", label: "Partially completed" },
  COMPLETED: { variant: "success", label: "Completed" },
  COMPLETED_WITH_CONFLICTS: { variant: "default", label: "Completed with conflicts" },
  ALREADY_COMPLETED: { variant: "success", label: "Already completed" },
  PAUSED_QUOTA_LIMIT: { variant: "destructive", label: "Paused (quota limit)" },
  FAILED: { variant: "destructive", label: "Failed" },
};
const STATE_FALLBACK: Record<string, IndexStatusCode> = { IDLE: "IDLE", RUNNING: "RUNNING", DONE: "COMPLETED", FAILED: "FAILED" };

function codeOf(s: IndexStatus | null): IndexStatusCode {
  return (s?.status as IndexStatusCode | null | undefined) ?? STATE_FALLBACK[s?.state ?? "IDLE"] ?? "IDLE";
}

function Counter({ label, value }: { label: string; value: string | number }) {
  return (
    <div className="rounded-md border bg-muted p-3">
      <p className="text-xs text-muted-foreground">{label}</p>
      <p className="text-xl font-bold tabular-nums">{typeof value === "number" ? formatNumber(value) : value}</p>
    </div>
  );
}

export function StatusPanel() {
  const dispatch = useAppDispatch();
  const status = useAppSelector((s) => s.index.status);
  const error = useAppSelector((s) => s.index.statusError);
  const [now, setNow] = useState(() => Date.now());
  const [downloading, setDownloading] = useState(false);
  const running = status?.state === "RUNNING";

  useEffect(() => {
    if (!running) return;
    const id = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(id);
  }, [running]);

  const code = codeOf(status);
  const badge = STATUS_BADGE[code] ?? STATUS_BADGE.IDLE;
  const isPdf = Boolean(status?.documentId);
  const stages = isPdf ? PDF_STAGES : JSON_STAGES;
  const started = status?.startedAt ? new Date(status.startedAt).getTime() : null;
  const finished = status?.finishedAt ? new Date(status.finishedAt).getTime() : null;
  const elapsed = started ? (finished ?? now) - started : null;
  const stageIndex = stages.findIndex((s) => s.key === status?.stage);
  const total = status?.totalMovies ?? 0;
  const percent = isPdf ? (status?.progressPercentage ?? 0) : status && status.batchesTotal > 0 ? Math.round((status.batchesDone / status.batchesTotal) * 100) : 0;
  const finishedOk = status?.state === "DONE";
  const u = status?.apiUsage;

  async function downloadBatch() {
    if (!status?.documentId) return;
    setDownloading(true);
    try {
      const blob = await api.downloadBatchJson(status.documentId);
      const url = URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = url;
      a.download = "processed-batch.json";
      a.click();
      URL.revokeObjectURL(url);
    } catch (err) {
      toast.error("Could not download the batch JSON", { description: errorMessage(err) });
    } finally {
      setDownloading(false);
    }
  }

  return (
    <Card>
      <CardHeader className="flex-row items-start justify-between gap-3 space-y-0">
        <div>
          <CardTitle>Indexing job</CardTitle>
          <CardDescription>Live status from GET /api/v1/index/status</CardDescription>
        </div>
        <Badge variant={badge.variant} className="shrink-0">
          {running ? <Loader2 className="size-3 animate-spin" /> : null}
          {badge.label}
        </Badge>
      </CardHeader>
      <CardContent className="space-y-5">
        {error ? <ErrorState title="Could not load status" message={error} /> : null}

        {!status && !error ? <p className="text-sm text-muted-foreground">Loading status…</p> : null}

        {status ? (
          <>
            {status.filename ? <p className="truncate text-sm font-medium">{status.filename}</p> : null}

            <ol className="grid grid-cols-2 gap-2" aria-label="Pipeline stages">
              {stages.map((st, i) => {
                const done = (finishedOk && status.stage === "FINISHED") || (isPdf && i === 0 && code !== "IDLE") || (stageIndex >= 0 && i < stageIndex);
                const current = running && i === stageIndex;
                const failed = status.state === "FAILED" && i === stageIndex;
                return (
                  <li
                    key={st.key}
                    className={cn(
                      "flex items-center gap-2 rounded-md border px-2.5 py-2 text-xs",
                      current && "border-dashed border-foreground font-medium",
                      done && "border-foreground bg-muted font-medium",
                      failed && "border-destructive text-destructive",
                      !current && !done && !failed && "text-muted-foreground",
                    )}
                  >
                    {failed ? <XCircle className="size-4" /> : done ? <CheckCircle2 className="size-4" /> : current ? <Loader2 className="size-4 animate-spin" /> : <CircleDot className="size-4" />}
                    {st.label}
                  </li>
                );
              })}
            </ol>

            {isPdf || status.batchesTotal > 0 ? (
              <div>
                <div className="mb-1.5 flex justify-between text-xs text-muted-foreground">
                  <span>{isPdf ? `Overall progress ${formatNumber(status.completedMovies ?? 0)}/${formatNumber(total)} movies` : `Batches ${status.batchesDone}/${status.batchesTotal}`}</span>
                  <span className="tabular-nums">{percent}%</span>
                </div>
                <Progress value={percent} aria-label="Indexing progress" />
              </div>
            ) : running ? (
              <Progress indeterminate aria-label="Working" />
            ) : null}

            {isPdf ? (
              <div className="grid grid-cols-2 gap-3">
                <Counter label="Total movies" value={total} />
                <Counter label="Previously indexed" value={status.previouslyCompleted ?? 0} />
                <Counter label="Current batch" value={status.batchStart ? `${status.batchStart}–${status.batchEnd}` : "-"} />
                <Counter label="Max per upload" value={status.batchLimit ?? "-"} />
                <Counter label="Indexed this upload" value={status.processedThisUpload ?? 0} />
                <Counter label="Failed" value={status.failedMovies ?? 0} />
                <Counter label="Remaining" value={status.remainingMovies ?? 0} />
                <Counter label="Next movie" value={status.nextPendingMovie ?? "-"} />
                <Counter label="Neo4j graph" value={`${status.graphCompletedMovies ?? 0}/${total}`} />
                <Counter label="Pinecone vectors" value={`${status.vectorCompletedMovies ?? 0}/${total}`} />
                {(status.conflictMovies ?? 0) > 0 ? <Counter label="Conflicts (skipped)" value={status.conflictMovies ?? 0} /> : null}
              </div>
            ) : (
              <div className="grid grid-cols-2 gap-3">
                <Counter label="Movies" value={status.extractedMovies} />
                <Counter label="Failed batches" value={status.failedBatches} />
              </div>
            )}

            {status.message ? (
              <p className={cn("break-words rounded-md border px-3 py-2 text-sm", status.state === "FAILED" ? "border-destructive" : "bg-muted")}>{status.message}</p>
            ) : null}

            {isPdf && status.canResume ? (
              <p className="text-sm text-muted-foreground">
                To control embedding API usage, only {status.batchLimit ?? 10} movies are processed per upload. Upload the same PDF again to continue from movie {status.nextPendingMovie ?? "-"}.
              </p>
            ) : null}

            {isPdf && u ? (
              <div className="rounded-md border p-3">
                <p className="mb-2 text-xs font-medium uppercase text-muted-foreground">Gemini embedding usage (this application)</p>
                <dl className="grid grid-cols-2 gap-x-4 gap-y-1 text-xs">
                  <dt className="text-muted-foreground">Inputs (this batch)</dt>
                  <dd className="text-right tabular-nums">{u.embeddingInputs ?? "n/a"}</dd>
                  <dt className="text-muted-foreground">API requests (this batch)</dt>
                  <dd className="text-right tabular-nums">{u.embeddingRequests ?? "n/a"}</dd>
                  <dt className="text-muted-foreground">Retries / failed</dt>
                  <dd className="text-right tabular-nums">{u.retryAttempts ?? "n/a"} / {u.failedRequests ?? "n/a"}</dd>
                  <dt className="text-muted-foreground">Tokens</dt>
                  <dd className="text-right tabular-nums">{u.tokensConsumed ?? "not reported"}</dd>
                  <dt className="text-muted-foreground">Requests today (tracked)</dt>
                  <dd className="text-right tabular-nums">{u.dailyRequestsUsed ?? "n/a"}</dd>
                  <dt className="text-muted-foreground">Quota used</dt>
                  <dd className="text-right tabular-nums">{u.quotaUsagePercentage != null ? `${u.quotaUsagePercentage}% (estimate)` : "not available"}</dd>
                </dl>
                {u.quotaUsagePercentage != null ? <Progress className="mt-2" value={Math.min(100, u.quotaUsagePercentage)} aria-label="Estimated quota usage" /> : null}
                {u.note ? <p className="mt-2 text-xs text-muted-foreground">{u.note}</p> : null}
              </div>
            ) : null}

            <div className="flex flex-wrap gap-2">
              <Button variant="outline" size="sm" onClick={() => void dispatch(fetchIndexStatus())}>
                <RefreshCw /> Refresh status
              </Button>
              {isPdf ? (
                <Button variant="outline" size="sm" disabled={downloading} onClick={() => void downloadBatch()}>
                  {downloading ? <Loader2 className="animate-spin" /> : <Download />} Download batch JSON
                </Button>
              ) : null}
            </div>

            <dl className="grid grid-cols-1 gap-2 text-xs text-muted-foreground sm:grid-cols-3">
              <div>
                <dt>Started</dt>
                <dd className="text-foreground">{formatDateTime(status.startedAt)}</dd>
              </div>
              <div>
                <dt>Finished</dt>
                <dd className="text-foreground">{formatDateTime(status.finishedAt)}</dd>
              </div>
              <div>
                <dt>Elapsed</dt>
                <dd className="text-foreground">{elapsed !== null ? formatDuration(elapsed) : "-"}</dd>
              </div>
            </dl>
          </>
        ) : null}
      </CardContent>
    </Card>
  );
}
