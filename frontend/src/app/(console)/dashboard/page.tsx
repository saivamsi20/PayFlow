"use client";

/**
 * Dashboard — `/dashboard` (FRONTEND_PLAN §7.4, reference screen 05).
 * One endpoint drives all panels; DEV sees no balance UI even if a rogue
 * response contained wallet_balances (component-level guard).
 */
import { useState } from "react";
import Link from "next/link";
import { useQuery } from "@tanstack/react-query";
import {
  ResponsiveContainer, BarChart, Bar, XAxis, YAxis, Tooltip, Cell,
  AreaChart, Area, PieChart, Pie, Legend,
} from "recharts";
import { getAnalyticsOverview } from "@/lib/queries";
import { useAuth } from "@/lib/auth";
import { canSeeBalances } from "@/lib/rbac";
import {
  StatTile, PageHeader, ErrorBanner, RunPill, Money, Card as PfCard,
} from "@/components/pf";
import { Skeleton, Button, Card } from "@/components/ui";
import { formatMinorUnits } from "@/lib/money";
import { CHART_COLORS } from "@/lib/tokens";
import type { Currency, PaymentState, WalletType } from "@/lib/types";

const STATE_COLORS: Record<PaymentState, string> = {
  CREATED: "#9BA39A",
  AUTHORIZED: "#F5D90A",
  CAPTURED: "#3EE163",
  SETTLED: "#1F5229",
  REFUNDED: "#C084FC",
  FAILED: "#E5484D",
};

