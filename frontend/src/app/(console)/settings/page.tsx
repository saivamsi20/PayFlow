"use client";

/**
 * Settings — `/settings` (FRONTEND_PLAN §7.14). Profile, session (access
 * token countdown), appearance density, developer diagnostics (recent
 * correlation ids). No custom roles / SSO (PRD non-goals).
 */
import { useState } from "react";
import { useAuth } from "@/lib/auth";
import { PageHeader, Mono, Badge } from "@/components/pf";
import { Card, Button, Switch, toast } from "@/components/ui";
import { useRouter } from "next/navigation";

const CORRID_KEY = "pf.corrids";
export function rememberCorrelation(id: string, status: number) {
  if (typeof window === "undefined") return;
  try {
    const raw = JSON.parse(localStorage.getItem(CORRID_KEY) ?? "[]") as
      { id: string; status: number; at: number }[];
    raw.unshift({ id, status, at: Date.now() });
    localStorage.setItem(CORRID_KEY, JSON.stringify(raw.slice(0, 20)));
  } catch { /* private mode */ }
}

export default function SettingsPage() {
  const router = useRouter();
  const email = useAuth((s) => s.email);
  const role = useAuth((s) => s.role);
  const orgId = useAuth((s) => s.orgId);
  const expiresAt = useAuth((s) => s.expiresAt);
  const logout = useAuth((s) => s.logout);
  const [compact, setCompact] = useState(false);

  const secondsLeft = expiresAt ? Math.max(0, Math.round((expiresAt - Date.now()) / 1000)) : null;
  let corrids: { id: string; status: number; at: number }[] = [];
  if (typeof window !== "undefined") {
    try {
      corrids = JSON.parse(localStorage.getItem(CORRID_KEY) ?? "[]");
    } catch { corrids = []; }
  }

  return (
    <>
      <PageHeader title="Settings" subtitle="Profile, session and diagnostics — no custom roles or SSO (PRD non-goals)." />

      <div className="grid gap-4 lg:grid-cols-2">
        <Card>
          <h3 className="text-sm font-semibold text-ink mb-3">Profile</h3>
          <dl className="space-y-2 text-sm">
            <div className="flex justify-between">
              <dt className="text-ink2">Email</dt>
              <dd>{email ?? "—"}</dd>
            </div>
            <div className="flex justify-between">
              <dt className="text-ink2">Role</dt>
              <dd><Badge tone="green">{role}</Badge></dd>
            </div>
            <div className="flex justify-between items-center">
              <dt className="text-ink2">Organization</dt>
              <dd><Mono>{orgId ?? "—"}</Mono></dd>
            </div>
          </dl>
        </Card>

        <Card>
          <h3 className="text-sm font-semibold text-ink mb-3">Session</h3>
          <div className="text-sm text-ink2 mb-2">
            Access token {secondsLeft != null ? `expires in ${Math.floor(secondsLeft / 60)}m ${secondsLeft % 60}s` : "—"}.
            Silent refresh runs 60 s before expiry.
          </div>
          <Button
            variant="danger"
            onClick={() => {
              void logout().then(() => {
                toast("Signed out — refresh family revoked");
                router.replace("/login");
              });
            }}
          >
            Sign out (revoke refresh family)
          </Button>
        </Card>

        <Card>
          <h3 className="text-sm font-semibold text-ink mb-3">Appearance</h3>
          <div className="flex items-center justify-between text-sm">
            <span className="text-ink2">Compact density</span>
            <Switch checked={compact} onChange={(v) => { setCompact(v); toast("Density is a per-tab preference"); }} />
          </div>
        </Card>

        <Card>
          <h3 className="text-sm font-semibold text-ink mb-3">Developer diagnostics</h3>
          {corrids.length === 0 ? (
            <p className="text-xs text-ink3">
              Correlation ids of failed/abnormal requests appear here (last 20).
            </p>
          ) : (
            <ul className="space-y-1 max-h-40 overflow-y-auto">
              {corrids.map((c, i) => (
                <li key={i} className="flex items-center justify-between text-xs">
                  <Mono>{c.id}</Mono>
                  <Mono className={c.status >= 400 ? "text-[#ff8589]" : "text-green"}>{c.status}</Mono>
                </li>
              ))}
            </ul>
          )}
        </Card>
      </div>
    </>
  );
}
