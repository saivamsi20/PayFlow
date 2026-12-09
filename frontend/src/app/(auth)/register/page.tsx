"use client";

/**
 * Register — `/register` org onboarding (FRONTEND_PLAN §7.2). POST
 * /v1/organizations returns no token; on success we route to /login with the
 * email prefilled (FR-1.5 semantics kept). 409 EMAIL_ALREADY_REGISTERED
 * surfaces inline on the email field.
 */
import { useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { Button, Input, Label, Modal, toast } from "@/components/ui";
import { createOrganization } from "@/lib/queries";
import { isApiError } from "@/lib/problems";

function passwordScore(pw: string): number {
  let s = 0;
  if (pw.length >= 12) s++;
  if (pw.length >= 16) s++;
  if (/[A-Z]/.test(pw)) s++;
  if (/[a-z]/.test(pw)) s++;
  if (/\d/.test(pw)) s++;
  if (/[^A-Za-z0-9]/.test(pw)) s++;
  return Math.min(4, Math.floor(s / 1.5));
}

export default function RegisterPage() {
  const router = useRouter();
  const [org, setOrg] = useState("");
  const [email, setEmail] = useState("");
  const [pw, setPw] = useState("");
  const [busy, setBusy] = useState(false);
  const [fieldError, setFieldError] = useState<{ field: string; msg: string } | null>(null);
  const [created, setCreated] = useState(false);

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true);
    setFieldError(null);
    try {
      await createOrganization({ name: org, owner_email: email, owner_password: pw });
      setCreated(true);
    } catch (err) {
      const api = isApiError(err) ? err : null;
      const validation = api?.problem.errors?.[0];
      if (api?.code === "EMAIL_ALREADY_REGISTERED") {
        setFieldError({ field: "email", msg: "This email is already registered." });
      } else if (validation) {
        setFieldError({ field: validation.field, msg: validation.message });
      } else {
        toast(api?.detail ?? (err as Error).message, { tone: "danger" });
      }
    } finally {
      setBusy(false);
    }
  }

  const score = passwordScore(pw);
  const scoreLabel = ["too short", "weak", "fair", "strong", "excellent"][score];

  return (
    <div className="pf-wash relative flex min-h-screen items-center justify-center p-4">
      <div aria-hidden className="absolute inset-0 overflow-hidden">
        <div className="absolute -top-32 left-1/2 h-[420px] w-[720px] -translate-x-1/2 rounded-full bg-[#1f5229]/45 blur-[130px]" />
      </div>
      <div className="relative z-10 w-full max-w-md pf-rise">
        <Modal
          open={created}
          onClose={() => {
            setCreated(false);
            router.replace(`/login?created=1&email=${encodeURIComponent(email)}`);
          }}
          title="Organization created"
        >
          <p className="text-sm text-ink2">
            <span className="text-green font-medium">{org}</span> is ready — your first
            wallets (ESCROW / AVAILABLE in INR & USD) and default split rules are set up.
          </p>
          <p className="text-xs text-ink3 mt-2">
            For sign-in security the onboarding flow returns no token. Continue to sign in.
          </p>
          <Button
            variant="green"
            className="w-full mt-4"
            onClick={() => router.replace(`/login?created=1&email=${encodeURIComponent(email)}`)}
          >
            Continue to sign in
          </Button>
        </Modal>

        <div className="rounded-2xl border border-hairline bg-surface p-6">
          <h1 className="text-lg font-semibold text-ink mb-1">Create your organization</h1>
          <p className="text-xs text-ink2 mb-5">
            You become its MERCHANT_ADMIN owner.
          </p>
          <form onSubmit={submit} className="space-y-4">
            <div>
              <Label htmlFor="org">Organization name</Label>
              <Input
                id="org"
                required
                maxLength={200}
                value={org}
                onChange={(e) => setOrg(e.target.value)}
                placeholder="Acme Commerce Pvt Ltd"
              />
            </div>
            <div>
              <Label htmlFor="email">Owner email</Label>
              <Input
                id="email"
                type="email"
                required
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                placeholder="owner@acme.com"
                className={
                  fieldError?.field.includes("email") ? "ring-2 ring-[#e5484d]/50" : ""
                }
              />
              {fieldError?.field.includes("email") && (
                <p className="text-xs text-[#ff8589] mt-1.5">{fieldError.msg}</p>
              )}
            </div>
            <div>
              <Label htmlFor="pw">Password (min 12 chars)</Label>
              <Input
                id="pw"
                type="password"
                required
                minLength={12}
                value={pw}
                onChange={(e) => setPw(e.target.value)}
                placeholder="••••••••••••"
              />
              {pw && (
                <div className="mt-2 flex items-center gap-2">
                  <div className="h-1 flex-1 rounded-full bg-white/10 overflow-hidden">
                    <div
                      className="h-full rounded-full transition-all"
                      style={{
                        width: `${(score / 4) * 100}%`,
                        background:
                          score <= 1 ? "#e5484d" : score === 2 ? "#f5d90a" : "#3ee163",
                      }}
                    />
                  </div>
                  <span className="text-xs text-ink3 w-20">{scoreLabel}</span>
                </div>
              )}
              {fieldError?.field.includes("password") && (
                <p className="text-xs text-[#ff8589] mt-1.5">{fieldError.msg}</p>
              )}
            </div>
            <Button
              type="submit"
              variant="green"
              className="w-full"
              disabled={busy || pw.length < 12}
            >
              {busy ? "Creating…" : "Create organization"}
            </Button>
          </form>
          <div className="mt-4 text-center text-xs text-ink2">
            Already onboarded? {" "}
            <Link href="/login" className="text-green hover:underline">
              Sign in
            </Link>
          </div>
        </div>
      </div>
    </div>
  );
}
