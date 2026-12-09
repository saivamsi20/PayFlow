"use client";

/**
 * Wallets & Ledger — `/wallets` (FRONTEND_PLAN §7.6). PA/MA/FM only (guard in
 * shell). Tabs: Wallets | Ledger | Withdrawals. Zero-sum footer recomputed
 * client-side; 422 INSUFFICIENT_BALANCE surfaces inline with short wallet ids.
 */
import { useState } from "react";
import { useQuery, useMutation, useQueryClient } from "@tanstack/react-query";
import { listWallets, withdraw } from "@/lib/queries";
import { useAuth } from "@/lib/auth";
import { PageHeader, StatTile, Money, ErrorBanner, EmptyState, Mono, CopyId } from "@/components/pf";
import { Button, Input, Label, Select, Tabs, Card, toast } from "@/components/ui";
import { LedgerTable } from "@/components/ui-extras";
import { isApiError } from "@/lib/problems";
import { parseMajorToMinor } from "@/lib/money";
import type { Wallet, Currency } from "@/lib/types";

const TYPE_GLYPH: Record<string, string> = {
  ESCROW: "🔒",
  AVAILABLE: "💧",
  PLATFORM_FEE: "⊗",
};

export default function WalletsPage() {
  const role = useAuth((s) => s.role)!;
  const [tab, setTab] = useState("wallets");
  const [ledgerWallet, setLedgerWallet] = useState<string | null>(null);

  const { data: wallets, isLoading, error, refetch } = useQuery({
    queryKey: ["wallets"],
    queryFn: listWallets,
    staleTime: 20_000,
  });

  return (
    <>
      <PageHeader
        title="Wallets & Ledger"
        subtitle="Every balance is a cached view of the ledger — the ledger is the source of truth."
        actions={
          <Tabs
            tabs={[
              { value: "wallets", label: "Wallets" },
              { value: "ledger", label: "Ledger" },
              ...(role === "MERCHANT_ADMIN" || role === "FINANCE_MANAGER"
                ? [{ value: "withdrawals", label: "Withdrawals" }]
                : []),
            ]}
            value={tab}
            onChange={setTab}
          />
        }
      />

      {error && <ErrorBanner error={error} onRetry={() => refetch()} />}

      {tab === "wallets" && (
        <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
          {isLoading &&
            Array.from({ length: 4 }).map((_, i) => <div key={i} className="pf-skeleton h-32 w-full" />)}
          {wallets?.map((w) => (
            <button
              key={w.id}
              onClick={() => {
                setLedgerWallet(w.id);
                setTab("ledger");
              }}
              className="text-left rounded-xl border border-hairline bg-card p-4 relative overflow-hidden hover:bg-card-hover transition-colors"
            >
              <div className="flex items-center gap-2 text-xs text-ink2">
                <span aria-hidden>{TYPE_GLYPH[w.type]}</span>
                {w.type} · {w.currency}
              </div>
              <div className="mt-2 text-2xl font-semibold text-ink tabular-nums">
                <Money amount={w.cached_balance} currency={w.currency} />
              </div>
              <div className="mt-2"><CopyId id={w.id} /></div>
              <div className="absolute -right-5 -bottom-6 h-20 w-20 rounded-full bg-glow blur-2xl" />
            </button>
          ))}
          {!isLoading && wallets && wallets.length === 0 && (
            <div className="col-span-full">
              <EmptyState title="No wallets" body="Wallets are provisioned during onboarding." />
            </div>
          )}
        </div>
      )}

      {tab === "ledger" && (
        <section className="space-y-4">
          <div className="flex items-center gap-3 flex-wrap">
            <span className="text-xs text-ink2">Wallet</span>
            <Select value={ledgerWallet ?? ""} onChange={(e) => setLedgerWallet(e.target.value || null)}>
              <option value="">All wallets (select one)</option>
              {wallets?.map((w) => (
                <option key={w.id} value={w.id}>
                  {w.type} · {w.currency} · {w.id.slice(0, 8)}…
                </option>
              ))}
            </Select>
          </div>
          {ledgerWallet ? (
            <LedgerTable walletId={ledgerWallet} />
          ) : (
            <EmptyState
              title="Pick a wallet"
              body="The ledger endpoint is per-wallet. Select a wallet above — or click a wallet card."
            />
          )}
        </section>
      )}

      {tab === "withdrawals" && (role === "MERCHANT_ADMIN" || role === "FINANCE_MANAGER") && (
        <WithdrawalsPanel wallets={wallets ?? []} />
      )}
    </>
  );
}

