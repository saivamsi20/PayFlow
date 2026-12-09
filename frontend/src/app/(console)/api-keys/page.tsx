"use client";

/**
 * API keys — `/api-keys` (FRONTEND_PLAN §7.8, FR-1.8/1.9). Full key shown
 * ONCE in CopyOnce; Query cache never stores the plaintext after dismissal.
 */
import { useState } from "react";
import { useQuery, useMutation, useQueryClient } from "@tanstack/react-query";
import { listApiKeys, createApiKey, rotateApiKey, revokeApiKey } from "@/lib/queries";
import {
  PageHeader, ErrorBanner, EmptyState, Mono, CopyOnce, relTime, HoldButton, Badge,
} from "@/components/pf";
import { Button, Card, Modal, Table, Th, Td, Select, toast } from "@/components/ui";
import { asApiError } from "@/lib/problems";
import type { ApiKeyCreated, ApiKeyRotated, ApiKeyType } from "@/lib/types";

export default function ApiKeysPage() {
  const qc = useQueryClient();
  const [createOpen, setCreateOpen] = useState(false);
  const [reveal, setReveal] = useState<{ key: string; caption: string } | null>(null);

  const { data, isLoading, error, refetch } = useQuery({
    queryKey: ["api-keys"],
    queryFn: () => listApiKeys({ limit: 50 }),
    staleTime: 60_000,
  });

  function done() {
    qc.invalidateQueries({ queryKey: ["api-keys"] });
    setCreateOpen(false);
  }

  return (
    <>
      <PageHeader
        title="API keys"
        subtitle="Publishable keys identify, secret keys authenticate server calls. Plaintext is shown exactly once."
        actions={<Button variant="green" onClick={() => setCreateOpen(true)}>Create key</Button>}
      />

      {isLoading && <SkeletonList />}
      {error && <ErrorBanner error={error} onRetry={() => refetch()} />}

      {data && data.items.length === 0 && (
        <EmptyState
          title="No API keys yet"
          body="Create a publishable key for browser use and a secret key for your server."
          action={<Button variant="green" onClick={() => setCreateOpen(true)}>Create key</Button>}
        />
      )}

      {data && data.items.length > 0 && (
        <Table>
          <thead>
            <tr>
              <Th>Type</Th>
              <Th>Key</Th>
              <Th>Status</Th>
              <Th>Last used</Th>
              <Th>Expires</Th>
              <Th>Created</Th>
              <Th></Th>
            </tr>
          </thead>
          <tbody>
            {data.items.map((k) => (
              <tr key={k.id}>
                <Td>
                  <Badge tone={k.type === "PUBLISHABLE" ? "green" : "violet"}>
                    {k.type === "PUBLISHABLE" ? "pk · publishable" : "sk · secret"}
                  </Badge>
                </Td>
                <Td>
                  <Mono className="text-ink">
                    {k.key_prefix}••••{k.last4}
                  </Mono>
                </Td>
                <Td>
                  <Badge
                    tone={
                      k.status === "ACTIVE" ? "green" : k.status === "REVOKED" ? "danger" : "warning"
                    }
                  >
                    {k.status}
                  </Badge>
                </Td>
                <Td><Mono>{relTime(k.last_used_at)}</Mono></Td>
                <Td><Mono>{k.expires_at ? new Date(k.expires_at).toLocaleDateString() : "—"}</Mono></Td>
                <Td><Mono>{relTime(k.created_at)}</Mono></Td>
                <Td>
                  <div className="flex items-center gap-2">
                    {k.status === "ACTIVE" && (
                      <>
                        <Button
                          size="sm"
                          variant="outline"
                          onClick={() => {
                            rotate(k.id)
                              .then((r: ApiKeyRotated) => {
                                done();
                                setReveal({
                                  key: r.key,
                                  caption: `Rotated from ${k.key_prefix}…${k.last4} — the previous key keeps working for 24 h (overlap window), then expires.`,
                                });
                              })
                              .catch((e) =>
                                toast(asApiError(e)?.detail ?? (e as Error).message, { tone: "danger" }),
                              );
                          }}
                        >
                          Rotate
                        </Button>
                        <HoldButton
                          label="Hold to revoke"
                          onHold={() => {
                            revokeApiKey(k.id)
                              .then(() => {
                                done();
                                toast("Key revoked — Redis eviction takes effect within 1 second");
                              })
                              .catch((e) =>
                                toast(asApiError(e)?.detail ?? (e as Error).message, { tone: "danger" }),
                              );
                          }}
                        />
                      </>
                    )}
                  </div>
                </Td>
              </tr>
            ))}
          </tbody>
        </Table>
      )}

      <CreateKeyModal
        open={createOpen}
        onClose={done}
        onCreated={(created) => {
          done();
          setReveal({
            key: created.key,
            caption: `New ${created.type === "PUBLISHABLE" ? "publishable (pk)" : "secret (sk)"} key — copy now, this is the only time.`,
          });
        }}
      />

      <Modal open={reveal !== null} onClose={() => setReveal(null)} title="Your new key">
        {reveal && <CopyOnce value={reveal.key} caption={reveal.caption} />}
      </Modal>
    </>
  );
}

function rotate(id: string): Promise<ApiKeyRotated> {
  return rotateApiKey(id);
}

function SkeletonList() {
  return (
    <div className="space-y-2">
      {Array.from({ length: 3 }).map((_, i) => (
        <div key={i} className="pf-skeleton h-12 w-full" />
      ))}
    </div>
  );
}

function CreateKeyModal({
  open, onClose, onCreated,
}: {
  open: boolean;
  onClose: () => void;
  onCreated: (k: ApiKeyCreated) => void;
}) {
  const [type, setType] = useState<ApiKeyType>("SECRET");
  const mut = useMutation({
    mutationFn: () => createApiKey({ type }),
    onSuccess: onCreated,
    onError: (e) => toast(asApiError(e)?.detail ?? (e as Error).message, { tone: "danger" }),
  });
  return (
    <Modal open={open} onClose={onClose} title="Create API key">
      <div className="space-y-4">
        <div>
          <div className="text-xs text-ink2 mb-1.5">Key type</div>
          <Select value={type} onChange={(e) => setType(e.target.value as ApiKeyType)}>
            <option value="SECRET">SECRET — sk_test_… server-to-server</option>
            <option value="PUBLISHABLE">PUBLISHABLE — pk_test_… browser-safe</option>
          </Select>
        </div>
        <p className="text-xs text-ink3">
          The full key is returned exactly once by the API. PayFlow never stores it in
          component state after this dialog closes.
        </p>
        <Button variant="green" className="w-full" disabled={mut.isPending} onClick={() => mut.mutate()}>
          {mut.isPending ? "Creating…" : "Create"}
        </Button>
      </div>
    </Modal>
  );
}
