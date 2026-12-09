"use client";

/**
 * Sub-vendors — `/sub-vendors` (FRONTEND_PLAN §7.11, MA only, FR-1.4).
 * No GET sub-vendors endpoint exists (§12 R1): the list surface derives each
 * vendor from AVAILABLE split-rule rows + the local registry cache.
 */
import { useState } from "react";
import Link from "next/link";
import { useQuery, useMutation, useQueryClient } from "@tanstack/react-query";
import { createSubVendor, getSplitRules } from "@/lib/queries";
import { useAuth } from "@/lib/auth";
import { getVendors, addVendor, type VendorRef } from "@/lib/vendorRegistry";
import { PageHeader, ErrorBanner, EmptyState, Mono, Money, Badge } from "@/components/pf";
import { Button, Card, Input, Label, Modal, toast } from "@/components/ui";
import { asApiError } from "@/lib/problems";
import type { SplitRuleSet } from "@/lib/types";
import { useEffect } from "react";
import { formatMinorUnits } from "@/lib/money";

export default function SubVendorsPage() {
  const qc = useQueryClient();
  const [open, setOpen] = useState(false);
  const [vendors, setVendors] = useState<VendorRef[]>([]);
  useEffect(() => setVendors(getVendors()), []);

  const rulesInr = useQuery({
    queryKey: ["split-rules", "INR"],
    queryFn: () => getSplitRules("INR"),
    staleTime: 30_000,
  });
  const rulesUsd = useQuery({
    queryKey: ["split-rules", "USD"],
    queryFn: () => getSplitRules("USD"),
    staleTime: 30_000,
  });

  const availableRows = [rulesInr.data, rulesUsd.data]
    .filter((s): s is SplitRuleSet => !!s)
    .flatMap((set) =>
      set.rules
        .filter((r) => r.destination_type === "AVAILABLE")
        .map((r) => ({ currency: set.currency, rule: r })),
    );

  return (
    <>
      <PageHeader
        title="Sub-vendors"
        subtitle="Child organizations receive funds only through your split rules — they never touch escrow."
        actions={<Button variant="green" onClick={() => setOpen(true)}>Create sub-vendor</Button>}
      />

      {(rulesInr.error || rulesUsd.error) && (
        <ErrorBanner error={rulesInr.error ?? rulesUsd.error} onRetry={() => { rulesInr.refetch(); rulesUsd.refetch(); }} />
      )}

      {vendors.length === 0 && availableRows.length === 0 && (
        <EmptyState
          title="No sub-vendors yet"
          body="Create a child organization, then add its AVAILABLE split rule — funds flow to it on every capture."
          action={<Button variant="green" onClick={() => setOpen(true)}>Create sub-vendor</Button>}
        />
      )}

      {vendors.length > 0 && (
        <div className="grid gap-4 lg:grid-cols-2">
          {vendors.map((v) => {
            const rows = availableRows.filter(
              (r) => r.rule.destination_wallet_id === v.id,
            );
            return (
              <Card key={v.id}>
                <div className="flex items-start justify-between gap-2">
                  <div>
                    <div className="text-sm font-medium text-ink">{v.name}</div>
                    <Mono className="mt-1 block">{v.id}</Mono>
                  </div>
                  <Badge tone="green">SUB_VENDOR</Badge>
                </div>
                <div className="mt-3 text-xs text-ink2">
                  {rows.length === 0 ? (
                    <>
                      No AVAILABLE rule links this vendor yet.{" "}
                      <Link href="/split-rules" className="text-green hover:underline">
                        Add split rule →
                      </Link>
                    </>
                  ) : (
                    <ul className="space-y-1">
                      {rows.map(({ currency, rule }) => (
                        <li key={rule.id} className="flex items-center justify-between">
                          <span>{currency}</span>
                          <span>
                            {rule.rule_type === "PERCENTAGE"
                              ? `${(rule.value / 100).toFixed(2)}% (${rule.value} bps)`
                              : formatMinorUnits(rule.value, currency)}
                          </span>
                        </li>
                      ))}
                    </ul>
                  )}
                </div>
              </Card>
            );
          })}
        </div>
      )}

      <Card className="mt-4 border-dashed">
        <p className="text-xs text-ink3">
          The API has no &quot;list sub-vendors&quot; endpoint (recorded gap §12 R1). This page
          lists vendors created here plus their AVAILABLE rule rows from the split-rules
          endpoint — propose <code className="font-mono">GET /v1/organizations/&#123;id&#125;/sub-vendors</code> as a backend follow-up.
        </p>
      </Card>

      <CreateSubVendorModal
        open={open}
        onClose={() => {
          setOpen(false);
          qc.invalidateQueries({ queryKey: ["split-rules"] });
          setVendors(getVendors());
        }}
        onCreated={(v) => {
          addVendor(v);
          setVendors(getVendors());
        }}
      />
    </>
  );
}

function CreateSubVendorModal({
  open, onClose, onCreated,
}: {
  open: boolean;
  onClose: () => void;
  onCreated: (v: VendorRef) => void;
}) {
  const orgId = useAuth((s) => s.orgId)!;
  const [name, setName] = useState("");
  const [email, setEmail] = useState("");
  const [pw, setPw] = useState("");
  const [created, setCreated] = useState<{ id: string; name: string } | null>(null);

  const mut = useMutation({
    mutationFn: () =>
      createSubVendor(orgId, { name, owner_email: email, owner_password: pw }),
    onSuccess: (res) => {
      setCreated({ id: res.organization.id, name: res.organization.name });
      onCreated({ id: res.organization.id, name: res.organization.name });
      toast("Sub-vendor created — its wallets and escrow are isolated");
    },
    onError: (e) =>
      toast(asApiError(e)?.detail ?? (e as Error).message, { tone: "danger" }),
  });

  return (
    <Modal
      open={open}
      onClose={() => {
        setCreated(null);
        onClose();
      }}
      title={created ? "Child organization created" : "Create sub-vendor"}
    >
      {created ? (
        <div className="space-y-4">
          <div className="rounded-xl border border-[#3ee163]/30 bg-deep/25 p-4 text-sm text-ink2">
            <span className="text-green font-medium">{created.name}</span> is ready. It
            receives funds <em>only</em> through your split rules (FR-1.4) — add its
            AVAILABLE row in the editor next.
          </div>
          <div className="flex gap-2">
            <Link href="/split-rules" className="flex-1">
              <Button variant="green" className="w-full">Add split rule</Button>
            </Link>
            <Button
              variant="outline"
              onClick={() => {
                setCreated(null);
                onClose();
              }}
            >
              Close
            </Button>
          </div>
        </div>
      ) : (
        <form
          className="space-y-4"
          onSubmit={(e) => {
            e.preventDefault();
            mut.mutate();
          }}
        >
          <div>
            <Label htmlFor="vname">Vendor name</Label>
            <Input id="vname" required maxLength={200} value={name} onChange={(e) => setName(e.target.value)} />
          </div>
          <div>
            <Label htmlFor="vemail">Owner email</Label>
            <Input id="vemail" type="email" required value={email} onChange={(e) => setEmail(e.target.value)} />
          </div>
          <div>
            <Label htmlFor="vpw">Owner password (min 12)</Label>
            <Input id="vpw" type="password" required minLength={12} value={pw} onChange={(e) => setPw(e.target.value)} />
          </div>
          <Button type="submit" variant="green" className="w-full" disabled={mut.isPending}>
            {mut.isPending ? "Creating…" : "Create sub-vendor"}
          </Button>
        </form>
      )}
    </Modal>
  );
}
