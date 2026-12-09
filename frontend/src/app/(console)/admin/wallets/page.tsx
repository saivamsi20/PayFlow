"use client";

/**
 * Admin wallets — `/admin/wallets` (PA only). All-org wallet table with
 * ledger drill-down via GET /v1/admin/wallets/{id}/ledger.
 */
import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { adminListWallets } from "@/lib/queries";
import { PageHeader, Money, Mono, CopyId, EmptyState, ErrorBanner, Skeleton } from "@/components/pf";
import { Table, Th, Td, Button, Modal } from "@/components/ui";
import { LedgerTable } from "@/components/ui-extras";

export default function AdminWalletsPage() {
  const [drill, setDrill] = useState<string | null>(null);
  const { data, isLoading, error, refetch } = useQuery({
    queryKey: ["admin-wallets"],
    queryFn: () => adminListWallets(),
    staleTime: 30_000,
  });

  return (
    <>
      <PageHeader
        title="All wallets"
        subtitle="Every wallet across organizations — drill into any ledger, read-only."
      />

      {isLoading && <Skeleton className="h-56 w-full" />}
      {error && <ErrorBanner error={error} onRetry={() => refetch()} />}
      {data && data.length === 0 && (
        <EmptyState title="No wallets" body="Onboarding provisions 4 wallets per organization." />
      )}
      {data && data.length > 0 && (
        <Table>
          <thead>
            <tr>
              <Th>Wallet</Th>
              <Th>Organization</Th>
              <Th>Type</Th>
              <Th>Currency</Th>
              <Th>Cached balance</Th>
              <Th></Th>
            </tr>
          </thead>
          <tbody>
            {data.map((w) => (
              <tr key={w.id}>
                <Td><CopyId id={w.id} /></Td>
                <Td><CopyId id={w.organization_id} /></Td>
                <Td><Mono>{w.type}</Mono></Td>
                <Td><Mono>{w.currency}</Mono></Td>
                <Td><Money amount={w.cached_balance} currency={w.currency} /></Td>
                <Td>
                  <Button size="sm" variant="outline" onClick={() => setDrill(w.id)}>
                    Ledger
                  </Button>
                </Td>
              </tr>
            ))}
          </tbody>
        </Table>
      )}

      <Modal open={drill !== null} onClose={() => setDrill(null)} title="Wallet ledger (read-only)" wide>
        {drill && <LedgerTable walletId={drill} adminMode />}
      </Modal>
    </>
  );
}
