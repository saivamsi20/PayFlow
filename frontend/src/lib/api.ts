"use client";

/**
 * Typed API client (FRONTEND_PLAN §6.1). All fetches go through this module.
 * - baseURL: NEXT_PUBLIC_PAYFLOW_API_URL, or the dev rewrite `/api` (next.config.ts
 *   proxies /api/v1/* → ${PAYFLOW_API_URL}/v1/*, avoiding CORS in local dev).
 * - Injects Authorization, X-Correlation-ID, and — automatically on every
 *   financial POST (FR-4.1 list) — an Idempotency-Key that is stable per action
 *   scope so a double-click replays the same key (server answers byte-for-byte
 *   with Idempotent-Replayed: true).
 * - 401 → single-flight silent refresh → replay the original request once.
 * - problem+json → ApiError with code, correlation_id, Retry-After.
 */
import { API_BASE, refreshSession, useAuth } from "./auth";
import { ApiError } from "./problems";
import type { ProblemBody } from "./types";

export interface RequestOptions {
  method?: "GET" | "POST" | "PUT" | "PATCH" | "DELETE";
  body?: unknown;
  /** Stable scope for the auto Idempotency-Key (e.g. `capture:<intentId>:<nonce>`). */
  idempotencyScope?: string;
  /** Explicit Idempotency-Key override (chaos tools share one key). */
  idempotencyKey?: string;
  /** Abort timeout in ms (chaos 3s tool aborts at 2000). */
  timeoutMs?: number;
  signal?: AbortSignal;
  /** Extra headers (chaos delay header). */
  headers?: Record<string, string>;
  /** Query parameters; values are URL-encoded, null/undefined skipped. */
  query?: Record<string, string | number | null | undefined>;
  /** Auto-retry 409 IDEMPOTENCY_IN_PROGRESS at 1 s intervals (max 5, §5). */
  retryInProgress?: boolean;
  /** Internal retry counter. */
  _inFlightRetries?: number;
}

export interface ResponseMeta<T> {
  data: T;
  status: number;
  headers: Headers;
  replayed: boolean;
}

const correlationId = (): string =>
  typeof crypto !== "undefined" && "randomUUID" in crypto
    ? crypto.randomUUID()
    : `pf-${Date.now()}-${Math.random().toString(36).slice(2, 12)}`;

/**
 * Idempotency keys live for the lifetime of the tab, scoped per action
 * (FR-4.1: create/authorize/capture/settle/refund + withdrawals).
 */
const keyRegistry = new Map<string, string>();

function idempotencyKey(scope: string): string {
  const existing = keyRegistry.get(scope);
  if (existing) return existing;
  const key =
    typeof crypto !== "undefined" && "randomUUID" in crypto
      ? `idem-${crypto.randomUUID()}`
      : `idem-${Date.now()}-${Math.random().toString(36).slice(2, 14)}`;
  keyRegistry.set(scope, key);
  return key;
}

function buildUrl(path: string, query?: RequestOptions["query"]): string {
  let url = `${API_BASE}${path}`;
  if (query) {
    const params = new URLSearchParams();
    for (const [k, v] of Object.entries(query)) {
      if (v !== null && v !== undefined && v !== "") params.set(k, String(v));
    }
    const qs = params.toString();
    if (qs) url += (url.includes("?") ? "&" : "?") + qs;
  }
  return url;
}

async function parseProblem(res: Response): Promise<ApiError> {
  let body: ProblemBody = {};
  try {
    const ct = res.headers.get("Content-Type") ?? "";
    if (ct.includes("json")) {
      body = (await res.json()) as ProblemBody;
    } else {
      await res.text();
    }
  } catch {
    /* keep empty body */
  }
  return new ApiError(body, res.status, res.headers);
}

/** Low-level request returning status + headers (chaos inspector needs them). */
export async function requestRaw<T>(
  path: string,
  options: RequestOptions = {},
): Promise<ResponseMeta<T>> {
  const {
    method = "GET",
    body,
    idempotencyScope,
    idempotencyKey: explicitKey,
    timeoutMs,
    signal,
    headers = {},
    query,
  } = options;

  const authHeaders: Record<string, string> = {};
  const token = useAuth.getState().accessToken;
  if (token) authHeaders.Authorization = `Bearer ${token}`;
  authHeaders["X-Correlation-ID"] = correlationId();
  if (body !== undefined) authHeaders["Content-Type"] = "application/json";
  if (method === "POST") {
    // FR-4.1: the six money endpoints require Idempotency-Key. Webhook replay
    // (POST .../retry) moves no money and is excluded by scope absence.
    const key = explicitKey ?? (idempotencyScope ? idempotencyKey(idempotencyScope) : undefined);
    if (key) authHeaders["Idempotency-Key"] = key;
  }

  const finalSignal = timeoutMs
    ? AbortSignal.any([AbortSignal.timeout(timeoutMs), ...(signal ? [signal] : [])])
    : signal;

  let res: Response;
  try {
    res = await fetch(buildUrl(path, query), {
      method,
      headers: { ...authHeaders, ...headers },
      body: body !== undefined ? JSON.stringify(body) : undefined,
      signal: finalSignal,
      cache: "no-store",
    });
  } catch (e) {
    if ((e as Error).name === "TimeoutError" || (e as Error).name === "AbortError") {
      const err = new ApiError(
        { title: "Request timed out", detail: "The client aborted the request.", code: "CLIENT_TIMEOUT", status: 0, correlation_id: null },
        0,
      );
      throw err;
    }
    throw new ApiError(
      { title: "Network error", detail: (e as Error).message, code: "NETWORK_ERROR", status: 0, correlation_id: null },
      0,
    );
  }

  // Silent refresh + single replay on 401 (§5: UNAUTHENTICATED)
  if (res.status === 401 && !path.startsWith("/v1/auth/")) {
    const refreshed = await refreshSession();
    if (refreshed) return requestRaw<T>(path, { ...options, headers });
    // refresh failed → clearSession already ran; surface the 401 for guards
  }

  if (!res.ok) throw await parseProblem(res);

  let data: unknown = null;
  if (res.status !== 204) {
    const text = await res.text();
    if (text) data = JSON.parse(text) as T;
  }
  return {
    data: data as T,
    status: res.status,
    headers: res.headers,
    replayed: res.headers.get("Idempotent-Replayed") === "true",
  };
}

/** Standard request: returns parsed data, throws ApiError.
 *  With retryInProgress, 409 IDEMPOTENCY_IN_PROGRESS is retried at 1 s up to 5 times. */
export async function request<T>(
  path: string,
  options: RequestOptions = {},
): Promise<T> {
  try {
    const { data } = await requestRaw<T>(path, options);
    return data;
  } catch (e) {
    if (
      options.retryInProgress &&
      isProgressError(e) &&
      (options._inFlightRetries ?? 0) < 5
    ) {
      await new Promise((r) => setTimeout(r, 1000));
      return request<T>(path, {
        ...options,
        _inFlightRetries: (options._inFlightRetries ?? 0) + 1,
      });
    }
    throw e;
  }
}

function isProgressError(e: unknown): boolean {
  return e instanceof ApiError && e.code === "IDEMPOTENCY_IN_PROGRESS";
}

export function buildApiUrl(path: string, query?: RequestOptions["query"]): string {
  return buildUrl(path, query);
}
