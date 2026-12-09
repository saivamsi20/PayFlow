"use client";

/**
 * Console shell (FRONTEND_PLAN §4.2): auth guard + role-filtered sidebar,
 * topbar (health pill, org badge, user menu), gradient wash and the global
 * chaos toolbar (FR-7.7 gate). Backend remains the authority; guards are UX.
 */
import React, { useEffect } from "react";
import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { useAuth, readRefreshToken } from "@/lib/auth";
import { routeAllowed, canSeeBalances } from "@/lib/rbac";
import { GradientWash, RoleSplash, HealthPill } from "@/components/pf";
import { Button } from "@/components/ui";
import { cn } from "@/lib/utils";
import ChaosToolbar from "@/components/pf/ChaosToolbar";
const NAV: {
  section: string;
  items: { href: string; label: string; roles: string[] }[];
}[] = [
  {
    section: "Overview",
    items: [
      { href: "/home", label: "Home", roles: ["*"] },
      { href: "/dashboard", label: "Dashboard", roles: ["*"] },
    ],
  },
  {
    section: "Money",
    items: [
      { href: "/payments", label: "Payments", roles: ["*"] },
      {
        href: "/wallets",
        label: "Wallets & Ledger",
        roles: ["PLATFORM_ADMIN", "MERCHANT_ADMIN", "FINANCE_MANAGER"],
      },
      {
        href: "/split-rules",
        label: "Split rules",
        roles: ["MERCHANT_ADMIN", "FINANCE_MANAGER"],
      },
    ],
  },
  {
    section: "Integrations",
    items: [
      { href: "/api-keys", label: "API keys", roles: ["MERCHANT_ADMIN", "DEVELOPER"] },
      { href: "/webhooks", label: "Webhooks", roles: ["MERCHANT_ADMIN", "DEVELOPER"] },
      {
        href: "/developer",
        label: "Developer console",
        roles: ["DEVELOPER", "MERCHANT_ADMIN"],
      },
    ],
  },
  {
    section: "Assurance",
    items: [
      {
        href: "/reconciliation",
        label: "Reconciliation",
        roles: ["PLATFORM_ADMIN", "MERCHANT_ADMIN", "FINANCE_MANAGER"],
      },
    ],
  },
  {
    section: "Workspace",
    items: [
      { href: "/users", label: "Users", roles: ["MERCHANT_ADMIN"] },
      { href: "/sub-vendors", label: "Sub-vendors", roles: ["MERCHANT_ADMIN"] },
      { href: "/admin", label: "Platform admin", roles: ["PLATFORM_ADMIN"] },
      { href: "/settings", label: "Settings", roles: ["*"] },
    ],
  },
];

const TITLES: Record<string, string> = {
  "/home": "Home",
  "/dashboard": "Dashboard",
  "/payments": "Payments",
  "/wallets": "Wallets & Ledger",
  "/split-rules": "Split rules",
  "/api-keys": "API keys",
  "/webhooks": "Webhooks",
  "/reconciliation": "Reconciliation",
  "/users": "Users",
  "/sub-vendors": "Sub-vendors",
  "/admin": "Platform portfolio",
  "/admin/payments": "All-tenant payments",
  "/admin/wallets": "All wallets",
  "/developer": "Developer console",
  "/developer/playground": "Payment playground",
  "/developer/chaos": "Chaos Lab",
  "/settings": "Settings",
};

