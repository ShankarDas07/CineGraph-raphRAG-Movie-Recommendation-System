import { createAsyncThunk, createSlice, type PayloadAction } from "@reduxjs/toolkit";
import { api } from "@/api/endpoints";
import { ApiError } from "@/api/client";
import type { ExtractedMovie, IndexMoviesResult, IndexStatus, ProblemDetail, ValidationSummary } from "@/api/types";
import { errorMessage } from "@/lib/errors";

type Submitting = "pdf" | "validate" | "json" | "movies" | null;

interface IndexState {
  status: IndexStatus | null;
  statusError: string | null;
  submitting: Submitting;
  moviesResult: IndexMoviesResult | null;
  /** Validation report of the last rejected / dry-run PDF (null = none). */
  validation: ValidationSummary | null;
  /** Result of the last "Validate only" dry run. */
  dryRun: IndexStatus | null;
}

const initialState: IndexState = { status: null, statusError: null, submitting: null, moviesResult: null, validation: null, dryRun: null };

function validationOf(err: unknown): ValidationSummary | null {
  return err instanceof ApiError && err.body && typeof err.body === "object" ? ((err.body as ProblemDetail).validation ?? null) : null;
}

const cfg = {} as { rejectValue: string };

export const fetchIndexStatus = createAsyncThunk<IndexStatus, void, { rejectValue: string }>(
  "index/status",
  async (_arg, { rejectWithValue, signal }) => {
    try {
      return await api.indexStatus(signal);
    } catch (err) {
      return rejectWithValue(errorMessage(err));
    }
  },
);

export const startPdfIndexing = createAsyncThunk<IndexStatus, File, typeof cfg>(
  "index/pdf",
  async (file, { rejectWithValue, dispatch }) => {
    try {
      return await api.indexPdf(file);
    } catch (err) {
      dispatch(setValidation(validationOf(err)));
      return rejectWithValue(errorMessage(err));
    }
  },
);

export const validatePdfOnly = createAsyncThunk<IndexStatus, File, typeof cfg>(
  "index/pdfValidate",
  async (file, { rejectWithValue, dispatch }) => {
    try {
      return await api.validatePdf(file);
    } catch (err) {
      dispatch(setValidation(validationOf(err)));
      return rejectWithValue(errorMessage(err));
    }
  },
);

export const startJsonIndexing = createAsyncThunk<IndexStatus, { graph: boolean; vectors: boolean }, typeof cfg>(
  "index/json",
  async ({ graph, vectors }, { rejectWithValue }) => {
    try {
      return await api.indexJson(graph, vectors);
    } catch (err) {
      return rejectWithValue(errorMessage(err));
    }
  },
);

export const submitMovies = createAsyncThunk<IndexMoviesResult, ExtractedMovie[], typeof cfg>(
  "index/movies",
  async (movies, { rejectWithValue }) => {
    try {
      return await api.indexMovies(movies);
    } catch (err) {
      return rejectWithValue(errorMessage(err));
    }
  },
);

const indexSlice = createSlice({
  name: "index",
  initialState,
  reducers: {
    setValidation(state, action: PayloadAction<ValidationSummary | null>) {
      state.validation = action.payload;
    },
  },
  extraReducers: (builder) => {
    builder
      .addCase(fetchIndexStatus.fulfilled, (state, action) => {
        state.status = action.payload;
        state.statusError = null;
      })
      .addCase(fetchIndexStatus.rejected, (state, action) => {
        if (action.meta.aborted) return;
        state.statusError = action.payload ?? action.error.message ?? "Could not load indexing status.";
      })
      .addCase(startPdfIndexing.pending, (state) => {
        state.submitting = "pdf";
      })
      .addCase(startPdfIndexing.fulfilled, (state, action) => {
        state.submitting = null;
        state.status = action.payload;
        state.statusError = null;
        state.validation = null;
        state.dryRun = null;
      })
      .addCase(startPdfIndexing.rejected, (state) => {
        state.submitting = null;
      })
      .addCase(validatePdfOnly.pending, (state) => {
        state.submitting = "validate";
        state.dryRun = null;
      })
      .addCase(validatePdfOnly.fulfilled, (state, action) => {
        state.submitting = null;
        state.dryRun = action.payload;
        state.validation = null;
      })
      .addCase(validatePdfOnly.rejected, (state) => {
        state.submitting = null;
      })
      .addCase(startJsonIndexing.pending, (state) => {
        state.submitting = "json";
      })
      .addCase(startJsonIndexing.fulfilled, (state, action) => {
        state.submitting = null;
        state.status = action.payload;
        state.statusError = null;
      })
      .addCase(startJsonIndexing.rejected, (state) => {
        state.submitting = null;
      })
      .addCase(submitMovies.pending, (state) => {
        state.submitting = "movies";
      })
      .addCase(submitMovies.fulfilled, (state, action) => {
        state.submitting = null;
        state.moviesResult = action.payload;
      })
      .addCase(submitMovies.rejected, (state) => {
        state.submitting = null;
      });
  },
});

export const { setValidation } = indexSlice.actions;
export default indexSlice.reducer;
