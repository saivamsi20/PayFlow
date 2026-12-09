"use client";

/**
 * PayFlow custom primitives (FRONTEND_PLAN §3.2) — signature components
 * extracted from the AI-CFO reference. Charts stay Recharts; motion is
 * restrained (150–250 ms) inside the console.
 */
import React from "react";
import { cn } from "@/lib/utils";
import { formatMinorUnits } from "@/lib/money";
import type { Currency, PaymentState, RunStatus, DeliveryStatus, Role } from "@/lib/types";
import { Button, Badge, Skeleton, Card } from "@/components/ui";
import { useQuery } from "@tanstack/react-query";
import { getHealth } from "@/lib/queries";
import { isApiError } from "@/lib/problems";

/* ------------------------------- Money ----------------------------------- */
export function Money({
  amount,
  currency,
  className,
}: {
  amount: number | bigint;
  currency: Currency;
  className?: string;
}) {
  return (
    <span className={cn("font-mono tabular-nums", className)}>
      {formatMinorUnits(amount, currency)}
    </span>
  );
}

/* ------------------------------ StatePill -------------------------------- */
const STATE_TONE: Record<PaymentState, string> = {
  CREATED: "bg-white/5 text-ink2 border-white/15",
  AUTHORIZED: "bg-[#f5d90a]/10 text-[#f5d90a] border-[#f5d90a]/30",
  CAPTURED: "bg-[#3ee163]/10 text-green border-[#3ee163]/30",
  SETTLED: "bg-deep/60 text-green border-[#3ee163]/25",
  REFUNDED: "bg-[#c084fc]/10 text-[#c084fc] border-[#c084fc]/30",
  FAILED: "bg-[#e5484d]/10 text-[#ff8589] border-[#e5484d]/30",
};
export function StatePill({ state }: { state: PaymentState }) {
  return (
    <span
      className={cn(
        "inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-xs font-medium",
        STATE_TONE[state],
      )}
    >
      <span className="h-1.5 w-1.5 rounded-full bg-current" />
      {state}
    </span>
  );
}

export function DeliveryPill({ status }: { status: DeliveryStatus }) {
  const map: Record<DeliveryStatus, string> = {
    SUCCEEDED: STATE_TONE.CAPTURED,
    RETRY_SCHEDULED: STATE_TONE.AUTHORIZED,
    DEAD_LETTERED: STATE_TONE.FAILED,
  };
  return (
    <span
      className={cn(
        "inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-xs font-medium",
        map[status],
      )}
    >
      {status}
    </span>
  );
}

export function RunPill({ status }: { status: RunStatus }) {
  const tone =
    status === "COMPLETED"
      ? STATE_TONE.CAPTURED
      : status === "COMPLETED_WITH_ANOMALIES"
        ? STATE_TONE.AUTHORIZED
        : STATE_TONE.FAILED;
  return (
    <span
      className={cn(
        "inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-xs font-medium",
        tone,
      )}
    >
      {status}
    </span>
  );
}

/* ------------------------------ GradientWash ------------------------------ */
export function GradientWash() {
  return <div className="pf-wash" aria-hidden />;
}

/* ------------------------------- StatTile -------------------------------- */
export function StatTile({
  label,
  children,
  delta,
  hint,
  loading,
}: {
  label: string;
  children: React.ReactNode;
  delta?: string;
  hint?: string;
  loading?: boolean;
}) {
  return (
    <div className="rounded-xl border border-hairline bg-card p-4 relative overflow-hidden group hover:bg-card-hover transition-colors">
      <div className="text-xs text-ink2">{label}</div>
      {loading ? (
        <Skeleton className="h-9 w-28 mt-2" />
      ) : (
        <div className="mt-1.5 text-3xl font-semibold tracking-tight text-ink tabular-nums">
          {children}
        </div>
      )}
      <div className="mt-1 flex items-center gap-2">
        {delta && (
          <span className="text-xs text-green font-medium">{delta}</span>
        )}
        {hint && <span className="text-xs text-ink3">{hint}</span>}
      </div>
      <div className="absolute -right-6 -bottom-8 h-24 w-24 rounded-full bg-glow blur-2xl opacity-70 group-hover:opacity-100 transition-opacity" />
    </div>
  );
}

/* ------------------------------ PageHeader ------------------------------- */
export function PageHeader({
  title,
  subtitle,
  actions,
}: {
  title: string;
  subtitle?: React.ReactNode;
  actions?: React.ReactNode;
}) {
  return (
    <div className="flex flex-wrap items-end justify-between gap-3 mb-6">
      <div>
        <h1 className="text-[22px] leading-7 font-semibold tracking-tight text-ink">
          {title}
        </h1>
        {subtitle && <p className="text-sm text-ink2 mt-1">{subtitle}</p>}
      </div>
      {actions && <div className="flex items-center gap-2">{actions}</div>}
    </div>
  );
}

