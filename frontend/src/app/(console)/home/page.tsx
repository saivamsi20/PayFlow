"use client";

/**
 * Home — `/home` signed-in hub (FRONTEND_PLAN §7.3). ≤ 3 requests on load;
 * role action cards match PRD §3.2 cell-for-cell; InsightsCard is rule-based
 * and always links to the screen that proves it.
 */
import Link from "next/link";
import { useQuery } from "@tanstack/react-query";
import { getAnalyticsOverview, listPayments, listDeliveries, listReconRuns } from "@/lib/queries";
import { useAuth } from "@/lib/auth";
import {
  StatTile, StatePill, PageHeader, EmptyState, ErrorBanner, Money, relTime,
} from "@/components/pf";
import { Skeleton, Card } from "@/components/ui";
import { formatMinorUnits } from "@/lib/money";
import type { Currency, Role, PaymentIntent } from "@/lib/types";

const ROLE_ACTIONS: Record<Role, { label: string; href: string; hint: string }[]> = {
  MERCHANT_ADMIN: [
    { label: "Create payment", href: "/payments", hint: "new intent" },
    { label: "Invite user", href: "/users", hint: "MERCHANT_ADMIN / FINANCE_MANAGER / DEVELOPER" },
    { label: "Rotate API keys", href: "/api-keys", hint: "24 h overlap" },
    { label: "Manage webhooks", href: "/webhooks", hint: "endpoints & deliveries" },
  ],
  FINANCE_MANAGER: [
    { label: "Release escrow", href: "/payments?state=CAPTURED", hint: "capture → settle" },
    { label: "Withdraw funds", href: "/wallets", hint: "AVAILABLE wallets only" },
    { label: "Refund", href: "/payments?state=CAPTURED", hint: "compensating entries" },
  ],
  DEVELOPER: [
    { label: "API keys", href: "/api-keys", hint: "pk / sk" },
    { label: "Webhooks", href: "/webhooks", hint: "delivery inspector" },
    { label: "Playground", href: "/developer/playground", hint: "guided Stories 1–3" },
    { label: "Chaos Lab", href: "/developer/chaos", hint: "FR-7.7 tools" },
  ],
  PLATFORM_ADMIN: [
    { label: "Platform portfolio", href: "/admin", hint: "all organizations" },
    { label: "All-tenant payments", href: "/admin/payments", hint: "read-only" },
    { label: "Reconciliation findings", href: "/reconciliation", hint: "anomalies" },
  ],
};

