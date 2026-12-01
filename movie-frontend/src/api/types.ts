/**
 * TypeScript mirrors of the backend DTOs (com.shankar.movierec.dto.* / entity.ExtractedMovie).
 * Jackson serialises null fields, so nullable fields are typed `| null`.
 */

export type QueryType = "factual" | "similarity" | "descriptive";
export type QueryMode = "auto" | QueryType;

/** QueryResponse */
export interface QueryResponse {
  question: string;
  type: string;
  reasoning: string | null;
  answer: string;
  /** Only populated for factual queries: plan, cypher, params, rowCount, rows. */
  debug: Record<string, unknown> | null;
}

/**
 * IndexStatusResponse. `state` keeps the original vocabulary (old clients); `status` carries the detailed outcome.
 * Every field added by the checkpoint-based PDF indexing is optional: JSON jobs and old backends omit them.
 */
export type IndexState = "IDLE" | "RUNNING" | "DONE" | "FAILED";

export type IndexStatusCode =
  | "IDLE"
  | "VALIDATING"
  | "VALIDATED"
  | "RUNNING"
  | "PARTIALLY_COMPLETED"
  | "COMPLETED"
  | "COMPLETED_WITH_CONFLICTS"
  | "ALREADY_COMPLETED"
  | "PAUSED_QUOTA_LIMIT"
  | "FAILED";

export interface ApiUsage {
  embeddingInputs: number | null;
  embeddingRequests: number | null;
  failedRequests: number | null;
  retryAttempts: number | null;
  tokensConsumed: number | null;
  dailyRequestsUsed: number | null;
  dailyIndexingRequests: number | null;
  dailyInputsUsed: number | null;
  dailyTokensUsed: number | null;
  dailyRequestLimit: number | null;
  dailyInputLimit: number | null;
  dailyTokenLimit: number | null;
  quotaUsagePercentage: number | null;
  estimatedRemainingRequests: number | null;
  /** UNKNOWN | CONFIGURED_APPLICATION_TRACKED */
  quotaSource: string | null;
  note: string | null;
}

export interface ValidationIssue {
  recordNumber: number;
  field: string | null;
  message: string;
}

export interface ValidationSummary {
  totalDetected: number;
  totalValid: number;
  totalInvalid: number;
  duplicateRecords: number;
  errors: ValidationIssue[];
}

export interface IndexStatus {
  state: IndexState;
  stage: string | null;
  pdfMovieBlocks: number;
  batchesDone: number;
  batchesTotal: number;
  failedBatches: number;
  extractedMovies: number;
  message: string | null;
  startedAt: string | null;
  finishedAt: string | null;
  // checkpoint based fields (PDF indexing)
  documentId?: string | null;
  filename?: string | null;
  status?: IndexStatusCode | null;
  totalMovies?: number | null;
  previouslyCompleted?: number | null;
  batchLimit?: number | null;
  batchStart?: number | null;
  batchEnd?: number | null;
  processedThisUpload?: number | null;
  completedMovies?: number | null;
  remainingMovies?: number | null;
  nextPendingMovie?: number | null;
  progressPercentage?: number | null;
  graphCompletedMovies?: number | null;
  vectorCompletedMovies?: number | null;
  failedMovies?: number | null;
  conflictMovies?: number | null;
  canResume?: boolean | null;
  pdfFingerprint?: string | null;
  datasetFingerprint?: string | null;
  apiUsage?: ApiUsage | null;
  validation?: ValidationSummary | null;
}

/** IndexMoviesResponse */
export interface IndexMoviesResult {
  received: number;
  insertedInGraph: number;
  storedInVectorStore: number;
}

/** GraphStatsResponse */
export interface GraphStats {
  nodes: number;
  relationships: number;
  nodesByLabel: Record<string, number>;
}

/** ConnectionStatusResponse */
export interface ServiceStatus {
  ok: boolean;
  detail: string | null;
}

export interface ConnectionStatus {
  allOk: boolean;
  services: Record<string, ServiceStatus>;
}

/** ExtractedMovie - body element of POST /api/v1/index/movies */
export interface ExtractedMovie {
  movie: { title: string; year?: number | null };
  director?: { name: string } | null;
  actors?: string[];
  genres?: string[];
  themes?: string[];
  awards?: string[];
}

/** Spring ProblemDetail (RFC 7807) returned by GlobalExceptionHandler. */
export interface ProblemDetail {
  type?: string;
  title?: string;
  status?: number;
  detail?: string;
  instance?: string;
  /** Present on 400 responses for invalid PDFs. */
  validation?: ValidationSummary;
}
