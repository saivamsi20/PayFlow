"use client";

/**
 * PayFlow UI primitives — lean shadcn-style kit styled with the Emerald
 * tokens (FRONTEND_PLAN §3.1). Kept dependency-free on purpose: Radix deps
 * remain available for future upgrades, these cover the console needs.
 */
import React from "react";
import { cn } from "@/lib/utils";

/* ------------------------------- Button ---------------------------------- */
export function Button({
  className,
  variant = "default",
  size = "md",
  ...props
}: React.ButtonHTMLAttributes<HTMLButtonElement> & {
  variant?: "default" | "green" | "ghost" | "outline" | "danger" | "subtle";
  size?: "sm" | "md" | "lg" | "icon";
}) {
  const variants: Record<string, string> = {
    default:
      "bg-card text-ink border border-hairline hover:bg-card-hover",
    green:
      "bg-[#3ee163] text-[#08130a] font-semibold hover:bg-[#4bef72] shadow-[0_0_24px_rgba(62,225,99,0.25)]",
    ghost: "text-ink2 hover:text-ink hover:bg-card",
    outline:
      "border border-hairline text-ink hover:bg-card hover:border-white/20",
    danger:
      "bg-[#e5484d]/15 text-[#ff8589] border border-[#e5484d]/40 hover:bg-[#e5484d]/25",
    subtle: "bg-deep/40 text-green border border-[#3ee163]/25 hover:bg-deep/60",
  };
  const sizes: Record<string, string> = {
    sm: "h-8 px-3 text-xs",
    md: "h-9 px-4 text-sm",
    lg: "h-11 px-6 text-sm",
    icon: "h-9 w-9",
  };
  return (
    <button
      className={cn(
        "inline-flex items-center justify-center gap-2 rounded-lg transition-colors disabled:opacity-40 disabled:pointer-events-none whitespace-nowrap",
        variants[variant],
        sizes[size],
        className,
      )}
      {...props}
    />
  );
}

/* -------------------------------- Input ---------------------------------- */
export function Input({
  className,
  ...props
}: React.InputHTMLAttributes<HTMLInputElement>) {
  return (
    <input
      className={cn(
        "h-9 w-full rounded-lg bg-[#111310] border border-hairline px-3 text-sm text-ink placeholder:text-ink3",
        "focus:outline-none focus:ring-2 focus:ring-[#3ee163]/40",
        className,
      )}
      {...props}
    />
  );
}

export function Label({
  className,
  ...props
}: React.LabelHTMLAttributes<HTMLLabelElement>) {
  return (
    <label
      className={cn("text-xs font-medium text-ink2 mb-1.5 block", className)}
      {...props}
    />
  );
}

export function Textarea({
  className,
  ...props
}: React.TextareaHTMLAttributes<HTMLTextAreaElement>) {
  return (
    <textarea
      className={cn(
        "w-full rounded-lg bg-[#111310] border border-hairline px-3 py-2 text-sm text-ink placeholder:text-ink3 font-mono",
        "focus:outline-none focus:ring-2 focus:ring-[#3ee163]/40",
        className,
      )}
      {...props}
    />
  );
}

/* -------------------------------- Card ----------------------------------- */
export function Card({
  className,
  ...props
}: React.HTMLAttributes<HTMLDivElement>) {
  return (
    <div
      className={cn(
        "rounded-xl border border-hairline bg-card p-5",
        className,
      )}
      {...props}
    />
  );
}

/* -------------------------------- Badge ---------------------------------- */
export function Badge({
  className,
  tone = "neutral",
  ...props
}: React.HTMLAttributes<HTMLSpanElement> & {
  tone?: "neutral" | "green" | "warning" | "danger" | "violet" | "deep";
}) {
  const tones: Record<string, string> = {
    neutral: "bg-white/5 text-ink2 border-hairline",
    green: "bg-[#3ee163]/10 text-green border-[#3ee163]/25",
    warning: "bg-[#f5d90a]/10 text-[#f5d90a] border-[#f5d90a]/25",
    danger: "bg-[#e5484d]/10 text-[#ff8589] border-[#e5484d]/30",
    violet: "bg-[#c084fc]/10 text-[#c084fc] border-[#c084fc]/25",
    deep: "bg-deep/50 text-green border-[#3ee163]/20",
  };
  return (
    <span
      className={cn(
        "inline-flex items-center gap-1 rounded-full border px-2.5 py-0.5 text-xs font-medium",
        tones[tone],
        className,
      )}
      {...props}
    />
  );
}

/* ------------------------------- Skeleton -------------------------------- */
export function Skeleton({ className }: { className?: string }) {
  return <div className={cn("pf-skeleton", className)} />;
}

/* --------------------------------- Tabs ---------------------------------- */
export function Tabs({
  tabs,
  value,
  onChange,
  className,
}: {
  tabs: { value: string; label: string }[];
  value: string;
  onChange: (v: string) => void;
  className?: string;
}) {
  return (
    <div
      role="tablist"
      className={cn(
        "inline-flex items-center gap-1 rounded-xl border border-hairline bg-surface p-1",
        className,
      )}
    >
      {tabs.map((t) => (
        <button
          key={t.value}
          role="tab"
          aria-selected={value === t.value}
          onClick={() => onChange(t.value)}
          className={cn(
            "rounded-lg px-3 h-8 text-sm transition-colors",
            value === t.value
              ? "bg-deep/60 text-green border border-[#3ee163]/20"
              : "text-ink2 hover:text-ink",
          )}
        >
          {t.label}
        </button>
      ))}
    </div>
  );
}

