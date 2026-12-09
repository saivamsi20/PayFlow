"use client";

/**
 * Webhooks — `/webhooks` (FRONTEND_PLAN §7.9, FR-5.x/FR-7.6). Endpoints tab +
 * Delivery inspector: server-side filters, 2 s polling while any row is
 * RETRY_SCHEDULED (or chaos toolbar open), attempt expansion with signature
 * headers, payload tree and Replay (no Idempotency-Key per FR-5.9).
 */
import { useState } from "react";
import { useSearchParams } from "next/navigation";
import { useQuery, useMutation, useQueryClient } from "@tanstack/react-query";
import {
  listWebhookEndpoints, createWebhookEndpoint, updateWebhookEndpoint,
  listDeliveries, getDelivery, replayDelivery,
} from "@/lib/queries";
import { useAuth } from "@/lib/auth";
import {
  PageHeader, ErrorBanner, EmptyState, DeliveryPill, Mono, CopyId, CopyOnce,
  relTime, Badge,
} from "@/components/pf";
import {
  Button, Card, Modal, Select, Switch, Tabs, Table, Th, Td, Textarea, toast,
} from "@/components/ui";
import { asApiError } from "@/lib/problems";
import { EVENT_TYPES, type DeliveryStatus, type WebhookDelivery, type EventFilter } from "@/lib/types";