export default function HomePage() {
  const role = useAuth((s) => s.role)!;
  const email = useAuth((s) => s.email);

  const overview = useQuery({
    queryKey: ["analytics", "7d"],
    queryFn: () => getAnalyticsOverview({ range: "7d" }),
    staleTime: 30_000,
  });
  const recent = useQuery({
    queryKey: ["payments", { limit: 5 }],
    queryFn: () => listPayments({ limit: 5 }),
    staleTime: 15_000,
  });
  const deliveries = useQuery({
    queryKey: ["deliveries", "home-dlq"],
    queryFn: () => listDeliveries({ status: "DEAD_LETTERED", limit: 1 }),
    enabled: role === "MERCHANT_ADMIN" || role === "DEVELOPER",
    staleTime: 30_000,
  });
  const recon = useQuery({
    queryKey: ["recon-runs", "home-latest"],
    queryFn: () => listReconRuns({ limit: 1 }),
    enabled: role !== "DEVELOPER",
    staleTime: 60_000,
  });

  const ov = overview.data;
  const currencies = new Set<Currency>((ov?.volume_by_day ?? []).map((v) => v.currency));
  const capturedTotal = (cur: Currency) =>
    (ov?.volume_by_day ?? [])
      .filter((v) => v.currency === cur)
      .reduce((acc, v) => acc + v.captured_amount, 0);
  const counts = ov?.counts_by_state;
  const terminal =
    (counts?.CAPTURED ?? 0) + (counts?.SETTLED ?? 0) + (counts?.REFUNDED ?? 0);
  const successRate = terminal > 0 ? Math.round(((counts?.CAPTURED ?? 0) / terminal) * 100) : null;
  const failedRate =
    counts && terminal + (counts?.FAILED ?? 0) > 0
      ? (counts.FAILED ?? 0) / (terminal + (counts?.FAILED ?? 0))
      : 0;
  const dlq = deliveries.data?.items.length ?? 0;
  const anomalies = recon.data?.items[0]?.anomalies_found ?? 0;

  return (
    <>
      <PageHeader
        title={`Welcome back${email ? `, ${email.split("@")[0]}` : ""}`}
        subtitle={`Signed in as ${role.replace("_", " ").toLowerCase()} · last 7 days`}
      />

      {/* KPI strip */}
      <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        {[...currencies].length === 0 && (
          <StatTile label="Captured volume (INR)" loading={overview.isLoading}>
            ₹0.00
          </StatTile>
        )}
        {[...currencies].map((cur) => (
          <StatTile
            key={cur}
            label={`Captured volume (${cur})`}
            loading={overview.isLoading}
          >
            {formatMinorUnits(capturedTotal(cur), cur)}
          </StatTile>
        ))}
        <StatTile label="Payments (7d)" loading={overview.isLoading}>
          {(ov?.volume_by_day ?? []).reduce((a, v) => a + v.payment_count, 0)}
        </StatTile>
        <StatTile
          label="Success rate"
          hint="CAPTURED ÷ terminal"
          loading={overview.isLoading}
        >
          {successRate != null ? `${successRate}%` : "—"}
        </StatTile>
      </div>

      {/* Recent payments */}
      <section className="mt-8">
        <div className="flex items-center justify-between mb-3">
          <h3 className="text-sm font-semibold text-ink">Continue where you left off</h3>
          <Link href="/payments" className="text-xs text-green hover:underline">
            All payments →
          </Link>
        </div>
        {recent.isLoading ? (
          <div className="space-y-2">
            {Array.from({ length: 3 }).map((_, i) => (
              <Skeleton key={i} className="h-14 w-full" />
            ))}
          </div>
        ) : recent.error ? (
          <ErrorBanner error={recent.error} onRetry={() => recent.refetch()} />
        ) : (recent.data?.items.length ?? 0) === 0 ? (
          <EmptyState
            title="No payments yet"
            body="Create your first payment intent to see it here."
            action={
              <Link href="/payments" className="text-green hover:underline text-sm">
                Open payments →
              </Link>
            }
          />
        ) : (
          <ul className="space-y-2">
            {recent.data!.items.map((p: PaymentIntent, i) => (
              <li key={p.id} className="pf-rise" style={{ animationDelay: `${i * 30}ms` }}>
                <Link
                  href={`/payments/${p.id}`}
                  className="flex items-center gap-3 rounded-xl border border-hairline bg-card px-4 py-3 hover:bg-card-hover transition-colors"
                >
                  <StatePill state={p.state} />
                  <Money amount={p.amount} currency={p.currency} className="text-sm" />
                  <span className="text-xs text-ink3 font-mono truncate max-w-[180px]">
                    {p.merchant_reference ?? p.id.slice(0, 13)}
                  </span>
                  <span className="ml-auto text-xs text-ink3">{relTime(p.created_at)}</span>
                </Link>
              </li>
            ))}
          </ul>
        )}
      </section>

      {/* Role action cards */}
      <section className="mt-8">
        <h3 className="text-sm font-semibold text-ink mb-3">
          Quick actions — exactly your role&apos;s powers
        </h3>
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
          {ROLE_ACTIONS[role].map((a) => (
            <Link
              key={a.label}
              href={a.href}
              className="rounded-xl border border-hairline bg-card p-4 hover:bg-card-hover transition-colors"
            >
              <div className="text-sm font-medium text-ink">{a.label}</div>
              <div className="text-xs text-ink3 mt-1">{a.hint}</div>
            </Link>
          ))}
        </div>
      </section>

      {/* Insights — rule-based, honest */}
      <section className="mt-8">
        <h3 className="text-sm font-semibold text-ink mb-3">Insights</h3>
        <p className="text-xs text-ink3 mb-3">
          Computed from your data, not AI. Every card links to the screen that proves it.
        </p>
        <div className="space-y-3">
          {anomalies > 0 && (
            <Link href="/reconciliation" className="block">
              <Card className="border-[#e5484d]/40 bg-[#e5484d]/10 hover:bg-[#e5484d]/15 transition-colors">
                <div className="text-sm font-medium text-[#ffb3b6]">
                  {anomalies} reconciliation anomal{anomalies === 1 ? "y" : "ies"} in the
                  latest run
                </div>
                <div className="text-xs text-ink2 mt-1">
                  Latest run {recon.data?.items[0]?.status} · review findings →
                </div>
              </Card>
            </Link>
          )}
          {dlq > 0 && (
            <Link href="/webhooks?status=DEAD_LETTERED" className="block">
              <Card className="border-[#f5d90a]/40 bg-[#f5d90a]/10 hover:bg-[#f5d90a]/15 transition-colors">
                <div className="text-sm font-medium text-[#f5d90a]">
                  {dlq} dead-lettered webhook deliver{dlq === 1 ? "y" : "ies"}
                </div>
                <div className="text-xs text-ink2 mt-1">
                  Inspect & replay from the delivery inspector →
                </div>
              </Card>
            </Link>
          )}
          {failedRate > 0.2 && (
            <Link href="/payments?state=FAILED" className="block">
              <Card className="border-[#f5d90a]/40 bg-[#f5d90a]/10 hover:bg-[#f5d90a]/15 transition-colors">
                <div className="text-sm font-medium text-[#f5d90a]">
                  Failed-payment rate above 20% in this range
                </div>
                <div className="text-xs text-ink2 mt-1">
                  See FAILED intents (declines commit a permanent FAILED state) →
                </div>
              </Card>
            </Link>
          )}
          {anomalies === 0 && dlq === 0 && failedRate <= 0.2 && (
            <Card>
              <div className="text-sm text-ink2">
                Nothing needs attention right now — ledger is clean, deliveries flowing,
                no failure spike.
              </div>
            </Card>
          )}
        </div>
      </section>
    </>
  );
}
