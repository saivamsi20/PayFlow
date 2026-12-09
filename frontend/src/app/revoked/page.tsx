"use client";

/**
 * Session revoked — REFRESH_TOKEN_REUSED screen (FRONTEND_PLAN §5): the
 * refresh family died, so the session was cleared for safety.
 */
import Link from "next/link";

export default function RevokedPage() {
  return (
    <div className="pf-wash relative min-h-screen grid place-items-center p-6">
      <div className="relative z-10 max-w-md text-center rounded-2xl border border-[#f5d90a]/40 bg-[#f5d90a]/5 p-8">
        <div className="text-3xl mb-3">🛡</div>
        <h1 className="text-lg font-semibold text-ink">Session revoked for safety</h1>
        <p className="text-sm text-ink2 mt-2">
          A refresh token from your family was already used — rotation treats that as a
          leak and revoked the whole family (FR-1.5). Sign in again; nothing was lost.
        </p>
        <Link
          href="/login"
          className="mt-5 inline-flex h-10 items-center rounded-lg bg-[#3ee163] px-5 text-sm font-semibold text-[#08130a]"
        >
          Sign in
        </Link>
      </div>
    </div>
  );
}
