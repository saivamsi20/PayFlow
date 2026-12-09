"use client";

/**
 * Shared feature components — create-payment dialog, state timeline,
 * split snapshot receipt, ledger table. Used across payments, wallets,
 * playground and admin screens.
 */
import React, { useState } from "react";
import Link from "next/link";
import { useQuery, useMutation, useQueryClient } from "@tanstack/react-query";
import {
  Button, Input, Label, Modal, Select, Table, Th, Td, toast,
} from "@/components/ui";
import {
  StatePill, Money, Mono, CopyId, ErrorBanner, EmptyState, relTime,
} from "@/components/pf";
import {
  createPayment, getLedger, adminGetWalletLedger,
} from "@/lib/queries";
import { isApiError } from "@/lib/problems";
import { parseMajorToMinor } from "@/lib/money";
import type {
  PaymentIntent, StateHistoryEntry, SplitLegSnapshot, LedgerEntry,
  Currency,
} from "@/lib/types";

/* --------------------------- SegmentedControl ------------------------------ */
export function SegmentedControl({
  options, value, onChange,
}: {
  options: { value: string; label: string }[];
  value: string;
  onChange: (v: string) => void;
}) {
  return (
    <div className="inline-flex rounded-lg border border-hairline bg-[#111310] p-0.5">
      {options.map((o) => (
        <button
          key={o.value}
          type="button"
          onClick={() => onChange(o.value)}
          className={`px-3 h-7 rounded-md text-xs transition-colors ${
            value === o.value
              ? "bg-deep/60 text-green border border-[#3ee163]/20"
              : "text-ink2 hover:text-ink"
          }`}
        >
          {o.label}
        </button>
      ))}
    </div>
  );
}

/* --------------------------- Create payment ------------------------------- */
export function CreatePaymentDialog({
  open, onClose, prefillIdempotency,
}: {
  open: boolean;
  onClose: () => void;
  prefillIdempotency?: string;
}) {
  const qc = useQueryClient();
  const [amount, setAmount] = useState("");
  const [currency, setCurrency] = useState<Currency>("INR");
  const [ref, setRef] = useState("");
  const [fieldError, setFieldError] = useState<string | null>(null);
  const [created, setCreated] = useState<PaymentIntent | null>(null);

  const mut = useMutation({
    mutationFn: () =>
      createPayment({
        amount: parseMajorToMinor(amount)!,
        currency,
        merchant_reference: ref || null,
      }),
    onSuccess: (pi) => {
      qc.invalidateQueries({ queryKey: ["payments"] });
      qc.invalidateQueries({ queryKey: ["analytics"] });
      setCreated(pi);
      toast(`PaymentIntent ${pi.id.slice(0, 8)}… created`);
    },
    onError: (e) => {
      const api = isApiError(e) ? e : null;
      setFieldError(api?.detail ?? (e as Error).message);
    },
  });

  const minor = parseMajorToMinor(amount);

  function reset() {
    setAmount("");
    setRef("");
    setFieldError(null);
    setCreated(null);
    onClose();
  }

  return (
    <Modal open={open} onClose={reset} title="Create payment intent">
      {created ? (
        <div className="space-y-4">
          <div className="rounded-xl border border-[#3ee163]/30 bg-deep/25 p-4">
            <div className="text-xs text-ink2">Created — state</div>
            <div className="flex items-center gap-3 mt-1">
              <StatePill state={created.state} />
              <Money amount={created.amount} currency={created.currency} className="text-lg" />
            </div>
            <div className="mt-2">
              <CopyId id={created.id} />
            </div>
          </div>
          <div className="flex gap-2">
            <Link href={`/payments/${created.id}`} className="flex-1">
              <Button variant="green" className="w-full">Open detail</Button>
            </Link>
            <Button variant="outline" onClick={reset}>Close</Button>
          </div>
        </div>
      ) : (
        <form
          className="space-y-4"
          onSubmit={(e) => {
            e.preventDefault();
            setFieldError(null);
            if (minor == null || minor < 1) {
              setFieldError("Enter a valid amount (e.g. 1000.50)");
              return;
            }
            mut.mutate();
          }}
        >
          <div className="grid grid-cols-3 gap-3">
            <div className="col-span-2">
              <Label htmlFor="amt">Amount (major units)</Label>
              <Input
                id="amt" inputMode="decimal" placeholder="1000.00" value={amount}
                onChange={(e) => setAmount(e.target.value)} required
              />
            </div>
            <div>
              <Label htmlFor="cur">Currency</Label>
              <Select id="cur" value={currency} onChange={(e) => setCurrency(e.target.value as Currency)}>
                <option>INR</option>
                <option>USD</option>
              </Select>
            </div>
          </div>
          <div>
            <Label htmlFor="mref">Merchant reference (optional)</Label>
            <Input id="mref" maxLength={64} value={ref} onChange={(e) => setRef(e.target.value)}
              placeholder="order-1001" />
          </div>
          {minor != null && (
            <p className="text-xs text-ink3">
              Sends <code className="font-mono">{minor}</code> minor units · a fresh
              Idempotency-Key is generated for this dialog (a double-click replays it).
            </p>
          )}
          {fieldError && (
            <div role="alert" className="rounded-lg border border-[#e5484d]/40 bg-[#e5484d]/10 px-3 py-2 text-xs text-[#ffb3b6]">
              {fieldError}
            </div>
          )}
          <Button type="submit" variant="green" className="w-full" disabled={mut.isPending}>
            {mut.isPending ? "Creating…" : "Create intent"}
          </Button>
        </form>
      )}
    </Modal>
  );
}

