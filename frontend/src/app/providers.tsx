"use client";

import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { useState } from "react";
import { useProactiveRefresh, useAuth } from "@/lib/auth";
import { refreshSession } from "@/lib/auth";
import { readRefreshToken } from "@/lib/auth";
import { usePathname, useRouter } from "next/navigation";
import { useEffect } from "react";

function SessionBootstrap() {
  // Restore a session from a persisted refresh token (reload / new tab).
  const router = useRouter();
  const pathname = usePathname();
  const accessToken = useAuth((s) => s.accessToken);
  const revoked = useAuth((s) => s.revoked);
  useProactiveRefresh();

  useEffect(() => {
    if (accessToken) return;
    const refresh = readRefreshToken();
    if (!refresh) return;
    void refreshSession().then((ok) => {
      if (ok && (pathname === "/" || pathname === "/login")) router.replace("/home");
    });
  }, [accessToken, pathname, router]);

  useEffect(() => {
    if (revoked) router.replace("/revoked");
  }, [revoked, router]);

  return null;
}

export default function Providers({ children }: { children: React.ReactNode }) {
  const [client] = useState(
    () =>
      new QueryClient({
        defaultOptions: {
          queries: {
            retry: 1,
            refetchOnWindowFocus: false,
          },
        },
      }),
  );
  return (
    <QueryClientProvider client={client}>
      <SessionBootstrap />
      {children}
    </QueryClientProvider>
  );
}
