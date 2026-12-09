"use client";

/**
 * Auth flow (FR-1.5): RS256 access JWT (15 min, claims sub/org/role) held in
 * memory; opaque refresh token (7 d) in localStorage — rotation makes reuse
 * fatal, so a leaked family dies on its next refresh; localStorage (not
 * sessionStorage) so a reload or a new preview tab can silently restore the
 * session instead of bouncing to /login.
 * Proactive refresh at T-minus-60 s + reactive single-flight on 401 (api.ts).
 */
import { useEffect } from "react";
import { create } from "zustand";
import type { JwtClaims, TokenResponse, Role, ResetOtpVerified, ProblemBody } from "./types";
import { ApiError } from "./problems";

const REFRESH_KEY = "pf.refresh";
const STORE: Storage | null =
  typeof window !== "undefined" ? window.localStorage : null;

export function decodeJwt(token: string): JwtClaims | null {
  try {
    const payload = token.split(".")[1];
    const json = atob(payload.replace(/-/g, "+").replace(/_/g, "/"));
    return JSON.parse(json) as JwtClaims;
  } catch {
    return null;
  }
}

export function readRefreshToken(): string | null {
  try {
    return STORE?.getItem(REFRESH_KEY) ?? null;
  } catch {
    return null;
  }
}

const EMAIL_KEY = "pf.email";

export function readStoredEmail(): string | null {
  try {
    return STORE?.getItem(EMAIL_KEY) ?? null;
  } catch {
    return null;
  }
}

function writeStoredEmail(email: string | null) {
  try {
    if (email) STORE?.setItem(EMAIL_KEY, email);
    else STORE?.removeItem(EMAIL_KEY);
  } catch {
    /* private mode */
  }
}

function writeRefreshToken(token: string | null) {
  try {
    if (token) STORE?.setItem(REFRESH_KEY, token);
    else STORE?.removeItem(REFRESH_KEY);
  } catch {
    /* private mode */
  }
}

export const API_BASE: string =
  process.env.NEXT_PUBLIC_PAYFLOW_API_URL || "/api";

interface AuthState {
  accessToken: string | null;
  expiresAt: number | null;
  userId: string | null;
  orgId: string | null;
  role: Role | null;
  email: string | null;
  /** Set when the refresh family was revoked (REFRESH_TOKEN_REUSED). */
  revoked: boolean;
  /** RoleSplash gate: true after a fresh sign-in until dismissed. */
  freshLogin: boolean;
  login: (email: string, password: string) => Promise<void>;
  logout: () => Promise<void>;
  setTokens: (tokens: TokenResponse) => void;
  clearSession: (opts?: { revoked?: boolean }) => void;
  dismissSplash: () => void;
}

export const useAuth = create<AuthState>((set, get) => ({
  accessToken: null,
  expiresAt: null,
  userId: null,
  orgId: null,
  role: null,
  email: null,
  revoked: false,
  freshLogin: false,

  async login(email, password) {
    writeStoredEmail(email.trim().toLowerCase());
    const res = await fetch(`${API_BASE}/v1/auth/login`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email, password }),
    });
    if (!res.ok) {
      let body: Record<string, unknown> = {};
      try {
        body = (await res.json()) as Record<string, unknown>;
      } catch {
        /* non-json */
      }
      const err = new Error(
        (body.detail as string) ?? (body.title as string) ?? "Sign-in failed",
      );
      (err as Error & { status?: number; code?: string; retryAfter?: number }).status = res.status;
      (err as Error & { status?: number; code?: string }).code =
        (body.code as string) ?? "UNAUTHENTICATED";
      (err as Error & { status?: number; code?: string; retryAfter?: number }).retryAfter = Number.parseInt(
        res.headers.get("Retry-After") ?? "",
        10,
      );
      throw err;
    }
    const tokens = (await res.json()) as TokenResponse;
    get().setTokens(tokens);
    set({ email, freshLogin: true, revoked: false });
  },

  async logout() {
    const refresh = readRefreshToken();
    writeRefreshToken(null);
    const token = get().accessToken;
    try {
      if (refresh) {
        await fetch(`${API_BASE}/v1/auth/logout`, {
          method: "POST",
          headers: {
            "Content-Type": "application/json",
            ...(token ? { Authorization: `Bearer ${token}` } : {}),
          },
          body: JSON.stringify({ refresh_token: refresh }),
        });
      }
    } catch {
      /* best-effort; clear locally regardless */
    }
    get().clearSession();
  },

  setTokens(tokens) {
    const claims = decodeJwt(tokens.access_token);
    writeRefreshToken(tokens.refresh_token);
    set({
      accessToken: tokens.access_token,
      expiresAt: Date.now() + tokens.expires_in * 1000,
      userId: claims?.sub ?? null,
      orgId: claims?.org ?? null,
      role: claims?.role ?? null,
    });
  },

  clearSession(opts) {
    writeRefreshToken(null);
    writeStoredEmail(null);
    set({
      accessToken: null,
      expiresAt: null,
      userId: null,
      orgId: null,
      role: null,
      revoked: opts?.revoked ?? false,
      freshLogin: false,
    });
  },

  dismissSplash() {
    set({ freshLogin: false });
  },
}));

