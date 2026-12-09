"use client";

/**
 * Admin payments — `/admin/payments` (PA only, READ-ONLY). No authorize/
 * capture/settle/refund controls exist on this page by design.
 */
import { useState } from "react";
import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { useQuery } from "@tanstack/react-query";
import { adminListPayments } from "@/lib/queries";
import { PageHeader, StatePill, Money, Mono, CopyId, EmptyState, ErrorBanner, relTime, Skeleton } from "@/components/pf";
import { Select, Table, Th, Td } from "@/components/ui";
import { PAYMENT_STATES, type PaymentState } from "@/lib/types";

export default function AdminPaymentsPage() {
  const params = useSearchParams();
  const [orgId, setOrgId] = useState(params.get("organization_id") ?? "");
  const [state, setState] = useState<PaymentState | "">("");

  const { data, isLoading, error, refetch } = useQuery({
    queryKey: ["admin-payments", orgId, state],
    queryFn: () =>
      adminListPayments({
        organization_id: orgId || undefined,
        state: state || undefined,
        limit: 50,
      }),
    staleTime: 30_000,
  });

  return (
    <>
      <PageHeader
        title="All-tenant payments"
        subtitle="Cross-tenant read. Cross-tenant crossing is a 404 by contract — shown as Not found, never as permission errors."
        actions={<Link href="/admin"><span className="text-xs text-green hover:underline">← portfolio</span></Link>}
      />

      <div className="flex flex-wrap gap-2 mb-4">
        <input
          value={orgId}
          onChange={(e) => setOrgId(e.target.value)}
          placeholder="filter by organization_id (uuid)"
          className="h-9 w-80 rounded-lg bg-[#111310] border border-hairline px-3 text-xs font-mono"
        />
        <Select value={state} onChange={(e) => setState(e.target.value as PaymentState | "")}>
          <option value="">All states</option>
          {PAYMENT_STATES.map((s) => (
            <option key={s} value={s}>{s}</option>
          ))}
        </Select>
      </div>

      {isLoading && <Skeleton className="h-48 w-full" />}
      {error && <ErrorBanner error={error} onRetry={() => refetch()} />}
      {data && data.items.length === 0 && (
        <EmptyState title="No payments match" body="Adjust the org filter or state." />
      )}
      {data && data.items.length > 0 && (
        <Table>
          <thead>
            <tr>
              <Th>Intent</Th>
              <Th>Org</Th>
              <Th>Amount</Th>
              <Th>State</Th>
              <Th>Created</Th>
            </tr>
          </thead>
          <tbody>
            {data.items.map((p) => (
              <tr key={p.id}>
                <Td><CopyId id={p.id} /></Td>
                <Td><CopyId id={p.organization_id} /></Td>
                <Td><Money amount={p.amount} currency={p.currency} /></Td>
                <Td><StatePill state={p.state} /></Td>
                <Td><Mono>{relTime(p.created_at)}</Mono></Td>
              </tr>
            ))}
          </tbody>
        </Table>
      )}
      <p className="text-xs text-ink3 mt-3">
        Read-only view — no money-moving actions are rendered anywhere under /admin.
      </p>
    </>
  );
}
