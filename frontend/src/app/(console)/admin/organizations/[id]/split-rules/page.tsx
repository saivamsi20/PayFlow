"use client";

/**
 * Admin split-rule override — `/admin/organizations/[id]/split-rules`
 * (PA only). Same BpsEditor semantics bound to the chosen organization;
 * audited banner + confirm; org context chip always visible.
 */
import { use, useState, useEffect, useMemo } from "react";
import { useQuery, useMutation, useQueryClient } from "@tanstack/react-query";
import { adminReplaceSplitRules } from "@/lib/queries";
import { PageHeader, ErrorBanner, Mono, Badge } from "@/components/pf";
import { Button, Card, Select, Input, toast } from "@/components/ui";
import { TOTAL_BPS } from "@/lib/splitConstants";
import type { Currency, SplitRuleType, WalletType } from "@/lib/types";

interface Row {
  key: string;
  destination_type: WalletType;
  rule_type: SplitRuleType;
  value: number;
}

export default function AdminSplitRulesPage({
  params,
}: {
  params: Promise<{ id: string }>;
}) {
  const { id: orgId } = use(params);
  const qc = useQueryClient();
  const [currency, setCurrency] = useState<Currency>("INR");
  const [rows, setRows] = useState<Row[]>(defaultRows());
  const [confirmed, setConfirmed] = useState(false);

  useEffect(() => setRows(defaultRows()), [currency]);

  const pctTotal = rows
    .filter((r) => r.rule_type === "PERCENTAGE")
    .reduce((a, r) => a + r.value, 0);
  const errors = useMemo(() => {
    const errs: string[] = [];
    if (rows.filter((r) => r.destination_type === "ESCROW").length !== 1)
      errs.push("Exactly one ESCROW PERCENTAGE rule required.");
    if (rows.filter((r) => r.destination_type === "PLATFORM_FEE").length !== 1)
      errs.push("Exactly one PLATFORM_FEE PERCENTAGE rule required.");
    const fee = rows.find((r) => r.destination_type === "PLATFORM_FEE");
    if (fee && fee.value < 100) errs.push("Platform fee must be ≥ 100 bps.");
    if (pctTotal !== TOTAL_BPS) errs.push(`PERCENTAGE Σ must be exactly 10,000 bps (currently ${pctTotal}).`);
    return errs;
  }, [rows, pctTotal]);

  const mut = useMutation({
    mutationFn: () =>
      adminReplaceSplitRules(orgId, {
        currency,
        rules: rows.map((r) => ({
          destination_type: r.destination_type,
          rule_type: r.rule_type,
          value: r.value,
        })),
      }),
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ["admin-wallets"] });
      toast(`Rule set for org ${orgId.slice(0, 8)}… replaced — change is audited`);
      setConfirmed(false);
    },
    onError: (e) => toast((e as Error).message, { tone: "danger" }),
  });

  return (
    <>
      <PageHeader
        title="Override split rules"
        subtitle="Platform-level override for one organization's ACTIVE rule set."
        actions={<Badge tone="violet">org {orgId.slice(0, 13)}…</Badge>}
      />

      <Card className="mb-5 border-[#f5d90a]/40 bg-[#f5d90a]/5">
        <p className="text-sm text-[#f5d90a]">
          This change is audited. The next capture in this organization freezes the new
          snapshot; historical intents keep their original legs.
        </p>
      </Card>

      <div className="grid gap-5 lg:grid-cols-3">
        <div className="lg:col-span-2 space-y-3">
          <Select value={currency} onChange={(e) => setCurrency(e.target.value as Currency)}>
            <option>INR</option>
            <option>USD</option>
          </Select>
          {rows.map((row, i) => (
            <Card key={row.key} className="p-4">
              <div className="flex flex-wrap items-center gap-3">
                <span className="text-xs text-ink3 font-mono w-6">#{i + 1}</span>
                <Badge
                  tone={
                    row.destination_type === "PLATFORM_FEE"
                      ? "violet"
                      : row.destination_type === "ESCROW"
                        ? "warning"
                        : "green"
                  }
                >
                  {row.destination_type}
                </Badge>
                <Mono>{row.rule_type}</Mono>
                <div className="ml-auto">
                  <Input
                    type="number"
                    min={1}
                    value={row.value}
                    onChange={(e) =>
                      setRows(
                        rows.map((r) =>
                          r.key === row.key
                            ? { ...r, value: Math.max(1, Number(e.target.value) || 0) }
                            : r,
                        ),
                      )
                    }
                    className="w-28 font-mono"
                  />
                </div>
              </div>
            </Card>
          ))}
        </div>

        <div className="space-y-4">
          <Card>
            <div className="text-xs text-ink2 mb-2">PERCENTAGE total</div>
            <div className={`text-3xl font-semibold tabular-nums ${pctTotal === TOTAL_BPS ? "text-green" : "text-[#f5d90a]"}`}>
              {pctTotal.toLocaleString()}
              <span className="text-sm text-ink3 font-normal"> / 10,000 bps</span>
            </div>
            {errors.length > 0 ? (
              <ul className="mt-3 space-y-1 text-xs text-[#f5d90a]">
                {errors.map((e, i) => (
                  <li key={i}>{e}</li>
                ))}
              </ul>
            ) : (
              <p className="text-sm text-green mt-3">Rule set is valid.</p>
            )}
            {errors.length === 0 && (
              <label className="flex items-center gap-2 mt-4 text-xs text-ink2">
                <input
                  type="checkbox"
                  checked={confirmed}
                  onChange={(e) => setConfirmed(e.target.checked)}
                />
                I confirm this override for org {orgId.slice(0, 8)}… ({currency})
              </label>
            )}
            <Button
              variant="green"
              className="w-full mt-4"
              disabled={errors.length > 0 || !confirmed || mut.isPending}
              onClick={() => mut.mutate()}
            >
              {mut.isPending ? "Replacing…" : "Replace rule set"}
            </Button>
          </Card>
        </div>
      </div>
    </>
  );
}

function defaultRows(): Row[] {
  return [
    { key: "pf", destination_type: "PLATFORM_FEE", rule_type: "PERCENTAGE", value: 200 },
    { key: "esc", destination_type: "ESCROW", rule_type: "PERCENTAGE", value: 8800 },
    { key: "avl", destination_type: "AVAILABLE", rule_type: "PERCENTAGE", value: 1000 },
  ];
}
