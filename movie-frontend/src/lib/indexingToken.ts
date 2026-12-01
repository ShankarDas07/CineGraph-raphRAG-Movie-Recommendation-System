/**
 * Indexing token (backend INDEXING_ADMIN_TOKEN). Typed by the operator and kept in sessionStorage only:
 * it is never part of the build, so it cannot leak through the public bundle.
 */
const KEY = "cinegraph.indexingToken";
const listeners = new Set<() => void>();

export function getIndexingToken(): string {
  try {
    return window.sessionStorage.getItem(KEY) ?? "";
  } catch {
    return "";
  }
}

export function setIndexingToken(token: string): void {
  try {
    if (token) window.sessionStorage.setItem(KEY, token);
    else window.sessionStorage.removeItem(KEY);
  } catch {
    /* ignore */
  }
  listeners.forEach((l) => l());
}

export function subscribeIndexingToken(cb: () => void): () => void {
  listeners.add(cb);
  return () => listeners.delete(cb);
}
