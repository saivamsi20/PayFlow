"use client";

/**
 * Reconciliation — `/reconciliation` (FRONTEND_PLAN §7.10, FR-6.x). PA sees
 * all-org findings incl. UNBALANCED_TRANSACTION rows; org roles never do
 * (FR-6.5). Nightly 02:00 Asia/Kolkata.
 */
import { useState } from "react";
import Link from "next/link";
import { useQuery } from "@tanstack/react-query";
import { listReconRuns } from "@/lib/queries";
import { useAuth } from "@/lib/auth";
import { PageHeader, ErrorBanner, EmptyState, RunPill, Mono, relTime } from "@/components/pf";
import { Table, Th, Td, Skeleton } from "@/components/ui";

export default function ReconciliationPage() {
  const role = useAuth((s) => s.role)!;
  const { data, isLoading, error, refetch } = useQuery({
    queryKey: ["recon-runs"],
    queryFn: () => listReconRuns({ limit: 30 }),
    staleTime: 60_000,
  });

  return (
    <>
      <PageHeader
        title="Reconciliation"
        subtitle="Every wallet re-derives its balance from the ledger nightly (0 0 2 * * * Asia/Kolkata). Anomalies become findings."
      />

      {isLoading && (
        <div className="space-y-2">
          {Array.from({ length: 3 }).map((_, i) => (
            <Skeleton key={i} className="h-12 w-full" />
          ))}
        </div>
      )}
      {error && <ErrorBanner error={error} onRetry={() => refetch()} />}

      {data && data.items.length === 0 && (
        <EmptyState
          title="No runs yet"
          body="The first nightly run hasn't happened. Runs also trigger in CI with the Testcontainers suite."
        />
      )}

      {data && data.items.length > 0 && (
        <>
          <Table>
            <thead>
              <tr>
                <Th>Run</Th>
                <Th>Started</Th>
                <Th>Finished</Th>
                <Th>Wallets checked</Th>
                {role === "PLATFORM_ADMIN" && <Th>Transactions checked</Th>}
                <Th>Anomalies</Th>
                <Th>Status</Th>
                <Th></Th>
              </tr>
            </thead>
            <tbody>
              {data.items.map((r) => (
                <tr key={r.id} className="hover:bg-card-hover transition-colors">
                  <Td><Mono>#{r.id}</Mono></Td>
                  <Td><Mono>{relTime(r.started_at)}</Mono></Td>
                  <Td><Mono>{r.finished_at ? relTime(r.finished_at) : "—"}</Mono></Td>
                  <Td className="font-mono text-xs">{r.wallets_checked}</Td>
                  {role === "PLATFORM_ADMIN" && (
                    <Td className="font-mono text-xs">{r.transactions_checked ?? "—"}</Td>
                  )}
                  <Td>
                    <span className={r.anomalies_found > 0 ? "text-[#ff8589] font-medium" : "text-green"}>
                      {r.anomalies_found}
                    </span>
                  </Td>
                  <Td><RunPill status={r.status} /></Td>
                  <Td>
                    <Link
                      href={`/reconciliation/${r.id}`}
                      className="text-xs text-green hover:underline"
                    >
                      Findings →
                    </Link>
                  </Td>
                </tr>
              ))}
            </tbody>
          </Table>
          <p className="text-xs text-ink3 mt-3">
            {role === "PLATFORM_ADMIN"
              ? "Platform view: includes UNBALANCED_TRANSACTION findings (org roles never see those)."
              : "Your view: balance and negative-balance findings for your organization only."}
          </p>
        </>
      )}
    </>
  );
}