/* -------------------------------- Select --------------------------------- */
export function Select({
  className,
  children,
  ...props
}: React.SelectHTMLAttributes<HTMLSelectElement>) {
  return (
    <select
      className={cn(
        "h-9 rounded-lg bg-[#111310] border border-hairline px-3 text-sm text-ink",
        "focus:outline-none focus:ring-2 focus:ring-[#3ee163]/40",
        className,
      )}
      {...props}
    >
      {children}
    </select>
  );
}

/* -------------------------------- Switch --------------------------------- */
export function Switch({
  checked,
  onChange,
  disabled,
  label,
}: {
  checked: boolean;
  onChange: (v: boolean) => void;
  disabled?: boolean;
  label?: string;
}) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={label}
      disabled={disabled}
      onClick={() => onChange(!checked)}
      className={cn(
        "relative h-6 w-10 rounded-full transition-colors disabled:opacity-40",
        checked ? "bg-[#3ee163]/80" : "bg-white/10",
      )}
    >
      <span
        className={cn(
          "absolute top-0.5 h-5 w-5 rounded-full bg-white transition-transform",
          checked ? "translate-x-[18px]" : "translate-x-0.5",
        )}
      />
    </button>
  );
}

/* -------------------------------- Modal ---------------------------------- */
export function Modal({
  open,
  onClose,
  title,
  children,
  wide,
}: {
  open: boolean;
  onClose: () => void;
  title: string;
  children: React.ReactNode;
  wide?: boolean;
}) {
  if (!open) return null;
  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center p-4">
      <div
        className="absolute inset-0 bg-black/70 backdrop-blur-sm"
        onClick={onClose}
        aria-hidden
      />
      <div
        role="dialog"
        aria-modal="true"
        aria-label={title}
        className={cn(
          "relative z-10 pf-rise w-full rounded-2xl border border-hairline bg-surface p-6 max-h-[85vh] overflow-y-auto",
          wide ? "max-w-2xl" : "max-w-md",
        )}
      >
        <div className="flex items-center justify-between mb-4">
          <h2 className="text-base font-semibold text-ink">{title}</h2>
          <Button variant="ghost" size="icon" onClick={onClose} aria-label="Close">
            ✕
          </Button>
        </div>
        {children}
      </div>
    </div>
  );
}

/* -------------------------------- Table ---------------------------------- */
export function Table({
  children,
  className,
}: {
  children: React.ReactNode;
  className?: string;
}) {
  return (
    <div className={cn("overflow-x-auto rounded-xl border border-hairline", className)}>
      <table className="w-full text-sm">{children}</table>
    </div>
  );
}
export function Th({
  children,
  className,
}: {
  children?: React.ReactNode;
  className?: string;
}) {
  return (
    <th
      className={cn(
        "sticky top-0 bg-card px-4 py-2.5 text-left text-xs font-medium text-ink3 border-b border-hairline whitespace-nowrap",
        className,
      )}
    >
      {children}
    </th>
  );
}
export function Td({
  children,
  className,
}: {
  children?: React.ReactNode;
  className?: string;
}) {
  return (
    <td className={cn("px-4 py-2.5 border-b border-hairline/60 text-ink", className)}>
      {children}
    </td>
  );
}

/* -------------------------------- Toast ---------------------------------- */
let toastFn: ((msg: string, opts?: { tone?: "green" | "danger" }) => void) | null =
  null;
export function registerToast(
  fn: (msg: string, opts?: { tone?: "green" | "danger" }) => void,
) {
  toastFn = fn;
}
export function toast(msg: string, opts?: { tone?: "green" | "danger" }) {
  toastFn?.(msg, opts);
}

/* --------------------------- Toaster (mount once) ------------------------- */
export function Toaster() {
  const [items, setItems] = React.useState<
    { id: number; msg: string; tone: "green" | "danger" }[]
  >([]);
  React.useEffect(() => {
    registerToast((msg, opts) => {
      const id = Date.now() + Math.random();
      setItems((xs) => [...xs, { id, msg, tone: opts?.tone ?? "green" }]);
      setTimeout(() => setItems((xs) => xs.filter((x) => x.id !== id)), 4200);
    });
  }, []);
  return (
    <div className="fixed bottom-4 right-4 z-[70] flex flex-col gap-2">
      {items.map((t) => (
        <div
          key={t.id}
          className={cn(
            "pf-rise rounded-xl border px-4 py-3 text-sm shadow-xl max-w-sm",
            t.tone === "green"
              ? "bg-deep/90 border-[#3ee163]/30 text-ink"
              : "bg-[#2a0d10]/95 border-[#e5484d]/40 text-[#ffb3b6]",
          )}
        >
          {t.msg}
        </div>
      ))}
    </div>
  );
}
