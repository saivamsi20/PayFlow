"use client";

/**
 * Split rules — `/split-rules` (FRONTEND_PLAN §7.7, FR-3.3/FR-3.4/FR-7.5).
 * Exactly 1 ESCROW + 1 PLATFORM_FEE (PERCENTAGE) + 0–10 AVAILABLE rows.
 * Save enabled only when Σ PERCENTAGE bps == 10,000 exactly and every
 * client-side rule passes; server 422 SPLIT_RULES_INVALID highlights the
 * failed rule number.
 */
import { useMemo, useState } from "react";
import { useQuery, useMutation, useQueryClient } from "@tanstack/react-query";
import { getSplitRules, replaceSplitRules, listWallets } from "@/lib/queries";
import { PageHeader, ErrorBanner, EmptyState, Money, Mono, Badge } from "@/components/pf";
import { Button, Card, Select, Skeleton, Tabs, toast } from "@/components/ui";
import { parseMajorToMinor } from "@/lib/money";
import { isApiError } from "@/lib/problems";
import type {
  Currency, SplitRule, WalletType, SplitRuleType, SplitRuleSet,
} from "@/lib/types";

const TOTAL_BPS = 10_000;

interface DraftRow {
  key: string;
  destination_type: WalletType;
  sub_vendor_organization_id: string | null;
  rule_type: SplitRuleType;
  value: number; // bps for PERCENTAGE, minor units for FIXED
}