export default function DashboardPage() {
  const role = useAuth((s) => s.role)!;
  const [range, setRange] = useState<"7d" | "30d">("7d");
  const [metric, setMetric] = useState<"payment_count" | "captured_amount">("payment_count");
  const showBalances = canSeeBalances(role);

  const { data: ov, isLoading, error, refetch } = useQuery({
    queryKey: ["analytics", range],
    queryFn: () => getAnalyticsOverview({ range }),
    staleTime: 30_000,
  });

  const currencies = new Set<Currency>((ov?.volume_by_day ?? []).map((v) => v.currency));
  const activeCur: Currency = currencies.has("INR") ? "INR" : [...currencies][0] ?? "INR";
  const byDay = (ov?.volume_by_day ?? [])
    .filter((v) => v.currency === activeCur)
    .map((v) => ({ ...v, date: v.date.slice(5) }));
  const maxIdx = byDay.reduce(
    (best, v, i) => (Number(v[metric]) > Number(byDay[best]?.[metric] ?? -1) ? i : best),
    0,
  );
  const donutData = ov
    ? (Object.entries(ov.counts_by_state) as [PaymentState, number][])
        .map(([state, count]) => ({ state, count }))
        .filter((d) => d.count > 0)
    : [];
  const splitData =
    ov?.split_distribution.filter((s) => s.currency === activeCur) ?? [];
  const capturedTotal = (ov?.volume_by_day ?? [])
    .filter((v) => v.currency === activeCur)
    .reduce((a, v) => a + v.captured_amount, 0);
  const payments = (ov?.volume_by_day ?? []).reduce((a, v) => a + v.payment_count, 0);
  const terminal =
    (ov?.counts_by_state.CAPTURED ?? 0) +
    (ov?.counts_by_state.SETTLED ?? 0) +
    (ov?.counts_by_state.REFUNDED ?? 0);
  const successRate = terminal > 0 ? Math.round(((ov?.counts_by_state.CAPTURED ?? 0) / terminal) * 100) : null;

  return (
    <>
      <PageHeader
        title="Company health overview"
        subtitle={`Analytics for your organization · ${range}`}
        actions={
          <>
            <div className="inline-flex rounded-xl border border-hairline bg-surface p-1">
              {(["7d", "30d"] as const).map((r) => (
                <button
                  key={r}
                  onClick={() => setRange(r)}
                  className={`rounded-lg px-3 h-8 text-sm ${range === r ? "bg-deep/60 text-green border border-[#3ee163]/20" : "text-ink2 hover:text-ink"}`}
                >
                  {r === "7d" ? "7 days" : "30 days"}
                </button>
              ))}
            </div>
            <Button
              variant="outline"
              size="sm"
              onClick={() => {
                if (!ov) return;
                const csv = [
                  "date,currency,payment_count,captured_amount",
                  ...ov.volume_by_day.map((v) => `${v.date},${v.currency},${v.payment_count},${v.captured_amount}`),
                ].join("\n");
                const url = URL.createObjectURL(new Blob([csv], { type: "text/csv" }));
                const a = document.createElement("a");
                a.href = url;
                a.download = `payflow-${range}.csv`;
                a.click();
                URL.revokeObjectURL(url);
              }}
            >
              Export CSV
            </Button>
          </>
        }
      />

      {error && <ErrorBanner error={error} onRetry={() => refetch()} />}

      {/* KPI row */}
      <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <StatTile label={`Captured volume (${activeCur})`} loading={isLoading}>
          {formatMinorUnits(capturedTotal, activeCur)}
        </StatTile>
        <StatTile label={`Payments (${range})`} loading={isLoading}>
          {payments}
        </StatTile>
        <StatTile label="Success rate" hint="CAPTURED ÷ terminal" loading={isLoading}>
          {successRate != null ? `${successRate}%` : "—"}
        </StatTile>
        <StatTile label="Latest reconciliation" loading={isLoading}>
          {ov?.latest_reconciliation ? (
            <span className="inline-flex items-center gap-2">
              <RunPill status={ov.latest_reconciliation.status} />
              <span className="text-sm text-ink2">
                {ov.latest_reconciliation.anomalies_found} anomal
                {ov.latest_reconciliation.anomalies_found === 1 ? "y" : "ies"}
              </span>
            </span>
          ) : (
            <span className="text-base text-ink3">no runs yet</span>
          )}
        </StatTile>
      </div>

      {/* Reconciliation banner (FR-6.6) */}
      {ov?.latest_reconciliation &&
        (ov.latest_reconciliation.status === "COMPLETED_WITH_ANOMALIES" ||
          ov.latest_reconciliation.status === "FAILED") && (
          <Link href="/reconciliation" className="block mt-4">
            <Card className="border-[#e5484d]/40 bg-[#e5484d]/10 hover:bg-[#e5484d]/15 transition-colors">
              <div className="text-sm font-medium text-[#ffb3b6]">
                Reconciliation run #{ov.latest_reconciliation.run_id} —{" "}
                {ov.latest_reconciliation.status} · {ov.latest_reconciliation.anomalies_found}{" "}
                anomal{ov.latest_reconciliation.anomalies_found === 1 ? "y" : "ies"} found
              </div>
              <div className="text-xs text-ink2 mt-1">Review findings →</div>
            </Card>
          </Link>
        )}

      {/* Charts grid */}
      <div className="grid gap-4 mt-6 lg:grid-cols-3">
        <Card className="lg:col-span-2">
          <div className="flex items-center justify-between mb-4">
            <h3 className="text-sm font-semibold text-ink">
              {metric === "payment_count" ? "Payments per day" : `Captured amount per day (${activeCur})`}
            </h3>
            <div className="inline-flex rounded-lg border border-hairline bg-surface p-0.5">
              <button
                onClick={() => setMetric("payment_count")}
                className={`px-2.5 h-7 rounded-md text-xs ${metric === "payment_count" ? "bg-deep/60 text-green" : "text-ink2"}`}
              >
                count
              </button>
              <button
                onClick={() => setMetric("captured_amount")}
                className={`px-2.5 h-7 rounded-md text-xs ${metric === "captured_amount" ? "bg-deep/60 text-green" : "text-ink2"}`}
              >
                volume
              </button>
            </div>
          </div>
          {isLoading ? (
            <Skeleton className="h-56 w-full" />
          ) : byDay.length === 0 ? (
            <div className="h-56 grid place-items-center text-sm text-ink3">
              No activity in this range
            </div>
          ) : (
            <ResponsiveContainer width="100%" height={240}>
              <BarChart data={byDay} margin={{ top: 4, right: 4, bottom: 0, left: 0 }}>
                <XAxis dataKey="date" tick={{ fill: "#6b7370", fontSize: 11 }} axisLine={false} tickLine={false} />
                <YAxis tick={{ fill: "#6b7370", fontSize: 11 }} axisLine={false} tickLine={false} width={36} />
                <Tooltip
                  contentStyle={{ background: "#141613", border: "1px solid rgba(255,255,255,0.07)", borderRadius: 10, color: "#F5F7F2" }}
                  cursor={{ fill: "rgba(62,225,99,0.06)" }}
                />
                <Bar dataKey={metric} radius={[5, 5, 0, 0]}>
                  {byDay.map((_, i) => (
                    <Cell
                      key={i}
                      fill={i === maxIdx ? CHART_COLORS.green : CHART_COLORS.dim}
                    />
                  ))}
                </Bar>
              </BarChart>
            </ResponsiveContainer>
          )}
        </Card>

        <Card>
          <h3 className="text-sm font-semibold text-ink mb-4">States distribution</h3>
          {isLoading ? (
            <Skeleton className="h-56 w-full" />
          ) : donutData.length === 0 ? (
            <div className="h-56 grid place-items-center text-sm text-ink3">No payments yet</div>
          ) : (
            <ResponsiveContainer width="100%" height={240}>
              <PieChart>
                <Pie
                  data={donutData}
                  dataKey="count"
                  nameKey="state"
                  innerRadius={58}
                  outerRadius={86}
                  paddingAngle={3}
                  stroke="none"
                >
                  {donutData.map((d) => (
                    <Cell key={d.state} fill={STATE_COLORS[d.state]} />
                  ))}
                </Pie>
                <Tooltip
                  contentStyle={{ background: "#141613", border: "1px solid rgba(255,255,255,0.07)", borderRadius: 10, color: "#F5F7F2" }}
                />
                <Legend
                  formatter={(v) => <span style={{ color: "#9BA39A", fontSize: 11 }}>{String(v)}</span>}
                />
                <text
                  x="50%"
                  y="47%"
                  textAnchor="middle"
                  fill="#F5F7F2"
                  fontSize="26"
                  fontWeight="600"
                >
                  {donutData.reduce((a, d) => a + d.count, 0)}
                </text>
                <text x="50%" y="58%" textAnchor="middle" fill="#6B7370" fontSize="11">
                  payments
                </text>
              </PieChart>
            </ResponsiveContainer>
          )}
        </Card>

        <Card className="lg:col-span-2">
          <h3 className="text-sm font-semibold text-ink mb-4">
            Captured amount trend ({activeCur})
          </h3>
          {isLoading ? (
            <Skeleton className="h-44 w-full" />
          ) : (
            <ResponsiveContainer width="100%" height={190}>
              <AreaChart data={byDay} margin={{ top: 4, right: 4, bottom: 0, left: 0 }}>
                <defs>
                  <linearGradient id="pfArea" x1="0" y1="0" x2="0" y2="1">
                    <stop offset="0%" stopColor="#3EE163" stopOpacity={0.35} />
                    <stop offset="100%" stopColor="#3EE163" stopOpacity={0} />
                  </linearGradient>
                </defs>
                <XAxis dataKey="date" tick={{ fill: "#6b7370", fontSize: 11 }} axisLine={false} tickLine={false} />
                <YAxis tick={{ fill: "#6b7370", fontSize: 11 }} axisLine={false} tickLine={false} width={44} tickFormatter={(v: number) => formatMinorUnits(v, activeCur)} />
                <Tooltip
                  contentStyle={{ background: "#141613", border: "1px solid rgba(255,255,255,0.07)", borderRadius: 10, color: "#F5F7F2" }}
                  formatter={(v) => formatMinorUnits(Number(v), activeCur)}
                />
                <Area
                  type="monotone"
                  dataKey="captured_amount"
                  stroke="#3EE163"
                  strokeWidth={2}
                  fill="url(#pfArea)"
                />
              </AreaChart>
            </ResponsiveContainer>
          )}
        </Card>

        <Card>
          <h3 className="text-sm font-semibold text-ink mb-4">Split distribution</h3>
          {isLoading ? (
            <Skeleton className="h-44 w-full" />
          ) : splitData.length === 0 ? (
            <div className="h-44 grid place-items-center text-sm text-ink3">
              {role === "DEVELOPER" ? "Split amounts are not available for your role" : "No captured payments yet"}
            </div>
          ) : (
            <ul className="space-y-3">
              {splitData.map((s) => {
                const total = splitData.reduce((a, x) => a + x.amount, 0);
                const pct = total > 0 ? Math.round((s.amount / total) * 100) : 0;
                return (
                  <li key={`${s.destination_type}-${s.currency}`}>
                    <div className="flex items-center justify-between text-xs mb-1">
                      <span className="text-ink2">{s.destination_type}</span>
                      <Money amount={s.amount} currency={s.currency} />
                    </div>
                    <div className="h-1.5 rounded-full bg-white/5">
                      <div
                        className="h-full rounded-full bg-[#3ee163]/70"
                        style={{ width: `${pct}%` }}
                      />
                    </div>
                  </li>
                );
              })}
            </ul>
          )}
        </Card>
      </div>

      {/* Wallet balances — only when present AND role allows (DEV guard) */}
      {showBalances && ov?.wallet_balances && ov.wallet_balances.length > 0 && (
        <section className="mt-6">
          <h3 className="text-sm font-semibold text-ink mb-3">Wallet balances</h3>
          <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
            {ov.wallet_balances.map((w) => (
              <Card key={w.id} className="hover:bg-card-hover transition-colors">
                <div className="text-xs text-ink2">
                  {w.type} · {w.currency}
                </div>
                <div className="mt-1 text-2xl font-semibold text-ink tabular-nums">
                  {formatMinorUnits(w.cached_balance, w.currency)}
                </div>
              </Card>
            ))}
          </div>
        </section>
      )}

      {role === "PLATFORM_ADMIN" && (
        <PfCard className="mt-6 border-[#c084fc]/25 bg-[#c084fc]/5">
          <div className="text-sm text-ink2">
            This is your organization context. For cross-tenant views, open the{" "}
            <Link href="/admin" className="text-[#c084fc] hover:underline">
              Platform portfolio
            </Link>
            .
          </div>
        </PfCard>
      )}
    </>
  );
}
