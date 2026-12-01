# CineGraph backend: GraphRAG movie recommendation

Spring Boot 4 / Java 25 service. Neo4j holds the movie knowledge graph, Pinecone holds Gemini embeddings
(`gemini-embedding-001`, 3072 dimensions), Gemini answers questions. This document covers the PDF indexing pipeline.
Query, recommendation, graph-stats and health endpoints are unchanged.

## PDF indexing architecture

```
Upload -> file checks -> PDFBox text -> Java parser -> per-record validation -> SHA-256 fingerprints
       -> checkpoint in Neo4j (Idx* labels) -> select next <= 10 pending movies -> JSON (Jackson) -> ExtractedMovie
       -> Neo4j graph write (per movie) -> Gemini embedding + Pinecone upsert (selected movies only)
       -> persist per-movie result -> stop. The next batch needs another upload of the same PDF.
```

No Gemini call is made for parsing or validation. Gemini is used only for embeddings (this pipeline) and for query
processing / answer generation (existing features). `PdfParserService` and `EntityExtractorService` (the old Gemini
extraction) were removed.

## Supported PDF format

```text
Movie Title: 777 Charlie
Release Year: 2022
Director: Kiranraj K
Actors: Raj B. Shetty, Rakshit Shetty
Genres: Drama, Adventure, Comedy
Themes: Friendship, Love
Awards: Oscar (Best Visual Effects)

----------------------------------------
```

Accepted variations: `Title:`/`Movie Title:`, `Year:`/`Release Year:`, any label case, extra spaces, CRLF/LF/CR, values that
continue on following lines, records that continue on the next page, separators of any length (3+ dashes), a new
`Movie Title:` also starts a new record, `None` / `N/A` / empty for optional fields, Unicode titles and names.

| Field | Rule |
|---|---|
| Title | required, not a placeholder (`Untitled`, `N/A`, ...), max 300 chars |
| Release Year | required integer, 4 digits, within `min-year` .. current year + `max-year-offset` |
| Director | required |
| Actors | field required, at least one name, comma separated, de-duplicated in order |
| Genres | required, at least one |
| Themes, Awards | optional; `None`/`N/A` become empty. Commas inside parentheses stay in one award |

Any invalid record rejects the whole PDF with a report (record number, field, message) and nothing is written or embedded.
Duplicate records (same title and year) and the same title with different years are rejected, because the graph stores one
movie per title.

### Upload validation

Non-empty, `.pdf` extension, MIME type (`application/pdf`, `x-pdf`, `octet-stream`), `%PDF-` signature, size limit,
PDFBox must open it, page limit, password-protected / extraction-restricted files are rejected, files without extractable
text (scanned) are rejected, text size cap, record cap, per-field length and control-character checks.

## Exported JSON

`GET /api/v1/index/documents/{documentId}/batch-json` returns the last processed batch as a JSON array in PDF order:

```json
{ "id": "movie-777-charlie",
  "metadata": { "actors": "...", "awards": "", "director": "Kiranraj K", "genres": "Drama, Adventure, Comedy",
                "text": "Title: 777 Charlie\nRelease Year: 2022\n...\nAwards: None",
                "themes": "...", "title": "777 Charlie", "year": 2022 } }
```

