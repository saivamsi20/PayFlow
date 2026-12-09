"use client";

/**
 * Payments — `/payments` (FRONTEND_PLAN §7.5 list). State filter tabs,
 * cursor pagination, mono ids, StatePills. URL query `?state=` is honored
 * (Home deep links use it).
 */
import { useState, useEffect } from "react";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { useQuery } from "@tanstack/react-query";
import { listPayments } from "@/lib/queries";
import { useAuth } from "@/lib/auth";
import { canCreatePayments } from "@/lib/rbac";
import {
  PageHeader, StatePill, EmptyState, ErrorBanner, Money, Mono, CopyId, relTime,
} from "@/components/pf";
import { Button, Table, Th, Td, Skeleton } from "@/components/ui";
import { CreatePaymentDialog } from "@/components/ui-extras";
import { PAYMENT_STATES, type PaymentState } from "@/lib/types";

export default function PaymentsPage() {
  const params = useSearchParams();
  const router = useRouter();
  const role = useAuth((s) => s.role)!;
  const [state, setState] = useState<PaymentState | "ALL">(
    (params.get("state") as PaymentState) ?? "ALL",
  );
  const [cursor, setCursor] = useState<string | null>(null);
  const [createOpen, setCreateOpen] = useState(false);

  useEffect(() => {
    const q = params.get("state");
    if (q && PAYMENT_STATES.includes(q as PaymentState)) setState(q as PaymentState);
  }, [params]);

  const { data, isLoading, error, refetch } = useQuery({
    queryKey: ["payments", state, cursor],
    queryFn: () =>
      listPayments({ state: state === "ALL" ? undefined : state, limit: 25, cursor: cursor ?? undefined }),
    staleTime: 15_000,
  });

  return (
    <>
      <PageHeader
        title="Payments"
        subtitle="Payment intents — the state machine is enforced server-side; illegal transitions are never rendered."
        actions={
          canCreatePayments(role) && (
            <Button variant="green" onClick={() => setCreateOpen(true)}>
              Create payment
            </Button>
          )
        }
      />

      <div className="flex flex-wrap items-center gap-1.5 mb-4">
        {(["ALL", ...PAYMENT_STATES] as const).map((s) => (
          <button
            key={s}
            onClick={() => {
              setState(s);
              setCursor(null);
              router.replace(s === "ALL" ? "/payments" : `/payments?state=${s}`);
            }}
            className={`rounded-full px-3 h-8 text-xs border transition-colors ${
              state === s
                ? "border-[#3ee163]/40 bg-deep/50 text-green"
                : "border-hairline text-ink2 hover:text-ink hover:bg-card"
            }`}
          >
            {s === "ALL" ? "All" : s}
          </button>
        ))}
      </div>

      {isLoading ? (
        <div className="space-y-2">
          {Array.from({ length: 5 }).map((_, i) => (
            <Skeleton key={i} className="h-12 w-full" />
          ))}
        </div>
      ) : error ? (
        <ErrorBanner error={error} onRetry={() => refetch()} />
      ) : (data?.items.length ?? 0) === 0 ? (
        <EmptyState
          title={state === "ALL" ? "No payments yet" : `No ${state} payments`}
          body={
            state === "ALL"
              ? "Create your first payment intent — money moves only after authorize → capture."
              : "No intents in this state right now."
          }
        />
      ) : (
        <>
          <Table>
            <thead>
              <tr>
                <Th>ID</Th>
                <Th>Merchant ref</Th>
                <Th>Amount</Th>
                <Th>State</Th>
                <Th>Created</Th>
              </tr>
            </thead>
            <tbody>
              {data!.items.map((p) => (
                <tr key={p.id} className="hover:bg-card-hover transition-colors cursor-pointer"
                    onClick={() => router.push(`/payments/${p.id}`)}>
                  <Td><CopyId id={p.id} /></Td>
                  <Td>
                    <Mono>{p.merchant_reference ?? "—"}</Mono>
                  </Td>
                  <Td>
                    <Money amount={p.amount} currency={p.currency} />
                  </Td>
                  <Td><StatePill state={p.state} /></Td>
                  <Td><Mono>{relTime(p.created_at)}</Mono></Td>
                </tr>
              ))}
            </tbody>
          </Table>
          <div className="mt-4 flex items-center justify-between text-xs text-ink3">
            <span>{data!.items.length} loaded</span>
            <Button
              size="sm"
              variant="outline"
              disabled={!data!.next_cursor}
              onClick={() => setCursor(data!.next_cursor)}
            >
              Load more
            </Button>
          </div>
        </>
      )}

      <CreatePaymentDialog open={createOpen} onClose={() => setCreateOpen(false)} />
    </>
  );
}
