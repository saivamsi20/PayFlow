"use client";

/**
 * Admin portfolio — `/admin` (FRONTEND_PLAN §7.12, PA only). Composes
 * GET /v1/admin/wallets client-side into org cards (R3, acceptable for v1).
 * PA is READ-ONLY: zero money-moving controls anywhere in /admin.
 */
import { useMemo, useState } from "react";
import Link from "next/link";
import { useQuery } from "@tanstack/react-query";
import { adminListWallets } from "@/lib/queries";
import { PageHeader, StatTile, Money, ErrorBanner, EmptyState, Mono, Skeleton } from "@/components/pf";
import { Card, Badge, Table, Th, Td } from "@/components/ui";
import { formatMinorUnits } from "@/lib/money";
import type { AdminWallet, Currency } from "@/lib/types";

export default function AdminPortfolioPage() {
  const { data: wallets, isLoading, error, refetch } = useQuery({
    queryKey: ["admin-wallets"],
    queryFn: () => adminListWallets(),
    staleTime: 30_000,
  });

  const orgs = useMemo(() => {
    const map = new Map<string, AdminWallet[]>();
    (wallets ?? []).forEach((w) => {
      map.set(w.organization_id, [...(map.get(w.organization_id) ?? []), w]);
    });
    return [...map.entries()].map(([id, ws]) => ({
      id,
      wallets: ws,
      escrowInr: ws.find((w) => w.type === "ESCROW" && w.currency === "INR")?.cached_balance ?? 0,
      availableInr: ws.find((w) => w.type === "AVAILABLE" && w.currency === "INR")?.cached_balance ?? 0,
      feeInr: ws.find((w) => w.type === "PLATFORM_FEE" && w.currency === "INR")?.cached_balance ?? 0,
      feeUsd: ws.find((w) => w.type === "PLATFORM_FEE" && w.currency === "USD")?.cached_balance ?? 0,
    }));
  }, [wallets]);

  const platformFeeTotalInr = orgs.reduce((a, o) => a + o.feeInr, 0);
  const platformFeeTotalUsd = orgs.reduce((a, o) => a + o.feeUsd, 0);

  return (
    <>
      <PageHeader
        title="Platform portfolio"
        subtitle="Read-only oversight across every organization — PayFlow operations never move merchant funds."
        actions={
          <>
            <Link href="/admin/payments"><Badge tone="neutral">All payments →</Badge></Link>
            <Link href="/admin/wallets"><Badge tone="neutral">All wallets →</Badge></Link>
          </>
        }
      />

      {error && <ErrorBanner error={error} onRetry={() => refetch()} />}

      <div className="grid gap-4 sm:grid-cols-3">
        <StatTile label="Organizations" loading={isLoading}>
          {orgs.length}
        </StatTile>
        <StatTile label="Platform fees (INR)" hint="PLATFORM_FEE wallets" loading={isLoading}>
          {formatMinorUnits(platformFeeTotalInr, "INR")}
        </StatTile>
        <StatTile label="Platform fees (USD)" hint="PLATFORM_FEE wallets" loading={isLoading}>
          {formatMinorUnits(platformFeeTotalUsd, "USD")}
        </StatTile>
      </div>

      <section className="mt-6">
        <h3 className="text-sm font-semibold text-ink mb-3">Organizations</h3>
        {isLoading ? (
          <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
            {Array.from({ length: 3 }).map((_, i) => (
              <Skeleton key={i} className="h-40 w-full" />
            ))}
          </div>
        ) : orgs.length === 0 ? (
          <EmptyState title="No organizations" body="Merchant onboarding will populate this portfolio." />
        ) : (
          <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
            {orgs.map((o) => (
              <Card key={o.id} className="hover:bg-card-hover transition-colors">
                <div className="flex items-center justify-between mb-3">
                  <Mono className="text-ink">{o.id.slice(0, 13)}…</Mono>
                  <Badge tone="green">merchant</Badge>
                </div>
                <div className="space-y-1.5 text-sm">
                  {o.wallets.map((w) => (
                    <div key={w.id} className="flex items-center justify-between">
                      <span className="text-xs text-ink2">
                        {w.type} · {w.currency}
                      </span>
                      <Money amount={w.cached_balance} currency={w.currency as Currency} />
                    </div>
                  ))}
                </div>
                <div className="mt-4 flex gap-2 text-xs">
                  <Link href={`/admin/payments?organization_id=${o.id}`} className="text-green hover:underline">
                    Payments
                  </Link>
                  <span className="text-ink3">·</span>
                  <Link href="/admin/wallets" className="text-green hover:underline">
                    Wallets
                  </Link>
                  <span className="text-ink3">·</span>
                  <Link href={`/admin/organizations/${o.id}/split-rules`} className="text-green hover:underline">
                    Override rules
                  </Link>
                </div>
              </Card>
            ))}
          </div>
        )}
      </section>

      <Card className="mt-6 border-[#c084fc]/25 bg-[#c084fc]/5">
        <p className="text-xs text-ink2">
          Audit invariant (FRONTEND_PLAN §7.12): no endpoint that mutates payment or wallet
          state is reachable from any /admin screen — PA reads, never writes money.
        </p>
      </Card>
    </>
  );
}