It is stored in Neo4j (not on Render's disk). `year` is an integer; no vectors or credentials are included. The internal
`ExtractedMovie` record is unchanged; `MovieJsonMapper` adapts between the two.

## Batches, checkpoints and resume

* `app.indexing.max-movies-per-upload` (default 10) is enforced in the backend. After one batch the job stops.
* The document id is derived from a SHA-256 of the ordered, normalised movie records, so renaming the file or re-exporting
  the same data is recognised. The raw PDF SHA-256 is stored as well.
* State lives in Neo4j under separate labels with no relationships to the movie graph: `IdxJob`, `IdxMovie`
  (one per record), `IdxMovieIdentity`, `IdxUsageDay`. `GET /graph/stats` ignores `Idx*` labels.
* A movie is complete only when `graphStatus` and `vectorStatus` are both `DONE`. A failed vector write leaves the record
  with graph `DONE`, vector `FAILED`; the next upload repeats only the missing step.
* Selection is by record state, not by offset: unfinished records come first, in PDF order, up to the limit.
* A job is reserved with an atomic lease in Neo4j (`lockOwner`, `lockedUntilMs`, default 15 min) plus an in-process guard,
  so concurrent uploads get `409`. A crashed run frees itself when the lease expires and is reported as interrupted.

Example for a 20-movie PDF: upload 1 -> movies 1-10, `PARTIALLY_COMPLETED`, 50%; upload 2 -> 11-20, `COMPLETED`;
upload 3 -> `ALREADY_COMPLETED`, zero embedding calls.

### Movie identity

Pinecone ids keep the existing scheme (slug of the title, no prefix), so re-indexing overwrites instead of duplicating.
The exported JSON id is `movie-<slug>`. Before writing, each movie is checked against: other PDFs (same title with different
data -> `CONFLICT`; same data already complete -> marked done without any API call) and the existing graph (same title with a
different year or director -> `CONFLICT`). Conflicting records are reported and never written or deleted. Nothing existing is
renamed, migrated or deleted.

## Embedding usage and failures

`TrackingEmbeddingModel` wraps the Gemini `EmbeddingModel` (disable with `app.indexing.track-embeddings=false`). It counts
calls, inputs, failures, retries and tokens when the provider reports them, and rejects any vector that is not 3072-dimensional
before it reaches Pinecone. Daily totals (UTC day) are stored in Neo4j and split into indexing and other embedding calls
(query embeddings). `embeddingRequests` counts calls at the Spring AI level; the SDK may issue more than one HTTP request per call.

Quota limits are never hardcoded. Set `GEMINI_EMBED_DAILY_REQUEST_LIMIT` (or `..._INPUT_LIMIT`, `..._TOKEN_LIMIT`) from your own
Google console. Without them `quotaUsagePercentage` is `null` and `quotaSource` is `UNKNOWN`. With them the percentage is an
estimate of this application's usage only; other users of the same Google project are not visible.

| Error | Handling |
|---|---|
| 429 per-minute / rate limit, 5xx, timeouts | up to `embedding-retries` retries, exponential backoff with jitter, provider "retry in Ns" honoured |
| Daily quota exhausted | no retry, progress saved, status `PAUSED_QUOTA_LIMIT` |
| Invalid API key / permission | no retry, status `FAILED` |
| Wrong dimension / other | batch isolated one movie at a time, bad record marked `FAILED` |

## API

All `/api/v1/index/**` endpoints require `X-Indexing-Token: <INDEXING_ADMIN_TOKEN>` (or `Authorization: Bearer`). If the variable
is empty, indexing returns 503. Search endpoints stay public. Set `app.indexing.require-auth=false` only for local development.

| Method | Path | Purpose |
|---|---|---|
| POST | `/api/v1/index/pdf` | upload (`file`); 202 while running, 200 otherwise, 400 with `validation` details when invalid, 409 when busy |
| POST | `/api/v1/index/pdf/validate` | dry run: validation report only |
| GET | `/api/v1/index/status` | latest job (live, or last persisted checkpoint after a restart) |
| GET | `/api/v1/index/documents/{id}` | progress for one dataset |
| GET | `/api/v1/index/documents/{id}/batch-json` | last batch JSON (download) |
| POST | `/api/v1/index/json`, `/movies` | unchanged; `/movies` now accepts at most `max-movies-per-upload` movies |

Compatibility: `state` keeps the old values (`IDLE|RUNNING|DONE|FAILED`) and all old fields; the new `status` has the detailed
value (`VALIDATING`, `PARTIALLY_COMPLETED`, `COMPLETED`, `COMPLETED_WITH_CONFLICTS`, `ALREADY_COMPLETED`, `PAUSED_QUOTA_LIMIT`,
`FAILED`). `PAUSED_QUOTA_LIMIT` reports `state: FAILED` so old clients treat it as not successful. `VALIDATED` is returned by the dry run.

```
curl -H "X-Indexing-Token: $TOKEN" -F file=@sample-data/sample-movies-25.pdf http://localhost:8080/api/v1/index/pdf
curl -H "X-Indexing-Token: $TOKEN" http://localhost:8080/api/v1/index/status
```

## Configuration

```yaml
app.indexing:
  max-movies-per-upload: 10     max-file-size-bytes: 10485760   max-pages: 200   max-movies-per-pdf: 5000
  min-year: 1888                max-year-offset: 5              embedding-dimensions: 3072
  embedding-retries: 3          retry-base-delay-ms: 2000       retry-max-delay-ms: 60000   max-provider-wait-ms: 120000
  lock-lease-seconds: 900       require-auth: true              admin-token: ${INDEXING_ADMIN_TOKEN:}
  track-embeddings: true        quota.daily-request-limit / daily-input-limit / daily-token-limit (0 = unknown)
```

Environment: existing `NEO4J_*`, `PINECONE_*`, `GEMINI_API_KEY`, plus the new `INDEXING_ADMIN_TOKEN`.

## Local run, tests, Render

```
./mvnw spring-boot:run          # needs a .env or environment with the variables above
./mvnw test                     # unit tests use fakes: no Gemini, Neo4j or Pinecone access
```

Render: add `INDEXING_ADMIN_TOKEN` (and optionally the quota variables) to the service environment. Dockerfile, ports, health
endpoint, CORS and heap settings are unchanged. Nothing is written to the local disk. Do not commit `.env`.

`frontend-drop-in/IndexingPanel.jsx` is a reference component for the dashboard (progress bar, batch range, usage, resume,
batch JSON download). It was written without access to the frontend source and is not integrated or built.

## Known limitations

* Movies that exist from earlier indexing (before checkpoints) are re-upserted once when they appear in a PDF: Pinecone offers
  no cheap existence check without an embedding call. Writes are idempotent, so no duplicates result.
* If an upsert fails after embedding succeeded, the embedding is regenerated on retry; embedding and upsert are one call.
* Daily usage uses a UTC day; Google's quota day may differ. Counters cover this application only.
* Only the text layout above is supported; there is no OCR and no free-form extraction.
* The in-memory worker thread is not resumed automatically after a restart; upload the same PDF again.