export default function WebhooksPage() {
  const params = useSearchParams();
  const chaosEnabled = process.env.NEXT_PUBLIC_CHAOS_ENABLED === "true";
  const role = useAuth((s) => s.role);
  const qc = useQueryClient();
  const [tab, setTab] = useState("deliveries");
  const [status, setStatus] = useState<DeliveryStatus | "">(
    (params.get("status") as DeliveryStatus) ?? "",
  );
  const [eventType, setEventType] = useState<EventFilter | "">("");
  const [endpointId, setEndpointId] = useState<string>("");
  const [createOpen, setCreateOpen] = useState(false);
  const [detail, setDetail] = useState<string | null>(null);

  const endpoints = useQuery({
    queryKey: ["webhook-endpoints"],
    queryFn: listWebhookEndpoints,
    staleTime: 30_000,
  });
  const deliveries = useQuery({
    queryKey: ["deliveries", { status, eventType, endpointId }],
    queryFn: () =>
      listDeliveries({
        status: status || undefined,
        event_type: eventType || undefined,
        endpoint_id: endpointId || undefined,
        limit: 30,
      }),
    staleTime: 5_000,
    refetchInterval: (q) => {
      const rows = q.state.data?.items ?? [];
      const chaosOpen = document.querySelector("[data-chaos-toolbar]") !== null;
      return chaosOpen || rows.some((r) => r.status === "RETRY_SCHEDULED") ? 2000 : false;
    },
  });

  const detailQuery = useQuery({
    queryKey: ["delivery", detail],
    queryFn: () => getDelivery(detail!),
    enabled: detail !== null,
  });

  const replay = useMutation({
    mutationFn: (id: string) => replayDelivery(id),
    onSuccess: (r) => {
      toast(`Replay scheduled — new chain ${r.new_chain_id.slice(0, 8)}… (attempt 1 of a fresh chain)`);
      qc.invalidateQueries({ queryKey: ["deliveries"] });
    },
    onError: (e) => toast(asApiError(e)?.detail ?? (e as Error).message, { tone: "danger" }),
  });

  const chainInFlight = (d: WebhookDelivery) =>
    d.status === "RETRY_SCHEDULED" || (d.next_attempt_at != null);

  return (
    <>
      <PageHeader
        title="Webhooks"
        subtitle="Endpoints receive HMAC-signed events; failures retry 1m → 5m → 30m → 2h, then dead-letter."
        actions={
          <>
            <Tabs
              tabs={[
                { value: "deliveries", label: "Deliveries" },
                { value: "endpoints", label: "Endpoints" },
              ]}
              value={tab}
              onChange={setTab}
            />
            {tab === "endpoints" && (
              <Button variant="green" onClick={() => setCreateOpen(true)}>
                Add endpoint
              </Button>
            )}
          </>
        }
      />

      {tab === "deliveries" && (
        <>
          <div className="flex flex-wrap items-center gap-2 mb-4">
            <Select value={status} onChange={(e) => setStatus(e.target.value as DeliveryStatus | "")}>
              <option value="">All statuses</option>
              <option value="SUCCEEDED">SUCCEEDED</option>
              <option value="RETRY_SCHEDULED">RETRY_SCHEDULED</option>
              <option value="DEAD_LETTERED">DEAD_LETTERED</option>
            </Select>
            <Select value={eventType} onChange={(e) => setEventType(e.target.value as EventFilter | "")}>
              <option value="">All event types</option>
              {EVENT_TYPES.map((t) => (
                <option key={t} value={t}>{t}</option>
              ))}
            </Select>
            <Select value={endpointId} onChange={(e) => setEndpointId(e.target.value)}>
              <option value="">All endpoints</option>
              {endpoints.data?.map((ep) => (
                <option key={ep.id} value={ep.id}>{ep.url}</option>
              ))}
            </Select>
            {deliveries.isFetching && (
              <span className="text-xs text-ink3 animate-pulse">refreshing…</span>
            )}
          </div>

          {deliveries.isLoading ? (
            <div className="space-y-2">
              {Array.from({ length: 4 }).map((_, i) => (
                <div key={i} className="pf-skeleton h-11 w-full" />
              ))}
            </div>
          ) : deliveries.error ? (
            <ErrorBanner error={deliveries.error} onRetry={() => deliveries.refetch()} />
          ) : (deliveries.data?.items.length ?? 0) === 0 ? (
            <EmptyState
              title="No deliveries match"
              body="Deliveries appear when events fire — try the playground or chaos tools to generate one."
            />
          ) : (
            <Table>
              <thead>
                <tr>
                  <Th>Event</Th>
                  <Th>Type</Th>
                  <Th>Attempt</Th>
                  <Th>Status</Th>
                  <Th>HTTP</Th>
                  <Th>Error</Th>
                  <Th>Duration</Th>
                  <Th>Next attempt</Th>
                  <Th></Th>
                </tr>
              </thead>
              <tbody>
                {deliveries.data!.items.map((d) => (
                  <tr key={d.id} className="hover:bg-card-hover transition-colors">
                    <Td>
                      <button onClick={() => setDetail(d.id)} className="text-left">
                        <Mono className="text-ink hover:text-green">{d.event_id}</Mono>
                      </button>
                    </Td>
                    <Td><Mono>{d.event_type}</Mono></Td>
                    <Td className="font-mono text-xs">{d.attempt_number}/5</Td>
                    <Td><DeliveryPill status={d.status} /></Td>
                    <Td className="font-mono text-xs">{d.http_status ?? "—"}</Td>
                    <Td><Mono className="text-[#ff8589]">{d.error ?? "—"}</Mono></Td>
                    <Td className="font-mono text-xs">{d.duration_ms}ms</Td>
                    <Td>
                      <Mono>
                        {d.next_attempt_at
                          ? `${Math.max(0, Math.round((new Date(d.next_attempt_at).getTime() - Date.now()) / 1000))}s`
                          : "—"}
                      </Mono>
                    </Td>
                    <Td>
                      <Button
                        size="sm"
                        variant="outline"
                        disabled={chainInFlight(d) || replay.isPending}
                        onClick={() => replay.mutate(d.id)}
                      >
                        Replay
                      </Button>
                    </Td>
                  </tr>
                ))}
              </tbody>
            </Table>
          )}
          <p className="text-xs text-ink3 mt-3">
            Polling every 2 s while any visible row is RETRY_SCHEDULED or the chaos toolbar is open (FR-7.6).
          </p>
        </>
      )}

      {tab === "endpoints" && (
        <div className="grid gap-4 lg:grid-cols-2">
          {endpoints.isLoading && Array.from({ length: 2 }).map((_, i) => <div key={i} className="pf-skeleton h-36 w-full" />)}
          {endpoints.data?.length === 0 && (
            <div className="lg:col-span-2">
              <EmptyState
                title="No webhook endpoints"
                body="Add your first endpoint — PayFlow signs every payload with HMAC-SHA256."
                action={<Button variant="green" onClick={() => setCreateOpen(true)}>Add endpoint</Button>}
              />
            </div>
          )}
          {endpoints.data?.map((ep) => (
            <Card key={ep.id}>
              <div className="flex items-start justify-between gap-3">
                <div className="min-w-0">
                  <div className="font-mono text-sm text-ink truncate" title={ep.url}>
                    {ep.url}
                  </div>
                  <div className="mt-2 flex flex-wrap gap-1.5">
                    {ep.event_types.map((t) => (
                      <Badge key={t} tone="neutral">{t}</Badge>
                    ))}
                  </div>
                  <div className="mt-2 text-xs text-ink3">
                    created {relTime(ep.created_at)} · chaos_mode {ep.chaos_mode}
                  </div>
                </div>
                <div className="flex flex-col items-end gap-2">
                  <Switch
                    checked={ep.status === "ACTIVE"}
                    label="endpoint status"
                    onChange={(v) =>
                      updateWebhookEndpoint(ep.id, { status: v ? "ACTIVE" : "DISABLED" })
                        .then(() => qc.invalidateQueries({ queryKey: ["webhook-endpoints"] }))
                        .catch((e) =>
                          toast(asApiError(e)?.detail ?? (e as Error).message, { tone: "danger" }),
                        )
                    }
                  />
                  {chaosEnabled && (role === "MERCHANT_ADMIN" || role === "DEVELOPER") && (
                    <Select
                      value={ep.chaos_mode}
                      onChange={(e) =>
                        updateWebhookEndpoint(ep.id, {
                          chaos_mode: e.target.value as "NONE" | "FAIL_500",
                        })
                          .then(() => {
                            qc.invalidateQueries({ queryKey: ["webhook-endpoints"] });
                            toast(
                              e.target.value === "FAIL_500"
                                ? "FAIL_500 armed — retry schedule compresses ÷60; watch the inspector"
                                : "Chaos disarmed — replay will succeed on attempt 1",
                            );
                          })
                          .catch((err) =>
                            toast(asApiError(err)?.detail ?? (err as Error).message, { tone: "danger" }),
                          )
                      }
                      className="h-8 text-xs"
                    >
                      <option value="NONE">chaos: NONE</option>
                      <option value="FAIL_500">chaos: FAIL_500</option>
                    </Select>
                  )}
                </div>
              </div>
            </Card>
          ))}
        </div>
      )}

      {/* Delivery detail drawer */}
      <Modal open={detail !== null} onClose={() => setDetail(null)} title="Delivery attempt" wide>
        {detailQuery.isLoading && <div className="pf-skeleton h-64 w-full" />}
        {detailQuery.data && (
          <div className="space-y-4">
            <div className="flex flex-wrap items-center gap-3">
              <DeliveryPill status={detailQuery.data.status} />
              <Mono>attempt {detailQuery.data.attempt_number}/5</Mono>
              <Mono>http {detailQuery.data.http_status ?? "—"}</Mono>
              <Mono>{detailQuery.data.duration_ms}ms</Mono>
              {detailQuery.data.error && (
                <Mono className="text-[#ff8589]">{detailQuery.data.error}</Mono>
              )}
              {detailQuery.data.replayed_from_id && (
                <Badge tone="violet">replayed</Badge>
              )}
            </div>
            <div>
              <div className="text-xs text-ink2 mb-1.5">Request headers (signature included, secret never sent)</div>
              <Textarea
                readOnly
                rows={5}
                value={Object.entries(detailQuery.data.request_headers)
                  .map(([k, v]) => `${k}: ${v}`)
                  .join("\n")}
              />
            </div>
            <div>
              <div className="text-xs text-ink2 mb-1.5">Payload (event body — verify with your whsec_ secret)</div>
              <Textarea
                readOnly
                rows={12}
                value={JSON.stringify(detailQuery.data.payload, null, 2)}
              />
            </div>
            <div className="flex justify-end">
              <Button
                variant="green"
                disabled={chainInFlight(detailQuery.data)}
                onClick={() => {
                  replay.mutate(detailQuery.data.id);
                }}
              >
                Replay delivery
              </Button>
            </div>
          </div>
        )}
      </Modal>

      <CreateEndpointModal
        open={createOpen}
        onClose={() => {
          setCreateOpen(false);
          endpoints.refetch();
        }}
      />
    </>
  );
}

