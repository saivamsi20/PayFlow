import type { ProblemBody } from "./types";

/**
 * RFC 7807 problem+json → ApiError (PRD §7.6 error contract).
 * Every error carries the stable `code` and `correlation_id` for support.
 */
export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly title: string;
  readonly detail: string;
  readonly correlationId: string | null;
  readonly problem: ProblemBody;
  readonly retryAfter: number | null;
  readonly replayed: boolean;

  constructor(body: ProblemBody, status: number, headers?: Headers) {
    super(body.detail ?? body.title ?? `HTTP ${status}`);
    this.name = "ApiError";
    this.status = status;
    this.code = body.code ?? "INTERNAL_ERROR";
    this.title = body.title ?? "Request failed";
    this.detail = body.detail ?? "";
    this.correlationId = body.correlation_id ?? null;
    this.problem = body;
    this.retryAfter = headers
      ? Number.parseInt(headers.get("Retry-After") ?? "", 10) || null
      : null;
    this.replayed = headers?.get("Idempotent-Replayed") === "true";
  }
}

export function isApiError(e: unknown): e is ApiError {
  return e instanceof ApiError;
}

/** Convenience: returns the ApiError when the value is one, else null. */
export function asApiError(e: unknown): ApiError | null {
  return e instanceof ApiError ? e : null;
}
