"use client";

/**
 * Reconciliation run detail — `/reconciliation/[runId]` (FRONTEND_PLAN
 * §7.10). Findings grouped by type; UNBALANCED_TRANSACTION renders for PA
 * only (FR-6.5); deep links into wallets + payment intent.
 */
import { use } from "react";
import Link from "next/link";
import { useQuery } from "@tanstack/react-query";
import { listReconFindings } from "@/lib/queries";
import { useAuth } from "@/lib/auth";
import {
  PageHeader, ErrorBanner, EmptyState, Money, Mono, CopyId, RunPill,
} from "@/components/pf";
import { Card, Skeleton, Badge } from "@/components/ui";
import { formatMinorUnits } from "@/lib/money";
import type { FindingType, ReconciliationFinding } from "@/lib/types";

const GROUPS: { type: FindingType; title: string; tone: "danger" | "warning" | "violet" }[] = [
  { type: "BALANCE_MISMATCH", title: "Balance mismatches", tone: "danger" },
  { type: "NEGATIVE_BALANCE", title: "Negative balances", tone: "warning" },
  { type: "UNBALANCED_TRANSACTION", title: "Unbalanced transactions (PA only)", tone: "violet" },
];

export default function RunDetailPage({
  params,
}: {
  params: Promise<{ runId: string }>;
}) {
  const { runId } = use(params);
  const role = useAuth((s) => s.role)!;
  const { data, isLoading, error, refetch } = useQuery({
    queryKey: ["recon-findings", runId],
    queryFn: () => listReconFindings(Number(runId), { limit: 200 }),
    staleTime: 60_000,
  });

  const items = data?.items ?? [];
  const visible = items.filter(
    (f) => f.finding_type !== "UNBALANCED_TRANSACTION" || role === "PLATFORM_ADMIN",
  );

  return (
    <>
      <PageHeader
        title={`Run #${runId}`}
        subtitle="Findings grouped by type — each one links to the ledger that proves it."
        actions={
          <Link href="/reconciliation">
            <Badge tone="neutral">← all runs</Badge>
          </Link>
        }
      />

      {isLoading && <Skeleton className="h-56 w-full" />}
      {error && <ErrorBanner error={error} onRetry={() => refetch()} />}

      {!isLoading && visible.length === 0 && (
        <EmptyState
          title="No findings for this run"
          body="Σ debits = Σ credits for every wallet in scope. That's the whole point."
        />
      )}

      <div className="space-y-6">
        {GROUPS.map((g) => {
          const rows = visible.filter((f) => f.finding_type === g.type);
          if (rows.length === 0 || (g.type === "UNBALANCED_TRANSACTION" && role !== "PLATFORM_ADMIN"))
            return null;
          return (
            <section key={g.type}>
              <h3 className="text-sm font-semibold text-ink mb-3 flex items-center gap-2">
                {g.title}
                <Badge tone={g.tone}>{rows.length}</Badge>
              </h3>
              <Card className="p-0 overflow-hidden">
                <table className="w-full text-sm">
                  <thead>
                    <tr className="border-b border-hairline bg-card">
                      <th className="px-4 py-2 text-left text-xs text-ink3">Finding</th>
                      <th className="px-4 py-2 text-left text-xs text-ink3">Wallet</th>
                      <th className="px-4 py-2 text-left text-xs text-ink3">Group</th>
                      <th className="px-4 py-2 text-left text-xs text-ink3">Expected</th>
                      <th className="px-4 py-2 text-left text-xs text-ink3">Actual</th>
                      <th className="px-4 py-2 text-left text-xs text-ink3">Delta</th>
                    </tr>
                  </thead>
                  <tbody>
                    {rows.map((f: ReconciliationFinding) => (
                      <tr key={f.id} className="border-b border-hairline/60">
                        <td className="px-4 py-2">
                          <Mono>{f.finding_type}</Mono>
                        </td>
                        <td className="px-4 py-2">
                          {f.wallet_id ? (
                            <Link href="/wallets" className="text-green hover:underline">
                              <CopyId id={f.wallet_id} />
                            </Link>
                          ) : (
                            "—"
                          )}
                        </td>
                        <td className="px-4 py-2">
                          {f.transaction_group_id ? <CopyId id={f.transaction_group_id} /> : "—"}
                        </td>
                        <td className="px-4 py-2 font-mono text-xs">
                          {formatMinorUnits(f.expected, "INR")}
                        </td>
                        <td className="px-4 py-2 font-mono text-xs">
                          {formatMinorUnits(f.actual, "INR")}
                        </td>
                        <td className="px-4 py-2">
                          <span
                            className={`font-mono text-xs ${f.delta === 0 ? "text-ink2" : "text-[#ff8589]"}`}
                          >
                            {f.delta > 0 ? "+" : ""}
                            {formatMinorUnits(f.delta, "INR")}
                          </span>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </Card>
            </section>
          );
        })}
      </div>
    </>
  );
}
