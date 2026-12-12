"use client";

/**
 * Password reset flow (FR-1.6) shared by /forgot-password and
 * /reset-password. The link token and 6-digit OTP are both required;
 * the OTP is valid for 10 minutes with at most 5 attempts.
 * then the new password (min 12 chars). A successful reset signs out every
 * session of the user.
 */
import { useState } from "react";
import Link from "next/link";
import { Button, Input, Label } from "@/components/ui";
import { requestPasswordReset, verifyResetOtp, resetPassword } from "@/lib/auth";
import { isApiError } from "@/lib/problems";

type Stage = "request" | "sent" | "verify" | "set" | "done";

export function PasswordResetFlow({ initialToken }: { initialToken: string | null }) {
  const [stage, setStage] = useState<Stage>(initialToken ? "verify" : "request");
  const [email, setEmail] = useState("");
  const [otp, setOtp] = useState("");
  const [token, setToken] = useState<string | null>(initialToken);
  const [password, setPassword] = useState("");
  const [confirm, setConfirm] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<{ msg: string; code?: string } | null>(null);
  const [linkToken, setLinkToken] = useState<string | null>(initialToken);

  function fail(err: unknown) {
    const api = isApiError(err) ? err : null;
    setError({
      msg: api?.detail ?? (err as Error).message ?? "Reset failed",
      code: api?.code,
    });
  }

  async function submitRequest(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await requestPasswordReset(email);
      setStage("sent");
    } catch (err) {
      fail(err);
    } finally {
      setBusy(false);
    }
  }

  async function submitOtp(e: React.FormEvent) {
    e.preventDefault();
    if (!linkToken) {
      setError({ msg: "Open the reset link from your email before entering the code" });
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const verified = await verifyResetOtp({
        otp,
        resetToken: linkToken,
      });
      setToken(verified.resetToken);
      setStage("set");
    } catch (err) {
      fail(err);
    } finally {
      setBusy(false);
    }
  }

  async function submitNewPassword(e: React.FormEvent) {
    e.preventDefault();
    if (password.length < 12) {
      setError({ msg: "Password must be at least 12 characters" });
      return;
    }
    if (password !== confirm) {
      setError({ msg: "Passwords do not match" });
      return;
    }
    setBusy(true);
    setError(null);
    try {
      if (!token) throw new Error("Missing reset token — start the flow again");
      await resetPassword(token, password);
      setStage("done");
    } catch (err) {
      fail(err);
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
          {stage === "request" && (
            <>
              <h1 className="text-lg font-semibold text-ink mb-1">Forgot password?</h1>
              <p className="text-xs text-ink2 mb-5">
                Enter your email and we will send a 6-digit code (valid 10 minutes)
                and a reset link (valid 30 minutes).
              </p>
              <form onSubmit={submitRequest} className="space-y-4">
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
                <Button type="submit" variant="green" className="w-full" disabled={busy}>
                  {busy ? "Sending…" : "Send reset email"}
                </Button>
              </form>
            </>
          )}

          {stage === "verify" && (
            <>
              <h1 className="text-lg font-semibold text-ink mb-1">Check your inbox</h1>
              <p className="text-xs text-ink2 mb-5">
                Enter the 6-digit code from the same email as this reset link.
              </p>
              <form onSubmit={submitOtp} className="space-y-4">
                <div>
                  <Label htmlFor="otp">One-time code</Label>
                  <Input
                    id="otp"
                    type="text"
                    inputMode="numeric"
                    pattern="[0-9]{6}"
                    autoComplete="one-time-code"
                    required
                    value={otp}
                    onChange={(e) => setOtp(e.target.value.replace(/\D/g, "").slice(0, 6))}
                    placeholder="000000"
                    className="text-center font-mono tracking-[0.4em]"
                  />
                </div>
                <Button type="submit" variant="green" className="w-full" disabled={busy || otp.length !== 6}>
                  {busy ? "Verifying…" : "Verify code"}
                </Button>
              </form>
              <div className="mt-4 text-center text-xs text-ink2">
                Wrong address? {" "}
                <button
                  type="button"
                  className="text-green hover:underline"
                  onClick={() => {
                    setStage("request");
                    setOtp("");
                    setError(null);
                    setLinkToken(null);
                    setToken(null);
                  }}
                >
                  Start again
                </button>
              </div>
            </>
          )}

          {stage === "sent" && (
            <div>
              <h1 className="text-lg font-semibold text-ink mb-1">Check your inbox</h1>
              <p className="text-xs text-ink2 mb-5">
                If an account matches that email, we sent a reset link and a 6-digit code.
                Open the link first, then enter the code from the same message.
              </p>
              <Button
                type="button"
                variant="green"
                className="w-full"
                onClick={() => setStage("request")}
              >
                Send another reset email
              </Button>
            </div>
          )}

          {stage === "set" && (
            <>
              <h1 className="text-lg font-semibold text-ink mb-1">Set a new password</h1>
              <p className="text-xs text-ink2 mb-5">
                Minimum 12 characters. Changing the password signs out every
                active PayFlow session.
              </p>
              <form onSubmit={submitNewPassword} className="space-y-4">
                <div>
                  <Label htmlFor="new-password">New password</Label>
                  <Input
                    id="new-password"
                    type="password"
                    autoComplete="new-password"
                    required
                    minLength={12}
                    value={password}
                    onChange={(e) => setPassword(e.target.value)}
                    placeholder="••••••••••••"
                  />
                </div>
                <div>
                  <Label htmlFor="confirm-password">Confirm password</Label>
                  <Input
                    id="confirm-password"
                    type="password"
                    autoComplete="new-password"
                    required
                    minLength={12}
                    value={confirm}
                    onChange={(e) => setConfirm(e.target.value)}
                    placeholder="••••••••••••"
                  />
                </div>
                <Button type="submit" variant="green" className="w-full" disabled={busy}>
                  {busy ? "Updating…" : "Update password"}
                </Button>
              </form>
            </>
          )}

          {stage === "done" && (
            <div className="text-center">
              <div className="mx-auto mb-3 flex h-10 w-10 items-center justify-center rounded-full bg-green/15 text-lg text-green">
                ✓
              </div>
              <h1 className="text-lg font-semibold text-ink mb-1">Password updated</h1>
              <p className="text-xs text-ink2 mb-5">
                Your password was changed and all active sessions were signed out.
              </p>
              <Link
                href="/login"
                className="inline-flex h-9 w-full items-center justify-center rounded-lg bg-[#3ee163] text-sm font-semibold text-[#08130a] shadow-[0_0_24px_rgba(62,225,99,0.25)] transition-colors hover:bg-[#4bef72]"
              >
                Sign in
              </Link>
            </div>
          )}

          {error && (
            <div
              role="alert"
              className="mt-4 rounded-lg border border-[#e5484d]/40 bg-[#e5484d]/10 px-3 py-2 text-xs text-[#ffb3b6] pf-rise"
            >
              {error.msg}
              {error.code && <code className="ml-2 font-mono opacity-80">{error.code}</code>}
            </div>
          )}
        </div>
        <div className="mt-4 text-center text-xs text-ink2">
          Remembered it? {" "}
          <Link href="/login" className="text-green hover:underline">
            Back to sign in
          </Link>
          {" · "}
          <Link href="/" className="text-ink3 hover:text-green transition-colors">
            <span aria-hidden>&larr;</span> Back to home
          </Link>
        </div>
      </div>
    </div>
  );
}
