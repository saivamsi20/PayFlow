"use client";

/**
 * /forgot-password (FR-1.6): step 1 of the reset flow — request the mail
 * with OTP + reset link, then verify and set a new password in one flow.
 */
import { PasswordResetFlow } from "@/components/password-reset";

export default function ForgotPasswordPage() {
  return <PasswordResetFlow initialToken={null} />;
}