export default function SplitRulesPage() {
  const qc = useQueryClient();
  const [currency, setCurrency] = useState<Currency>("INR");

  const sets = useQuery({
    queryKey: ["split-rules", currency],
    queryFn: () => getSplitRules(currency),
    staleTime: 30_000,
  });
  const wallets = useQuery({ queryKey: ["wallets"], queryFn: listWallets });

  const current: SplitRuleSet | undefined = sets.data;

  const [rows, setRows] = useState<DraftRow[] | null>(null);

  // hydrate drafts when data arrives (keyed on currency + data presence)
  const draftKey = `${currency}:${sets.isSuccess}`;
  const [hydratedKey, setHydratedKey] = useState("");
  if (rows === null && current && hydratedKey !== draftKey) {
    setRows(
      current.rules.map((r) => ({
        key: r.id,
        destination_type: r.destination_type,
        sub_vendor_organization_id: null,
        rule_type: r.rule_type,
        value: r.value,
      })),
    );
    setHydratedKey(draftKey);
  }

  const availableWallets = (wallets.data ?? []).filter(
    (w) => w.type === "AVAILABLE" && w.currency === currency,
  );

  const pctTotal = (rows ?? [])
    .filter((r) => r.rule_type === "PERCENTAGE")
    .reduce((a, r) => a + r.value, 0);
  const fixedTotal = (rows ?? [])
    .filter((r) => r.rule_type === "FIXED")
    .reduce((a, r) => a + r.value, 0);

  // FR-3.3 client-side validation
  const validation = useMemo(() => {
    const errs: { rule: number; msg: string }[] = [];
    const escrowCount = (rows ?? []).filter(
      (r) => r.destination_type === "ESCROW" && r.rule_type === "PERCENTAGE",
    ).length;
    const feeCount = (rows ?? []).filter(
      (r) => r.destination_type === "PLATFORM_FEE" && r.rule_type === "PERCENTAGE",
    ).length;
    if (escrowCount !== 1) errs.push({ rule: 0, msg: `Exactly one ESCROW PERCENTAGE rule required (found ${escrowCount}).` });
    if (feeCount !== 1) errs.push({ rule: 0, msg: `Exactly one PLATFORM_FEE PERCENTAGE rule required (found ${feeCount}).` });
    (rows ?? []).forEach((r, i) => {
      const n = i + 1;
      if (r.destination_type !== "AVAILABLE" && r.sub_vendor_organization_id)
        errs.push({ rule: n, msg: "sub_vendor id only allowed on AVAILABLE rules." });
      if (r.destination_type === "AVAILABLE" && !r.sub_vendor_organization_id)
        errs.push({ rule: n, msg: "AVAILABLE rules must link a sub-vendor organization." });
      if (r.destination_type === "PLATFORM_FEE" && r.rule_type === "PERCENTAGE" && r.value < 100)
        errs.push({ rule: n, msg: "Platform fee must be at least 100 bps (1%)." });
      if (r.value < 1) errs.push({ rule: n, msg: "Value must be ≥ 1." });
      if (r.rule_type === "PERCENTAGE" && r.value > TOTAL_BPS)
        errs.push({ rule: n, msg: "Percentage cannot exceed 10,000 bps." });
    });
    const dupDest = new Map<string, number>();
    (rows ?? []).forEach((r, i) => {
      const k = r.sub_vendor_organization_id ?? r.destination_type;
      if (dupDest.has(k)) errs.push({ rule: i + 1, msg: "Duplicate destination — each rule must point to a distinct destination." });
      dupDest.set(k, i);
    });
    if (pctTotal !== TOTAL_BPS)
      errs.push({ rule: 0, msg: `PERCENTAGE Σ must equal 10,000 bps exactly (currently ${pctTotal}).` });
    return errs;
  }, [rows, pctTotal]);

  const mut = useMutation({
    mutationFn: () =>
      replaceSplitRules({
        currency,
        rules: (rows ?? []).map((r) => ({
          destination_type: r.destination_type,
          rule_type: r.rule_type,
          value: r.value,
          sub_vendor_organization_id: r.sub_vendor_organization_id,
        })),
      }),
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ["split-rules"] });
      toast(`Rule set for ${currency} replaced atomically`);
      setRows(null);
      setHydratedKey("");
    },
    onError: (e) => {
      const api = isApiError(e) ? e : null;
      toast(
        `${api?.code}: ${api?.detail ?? (e as Error).message}${api?.problem.rule_number ? ` (rule ${api.problem.rule_number})` : ""}`,
        { tone: "danger" },
      );
    },
  });

  const canSave = validation.length === 0 && !mut.isPending && rows !== null;

  return (
    <>
      <PageHeader
        title="Split rules"
        subtitle="One ACTIVE rule set per currency. Capture freezes a snapshot — later edits never rewrite history."
        actions={
          <Tabs
            tabs={[
              { value: "INR", label: "INR" },
              { value: "USD", label: "USD" },
            ]}
            value={currency}
            onChange={(v) => {
              setCurrency(v as Currency);
              setRows(null);
              setHydratedKey("");
            }}
          />
        }
      />

      {sets.isLoading && <Skeleton className="h-64 w-full" />}
      {sets.error && <ErrorBanner error={sets.error} onRetry={() => sets.refetch()} />}

      {rows && (
        <div className="grid gap-5 lg:grid-cols-3">
          <div className="lg:col-span-2 space-y-3">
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
                  <Select
                    value={row.rule_type}
                    disabled={row.destination_type !== "AVAILABLE"}
                    onChange={(e) =>
                      setRows(
                        rows.map((r) =>
                          r.key === row.key
                            ? { ...r, rule_type: e.target.value as SplitRuleType }
                            : r,
                        ),
                      )
                    }
                  >
                    <option value="PERCENTAGE">PERCENTAGE</option>
                    <option value="FIXED">FIXED</option>
                  </Select>
                  {row.destination_type === "AVAILABLE" && (
                    <Select
                      value={row.sub_vendor_organization_id ?? ""}
                      onChange={(e) =>
                        setRows(
                          rows.map((r) =>
                            r.key === row.key
                              ? { ...r, sub_vendor_organization_id: e.target.value || null }
                              : r,
                          ),
                        )
                      }
                    >
                      <option value="">sub-vendor org…</option>
                      <option value="pending">enter id manually</option>
                    </Select>
                  )}
                  {row.destination_type === "AVAILABLE" &&
                    row.sub_vendor_organization_id === "pending" && (
                      <input
                        className="h-9 rounded-lg bg-[#111310] border border-hairline px-3 text-sm font-mono"
                        placeholder="sub-vendor organization id"
                        onBlur={(e) =>
                          setRows(
                            rows.map((r) =>
                              r.key === row.key
                                ? { ...r, sub_vendor_organization_id: e.target.value || null }
                                : r,
                            ),
                          )
                        }
                      />
                    )}
                  <div className="ml-auto flex items-center gap-2">
                    {row.rule_type === "PERCENTAGE" ? (
                      <>
                        <input
                          type="number"
                          min={1}
                          max={10000}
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
                          className="w-28 h-9 rounded-lg bg-[#111310] border border-hairline px-3 text-sm font-mono"
                        />
                        <Mono className="w-16">bps = {(row.value / 100).toFixed(2)}%</Mono>
                      </>
                    ) : (
                      <>
                        <input
                          className="w-28 h-9 rounded-lg bg-[#111310] border border-hairline px-3 text-sm font-mono"
                          placeholder="minor units"
                          defaultValue={row.value}
                          onBlur={(e) => {
                            const v = Number(e.target.value);
                            setRows(
                              rows.map((r) =>
                                r.key === row.key ? { ...r, value: Math.max(1, v) } : r,
                              ),
                            );
                          }}
                        />
                        <Mono className="w-16">minor</Mono>
                      </>
                    )}
                    {row.destination_type === "AVAILABLE" && (
                      <Button
                        size="sm"
                        variant="ghost"
                        onClick={() => setRows(rows.filter((r) => r.key !== row.key))}
                        aria-label={`Remove rule ${i + 1}`}
                      >
                        ✕
                      </Button>
                    )}
                  </div>
                </div>
              </Card>
            ))}

            {(rows.filter((r) => r.destination_type === "AVAILABLE").length ?? 0) < 10 && (
              <Button
                variant="outline"
                onClick={() =>
                  setRows([
                    ...rows,
                    {
                      key: `draft-${Date.now()}`,
                      destination_type: "AVAILABLE",
                      sub_vendor_organization_id: null,
                      rule_type: "PERCENTAGE",
                      value: 500,
                    },
                  ])
                }
              >
                + Add AVAILABLE row ({rows.filter((r) => r.destination_type === "AVAILABLE").length}/10)
              </Button>
            )}
          </div>

          {/* Right rail: totals + validation + rounding preview */}
          <div className="space-y-4">
            <Card>
              <div className="text-xs text-ink2 mb-2">PERCENTAGE total</div>
              <div className="flex items-end justify-between mb-2">
                <span
                  className={`text-3xl font-semibold tabular-nums ${
                    pctTotal === TOTAL_BPS ? "text-green" : "text-[#f5d90a]"
                  }`}
                >
                  {pctTotal.toLocaleString()}
                </span>
                <span className="text-sm text-ink3">/ 10,000 bps</span>
              </div>
              <div className="h-2 rounded-full bg-white/5 overflow-hidden">
                <div
                  className={`h-full rounded-full transition-all ${pctTotal === TOTAL_BPS ? "bg-[#3ee163]" : "bg-[#f5d90a]"}`}
                  style={{ width: `${Math.min(100, (pctTotal / TOTAL_BPS) * 100)}%` }}
                />
              </div>
              {fixedTotal > 0 && (
                <p className="text-xs text-ink3 mt-3">
                  Plus FIXED legs: <Money amount={fixedTotal} currency={currency} /> per capture.
                </p>
              )}
              <Button
                variant="green"
                className="w-full mt-4"
                disabled={!canSave}
                onClick={() => mut.mutate()}
              >
                {mut.isPending ? "Replacing…" : "Save (atomic replace)"}
              </Button>
              {!canSave && !mut.isPending && (
                <p className="text-[11px] text-ink3 mt-2">
                  Save unlocks only when every rule passes and PERCENTAGE Σ is exactly 10,000 bps.
                </p>
              )}
            </Card>

            <Card>
              <div className="text-xs text-ink2 mb-2">Validation (FR-3.3)</div>
              {validation.length === 0 ? (
                <p className="text-sm text-green">All rules pass client-side.</p>
              ) : (
                <ul className="space-y-1.5 text-xs">
                  {validation.map((v, i) => (
                    <li key={i} className="text-[#f5d90a]">
                      {v.rule > 0 && <span className="font-mono">rule {v.rule}: </span>}
                      {v.msg}
                    </li>
                  ))}
                </ul>
              )}
            </Card>

            <Card>
              <div className="text-xs text-ink2 mb-2">Rounding preview (FR-3.4)</div>
              <p className="text-xs text-ink3 leading-relaxed">
                On capture of ₹10,001 with 200 bps fee: fee = floor(100001 × 200 / 10000) =
                ₹200.00 (2000 minor); remainder carries into the next leg — the final
                residual lands on the LAST leg so every group still sums to zero.
              </p>
              <p className="text-xs text-ink3 mt-2">
                Capture of {currency === "INR" ? "₹" : "$"}
                {parseMajorToMinor("10.01")! / 100} → check the intent&apos;s snapshot legs
                after your next capture to verify against real postings.
              </p>
            </Card>
          </div>
        </div>
      )}
    </>
  );
}
