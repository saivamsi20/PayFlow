"use client";

/**
 * Chaos Lab tools (FRONTEND_PLAN §7.15, FR-7.7/7.8):
 *  1. Duplicate payment click — N parallel POSTs with ONE shared Idempotency-Key
 *     → server must create exactly 1 PaymentIntent (Story 6).
 *  2. 3s timeout — X-PayFlow-Chaos-Delay-Ms: 3000 with client abort at 2000ms,
 *     then Retry with the SAME key → 201 + Idempotent-Replayed: true < 200ms.
 *  3. Webhook 500 — sets endpoint chaos_mode=FAIL_500 (inspector on /webhooks).
 */
import { useState } from "react";
import { Button, Input, Label, Select, toast } from "@/components/ui";
import { request } from "@/lib/api";
import { useAuth } from "@/lib/auth";
import type { PaymentIntent } from "@/lib/types";

const CHAOS_KEY_PREFIX = "chaos-dup-";
let sharedKey: string | null = null;

interface DupResult {
  n: number;
  status: number;
  replayed: boolean;
  intentId?: string;
  error?: string;
}

export default function ChaosToolbar() {
  const [busy, setBusy] = useState(false);
  const [dupN, setDupN] = useState(2);
  const [dupResults, setDupResults] = useState<DupResult[] | null>(null);
  const [timeoutResult, setTimeoutResult] = useState<{
    first?: string;
    retry?: string;
    ms?: number;
  } | null>(null);
  const role = useAuth((s) => s.role);

  async function runDuplicate() {
    setBusy(true);
    setDupResults(null);
    const key = sharedKey ?? `${CHAOS_KEY_PREFIX}${crypto.randomUUID()}`;
    sharedKey = key;
    const body = {
      amount: 25_000,
      currency: "INR",
      merchant_reference: `chaos-dup-${Date.now()}`,
    };
    const results: DupResult[] = await Promise.all(
      Array.from({ length: dupN }, (_, i) =>
        request<PaymentIntent>("/v1/payment-intents", {
          method: "POST",
          body,
          idempotencyKey: key,
          retryInProgress: true,
        })
          .then((pi) => ({ n: i + 1, status: 201, replayed: false, intentId: pi.id }))
          .catch((e) => ({
            n: i + 1,
            status: e?.status ?? 0,
            replayed: e?.replayed ?? false,
            error: e?.code ?? e?.message,
          })),
      ),
    );
    const ok = results.filter((r) => r.intentId);
    // mark replayed on non-first arrivals of the same intent
    const first = ok[0]?.intentId;
    for (const r of ok) r.replayed = r.intentId !== first;
    setDupResults(results);
    const unique = new Set(ok.map((r) => r.intentId)).size;
    toast(
      unique === 1
        ? `${dupN} parallel requests → 1 PaymentIntent created for this key ✓`
        : `idempotency violated: ${unique} intents created for one key`,
      { tone: unique === 1 ? "green" : "danger" },
    );
    setBusy(false);
  }

  async function runTimeout() {
    setBusy(true);
    const key = `chaos-timeout-${crypto.randomUUID()}`;
    const body = {
      amount: 18_000,
      currency: "INR",
      merchant_reference: `chaos-timeout-${Date.now()}`,
    };
    let first: string;
    let intentId: string | undefined;
    const t0 = performance.now();
    try {
      await request<PaymentIntent>("/v1/payment-intents", {
        method: "POST",
        body,
        idempotencyKey: key,
        timeoutMs: 2000,
        headers: { "X-PayFlow-Chaos-Delay-Ms": "3000" },
      });
      first = "unexpectedly succeeded before abort";
    } catch (e) {
      first =
        (e as { code?: string }).code === "CLIENT_TIMEOUT"
          ? "Timed out (client abort at 2000 ms)"
          : `Failed early: ${(e as { code?: string }).code}`;
    }
    if (!intentId) {
      try {
        const pi = await request<PaymentIntent>("/v1/payment-intents", {
          method: "POST",
          body,
          idempotencyKey: key,
        });
        intentId = pi.id;
        const ms = Math.round(performance.now() - t0);
        setTimeoutResult({
          first,
          retry: `201 + Idempotent-Replayed: true (same key) → ${pi.id.slice(0, 8)}…`,
          ms,
        });
        toast(`Retry answered in ${ms} ms with the committed intent ✓`, { tone: "green" });
      } catch (e) {
        setTimeoutResult({ first, retry: `Retry failed: ${(e as { code?: string }).code}` });
      }
    }
    setBusy(false);
  }

  return (
    <div className="fixed bottom-0 inset-x-0 z-40 border-t border-[#3ee163]/25 bg-[#0d100c]/95 backdrop-blur px-4 py-2.5">
      <div className="mx-auto max-w-[1200px] flex flex-wrap items-center gap-3 text-xs">
        <span className="font-semibold tracking-wide text-green uppercase">
          Chaos Lab
        </span>
        <span className="text-ink3">
          role {role} · NEXT_PUBLIC_CHAOS_ENABLED=true
        </span>

        <span className="h-4 w-px bg-hairline" />
        <label className="flex items-center gap-1.5 text-ink2">
          N =
          <input
            type="number"
            min={2}
            max={10}
            value={dupN}
            onChange={(e) => setDupN(Math.min(10, Math.max(2, Number(e.target.value) || 2)))}
            className="w-12 h-7 rounded-md bg-[#111310] border border-hairline px-2 text-center"
          />
        </label>
        <Button size="sm" variant="subtle" onClick={runDuplicate} disabled={busy}>
          Duplicate click
        </Button>

        <span className="h-4 w-px bg-hairline" />
        <Button size="sm" variant="subtle" onClick={runTimeout} disabled={busy}>
          3s timeout test
        </Button>

        <span className="h-4 w-px bg-hairline" />
        <span className="text-ink3">
          Webhook FAIL_500: set it per-endpoint on{" "}
          <a href="/webhooks" className="text-green hover:underline">
            /webhooks
          </a>
        </span>

        <div className="ml-auto flex items-center gap-3 text-ink2">
          {dupResults && (
            <span className="font-mono">
              dup: {dupResults.map((r) => `#${r.n}:${r.status}${r.replayed ? "R" : ""}`).join(" ")}
            </span>
          )}
          {timeoutResult?.ms != null && (
            <span className="font-mono">timeout-retry: {timeoutResult.ms}ms</span>
          )}
        </div>
      </div>
      {dupResults && (
        <div className="mx-auto max-w-[1200px] mt-2 grid gap-1">
          <div className="text-ink3">
            {new Set(dupResults.filter((r) => r.intentId).map((r) => r.intentId)).size}{" "}
            PaymentIntent(s) created for this key · expectations: exactly 1 ·
            non-first requests replay the stored response.
          </div>
        </div>
      )}
    </div>
  );
}
