"use client";

/**
 * Login — `/login` (FRONTEND_PLAN §7.2). 401 shake + inline error, 429
 * countdown from Retry-After; success → /home with RoleSplash.
 */
import { useState, useEffect } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { Button, Input, Label, toast } from "@/components/ui";
import { useAuth } from "@/lib/auth";
import { isApiError } from "@/lib/problems";

export default function LoginPage() {
  const router = useRouter();
  const login = useAuth((s) => s.login);
  const email0 = typeof window !== "undefined"
    ? new URLSearchParams(window.location.search).get("email") ?? ""
    : "";
  const [email, setEmail] = useState(email0);
  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<{ msg: string; code?: string; retryAfter?: number | null } | null>(
    null,
  );
  const [countdown, setCountdown] = useState(0);

  useEffect(() => {
    if (!countdown) return;
    const t = setInterval(() => setCountdown((c) => Math.max(0, c - 1)), 1000);
    return () => clearInterval(t);
  }, [countdown]);

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await login(email, password);
      router.replace("/home");
    } catch (err) {
      const api = isApiError(err) ? err : null;
      const status = (err as { status?: number }).status;
      const retryAfter = (err as { retryAfter?: number }).retryAfter ?? null;
      setError({
        msg: api?.detail ?? (err as Error).message ?? "Sign-in failed",
        code: api?.code ?? (err as { code?: string }).code,
        retryAfter: status === 429 ? retryAfter : null,
      });
      if (status === 429) setCountdown(retryAfter ?? 60);
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="pf-wash relative flex min-h-screen items-center justify-center p-4">
      <div aria-hidden className="absolute inset-0 overflow-hidden">
        <div className="absolute -top-32 left-1/2 h-[420px] w-[720px] -translate-x-1/2 rounded-full bg-[#1f5229]/45 blur-[130px]" />
      </div>
      <div className="relative z-10 w-full max-w-sm pf-rise">
        <div className="flex items-center justify-center gap-2 mb-6">
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img src="/logo.svg" alt="" width={22} height={22} />
          <span className="font-semibold text-ink">PayFlow</span>
        </div>
        <div className="rounded-2xl border border-hairline bg-surface p-6">
          <h1 className="text-lg font-semibold text-ink mb-1">Sign in</h1>
          <p className="text-xs text-ink2 mb-5">
            Use your PayFlow console credentials.
          </p>
          <form onSubmit={submit} className="space-y-4">
            <div>
              <Label htmlFor="email">Email</Label>
              <Input
                id="email"
                type="email"
                autoComplete="email"
                required
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                placeholder="you@company.com"
              />
            </div>
            <div>
              <div className="flex items-center justify-between">
                <Label htmlFor="password">Password</Label>
                <Link
                  href="/forgot-password"
                  className="text-xs text-ink2 hover:text-green hover:underline"
                >
                  Forgot password?
                </Link>
              </div>
              <Input
                id="password"
                type="password"
                autoComplete="current-password"
                required
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                placeholder="••••••••••••"
              />
            </div>
            {error && (
              <div
                role="alert"
                className={`rounded-lg border px-3 py-2 text-xs ${
                  error.code === "UNAUTHENTICATED"
                    ? "border-[#e5484d]/40 bg-[#e5484d]/10 text-[#ffb3b6] pf-rise"
                    : "border-[#f5d90a]/40 bg-[#f5d90a]/10 text-[#f5d90a]"
                }`}
              >
                {error.msg}
                {error.code && (
                  <code className="ml-2 font-mono opacity-80">{error.code}</code>
                )}
                {error.retryAfter != null && error.retryAfter > 0 && (
                  <div className="mt-1 font-mono">
                    Retry in {error.retryAfter}s…
                  </div>
                )}
                {countdown > 0 && (
                  <div className="mt-1 font-mono">Too many attempts — {countdown}s</div>
                )}
              </div>
            )}
            <Button
              type="submit"
              variant="green"
              className="w-full"
              disabled={busy || countdown > 0}
            >
              {busy ? "Signing in…" : "Sign in"}
            </Button>
          </form>
          <div className="mt-4 text-center text-xs text-ink2">
            New here? {" "}
            <Link href="/register" className="text-green hover:underline">
              Create an organization
            </Link>
          </div>
        </div>
        <div className="mt-4 text-center">
          <Link
            href="/"
            className="inline-flex items-center gap-1 text-xs text-ink2 hover:text-green transition-colors"
          >
            <span aria-hidden>&larr;</span> Back to home
          </Link>
        </div>
      </div>
    </div>
  );
}