/* ------------------------------ EmptyState ------------------------------- */
export function EmptyState({
  title,
  body,
  action,
}: {
  title: string;
  body?: string;
  action?: React.ReactNode;
}) {
  return (
    <div className="rounded-xl border border-dashed border-hairline bg-card/50 px-8 py-14 text-center">
      <svg width="72" height="40" viewBox="0 0 72 40" className="mx-auto mb-4" aria-hidden>
        <g stroke="#262a24" strokeWidth="2">
          <line x1="6" y1="10" x2="52" y2="10" />
          <line x1="6" y1="19" x2="66" y2="19" />
          <line x1="6" y1="28" x2="40" y2="28" />
        </g>
        <circle cx="58" cy="28" r="7" fill="#1f5229" stroke="#3ee163" />
        <path d="M55 28l2.2 2.4L61.5 26" stroke="#3ee163" strokeWidth="1.6" fill="none" />
      </svg>
      <div className="text-sm font-medium text-ink">{title}</div>
      {body && <div className="text-xs text-ink2 mt-1 max-w-md mx-auto">{body}</div>}
      {action && <div className="mt-4 flex justify-center">{action}</div>}
    </div>
  );
}

/* ------------------------------ ErrorBanner ------------------------------ */
export function ErrorBanner({
  error,
  onRetry,
}: {
  error: unknown;
  onRetry?: () => void;
}) {
  if (!error) return null;
  const api = isApiError(error) ? error : null;
  return (
    <div
      role="alert"
      className="rounded-xl border border-[#e5484d]/40 bg-[#e5484d]/10 px-4 py-3 text-sm"
    >
      <div className="font-medium text-[#ffb3b6]">
        {api?.title ?? "Request failed"}
        {api?.code ? (
          <code className="ml-2 font-mono text-xs text-[#ff8589]">{api.code}</code>
        ) : null}
      </div>
      {(api?.detail || (error as Error).message) && (
        <div className="text-ink2 mt-1 text-xs">{api?.detail ?? (error as Error).message}</div>
      )}
      {api?.correlationId && (
        <button
          className="mt-2 font-mono text-xs text-ink3 hover:text-ink2 underline underline-offset-2"
          onClick={() => navigator.clipboard?.writeText(api.correlationId ?? "")}
          title="Copy correlation id"
        >
          {api.correlationId}
        </button>
      )}
      {onRetry && (
        <div className="mt-2">
          <Button size="sm" variant="outline" onClick={onRetry}>
            Retry
          </Button>
        </div>
      )}
    </div>
  );
}

/* ------------------------------- CopyOnce -------------------------------- */
export function CopyOnce({ value, caption }: { value: string; caption?: string }) {
  const [revealed, setRevealed] = React.useState(false);
  const [copied, setCopied] = React.useState(false);
  return (
    <div className="rounded-xl border border-[#3ee163]/30 bg-deep/30 p-4">
      {caption && <div className="text-xs text-ink2 mb-2">{caption}</div>}
      <div className="flex items-center gap-2">
        <code
          className={cn(
            "flex-1 font-mono text-sm rounded-lg bg-black/40 px-3 py-2 overflow-x-auto whitespace-nowrap",
            !revealed && "blur-sm select-none",
          )}
        >
          {revealed ? value : "•".repeat(Math.min(value.length, 44))}
        </code>
        {!revealed ? (
          <Button size="sm" variant="subtle" onClick={() => setRevealed(true)}>
            Reveal
          </Button>
        ) : (
          <Button
            size="sm"
            variant="green"
            onClick={() => {
              navigator.clipboard?.writeText(value);
              setCopied(true);
              setTimeout(() => setCopied(false), 2000);
            }}
          >
            {copied ? "Copied" : "Copy now"}
          </Button>
        )}
      </div>
      <div className="text-xs text-[#f5d90a] mt-2">
        Shown once — copy it now; PayFlow cannot display it again.
      </div>
    </div>
  );
}

/* ------------------------------ ConfirmDialog ----------------------------- */
export function HoldButton({
  onHold,
  label,
  disabled,
}: {
  onHold: () => void;
  label: string;
  disabled?: boolean;
}) {
  const [progress, setProgress] = React.useState(0);
  const timer = React.useRef<ReturnType<typeof setInterval> | null>(null);
  const stop = React.useCallback(() => {
    if (timer.current) clearInterval(timer.current);
    timer.current = null;
    setProgress(0);
  }, []);
  React.useEffect(() => stop, [stop]);
  const start = () => {
    if (timer.current) return;
    timer.current = setInterval(() => {
      setProgress((p) => {
        if (p >= 100) {
          stop();
          onHold();
          return 100;
        }
        return p + 7;
      });
    }, 50);
  };
  return (
    <Button
      variant="danger"
      disabled={disabled}
      onMouseDown={start}
      onMouseUp={stop}
      onMouseLeave={stop}
      onTouchStart={start}
      onTouchEnd={stop}
      className="relative overflow-hidden"
      style={{
        background: `linear-gradient(90deg, rgba(229,72,77,${0.25 + (progress / 100) * 0.55}) ${progress}%, transparent ${progress}%)`,
      }}
    >
      {label}
    </Button>
  );
}

