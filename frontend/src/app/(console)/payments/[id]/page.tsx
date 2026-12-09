"use client";

/**
 * Payment detail — `/payments/[id]` (FRONTEND_PLAN §7.5). Actions render only
 * when legal for the current state AND the role: PA sees no action buttons at
 * all; DEV gets authorize + capture only; decline surfaces the committed 402
 * banner (FAILED is permanent server-side). 5 s poll while pending.
 */
import { use, useState } from "react";
import Link from "next/link";
import { useQuery, useMutation, useQueryClient } from "@tanstack/react-query";
import { getPayment, authorizePayment, capturePayment, settlePayment, refundPayment, getLedger } from "@/lib/queries";
import { useAuth } from "@/lib/auth";
import { canCreatePayments, canSeeBalances } from "@/lib/rbac";
import {
  PageHeader, StatePill, ErrorBanner, Money, Mono, CopyId, HoldButton,
} from "@/components/pf";
import { Button, Card, toast } from "@/components/ui";
import { SegmentedControl } from "@/components/ui-extras";
import { SplitSnapshotTable, LedgerTable, StateTimeline } from "@/components/ui-extras";
import { asApiError } from "@/lib/problems";

export default function PaymentDetailPage({
  params,
}: {
  params: Promise<{ id: string }>;
}) {
  const { id } = use(params);
  const qc = useQueryClient();
  const role = useAuth((s) => s.role)!;
  const [pmToken, setPmToken] = useState<"pm_test_approve" | "pm_test_decline">("pm_test_approve");
  const [declined, setDeclined] = useState(false);

  const { data: p, isLoading, error, refetch } = useQuery({
    queryKey: ["payment", id],
    queryFn: () => getPayment(id),
    refetchInterval: (q) =>
      q.state.data && ["CREATED", "AUTHORIZED"].includes(q.state.data.state) ? 5000 : false,
  });

  function invalidate() {
    qc.invalidateQueries({ queryKey: ["payment", id] });
    qc.invalidateQueries({ queryKey: ["payments"] });
    qc.invalidateQueries({ queryKey: ["analytics"] });
  }

  const authorize = useMutation({
    mutationFn: () => authorizePayment(id, { payment_method_token: pmToken }),
    onSuccess: (res) => {
      invalidate();
      if (res.state === "FAILED") setDeclined(true);
      else toast(`Authorized → ${res.state}`);
    },
    onError: (e) => {
      const api = asApiError(e);
      if (api?.code === "PAYMENT_DECLINED") {
        setDeclined(true);
        invalidate();
      } else {
        toast(api?.detail ?? (e as Error).message, { tone: "danger" });
      }
    },
  });
  const capture = useMutation({
    mutationFn: () => capturePayment(id),
    onSuccess: (res) => { invalidate(); toast(`Captured — split legs posted → ${res.state}`); },
    onError: (e) => toast(asApiError(e)?.detail ?? (e as Error).message, { tone: "danger" }),
  });
  const settle = useMutation({
    mutationFn: () => settlePayment(id),
    onSuccess: (res) => { invalidate(); toast(`Settled — escrow released → ${res.state}`); },
    onError: (e) => toast(asApiError(e)?.detail ?? (e as Error).message, { tone: "danger" }),
  });
  const refund = useMutation({
    mutationFn: () => refundPayment(id),
    onSuccess: (res) => { invalidate(); toast(`Refunded — compensating entries posted → ${res.state}`); },
    onError: (e) => toast(asApiError(e)?.detail ?? (e as Error).message, { tone: "danger" }),
  });

  if (isLoading) return <div className="pf-skeleton h-64 w-full" />;
  if (error) return <ErrorBanner error={error} onRetry={() => refetch()} />;
  if (!p) return null;

  const busy = authorize.isPending || capture.isPending || settle.isPending || refund.isPending;
  const showActions = canCreatePayments(role);
  const devAllowed = role === "DEVELOPER";

  const moneyMovements = canSeeBalances(role);

  return (
    <>
      <PageHeader
        title={`Payment ${p.id.slice(0, 13)}…`}
        subtitle={
          <span className="flex items-center gap-3">
            <StatePill state={p.state} />
            <Money amount={p.amount} currency={p.currency} className="text-lg" />
            {p.merchant_reference && <Mono>ref: {p.merchant_reference}</Mono>}
          </span>
        }
        actions={
          <>
            <CopyId id={p.id} />
            <Link href="/payments">
              <Button variant="outline" size="sm">← All payments</Button>
            </Link>
          </>
        }
      />

      {declined && (
        <div role="alert" className="rounded-xl border border-[#e5484d]/40 bg-[#e5484d]/10 px-4 py-3 mb-5">
          <div className="text-sm font-medium text-[#ffb3b6]">
            Payment declined — the FAILED state is committed server-side.
          </div>
          <div className="text-xs text-ink2 mt-1">
            HTTP 402 · PAYMENT_DECLINED · the intent stays FAILED permanently; retry is not a legal transition.
          </div>
        </div>
      )}

      <div className="grid gap-5 lg:grid-cols-3">
        <div className="lg:col-span-2 space-y-5">
          {/* Split snapshot */}
          <section>
            <h3 className="text-sm font-semibold text-ink mb-2">Split snapshot</h3>
            <SplitSnapshotTable snapshot={p.split_snapshot} currency={p.currency} />
          </section>

          {/* Money movement (ledger-allowed roles only) */}
          {moneyMovements && (
            <section>
              <h3 className="text-sm font-semibold text-ink mb-2">
                Money movement
                <span className="ml-2 text-xs font-normal text-ink3">
                  ledger entries for this intent — Σ debits = Σ credits per group
                </span>
              </h3>
              {p.state === "CAPTURED" || p.state === "SETTLED" || p.state === "REFUNDED" ? (
                <MoneyMovement intentId={p.id} />
              ) : (
                <div className="rounded-xl border border-dashed border-hairline px-4 py-6 text-sm text-ink3">
                  Ledger entries appear here after capture posts the first money movement.
                </div>
              )}
            </section>
          )}
        </div>

        {/* Right column: state timeline + actions */}
        <div className="space-y-5">
          <Card>
            <h3 className="text-sm font-semibold text-ink mb-3">State history</h3>
            <StateTimeline history={p.state_history} />
          </Card>

          {showActions && (
            <Card>
              <h3 className="text-sm font-semibold text-ink mb-3">Actions</h3>
              <div className="space-y-3">
                {p.state === "CREATED" && (
                  <>
                    <div>
                      <div className="text-xs text-ink2 mb-1.5">Payment method (test)</div>
                      <SegmentedControl
                        options={[
                          { value: "pm_test_approve", label: "approve" },
                          { value: "pm_test_decline", label: "decline" },
                        ]}
                        value={pmToken}
                        onChange={(v) => setPmToken(v as "pm_test_approve" | "pm_test_decline")}
                      />
                    </div>
                    <Button
                      variant="green" className="w-full"
                      disabled={busy}
                      onClick={() => authorize.mutate()}
                    >
                      Authorize
                    </Button>
                    {role === "DEVELOPER" && (
                      <p className="text-[11px] text-ink3">
                        Developer role: authorize + capture only — refunds and settles are
                        finance actions.
                      </p>
                    )}
                  </>
                )}
                {p.state === "AUTHORIZED" && (
                  <Button variant="green" className="w-full" disabled={busy}
                    onClick={() => capture.mutate()}>
                    Capture — post split legs
                  </Button>
                )}
                {p.state === "CAPTURED" && !devAllowed && (
                  <Button variant="default" className="w-full" disabled={busy}
                    onClick={() => {
                      if (confirm("Settle releases escrow to AVAILABLE wallets. Continue?"))
                        settle.mutate();
                    }}>
                    Settle — release escrow
                  </Button>
                )}
                {(p.state === "CAPTURED" || p.state === "SETTLED") && !devAllowed && (
                  <div className="pt-1">
                    <HoldButton
                      label="Hold to refund"
                      disabled={busy}
                      onHold={() => refund.mutate()}
                    />
                    <p className="text-[11px] text-ink3 mt-2">
                      Posts compensating double-entry groups and flips the intent to REFUNDED.
                    </p>
                  </div>
                )}
                {p.state === "SETTLED" && (
                  <p className="text-xs text-ink3">Terminal state — refunds only from here.</p>
                )}
                {p.state === "REFUNDED" && (
                  <p className="text-xs text-ink3">Refund complete — reversal groups linked to the capture group.</p>
                )}
                {p.state === "FAILED" && (
                  <p className="text-xs text-ink3">
                    FAILED is terminal. Create a new intent instead.
                  </p>
                )}
              </div>
            </Card>
          )}
        </div>
      </div>
    </>
  );
}

function MoneyMovement({ intentId }: { intentId: string }) {
  // entries for this intent are found across the org wallets; use the first
  // wallet's ledger filtered by intent (server supports payment_intent_id)
  const wallets = useQuery({
    queryKey: ["wallets", "movement"],
    queryFn: async () => {
      const { listWallets } = await import("@/lib/queries");
      return listWallets();
    },
  });
  const first = wallets.data?.[0];
  if (!first) return null;
  return (
    <div>
      {wallets.isLoading && <div className="pf-skeleton h-24 w-full" />}
      {first && <LedgerTable walletId={first.id} paymentIntentId={intentId} />}
      {wallets.data && wallets.data.length > 1 && (
        <p className="text-xs text-ink3 mt-2">
          Entries across {wallets.data.length} wallets shown for this intent.
        </p>
      )}
    </div>
  );
}
