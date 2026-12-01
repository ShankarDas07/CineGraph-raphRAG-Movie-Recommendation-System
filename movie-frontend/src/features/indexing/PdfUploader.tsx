import { CheckCircle2, FileText, Loader2, ShieldCheck, Upload, X } from "lucide-react";
import { useRef, useState, type DragEvent } from "react";
import { toast } from "sonner";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card";
import { LIMITS } from "@/lib/env";
import { formatBytes } from "@/lib/format";
import { cn } from "@/lib/utils";
import { useAppDispatch, useAppSelector } from "@/store/hooks";
import { setValidation, startPdfIndexing, validatePdfOnly } from "@/store/slices/indexSlice";

function validate(file: File): string | null {
  if (!file.name.toLowerCase().endsWith(".pdf")) return "Only .pdf files are supported.";
  if (file.size === 0) return "The selected file is empty.";
  if (file.size > LIMITS.pdfMaxBytes) return `File is too large (${formatBytes(file.size)}). Maximum is ${formatBytes(LIMITS.pdfMaxBytes)}.`;
  return null;
}

export function PdfUploader() {
  const dispatch = useAppDispatch();
  const submitting = useAppSelector((s) => s.index.submitting === "pdf");
  const validating = useAppSelector((s) => s.index.submitting === "validate");
  const running = useAppSelector((s) => s.index.status?.state === "RUNNING");
  const canResume = useAppSelector((s) => s.index.status?.canResume === true);
  const batchLimit = useAppSelector((s) => s.index.status?.batchLimit ?? LIMITS.moviesMaxPerRequest);
  const validation = useAppSelector((s) => s.index.validation);
  const dryRun = useAppSelector((s) => s.index.dryRun);
  const [file, setFile] = useState<File | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [dragging, setDragging] = useState(false);
  const inputRef = useRef<HTMLInputElement>(null);

  function pick(f: File | undefined) {
    if (!f) return;
    const problem = validate(f);
    setError(problem);
    setFile(problem ? null : f);
    dispatch(setValidation(null));
  }

  function onDrop(e: DragEvent<HTMLDivElement>) {
    e.preventDefault();
    setDragging(false);
    pick(e.dataTransfer.files[0]);
  }

  async function start() {
    if (!file) return;
    try {
      const res = await dispatch(startPdfIndexing(file)).unwrap();
      if (res.status === "ALREADY_COMPLETED") {
        toast.info("Already indexed", { description: res.message ?? "No additional embedding API requests were made." });
      } else {
        toast.success("PDF indexing started", { description: "Progress updates appear in the status panel." });
      }
      setFile(null);
      if (inputRef.current) inputRef.current.value = "";
    } catch (err) {
      toast.error("Could not start indexing", { description: typeof err === "string" ? err : "Unexpected error" });
    }
  }

  async function checkOnly() {
    if (!file) return;
    try {
      const res = await dispatch(validatePdfOnly(file)).unwrap();
      toast.success("PDF is valid", { description: `${res.totalMovies ?? 0} movie records found. Nothing was indexed.` });
    } catch (err) {
      toast.error("PDF is not valid", { description: typeof err === "string" ? err : "Unexpected error" });
    }
  }

  return (
    <Card>
      <CardHeader>
        <CardTitle>Index a movies PDF</CardTitle>
        <CardDescription>
          POST /api/v1/index/pdf - the PDF is parsed and validated on the server without AI. Up to {batchLimit} pending movies are indexed per upload; upload the same PDF again to continue.
        </CardDescription>
      </CardHeader>
      <CardContent className="space-y-4">
        <div
          onDragOver={(e) => {
            e.preventDefault();
            setDragging(true);
          }}
          onDragLeave={() => setDragging(false)}
          onDrop={onDrop}
          className={cn(
            "flex flex-col items-center gap-3 rounded-md border-2 border-dashed p-8 text-center transition-colors",
            dragging ? "border-primary bg-muted" : "border-input",
          )}
        >
          <Upload className="size-8" aria-hidden />
          <p className="text-sm text-muted-foreground">Drag & drop a PDF here, or</p>
          <Button variant="outline" onClick={() => inputRef.current?.click()}>
            Choose file
          </Button>
          <input
            ref={inputRef}
            type="file"
            accept="application/pdf,.pdf"
            className="sr-only"
            aria-label="PDF file"
            onChange={(e) => pick(e.target.files?.[0])}
          />
          <p className="text-xs text-muted-foreground">.pdf only · up to {formatBytes(LIMITS.pdfMaxBytes)}</p>
        </div>

        {error ? (
          <p role="alert" className="text-sm text-destructive">
            {error}
          </p>
        ) : null}

        {validation && validation.errors.length > 0 ? (
          <div role="alert" className="rounded-md border border-destructive p-3 text-sm text-destructive">
            <p className="font-medium">
              Validation failed: {validation.totalInvalid} of {validation.totalDetected} records invalid
              {validation.duplicateRecords > 0 ? `, ${validation.duplicateRecords} duplicate` : ""}.
            </p>
            <ul className="mt-2 max-h-48 list-disc space-y-1 overflow-auto pl-5 text-xs">
              {validation.errors.map((e, i) => (
                <li key={i}>{e.message}</li>
              ))}
            </ul>
          </div>
        ) : null}

        {dryRun ? (
          <div className="flex items-start gap-3 rounded-md border bg-muted p-3 text-sm">
            <CheckCircle2 className="mt-0.5 size-5 shrink-0" aria-hidden />
            <p>
              Valid PDF with <b>{dryRun.totalMovies ?? 0}</b> movie records.
              {dryRun.completedMovies ? ` ${dryRun.completedMovies} already indexed, ${dryRun.remainingMovies ?? 0} remaining.` : ""}
            </p>
          </div>
        ) : null}

        {file ? (
          <div className="flex items-center gap-3 rounded-md border bg-muted p-3">
            <FileText className="size-5 shrink-0" />
            <div className="min-w-0 flex-1">
              <p className="truncate text-sm font-medium">{file.name}</p>
              <p className="text-xs text-muted-foreground">{formatBytes(file.size)}</p>
            </div>
            <Button variant="ghost" size="icon" aria-label="Remove file" onClick={() => {
                setFile(null);
                dispatch(setValidation(null));
              }}>
              <X />
            </Button>
          </div>
        ) : null}

        {running ? <p className="text-sm text-muted-foreground">A job is already running. Wait for it to finish before starting another.</p> : null}

        <div className="flex flex-col gap-3 sm:flex-row">
          <Button className="w-full sm:w-auto" disabled={!file || submitting || validating || running} onClick={() => void start()}>
            {submitting ? <Loader2 className="animate-spin" /> : <Upload />}
            {submitting ? "Uploading…" : canResume ? "Upload same PDF to continue" : "Upload & start indexing"}
          </Button>
          <Button variant="outline" className="w-full sm:w-auto" disabled={!file || submitting || validating || running} onClick={() => void checkOnly()}>
            {validating ? <Loader2 className="animate-spin" /> : <ShieldCheck />}
            {validating ? "Checking…" : "Validate only"}
          </Button>
        </div>
      </CardContent>
    </Card>
  );
}
