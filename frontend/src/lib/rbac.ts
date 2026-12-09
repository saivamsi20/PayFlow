"use client";

/**
 * RBAC helpers — FRONTEND_PLAN §4.1 route table. Guards are UX only; the
 * backend stays the authority (cross-tenant 404 renders "Not found").
 */
import type { Role } from "./types";

export const ALL_ROLES: Role[] = [
  "PLATFORM_ADMIN",
  "MERCHANT_ADMIN",
  "FINANCE_MANAGER",
  "DEVELOPER",
];

type RoleSet = Role[];

/** Route → allowed roles (§4.1). Empty set = all signed-in roles. */
export const ROUTE_ROLES: Record<string, RoleSet> = {
  "/home": ALL_ROLES,
  "/dashboard": ALL_ROLES,
  "/payments": ALL_ROLES,
  "/wallets": ["PLATFORM_ADMIN", "MERCHANT_ADMIN", "FINANCE_MANAGER"],
  "/split-rules": ["MERCHANT_ADMIN", "FINANCE_MANAGER"],
  "/api-keys": ["MERCHANT_ADMIN", "DEVELOPER"],
  "/webhooks": ["MERCHANT_ADMIN", "DEVELOPER"],
  "/reconciliation": ["PLATFORM_ADMIN", "MERCHANT_ADMIN", "FINANCE_MANAGER"],
  "/users": ["MERCHANT_ADMIN"],
  "/sub-vendors": ["MERCHANT_ADMIN"],
  "/admin": ["PLATFORM_ADMIN"],
  "/admin/payments": ["PLATFORM_ADMIN"],
  "/admin/wallets": ["PLATFORM_ADMIN"],
  "/admin/organizations": ["PLATFORM_ADMIN"],
  "/developer": ["DEVELOPER", "MERCHANT_ADMIN"],
  "/developer/playground": ["DEVELOPER", "MERCHANT_ADMIN", "FINANCE_MANAGER"],
  "/developer/chaos": ["DEVELOPER", "MERCHANT_ADMIN"],
  "/settings": ALL_ROLES,
};

export function routeAllowed(pathname: string, role: Role | null): boolean {
  if (!role) return false;
  const exact = ROUTE_ROLES[pathname];
  if (exact) return exact.includes(role);
  // longest-prefix match for nested routes (e.g. /admin/organizations/x/split-rules)
  const hit = Object.keys(ROUTE_ROLES)
    .filter((r) => pathname.startsWith(r))
    .sort((a, b) => b.length - a.length)[0];
  if (!hit) return true; // pages without restriction
  return ROUTE_ROLES[hit].includes(role);
}

export function canCreatePayments(role: Role): boolean {
  return role !== "PLATFORM_ADMIN"; // PA never moves merchant funds (§7.5)
}

export function canSeeBalances(role: Role): boolean {
  return role !== "DEVELOPER"; // ledger/wallet balance hidden for DEV (PRD §3.2)
}