function CreateEndpointModal({ open, onClose }: { open: boolean; onClose: () => void }) {
  const [url, setUrl] = useState("");
  const [events, setEvents] = useState<EventFilter[]>(["*"]);
  const [secret, setSecret] = useState<string | null>(null);
  const [urlError, setUrlError] = useState<string | null>(null);

  function submit(e: React.FormEvent) {
    e.preventDefault();
    setUrlError(null);
    if (!/^https?:\/\/[^\s]+$/.test(url)) {
      setUrlError("URL must start with http(s)://");
      return;
    }
    createWebhookEndpoint({ url, event_types: events })
      .then((r) => setSecret(r.secret))
      .catch((err) => toast(asApiError(err)?.detail ?? (err as Error).message, { tone: "danger" }));
  }

  return (
    <Modal
      open={open}
      onClose={() => {
        setSecret(null);
        onClose();
      }}
      title={secret ? "Endpoint created" : "Add webhook endpoint"}
    >
      {secret ? (
        <CopyOnce
          value={secret}
          caption="Signing secret (whsec_…) — used to verify X-PayFlow-Signature: t=…,v1=…. Shown once."
        />
      ) : (
        <form className="space-y-4" onSubmit={submit}>
          <div>
            <div className="text-xs text-ink2 mb-1.5">Endpoint URL (https)</div>
            <input
              className="w-full h-9 rounded-lg bg-[#111310] border border-hairline px-3 text-sm font-mono"
              value={url}
              onChange={(e) => setUrl(e.target.value)}
              placeholder="https://merchant.example.com/hooks"
              required
            />
            {urlError && <p className="text-xs text-[#ff8589] mt-1.5">{urlError}</p>}
          </div>
          <div>
            <div className="text-xs text-ink2 mb-1.5">Events</div>
            <div className="flex flex-wrap gap-1.5">
              <button
                type="button"
                onClick={() => setEvents(["*"])}
                className={`rounded-full px-3 h-7 text-xs border ${events[0] === "*" ? "border-[#3ee163]/40 bg-deep/50 text-green" : "border-hairline text-ink2"}`}
              >
                * (all)
              </button>
              {EVENT_TYPES.map((t) => (
                <button
                  key={t}
                  type="button"
                  onClick={() =>
                    setEvents((prev) =>
                      prev[0] === "*"
                        ? [t]
                        : prev.includes(t)
                          ? prev.filter((x) => x !== t)
                          : [...prev, t],
                    )
                  }
                  className={`rounded-full px-3 h-7 text-xs border ${
                    events[0] !== "*" && events.includes(t)
                      ? "border-[#3ee163]/40 bg-deep/50 text-green"
                      : "border-hairline text-ink2"
                  }`}
                >
                  {t}
                </button>
              ))}
            </div>
          </div>
          <Button type="submit" variant="green" className="w-full">
            Create endpoint
          </Button>
        </form>
      )}
    </Modal>
  );
}
