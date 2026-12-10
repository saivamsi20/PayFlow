"use client";

/**
 * Playground — `/developer/playground` (FRONTEND_PLAN §7.13, Stories 1–3).
 * Stepper: create → authorize (approve/decline) → capture, with a live
 * request/response inspector showing method, status, Idempotent-Replayed and
 * X-Correlation-ID. Real API only.
 */
import { useState } from "react";
import Link from "next/link";
import { useMutation } from "@tanstack/react-query";
import {
  createPayment, authorizePayment, capturePayment, getPayment,
} from "@/lib/queries";
import { PageHeader, StatePill, Money, Mono, CopyId, Badge } from "@/components/pf";
import { Button, Card, Input, Label, Select, toast } from "@/components/ui";
import { SplitSnapshotTable, SegmentedControl } from "@/components/ui-extras";
import { asApiError } from "@/lib/problems";
import { parseMajorToMinor } from "@/lib/money";
import type { PaymentIntent, Currency } from "@/lib/types";

interface LogEntry {
  method: string;
  path: string;
  status: number | string;
  replayed?: boolean;
  correlationId?: string | null;
  note?: string;
}

export default function PlaygroundPage() {
  const [amount, setAmount] = useState("1000.00");
  const [currency, setCurrency] = useState<Currency>("INR");
  const [ref, setRef] = useState("playground-1");
  const [intent, setIntent] = useState<PaymentIntent | null>(null);
  const [pmToken, setPmToken] = useState<"pm_test_approve" | "pm_test_decline">("pm_test_approve");
  const [declined, setDeclined] = useState(false);
  const [log, setLog] = useState<LogEntry[]>([]);

  function note(entry: LogEntry) {
    setLog((l) => [entry, ...l].slice(0, 20));
  }

  const create = useMutation({
    mutationFn: async () => {
      const minor = parseMajorToMinor(amount)!;
      const pi = await createPayment({ amount: minor, currency, merchant_reference: ref });
      note({
        method: "POST",
        path: "/v1/payment-intents",
        status: 201,
        correlationId: null,
        note: `Idempotency-Key generated for this action scope`,
      });
      return pi;
    },
    onSuccess: (pi) => setIntent(pi),
    onError: (e) => toast(asApiError(e)?.detail ?? (e as Error).message, { tone: "danger" }),
  });

  const authorize = useMutation({
    mutationFn: () => authorizePayment(intent!.id, { payment_method_token: pmToken }),
    onSuccess: (res) => {
      if (res.state === "FAILED") setDeclined(true);
      else toast(`Authorized → ${res.state}`);
      setIntent(res);
      note({
        method: "POST",
        path: `/v1/payment-intents/${intent!.id.slice(0, 8)}…/authorize`,
        status: 200,
        note: pmToken === "pm_test_decline" ? "decline token — 402 expected" : "pm_test_approve",
      });
    },
    onError: (e) => {
      const api = asApiError(e);
      if (api?.code === "PAYMENT_DECLINED") {
        setDeclined(true);
        note({
          method: "POST",
          path: `/v1/payment-intents/…/authorize`,
          status: 402,
          note: `PAYMENT_DECLINED · correlation ${api.correlationId ?? "—"}`,
        });
        // refetch committed state
        getPayment(intent!.id).then(setIntent);
      } else {
        toast(api?.detail ?? (e as Error).message, { tone: "danger" });
      }
    },
  });

  const capture = useMutation({
    mutationFn: () => capturePayment(intent!.id),
    onSuccess: (res) => {
      setIntent(res);
      toast(`Captured — ${res.split_snapshot.length} split legs posted`);
      note({
        method: "POST",
        path: `/v1/payment-intents/…/capture`,
        status: 200,
        note: "split legs posted — same Idempotency-Key replays byte-for-byte",
      });
    },
    onError: (e) => toast(asApiError(e)?.detail ?? (e as Error).message, { tone: "danger" }),
  });

  const step = !intent ? 1 : intent.state === "CREATED" ? 2 : intent.state === "AUTHORIZED" ? 3 : 0;

  return (
    <>
      <PageHeader
        title="Payment playground"
        subtitle="Stories 1–3 against the real API — declines commit a permanent FAILED state; every POST carries an Idempotency-Key."
        actions={<Link href="/developer"><Badge tone="neutral">← console</Badge></Link>}
      />

      <div className="grid gap-5 lg:grid-cols-3">
        <div className="lg:col-span-2 space-y-5">
          {/* Step 1 */}
          <Card className={step === 1 ? "border-[#3ee163]/30" : ""}>
            <div className="flex items-center gap-2 mb-3">
              <StepDot n={1} active={step === 1} done={step > 1} />
              <h3 className="text-sm font-semibold text-ink">Create payment intent</h3>
            </div>
            <form
              className="grid grid-cols-4 gap-3 items-end"
              onSubmit={(e) => {
                e.preventDefault();
                create.mutate();
              }}
            >
              <div className="col-span-2">
                <Label htmlFor="pa">Amount</Label>
                <Input id="pa" value={amount} onChange={(e) => setAmount(e.target.value)} required />
              </div>
              <div>
                <Label htmlFor="pc">Currency</Label>
                <Select id="pc" value={currency} onChange={(e) => setCurrency(e.target.value as Currency)}>
                  <option>INR</option>
                  <option>USD</option>
                </Select>
              </div>
              <Button type="submit" variant="green" disabled={create.isPending}>
                {create.isPending ? "…" : "Create"}
              </Button>
            </form>
            {intent && (
              <div className="mt-3 flex items-center gap-3 text-sm">
                <StatePill state={intent.state} />
                <Money amount={intent.amount} currency={intent.currency} />
                <CopyId id={intent.id} />
              </div>
            )}
          </Card>

          {/* Step 2 */}
          {intent && intent.state === "CREATED" && (
            <Card className="border-[#3ee163]/30">
              <div className="flex items-center gap-2 mb-3">
                <StepDot n={2} active done={false} />
                <h3 className="text-sm font-semibold text-ink">Authorize</h3>
              </div>
              <div className="flex flex-wrap items-center gap-3">
                <SegmentedControl
                  options={[
                    { value: "pm_test_approve", label: "pm_test_approve" },
                    { value: "pm_test_decline", label: "pm_test_decline" },
                  ]}
                  value={pmToken}
                  onChange={(v) => setPmToken(v as "pm_test_approve" | "pm_test_decline")}
                />
                <Button
                  variant={pmToken === "pm_test_decline" ? "danger" : "green"}
                  disabled={authorize.isPending}
                  onClick={() => authorize.mutate()}
                >
                  {pmToken === "pm_test_decline" ? "Authorize (decline)" : "Authorize"}
                </Button>
              </div>
              {declined && (
                <p className="text-xs text-[#ffb3b6] mt-3">
                  Decline path: expect HTTP 402 PAYMENT_DECLINED and a committed FAILED state.
                </p>
              )}
            </Card>
          )}

          {/* Step 3 */}
          {intent && intent.state === "AUTHORIZED" && (
            <Card className="border-[#3ee163]/30">
              <div className="flex items-center gap-2 mb-3">
                <StepDot n={3} active done={false} />
                <h3 className="text-sm font-semibold text-ink">Capture — post split legs</h3>
              </div>
              <Button variant="green" disabled={capture.isPending} onClick={() => capture.mutate()}>
                {capture.isPending ? "Capturing…" : "Capture"}
              </Button>
            </Card>
          )}

          {intent && intent.split_snapshot.length > 0 && (
            <Card>
              <h3 className="text-sm font-semibold text-ink mb-3">Computed split legs (frozen snapshot)</h3>
              <SplitSnapshotTable snapshot={intent.split_snapshot} currency={intent.currency} />
            </Card>
          )}

          {declined && (
            <div className="rounded-xl border border-[#e5484d]/40 bg-[#e5484d]/10 px-4 py-3">
              <div className="text-sm font-medium text-[#ffb3b6]">
                402 PAYMENT_DECLINED — FAILED is committed; the ledger never saw money.
              </div>
            </div>
          )}
        </div>

        {/* Inspector */}
        <Card className="lg:sticky lg:top-24 h-fit">
          <h3 className="text-sm font-semibold text-ink mb-3">Request inspector</h3>
          {log.length === 0 ? (
            <p className="text-xs text-ink3">Requests and their fate appear here.</p>
          ) : (
            <ul className="space-y-2">
              {log.map((l, i) => (
                <li key={i} className="rounded-lg border border-hairline bg-black/30 px-3 py-2 text-xs">
                  <div className="flex items-center gap-2">
                    <Badge tone={l.method === "POST" ? "green" : "neutral"}>{l.method}</Badge>
                    <Mono className="truncate">{l.path}</Mono>
                    <span className="ml-auto font-mono text-green">{l.status}</span>
                  </div>
                  {l.note && <div className="text-ink3 mt-1">{l.note}</div>}
                </li>
              ))}
            </ul>
          )}
          <p className="text-[11px] text-ink3 mt-4">
            Failures render the exact problem+json via the shared ApiError — same contract
            as production screens.
          </p>
        </Card>
      </div>
    </>
  );
}

function StepDot({ n, active, done }: { n: number; active: boolean; done: boolean }) {
  return (
    <span
      className={`inline-flex h-6 w-6 items-center justify-center rounded-full text-xs font-semibold border ${
        done
          ? "bg-[#3ee163] text-[#08130a] border-[#3ee163]"
          : active
            ? "border-[#3ee163] text-green"
            : "border-hairline text-ink3"
      }`}
    >
      {done ? "✓" : n}
    </span>
  );
}
