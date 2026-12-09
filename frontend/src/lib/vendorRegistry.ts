"use client";

/**
 * Client-side sub-vendor registry (FRONTEND_PLAN §12 R1): the API has no
 * "list sub-vendors" endpoint, so vendors created through the Sub-vendors
 * page are cached here — the split-rules editor uses them to link AVAILABLE
 * rows to sub-vendor organization ids.
 */
export interface VendorRef {
  id: string;
  name: string;
}

const KEY = "pf.vendors";

export function getVendors(): VendorRef[] {
  if (typeof window === "undefined") return [];
  try {
    return JSON.parse(localStorage.getItem(KEY) ?? "[]") as VendorRef[];
  } catch {
    return [];
  }
}

export function addVendor(v: VendorRef): void {
  const current = getVendors();
  if (!current.some((x) => x.id === v.id)) {
    localStorage.setItem(KEY, JSON.stringify([...current, v]));
  }
}