/* ------------------------------- HealthPill ------------------------------ */
export function HealthPill() {
  const { data, isError } = useQuery({
    queryKey: ["health"],
    queryFn: getHealth,
    refetchInterval: 30_000,
    staleTime: 25_000,
    retry: 1,
  });
  const up = !isError && data?.status === "UP";
  const parts = data?.components
    ? Object.entries(data.components)
        .map(([k, v]) => `${k}: ${v.status}`)
        .join(" · ")
    : "";
  return (
    <span
      title={up ? parts || "All systems up" : "Health check failed"}
      className="inline-flex items-center gap-1.5 rounded-full border border-hairline bg-surface px-2.5 py-1 text-xs text-ink2"
    >
      <span
        className={cn(
          "h-2 w-2 rounded-full",
          up ? "bg-green shadow-[0_0_8px_rgba(62,225,99,0.8)]" : "bg-danger",
        )}
      />
      {up ? "Operational" : "Degraded"}
    </span>
  );
}

/* -------------------------------- CheckList ------------------------------- */
export function CheckList({
  items,
}: {
  items: { ok: boolean; text: string }[];
}) {
  return (
    <ul className="space-y-2">
      {items.map((it, i) => (
        <li key={i} className="flex items-start gap-2 text-sm">
          <span
            className={cn(
              "mt-0.5 inline-flex h-4 w-4 items-center justify-center rounded-full text-[10px] font-bold",
              it.ok ? "bg-[#3ee163]/20 text-green" : "bg-[#f5d90a]/15 text-[#f5d90a]",
            )}
            aria-hidden
          >
            {it.ok ? "✓" : "!"}
          </span>
          <span className={it.ok ? "text-ink2" : "text-[#f5d90a]"}>{it.text}</span>
        </li>
      ))}
    </ul>
  );
}

/* ------------------------------- RoleSplash ------------------------------- */
const ROLE_LABEL: Record<Role, string> = {
  PLATFORM_ADMIN: "Platform Admin Role",
  MERCHANT_ADMIN: "Merchant Admin Role",
  FINANCE_MANAGER: "Finance Manager Role",
  DEVELOPER: "Developer Role",
};
export function RoleSplash({ role }: { role: Role }) {
  const [gone, setGone] = React.useState(true);
  React.useEffect(() => {
    setGone(false);
    const t = setTimeout(() => setGone(true), 1200);
    return () => clearTimeout(t);
  }, [role]);
  if (gone) return null;
  return (
    <div className="fixed inset-0 z-[80] flex items-center justify-center bg-canvas/95">
      <div className="pf-rise rounded-full border border-[#3ee163]/30 bg-deep/40 px-8 py-4 text-lg font-medium text-green tracking-wide shadow-[0_0_60px_rgba(62,225,99,0.15)]">
        {ROLE_LABEL[role]}
      </div>
    </div>
  );
}

/* ----------------------------- Relative time ------------------------------ */
export function relTime(iso: string | null): string {
  if (!iso) return "—";
  const diff = Date.now() - new Date(iso).getTime();
  if (diff < 60_000) return "≤ 1 min ago";
  if (diff < 3_600_000) return `${Math.floor(diff / 60_000)} min ago`;
  if (diff < 86_400_000) return `${Math.floor(diff / 3_600_000)} h ago`;
  return new Date(iso).toLocaleString(undefined, {
    dateStyle: "medium",
    timeStyle: "short",
  });
}

export function Mono({ children, className }: { children: React.ReactNode; className?: string }) {
  return <span className={cn("font-mono text-xs text-ink2", className)}>{children}</span>;
}

export function CopyId({ id }: { id: string }) {
  const [copied, setCopied] = React.useState(false);
  const short = id.length > 13 ? `${id.slice(0, 13)}…` : id;
  return (
    <button
      onClick={() => {
        navigator.clipboard?.writeText(id);
        setCopied(true);
        setTimeout(() => setCopied(false), 1500);
      }}
      className="font-mono text-xs text-ink2 hover:text-green underline-offset-2"
      title={`Copy ${id}`}
    >
      {copied ? "copied ✓" : short}
    </button>
  );
}

export { Badge, Skeleton, Card };