/* ---------------------------- StateTimeline ------------------------------- */
const ACTIONS = ["create", "authorize", "capture", "settle", "refund"] as const;
export function StateTimeline({ history }: { history: StateHistoryEntry[] }) {
  return (
    <ol className="relative ml-2 border-l border-hairline space-y-4">
      {history.map((h, i) => (
        <li key={i} className="pl-5 relative">
          <span
            className={`absolute -left-[7px] top-1 h-3 w-3 rounded-full border-2 ${
              h.to === "FAILED" ? "bg-[#e5484d] border-[#e5484d]/40"
                : h.to === "SETTLED" ? "bg-[#1f5229] border-[#3ee163]/50"
                : "bg-[#3ee163] border-[#3ee163]/30"
            }`}
          />
          <div className="flex items-center gap-2">
            <span className="text-xs uppercase tracking-wide text-ink3 font-mono">{h.action}</span>
            <StatePill state={h.to} />
            {i === history.length - 1 && (
              <span className="text-xs text-green">current</span>
            )}
          </div>
          <div className="text-xs text-ink3 mt-0.5 font-mono">
            {new Date(h.at).toLocaleString()} {h.from ? `· ${h.from} → ${h.to}` : ""}
          </div>
        </li>
      ))}
    </ol>
  );
}