function WithdrawalsPanel({ wallets }: { wallets: Wallet[] }) {
  const qc = useQueryClient();
  const available = wallets.filter((w) => w.type === "AVAILABLE");
  const [walletId, setWalletId] = useState<string>("");
  const [amount, setAmount] = useState("");
  const [inlineError, setInlineError] = useState<{ msg: string; shortIds?: string[] } | null>(null);
  const wallet = available.find((w) => w.id === walletId);

  const mut = useMutation({
    mutationFn: () =>
      withdraw(walletId, { amount: parseMajorToMinor(amount)!, currency: wallet!.currency }),
    onSuccess: (res) => {
      qc.invalidateQueries({ queryKey: ["wallets"] });
      qc.invalidateQueries({ queryKey: ["ledger"] });
      qc.invalidateQueries({ queryKey: ["analytics"] });
      toast(`Withdrawal posted — group ${res.transaction_group_id.slice(0, 8)}…`);
      setAmount("");
      setInlineError(null);
    },
    onError: (e) => {
      const api = isApiError(e) ? e : null;
      if (api?.code === "INSUFFICIENT_BALANCE") {
        setInlineError({
          msg: api.detail ?? "Insufficient balance",
          shortIds: api.problem.short_wallet_ids,
        });
      } else {
        setInlineError({ msg: api?.detail ?? (e as Error).message });
      }
    },
  });

  return (
    <div className="grid gap-5 lg:grid-cols-2">
      <Card>
        <h3 className="text-sm font-semibold text-ink mb-3">New withdrawal</h3>
        <form
          className="space-y-4"
          onSubmit={(e) => {
            e.preventDefault();
            setInlineError(null);
            if (!walletId) return setInlineError({ msg: "Pick an AVAILABLE wallet." });
            const minor = parseMajorToMinor(amount);
            if (minor == null || minor < 1)
              return setInlineError({ msg: "Enter a valid amount." });
            mut.mutate();
          }}
        >
          <div>
            <Label htmlFor="w">Wallet (AVAILABLE only)</Label>
            <Select id="w" value={walletId} onChange={(e) => setWalletId(e.target.value)}>
              <option value="">Select…</option>
              {available.map((w) => (
                <option key={w.id} value={w.id}>
                  {w.currency} · balance {(w.cached_balance / 100).toFixed(2)} · {w.id.slice(0, 8)}…
                </option>
              ))}
            </Select>
          </div>
          <div>
            <Label htmlFor="wa">Amount (major units)</Label>
            <Input id="wa" inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} placeholder="500.00" required />
            {wallet && amount && (
              <p className="text-xs text-ink3 mt-1">
                Sends {parseMajorToMinor(amount) ?? "?"} minor {wallet.currency}
              </p>
            )}
          </div>
          {inlineError && (
            <div role="alert" className="rounded-lg border border-[#e5484d]/40 bg-[#e5484d]/10 px-3 py-2 text-xs text-[#ffb3b6]">
              {inlineError.msg}
              {inlineError.shortIds && (
                <div className="font-mono mt-1 text-[10px]">
                  short wallets: {inlineError.shortIds.map((i) => i.slice(0, 8)).join(", ")}…
                </div>
              )}
            </div>
          )}
          <Button type="submit" variant="green" className="w-full" disabled={mut.isPending}>
            {mut.isPending ? "Posting…" : "Withdraw"}
          </Button>
          <p className="text-[11px] text-ink3">
            Double-submit replays the same Idempotency-Key — the server answers with the
            first response, no double debit.
          </p>
        </form>
      </Card>

      <Card>
        <h3 className="text-sm font-semibold text-ink mb-3">Recent withdrawals</h3>
        <p className="text-xs text-ink3">
          Withdrawal history is the wallet ledger filtered to{" "}
          <code className="font-mono">wallet.withdrawal.completed</code> operations.
        </p>
        <div className="mt-3">
          {walletId ? (
            <LedgerTable walletId={walletId} />
          ) : (
            <EmptyState title="Select the wallet above" body="We show its withdrawal groups from the ledger." />
          )}
        </div>
      </Card>
    </div>
  );
}
