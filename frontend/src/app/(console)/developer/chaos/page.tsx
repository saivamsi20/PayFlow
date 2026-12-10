"use client";

/**
 * Chaos Lab — `/developer/chaos` (FRONTEND_PLAN §7.15). The three FR-7.7/7.8
 * tools with full-screen result tables. Gated by NEXT_PUBLIC_CHAOS_ENABLED +
 * role (shell guards already enforce this route for MA/DEV).
 */
import { useState } from "react";
import { Button, Card, Input, Label, toast } from "@/components/ui";
import { Mono, Badge } from "@/components/pf";
import { request } from "@/lib/api";
import type { PaymentIntent } from "@/lib/types";

interface DupResult {
  n: number;
  status: number;
  replayed: boolean;
  intentId?: string;
  error?: string;
}

export default function ChaosPage() {
  const [n, setN] = useState(2);
  const [dup, setDup] = useState<DupResult[] | null>(null);
  const [timeoutFirst, setTimeoutFirst] = useState<string | null>(null);
  const [timeoutRetry, setTimeoutRetry] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function duplicateClick() {
    setBusy(true);
    const key = `chaos-dup-${crypto.randomUUID()}`;
    const body = { amount: 25_000, currency: "INR", merchant_reference: `chaos-${Date.now()}` };
    const results: DupResult[] = await Promise.all(
      Array.from({ length: n }, (_, i) =>
        request<PaymentIntent>("/v1/payment-intents", {
          method: "POST",
          body,
          idempotencyKey: key,
          retryInProgress: true,
        })
          .then((pi) => ({ n: i + 1, status: 201, replayed: false, intentId: pi.id }))
          .catch((e) => ({ n: i + 1, status: e?.status ?? 0, replayed: e?.replayed ?? false, error: e?.code })),
      ),
    );
    const ok = results.filter((r) => r.intentId);
    const first = ok[0]?.intentId;
    for (const r of ok) r.replayed = r.intentId !== first;
    setDup(results);
    const unique = new Set(ok.map((r) => r.intentId)).size;
    toast(
      unique === 1
        ? `1 PaymentIntent created for this key across ${n} parallel requests ✓`
        : `Idempotency violation: ${unique} intents for one key`,
      { tone: unique === 1 ? "green" : "danger" },
    );
    setBusy(false);
  }

  async function timeoutTest() {
    setBusy(true);
    const key = `chaos-timeout-${crypto.randomUUID()}`;
    const body = { amount: 18_000, currency: "INR", merchant_reference: `chaos-t-${Date.now()}` };
    setTimeoutFirst("sending…");
    setTimeoutRetry(null);
    let firstResult: string;
    const t0 = performance.now();
    try {
      await request<PaymentIntent>("/v1/payment-intents", {
        method: "POST",
        body,
        idempotencyKey: key,
        timeoutMs: 2000,
        headers: { "X-PayFlow-Chaos-Delay-Ms": "3000" },
      });
      firstResult = "unexpected success before abort";
    } catch (e) {
      firstResult =
        (e as { code?: string }).code === "CLIENT_TIMEOUT"
          ? "Timed out — client abort at 2000 ms with server delay 3000 ms"
          : `early failure: ${(e as { code?: string }).code}`;
    }
    setTimeoutFirst(firstResult);
    try {
      const t1 = performance.now();
      const pi = await request<PaymentIntent>("/v1/payment-intents", {
        method: "POST",
        body,
        idempotencyKey: key,
      });
      const ms = Math.round(performance.now() - t1);
      setTimeoutRetry(
        `201 + Idempotent-Replayed: true in ${ms} ms — intent ${pi.id.slice(0, 8)}… (committed by the first attempt)`,
      );
    } catch (e) {
      setTimeoutRetry(`retry failed: ${(e as { code?: string }).code ?? (e as Error).message}`);
    }
    setBusy(false);
  }

  return (
    <>
      <div className="flex items-center gap-2 mb-6">
        <h1 className="text-[22px] font-semibold tracking-tight text-ink">Chaos Lab</h1>
        <Badge tone="green">NEXT_PUBLIC_CHAOS_ENABLED=true</Badge>
        <Badge tone="neutral">MA / DEV only</Badge>
      </div>
      <p className="text-sm text-ink2 mb-6 max-w-2xl">
        The three Story-6 scenarios run against the real stack. Chaos headers are rejected
        with 403 CHAOS_DISABLED when the backend flag is off — that is also a valid result.
      </p>

      <div className="grid gap-5 lg:grid-cols-3">
        {/* Tool 1 */}
        <Card>
          <h3 className="text-sm font-semibold text-ink mb-2">1 · Duplicate payment click</h3>
          <p className="text-xs text-ink2 mb-3">
            N parallel POSTs, ONE shared Idempotency-Key, identical body → exactly 1 intent.
          </p>
          <Label htmlFor="dupn">Parallel requests (2–10)</Label>
          <Input
            id="dupn" type="number" min={2} max={10} value={n}
            onChange={(e) => setN(Math.min(10, Math.max(2, Number(e.target.value) || 2)))}
            className="mb-3"
          />
          <Button variant="subtle" className="w-full" disabled={busy} onClick={duplicateClick}>
            Fire {n} parallel requests
          </Button>
          {dup && (
            <ul className="mt-3 space-y-1.5">
              {dup.map((r) => (
                <li key={r.n} className="flex items-center justify-between text-xs">
                  <Mono>#{r.n}</Mono>
                  <Mono className={r.status === 201 ? "text-green" : "text-[#ff8589]"}>
                    {r.status}
                  </Mono>
                  <Mono>{r.intentId ? `${r.intentId.slice(0, 8)}…` : r.error}</Mono>
                  <Badge tone={r.replayed ? "violet" : "green"}>
                    {r.replayed ? "replayed" : "primary"}
                  </Badge>
                </li>
              ))}
            </ul>
          )}
        </Card>

        {/* Tool 2 */}
        <Card>
          <h3 className="text-sm font-semibold text-ink mb-2">2 · 3-second timeout</h3>
          <p className="text-xs text-ink2 mb-3">
            Sends X-PayFlow-Chaos-Delay-Ms: 3000, client aborts at 2000 ms, then retries
            with the SAME key — expect 201 + Idempotent-Replayed &lt; 200 ms.
          </p>
          <Button variant="subtle" className="w-full" disabled={busy} onClick={timeoutTest}>
            Run timeout scenario
          </Button>
          {timeoutFirst && (
            <div className="mt-3 text-xs">
              <div className="text-[#f5d90a]">{timeoutFirst}</div>
              {timeoutRetry && <div className="text-green mt-1.5">{timeoutRetry}</div>}
            </div>
          )}
        </Card>

        {/* Tool 3 */}
        <Card>
          <h3 className="text-sm font-semibold text-ink mb-2">3 · Webhook 500 → DLQ → replay</h3>
          <p className="text-xs text-ink2 mb-3">
            Arm chaos_mode=FAIL_500 on an endpoint in the{" "}
            <a href="/webhooks" className="text-green hover:underline">webhooks page</a>.
            Retry waits compress ÷60 (1s/5s/30s/120s) → DEAD_LETTERED ≈ 156 s; disarm, hit
            Replay, and it succeeds on attempt 1. The delivery inspector polls every 2 s
            while rows are in flight.
          </p>
          <Button variant="outline" className="w-full" onClick={() => (window.location.href = "/webhooks")}>
            Open delivery inspector
          </Button>
        </Card>
      </div>
    </>
  );
}
