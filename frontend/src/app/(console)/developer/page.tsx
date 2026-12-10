"use client";

/**
 * Developer console — `/developer` (FRONTEND_PLAN §7.13). Quickstart cards,
 * event catalog, signature verification snippet, endpoint health mini-list;
 * honest note that ledger/balances are not available to this role.
 */
import Link from "next/link";
import { useQuery } from "@tanstack/react-query";
import { listApiKeys, listWebhookEndpoints } from "@/lib/queries";
import { useAuth } from "@/lib/auth";
import { PageHeader, Mono, Badge, relTime, DeliveryPill } from "@/components/pf";
import { Card, Skeleton } from "@/components/ui";
import { EVENT_TYPES } from "@/lib/types";

const QUICKSTART = [
  {
    title: "Publishable vs secret keys",
    body: "pk_test_… goes in browsers and mobile apps (identify only). sk_test_… authenticates server-to-server calls — never ship it client-side.",
    href: "/api-keys",
    cta: "Manage keys",
  },
  {
    title: "Test payment playground",
    body: "Guided Stories 1–3: create → authorize (approve/decline) → capture, with a live request/response inspector and computed split legs.",
    href: "/developer/playground",
    cta: "Open playground",
  },
  {
    title: "Chaos Lab",
    body: "Duplicate-click idempotency, 3s timeout + same-key retry, and webhook FAIL_500 compression — the three Story-6 scenarios.",
    href: "/developer/chaos",
    cta: "Enter Chaos Lab",
  },
];

export default function DeveloperPage() {
  const role = useAuth((s) => s.role);
  const keys = useQuery({ queryKey: ["api-keys"], queryFn: () => listApiKeys({ limit: 10 }) });
  const endpoints = useQuery({ queryKey: ["webhook-endpoints"], queryFn: listWebhookEndpoints });

  const pk = keys.data?.items.find((k) => k.type === "PUBLISHABLE" && k.status === "ACTIVE");
  const sk = keys.data?.items.find((k) => k.type === "SECRET" && k.status === "ACTIVE");

  return (
    <>
      <PageHeader
        title="Developer console"
        subtitle={`Integration surface for ${role ?? "your"} role — everything here is the real API.`}
      />

      <div className="grid gap-4 lg:grid-cols-3">
        {QUICKSTART.map((q) => (
          <Card key={q.title} className="flex flex-col">
            <h3 className="text-sm font-semibold text-ink">{q.title}</h3>
            <p className="text-xs text-ink2 mt-2 leading-relaxed flex-1">{q.body}</p>
            <Link href={q.href} className="text-xs text-green hover:underline mt-3">
              {q.cta} →
            </Link>
          </Card>
        ))}
      </div>

      <div className="grid gap-4 lg:grid-cols-2 mt-6">
        <Card>
          <h3 className="text-sm font-semibold text-ink mb-3">Your active keys</h3>
          {keys.isLoading ? (
            <Skeleton className="h-20 w-full" />
          ) : (
            <ul className="space-y-2 text-sm">
              <li className="flex items-center justify-between">
                <span className="text-ink2">Publishable</span>
                <Mono>{pk ? `${pk.key_prefix}••••${pk.last4}` : "none — create one"}</Mono>
              </li>
              <li className="flex items-center justify-between">
                <span className="text-ink2">Secret</span>
                <Mono>{sk ? `${sk.key_prefix}••••${sk.last4}` : "none — create one"}</Mono>
              </li>
            </ul>
          )}
          <p className="text-[11px] text-ink3 mt-3">
            Full plaintext values are only ever shown once at creation/rotation — go to
            keys page for the audit trail.
          </p>
        </Card>

        <Card>
          <h3 className="text-sm font-semibold text-ink mb-3">Webhook endpoints health</h3>
          {endpoints.isLoading ? (
            <Skeleton className="h-20 w-full" />
          ) : (endpoints.data?.length ?? 0) === 0 ? (
            <p className="text-sm text-ink3">
              No endpoints yet —{" "}
              <Link href="/webhooks" className="text-green hover:underline">
                add one
              </Link>{" "}
              to receive signed events.
            </p>
          ) : (
            <ul className="space-y-2">
              {endpoints.data!.map((ep) => (
                <li key={ep.id} className="flex items-center justify-between text-sm">
                  <Mono className="truncate max-w-[240px]">{ep.url}</Mono>
                  <Badge tone={ep.status === "ACTIVE" ? "green" : "warning"}>{ep.status}</Badge>
                </li>
              ))}
            </ul>
          )}
        </Card>

        <Card>
          <h3 className="text-sm font-semibold text-ink mb-3">Event catalog (7 types)</h3>
          <ul className="space-y-1.5">
            {EVENT_TYPES.map((t) => (
              <li key={t} className="flex items-center justify-between">
                <Mono>{t}</Mono>
                <span className="text-xs text-ink3">
                  {t === "wallet.withdrawal.completed" ? "Withdrawal" : "PaymentIntent"}
                </span>
              </li>
            ))}
          </ul>
        </Card>

        <Card>
          <h3 className="text-sm font-semibold text-ink mb-3">Verify a webhook signature</h3>
          <pre className="rounded-lg bg-black/40 p-3 overflow-x-auto text-xs leading-relaxed">
{`expected = HMAC_SHA256(secret, t + "." + rawBody)
match    = constant_time_equal(expected, v1)
tolerance: |now - t| <= 300_000 ms  # 5 min`}
          </pre>
          <p className="text-xs text-ink3 mt-2">
            Header: <code className="font-mono">X-PayFlow-Signature: t=1700000000,v1=…</code>.
            Reject when the timestamp is stale or the MAC mismatches — replay attacks die here.
          </p>
          <Link href="/docs" onClick={(e) => e.preventDefault()} className="text-xs text-ink3 mt-2 block">
            Full verifier doc ships with your onboarding pack.
          </Link>
        </Card>
      </div>

      <Card className="mt-6 border-dashed">
        <p className="text-sm text-ink2">
          <strong className="text-ink">Honest RBAC:</strong> ledger entries and wallet
          balances are not available to the DEVELOPER role — the analytics endpoint omits
          them and this console never renders them.
        </p>
      </Card>
    </>
  );
}
