"use client";

/**
 * /reset-password (FR-1.6): landing for the emailed reset link
 * (`?token=…`). The token pairs with the 6-digit OTP from the same email;
 * without a token the visitor is sent to /forgot-password.
 */
import { Suspense } from "react";
import { useEffect, useState } from "react";
import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { PasswordResetFlow } from "@/components/password-reset";

function ResetWithToken() {
  const params = useSearchParams();
  const [token, setToken] = useState<string | null>(null);
  const [checked, setChecked] = useState(false);

  useEffect(() => {
    setToken(params.get("token"));
    setChecked(true);
  }, [params]);

  if (!checked) return null; // SSR-safe: wait for the token check
  if (!token) {
    return (
      <div className="pf-wash flex min-h-screen items-center justify-center p-4 text-center">
        <div className="max-w-sm rounded-2xl border border-hairline bg-surface p-6">
          <h1 className="text-lg font-semibold text-ink mb-1">Reset link incomplete</h1>
          <p className="text-xs text-ink2 mb-4">
            This link is missing its token. Start the reset again and use the
            latest email we sent you.
          </p>
          <Link href="/forgot-password" className="text-sm text-green hover:underline">
            Go to forgot password
          </Link>
        </div>
      </div>
    );
  }
  return <PasswordResetFlow initialToken={token} />;
}

export default function ResetPasswordPage() {
  return (
    <Suspense fallback={null}>
      <ResetWithToken />
    </Suspense>
  );
}