/* --------------------------- silent refresh ------------------------------- */

let refreshInFlight: Promise<boolean> | null = null;

/** Single-flight refresh; returns true when a fresh access token is in place. */
export function refreshSession(): Promise<boolean> {
  if (refreshInFlight) return refreshInFlight;
  refreshInFlight = (async () => {
    const refresh = readRefreshToken();
    if (!refresh) return false;
    try {
      const res = await fetch(`${API_BASE}/v1/auth/refresh`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ refresh_token: refresh }),
      });
      if (res.status === 401) {
        // Reuse of a rotated token revokes the family (FR-1.5).
        useAuth.getState().clearSession({ revoked: true });
        return false;
      }
      if (!res.ok) {
        if (res.status >= 500) return false; // transient; keep tokens
        useAuth.getState().clearSession();
        return false;
      }
      const tokens = (await res.json()) as TokenResponse;
      useAuth.getState().setTokens(tokens);
      return true;
    } catch {
      return false;
    } finally {
      refreshInFlight = null;
    }
  })();
  return refreshInFlight;
}

/** Schedule a proactive refresh 60 s before expiry. */
export function useProactiveRefresh() {
  const expiresAt = useAuth((s) => s.expiresAt);
  const accessToken = useAuth((s) => s.accessToken);
  useEffect(() => {
    if (!accessToken || !expiresAt) return;
    const wait = Math.max(expiresAt - Date.now() - 60_000, 5_000);
    const t = setTimeout(() => {
      void refreshSession();
    }, wait);
    return () => clearTimeout(t);
  }, [accessToken, expiresAt]);
}

/* ------------------------- password reset (FR-1.6) ------------------------ */

/**
 * Pre-auth fetch with problem+json → ApiError. The reset endpoints answer
 * 202 regardless of account existence, so a wrong email still "succeeds".
 */
async function resetFetch(path: string, body: Record<string, unknown>): Promise<Response> {
  let res: Response;
  try {
    res = await fetch(`${API_BASE}${path}`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    });
  } catch {
    throw new ApiError({ title: "Network error", detail: "Cannot reach PayFlow" }, 0);
  }
  if (!res.ok) {
    let problem: ProblemBody = {};
    try {
      problem = (await res.json()) as ProblemBody;
    } catch {
      /* non-json */
    }
    throw new ApiError(problem, res.status, res.headers);
  }
  return res;
}

/** Step 1: mail the OTP + reset link. Always 202 — no user enumeration. */
export async function requestPasswordReset(email: string): Promise<void> {
  await resetFetch("/v1/auth/forgot-password", { email: email.trim().toLowerCase() });
}

/** Step 2: verify the 6-digit OTP; returns the usable reset token. */
export async function verifyResetOtp(input: {
  otp: string;
  email?: string;
  resetToken?: string;
}): Promise<{ resetToken: string; expiresIn: number }> {
  const res = await resetFetch("/v1/auth/verify-reset-otp", {
    otp: input.otp,
    ...(input.email ? { email: input.email.trim().toLowerCase() } : {}),
    ...(input.resetToken ? { reset_token: input.resetToken } : {}),
  });
  const body = (await res.json()) as ResetOtpVerified;
  return { resetToken: body.reset_token, expiresIn: body.expires_in };
}

/** Step 3: set the new password; revokes every active session. */
export async function resetPassword(resetToken: string, newPassword: string): Promise<void> {
  await resetFetch("/v1/auth/reset-password", {
    reset_token: resetToken,
    new_password: newPassword,
  });
}