export default function ConsoleLayout({ children }: { children: React.ReactNode }) {
  const pathname = usePathname();
  const router = useRouter();
  const accessToken = useAuth((s) => s.accessToken);
  const role = useAuth((s) => s.role);
  const email = useAuth((s) => s.email);
  const freshLogin = useAuth((s) => s.freshLogin);
  const orgId = useAuth((s) => s.orgId);
  const logout = useAuth((s) => s.logout);
  const [restoring, setRestoring] = React.useState<boolean | null>(null);

  React.useEffect(() => {
    if (accessToken) {
      setRestoring(false);
      return;
    }
    // give the session-restoration effect one tick
    const t = setTimeout(() => {
      const has = !!readRefreshToken();
      if (!has) router.replace("/login");
      setRestoring(true);
    }, 600);
    return () => clearTimeout(t);
  }, [accessToken, router]);

  if (!accessToken && restoring !== false) {
    return (
      <div className="min-h-screen grid place-items-center">
        <div className="pf-skeleton h-10 w-48" />
      </div>
    );
  }

  if (!role) return null;

  const allowed = routeAllowed(pathname, role);
  const title =
    TITLES[pathname] ??
    (pathname.startsWith("/payments/") ? "Payment detail" : pathname);
  const chaosEnabled =
    process.env.NEXT_PUBLIC_CHAOS_ENABLED === "true" &&
    (role === "MERCHANT_ADMIN" || role === "DEVELOPER");

  return (
    <div className="pf-wash relative min-h-screen">
      <RoleSplash role={role} />
      {freshLogin && null}
      {/* Sidebar */}
      <aside
        className={cn(
          "fixed inset-y-0 left-0 z-20 w-60 border-r border-hairline bg-surface flex flex-col",
        )}
      >
        <Link href="/home" className="flex items-center gap-2.5 px-5 h-16 border-b border-hairline">
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img src="/logo.svg" alt="" width={22} height={22} />
          <span className="font-semibold tracking-tight text-ink">PayFlow</span>
        </Link>
        <nav className="flex-1 overflow-y-auto px-3 py-4 space-y-5">
          {NAV.map((group) => {
            const items = group.items.filter(
              (it) => it.roles.includes("*") || (role && it.roles.includes(role)),
            );
            if (!items.length) return null;
            return (
              <div key={group.section}>
                <div className="px-2 mb-1.5 text-[10px] font-semibold tracking-[0.14em] text-ink3 uppercase">
                  {group.section}
                </div>
                <ul className="space-y-0.5">
                  {items.map((it) => {
                    const active =
                      pathname === it.href || pathname.startsWith(it.href + "/");
                    return (
                      <li key={it.href}>
                        <Link
                          href={it.href}
                          className={cn(
                            "block rounded-lg px-3 h-[34px] leading-[34px] text-sm transition-colors relative",
                            active
                              ? "text-green bg-deep/40 border border-[#3ee163]/20 shadow-[inset_2px_0_0_#3ee163]"
                              : "text-ink2 hover:text-ink hover:bg-card",
                          )}
                        >
                          {it.label}
                        </Link>
                      </li>
                    );
                  })}
                </ul>
              </div>
            );
          })}
        </nav>
        <div className="px-4 py-3 border-t border-hairline">
          <div className="text-xs text-ink3 font-mono truncate" title={orgId ?? ""}>
            org {orgId?.slice(0, 8) ?? "—"}
          </div>
          {!canSeeBalances(role) && (
            <div className="text-[10px] text-ink3 mt-1">
              Ledger & balances hidden for your role
            </div>
          )}
        </div>
      </aside>

      {/* Content column */}
      <div className="relative z-10 pl-60">
        <header className="sticky top-0 z-30 h-16 border-b border-hairline bg-canvas/80 backdrop-blur flex items-center gap-4 px-6">
          <h2 className="text-sm font-semibold text-ink">{title}</h2>
          <div className="ml-auto flex items-center gap-3">
            <HealthPill />
            {role === "PLATFORM_ADMIN" && (
              <span className="rounded-full border border-[#c084fc]/30 bg-[#c084fc]/10 px-2.5 py-1 text-xs text-[#c084fc]">
                platform portfolio context
              </span>
            )}
            <div className="flex items-center gap-2">
              <span className="rounded-full border border-hairline bg-surface px-2.5 py-1 text-xs text-ink2">
                {role.replace("_", " ").toLowerCase()}
              </span>
              <Button
                variant="ghost"
                size="sm"
                onClick={() => {
                  void logout().then(() => router.replace("/login"));
                }}
              >
                {email ?? "Sign out"}
              </Button>
            </div>
          </div>
        </header>
        <main className="px-6 py-6 max-w-[1200px] mx-auto">
          {allowed ? (
            children
          ) : (
            <div className="rounded-xl border border-[#e5484d]/40 bg-[#e5484d]/10 px-6 py-10 text-center mt-10">
              <div className="text-2xl mb-2">🔒</div>
              <h2 className="text-base font-semibold text-ink">
                Not available for your role
              </h2>
              <p className="text-sm text-ink2 mt-1">
                Your role (<code className="font-mono">{role}</code>) cannot open{" "}
                <code className="font-mono">{pathname}</code>.
              </p>
              <Button variant="outline" className="mt-4" onClick={() => router.push("/home")}>
                Back to Home
              </Button>
            </div>
          )}
        </main>
      </div>
      {chaosEnabled && <ChaosToolbar />}
    </div>
  );
}