/* -------------------------- SplitSnapshotTable ----------------------------- */
export function SplitSnapshotTable({
  snapshot, currency,
}: {
  snapshot: SplitLegSnapshot[];
  currency: Currency;
}) {
  const pctSum = snapshot
    .filter((l) => l.rule_type === "PERCENTAGE")
    .reduce((a, l) => a + l.value, 0);
  return (
    <div className="rounded-xl border border-hairline overflow-hidden">
      <div className="px-4 py-2.5 border-b border-hairline bg-card text-xs text-ink2">
        Split snapshot — frozen at create time (immutable). PERCENTAGE Σ {pctSum} bps
        {pctSum !== 10_000 ? " (plus FIXED legs)" : ""}
      </div>
      <table className="w-full text-sm">
        <thead>
          <tr>
            <Th>Destination</Th>
            <Th>Rule</Th>
            <Th>Value</Th>
            <Th>Wallet</Th>
          </tr>
        </thead>
        <tbody>
          {snapshot.map((leg) => (
            <tr key={leg.rule_id}>
              <Td>
                <span className={leg.destination_type === "PLATFORM_FEE" ? "text-[#c084fc]" : leg.destination_type === "ESCROW" ? "text-[#f5d90a]" : "text-green"}>
                  {leg.destination_type}
                </span>
              </Td>
              <Td><Mono>{leg.rule_type}</Mono></Td>
              <Td>
                {leg.rule_type === "PERCENTAGE" ? (
                  <Mono>{(leg.value / 100).toFixed(2)}%</Mono>
                ) : (
                  <Money amount={leg.value} currency={currency} />
                )}
                {leg.rule_type === "PERCENTAGE" && <Mono className="ml-1">({leg.value} bps)</Mono>}
              </Td>
              <Td><CopyId id={leg.destination_wallet_id} /></Td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/* ------------------------------ LedgerTable ------------------------------- */
export function LedgerTable({
  walletId, paymentIntentId, adminMode,
}: {
  walletId?: string;
  paymentIntentId?: string;
  adminMode?: boolean;
}) {
  const [cursor, setCursor] = useState<string | null>(null);
  const { data, isLoading, error, refetch } = useQuery({
    queryKey: ["ledger", walletId, paymentIntentId, cursor],
    queryFn: () => {
      if (adminMode && walletId) {
        return adminGetWalletLedger(walletId, { cursor: cursor ?? undefined, limit: 25 });
      }
      if (!walletId) throw new Error("walletId required");
      return getLedger(walletId, {
        payment_intent_id: paymentIntentId,
        cursor: cursor ?? undefined,
        limit: 25,
      });
    },
    staleTime: 20_000,
  });

  if (isLoading)
    return <div className="space-y-2">{Array.from({ length: 4 }).map((_, i) => <div key={i} className="pf-skeleton h-10 w-full" />)}</div>;
  if (error) return <ErrorBanner error={error} onRetry={() => refetch()} />;
  const items = data?.items ?? [];

  // zero-sum proof, recomputed client-side (FR-2 made visible)
  const debit = items.filter((e) => e.entry_type === "DEBIT").reduce((a, e) => a + e.amount, 0);
  const credit = items.filter((e) => e.entry_type === "CREDIT").reduce((a, e) => a + e.amount, 0);

  if (items.length === 0)
    return <EmptyState title="No ledger entries" body="Nothing has moved through this wallet in the selected window." />;

  return (
    <>
      <Table>
        <thead>
          <tr>
            <Th>At</Th>
            <Th>Type</Th>
            <Th>Amount</Th>
            <Th>Operation</Th>
            <Th>Group</Th>
            <Th>Intent</Th>
          </tr>
        </thead>
        <tbody>
          {items.map((e: LedgerEntry) => (
            <tr key={e.id} className={e.reverses_transaction_group_id ? "bg-[#c084fc]/5" : ""}>
              <Td><Mono>{relTime(e.created_at)}</Mono></Td>
              <Td>
                <span className={e.entry_type === "DEBIT" ? "text-[#ff8589]" : "text-green"}>
                  {e.entry_type} {e.entry_type === "DEBIT" ? "−" : "+"}
                </span>
              </Td>
              <Td><Money amount={e.amount} currency={e.currency} /></Td>
              <Td><Mono>{e.operation}</Mono></Td>
              <Td><CopyId id={e.transaction_group_id} />
                {e.reverses_transaction_group_id && (
                  <span className="ml-1.5 text-[10px] text-[#c084fc]" title={`reverses ${e.reverses_transaction_group_id}`}>
                    ⟲ reversal
                  </span>
                )}
              </Td>
              <Td>{e.payment_intent_id ? <CopyId id={e.payment_intent_id} /> : "—"}</Td>
            </tr>
          ))}
        </tbody>
      </Table>
      <div className="mt-3 flex items-center justify-between text-xs text-ink3">
        <span className="font-mono">
          Σ debits {debit} · Σ credits {credit} · drift{" "}
          <span className={debit - credit === 0 ? "text-green" : "text-[#ff8589]"}>
            {debit - credit === 0 ? "0 (balanced)" : String(debit - credit)}
          </span>
        </span>
        <Button size="sm" variant="outline" disabled={!data?.next_cursor}
          onClick={() => setCursor(data!.next_cursor)}>
          Load more
        </Button>
      </div>
    </>
  );
}
